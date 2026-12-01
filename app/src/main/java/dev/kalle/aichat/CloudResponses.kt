package dev.kalle.aichat

import okhttp3.Response
import okio.BufferedSource
import org.json.JSONObject
import java.io.EOFException
import java.io.IOException

/** Safe diagnostics: never include arbitrary server text, prompts, credentials or URLs. */
internal class CloudFailure(
    val status: Int,val code: String,val requestId: String,val param: String="",val shape: String=""
): IOException(listOf("HTTP $status",code,param.takeIf { it.isNotBlank() }?.let { "Field $it" },shape,
    requestId.takeIf { it.isNotBlank() }?.let { "Request $it" }).filterNotNull().filter { it.isNotBlank() }.joinToString(" · "))

/** Reads the same Responses request as SSE or an explicitly completed JSON response. No retry. */
internal object CloudResponses {
    private const val JSON_LIMIT=1048576L
    private const val LINE_LIMIT=262144L
    private const val STREAM_LIMIT=4194304L
    private const val TEXT_LIMIT=24000
    private fun identifier(value: Any?)=(value as? String)?.takeIf { it.matches(Regex("[A-Za-z0-9_.\\[\\]-]{1,100}")) }.orEmpty()
    private fun requestId(response: Response)=identifier(response.header("x-request-id") ?: response.header("openai-request-id"))
    private fun failure(response: Response,code: String,shape: String="",error: JSONObject?=null)=CloudFailure(
        response.code,identifier(error?.opt("code")).ifBlank { code },requestId(response),identifier(error?.opt("param")),shape)
    private fun errorObject(json: JSONObject)=json.optJSONObject("error") ?: json.optJSONObject("response")?.optJSONObject("error")
    private fun shape(json: JSONObject)=when {
        json.has("error") && !json.isNull("error") -> "JSON error"
        json.has("detail") -> "JSON detail"
        json.optString("object")=="response" -> "JSON response"
        else -> "JSON object"
    }
    private fun json(source: BufferedSource,response: Response): JSONObject {
        if(source.request(JSON_LIMIT+1)) throw failure(response,"response_too_large")
        return try { JSONObject(source.readUtf8().removePrefix("\uFEFF")) }
        catch(_: Exception) { throw failure(response,"invalid_json_response") }
    }
    private fun completedText(json: JSONObject,response: Response,finalOnly: Boolean): String {
        errorObject(json)?.let { throw failure(response,"response_failed",shape(json),it) }
        if(json.optString("object")!="response" || json.optString("status")!="completed")
            throw failure(response,"response_not_completed",shape(json))
        val output=json.optJSONArray("output") ?: throw failure(response,"missing_response_output",shape(json))
        val text=StringBuilder()
        for(i in 0 until output.length()) {
            val item=output.optJSONObject(i) ?: continue
            if(item.optString("type")!="message" || item.optString("role")!="assistant") continue
            if(item.optString("status")!="completed") throw failure(response,"message_not_completed",shape(json))
            val content=item.optJSONArray("content") ?: continue
            for(j in 0 until content.length()) {
                val part=content.optJSONObject(j) ?: continue
                val field=when(part.optString("type")) { "output_text" -> "text"; "refusal" -> "refusal"; else -> continue }
                if (finalOnly && field=="refusal") throw failure(response,"response_refused")
                if (finalOnly && item.optString("phase")=="commentary") continue
                val value=part.opt(field) as? String ?: throw failure(response,"invalid_response_text")
                text.append(value)
                if(text.length>TEXT_LIMIT) throw failure(response,"reply_too_long")
            }
        }
        return text.toString()
    }
    fun read(response: Response,onText: (String)->Unit): String = read(response,false,onText = onText)

    fun read(response: Response,finalOnly: Boolean,allowEmpty: Boolean = false,onText: (String)->Unit): String {
        val source=response.body?.source() ?: throw failure(response,"empty_response")
        val media=response.body?.contentType()
        val isSse=media?.type.equals("text",true) && media?.subtype.equals("event-stream",true)
        if(!response.isSuccessful) {
            // Admission failures can use {detail:...}, rather than the standard {error:{...}}.
            val body=runCatching { json(source,response) }.getOrNull()
            throw failure(response,"request_rejected",body?.let(::shape) ?: "Non-JSON error",body?.let(::errorObject))
        }
        if(isSse) return stream(source,response,finalOnly,allowEmpty,onText)
        // Some gateways omit/mislabel Content-Type. Inspect bounded bytes without consuming them.
        source.request(64)
        val prefix=source.buffer.clone().readUtf8(minOf(source.buffer.size,256)).removePrefix("\uFEFF").trimStart()
        if(listOf("data:","event:",":","id:","retry:").any(prefix::startsWith)) return stream(source,response,finalOnly,allowEmpty,onText)
        if(prefix.startsWith("{") || media?.subtype=="json" || media?.subtype?.endsWith("+json")==true) {
            val body=json(source,response)
            if(body.has("detail") || body.has("error") && !body.isNull("error"))
                throw failure(response,"request_rejected",shape(body),errorObject(body))
            val text=completedText(body,response,finalOnly)
            if(text.isBlank() && !allowEmpty) throw failure(response,"completed_without_text",shape(body))
            onText(text)
            return text
        }
        throw failure(response,"unexpected_response_format",when {
            prefix.isEmpty() -> "Empty body"
            prefix.startsWith("<") -> "HTML body"
            else -> "Unrecognized body"
        })
    }
    private fun stream(source: BufferedSource,response: Response,finalOnly: Boolean,allowEmpty: Boolean,onText: (String)->Unit): String {
        val text=StringBuilder()
        val commentary = mutableSetOf<Int>()
        var finalText: String?=null
        val parser=CloudEvents { event ->
            when(event.optString("type")) {
                "response.output_item.added" -> {
                    val index = event.optInt("output_index", -1)
                    if (finalOnly && index >= 0 && event.optJSONObject("item")?.optString("phase") == "commentary") {
                        commentary.add(index)
                    }
                }
                "response.output_text.delta","response.refusal.delta" -> {
                    if (finalOnly && event.optInt("output_index", -1) in commentary) return@CloudEvents
                    if (finalOnly && event.optString("type")=="response.refusal.delta") throw failure(response,"response_refused")
                    val delta=event.opt("delta") as? String ?: throw failure(response,"invalid_stream_delta")
                    text.append(delta)
                    if(text.length>TEXT_LIMIT) throw failure(response,"reply_too_long")
                    onText(text.toString())
                }
                "response.completed" -> event.optJSONObject("response")?.let { finalText=completedText(it,response,finalOnly) }
                "response.failed","response.incomplete","error" -> throw failure(response,"response_failed_or_incomplete","SSE error",errorObject(event) ?: event)
            }
        }
        var bytes=0L
        var first=true
        while(!parser.terminal) {
            var eof=false
            var line=try { source.readUtf8LineStrict(LINE_LIMIT) }
            catch(_: EOFException) {
                if(source.buffer.size>LINE_LIMIT) throw failure(response,"response_event_too_large")
                eof=true
                source.readUtf8().removeSuffix("\r")
            }
            bytes+=line.toByteArray(Charsets.UTF_8).size+1
            if(bytes>STREAM_LIMIT) throw failure(response,"response_stream_too_large")
            if(first) { line=line.removePrefix("\uFEFF"); first=false }
            try { parser.line(line) }
            catch(e: CloudFailure) { throw e }
            catch(_: Exception) { throw failure(response,"invalid_response_event") }
            if(eof) break
        }
        try { parser.finish() }
        catch(e: CloudFailure) { throw e }
        catch(_: Exception) { throw failure(response,"stream_interrupted_before_completion") }
        if (finalOnly && finalText==null) throw failure(response,"missing_final_response")
        val completed=finalText ?: text.toString()
        if(completed.isBlank() && !allowEmpty) throw failure(response,"completed_without_text")
        return completed
    }
}
