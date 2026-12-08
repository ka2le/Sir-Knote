package dev.kalle.aichat

import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.TimeUnit

class CloudResponsesTest {
    private fun reasoning(vararg parts: String) = JSONObject().put("type", "reasoning")
        .put("encrypted_content", "never display this")
        .put("summary", JSONArray(parts.map { JSONObject().put("type", "summary_text").put("text", it) }))

    @Test fun streamsThinkingSeparatelyAndDoesNotDuplicateDoneEvents() {
        val thoughts = mutableListOf<String>()
        val answers = mutableListOf<String>()
        val body = event("response.reasoning_summary_part.added", ",\"output_index\":0,\"summary_index\":0,\"part\":{\"type\":\"summary_text\",\"text\":\"\"}") +
            event("response.reasoning_summary_text.delta", ",\"output_index\":0,\"summary_index\":0,\"delta\":\"Checking\"") +
            event("response.reasoning_summary_text.delta", ",\"output_index\":0,\"summary_index\":0,\"delta\":\" the numbers.\"") +
            event("response.reasoning_summary_text.done", ",\"output_index\":0,\"summary_index\":0,\"text\":\"Checking the numbers.\"") +
            event("response.output_item.done", ",\"output_index\":0,\"item\":${reasoning("Checking the numbers.")}") +
            event("response.output_text.delta", ",\"delta\":\"42\"") +
            event("response.completed", ",\"response\":${completed("42").put("output", JSONArray().put(reasoning("Checking the numbers.")).put(message("42")))}")
        http(body).use {
            assertEquals("42", CloudResponses.read(it, finalOnly = true, onThinking = thoughts::add, onText = answers::add))
        }
        assertEquals(listOf("", "Checking", "Checking the numbers."), thoughts)
        assertEquals(listOf("42"), answers)
    }

    @Test fun recoversMultipleThinkingPartsFromJsonAndCompletionOnlyStreams() {
        val final = completed().put("output", JSONArray().put(reasoning("First", "Second")).put(message("Hello")))
        for ((body, type) in listOf(final.toString() to "application/json", event("response.completed", ",\"response\":$final") to "text/event-stream")) {
            val thoughts = mutableListOf<String>()
            http(body, type).use {
                assertEquals("Hello", CloudResponses.read(it, finalOnly = true, onThinking = thoughts::add) {})
            }
            assertEquals("First\n\nSecond", thoughts.last())
            assertFalse(thoughts.any { it.contains("never display") })
        }
    }

    @Test fun interruptedThinkingIsDeliveredButNeverCountsAsAnAnswer() {
        val thoughts = mutableListOf<String>()
        val body = event("response.reasoning_summary_text.delta", ",\"delta\":\"Still checking\"")
        http(body).use { response ->
            assertThrows(CloudFailure::class.java) { CloudResponses.read(response, finalOnly = true, onThinking = thoughts::add) {} }
        }
        assertEquals(listOf("Still checking"), thoughts)
        http(event("response.completed", ",\"response\":${completed("").put("output", JSONArray().put(reasoning("No answer")))}")).use { response ->
            assertThrows(CloudFailure::class.java) { CloudResponses.read(response, finalOnly = true, onThinking = {}) {} }
        }
    }

    @Test fun thinkingHasItsOwnBoundedTextLimit() {
        val final = completed().put("output", JSONArray().put(reasoning("x".repeat(24001))).put(message("Hello")))
        http(final.toString(), "application/json").use { response ->
            val failure = assertThrows(CloudFailure::class.java) { CloudResponses.read(response, finalOnly = true, onThinking = {}) {} }
            assertEquals("thinking_too_long", failure.code)
        }
    }

    private fun message(text: String)=JSONObject().put("type","message").put("role","assistant").put("status","completed")
        .put("content",JSONArray().put(JSONObject().put("type","output_text").put("text",text)))
    private fun completed(text: String="Hello")=JSONObject().put("object","response").put("status","completed").put("error",JSONObject.NULL)
        .put("output",JSONArray().put(message(text)))
    private fun http(body: String,type: String?="text/event-stream",status: Int=200): Response=Response.Builder()
        .request(Request.Builder().url("https://api.openai.com/v1/responses").build()).protocol(Protocol.HTTP_1_1).code(status).message("Fixture")
        .header("x-request-id","req_fixture").apply { if(type!=null) header("Content-Type",type) }
        .body(body.toResponseBody(type?.toMediaTypeOrNull())).build()
    private fun read(body: String,type: String?="text/event-stream",status: Int=200,updates: MutableList<String> = mutableListOf()): String =
        http(body,type,status).use { CloudResponses.read(it,updates::add) }
    private fun rejected(body: String,type: String?="application/json",status: Int=200): CloudFailure {
        try { read(body,type,status);fail("Expected failed response") }
        catch(e: CloudFailure) { return e }
        error("Expected failed response")
    }
    private fun event(type: String,extra: String="")="data: {\"type\":\"$type\"$extra}\r\n\r\n"
    private fun stream()=event("response.output_text.delta",",\"delta\":\"Hello\"")+event("response.completed",",\"response\":${completed()}")

    @Test fun acceptsMediaTypeCaseParametersAndKeepsStreamedUpdates() {
        val updates=mutableListOf<String>()
        assertEquals("Hello",read(stream(),"Text/Event-Stream; charset=UTF-8",updates=updates))
        assertEquals(listOf("Hello"),updates)
    }
    @Test fun recognizesActualSseWhenContentTypeIsMissingOrJson() {
        for(type in listOf(null,"application/json","application/octet-stream"))
            assertEquals("Hello",read("\uFEFF: heartbeat\r\n\r\n"+stream(),type))
    }
    @Test fun handlesCompletedJsonWithoutRepeatingTheRequest() {
        val body=completed("Hej!")
        body.getJSONArray("output").put(0,JSONObject().put("type","reasoning").put("summary",JSONArray()))
        body.getJSONArray("output").put(message("Hej!"))
        val updates=mutableListOf<String>()
        assertEquals("Hej!",read(body.toString(),"application/json; charset=utf-8",updates=updates))
        assertEquals(listOf("Hej!"),updates)
    }
    @Test fun jsonRefusalsAreVisibleAndOnlyAssistantTextIsUsed() {
        val body=completed()
        body.getJSONArray("output").getJSONObject(0).put("content",JSONArray().put(JSONObject().put("type","refusal").put("refusal","I cannot help with that.")))
        body.getJSONArray("output").put(message("private user fixture").put("role","user"))
        assertEquals("I cannot help with that.",read(body.toString(),"application/json"))
    }
    @Test fun noIncompleteOrFailedJsonIsReportedAsCompleted() {
        for(status in listOf("failed","in_progress","incomplete","queued","cancelled")) {
            assertEquals("response_not_completed",rejected(completed().put("status",status).toString()).code)
        }
        assertEquals("response_not_completed",rejected("{\"output_text\":\"not a Responses object\"}").code)
        assertEquals("message_not_completed",rejected(completed().apply { getJSONArray("output").getJSONObject(0).put("status","incomplete") }.toString()).code)
    }
    @Test fun reportsJsonErrorsEvenOnHttp200WithoutExposingServerText() {
        val error=rejected("""{"error":{"code":"subscription_sharing_unsupported_capability","param":"model","message":"secret prompt and bearer token"}}""")
        assertEquals(200,error.status);assertEquals("subscription_sharing_unsupported_capability",error.code);assertEquals("model",error.param)
        assertTrue(error.message!!.contains("req_fixture"));assertTrue(error.message!!.contains("JSON error"));assertFalse(error.message!!.contains("secret"))
    }
    @Test fun directAdmissionDetailAndHtmlHaveSafeUsefulDiagnostics() {
        val detail=rejected("""{"detail":"private server text and credentials"}""",status=403)
        assertEquals(403,detail.status);assertTrue(detail.message!!.contains("JSON detail"));assertFalse(detail.message!!.contains("private"))
        val html=rejected("<!doctype html><p>secret</p>","text/html")
        assertEquals("unexpected_response_format",html.code);assertTrue(html.message!!.contains("HTML body"));assertFalse(html.message!!.contains("secret"))
        assertEquals("completed_without_text",rejected(completed("").toString()).code)
    }
    @Test fun eofNeverMakesPartialTextSuccessful() {
        assertEquals("stream_interrupted_before_completion",rejected(event("response.output_text.delta",",\"delta\":\"Partial\""),"text/event-stream").code)
        for(type in listOf("response.failed","response.incomplete","error"))
            assertEquals("response_failed_or_incomplete",rejected(event(type),"text/event-stream").code)
    }

    @Test fun editModeAcceptsCompletedEmptyRepliesButStillRejectsIncompleteStreams() {
        for ((body, type) in listOf(completed("").toString() to "application/json",
            event("response.completed", ",\"response\":${completed("")}") to "text/event-stream")) {
            http(body, type).use { assertEquals("", CloudResponses.read(it, finalOnly = true, allowEmpty = true) {}) }
        }
        for (body in listOf(event("response.output_text.delta", ",\"delta\":\"Partial\""),
            event("response.completed"), event("response.incomplete"))) {
            http(body).use { response ->
                assertThrows(CloudFailure::class.java) { CloudResponses.read(response, finalOnly = true, allowEmpty = true) {} }
            }
        }
    }
    @Test fun finalResponseRecoversTextWithoutDeltasOrTrailingBlankLine() {
        val body="data: ${JSONObject().put("type","response.completed").put("response",completed("Final text"))}"
        assertEquals("Final text",read(body))
        val contradiction=event("response.completed",",\"response\":${completed().put("status","failed")}")
        assertEquals("response_not_completed",rejected(contradiction,"text/event-stream").code)
        val emptyFinal=event("response.output_text.delta",",\"delta\":\"Partial\"")+event("response.completed",",\"response\":${completed("")}")
        assertEquals("completed_without_text",rejected(emptyFinal,"text/event-stream").code)
    }
    @Test fun operatorUsesOnlyTheCompletedFinalMessage() {
        val drive="""{"command":"drive","direction":"forward"}"""
        val final=completed().put("output",JSONArray()
            .put(message(drive).put("phase","commentary"))
            .put(message("Here you go. $drive").put("phase","final_answer")))
        val delta=event("response.output_text.delta",",\"delta\":${JSONObject.quote(drive)}")
        val body=delta+event("response.completed",",\"response\":$final")
        val reply=http(body).use { CloudResponses.read(it,finalOnly=true) {} }
        assertEquals("Here you go. $drive",reply)
        val incomplete=http(delta+event("response.completed")).use {
            assertThrows(CloudFailure::class.java) { CloudResponses.read(it,finalOnly=true) {} }
        }
        assertEquals("missing_final_response",incomplete.code)
    }
    @Test fun refusalTextCannotBecomeAnOperatorCommand() {
        val refusal=completed()
        val part=JSONObject().put("type","refusal").put("refusal","""{"command":"drive","direction":"forward"}""")
        refusal.getJSONArray("output").getJSONObject(0).put("content",JSONArray().put(part))
        val rejected=http(refusal.toString(),"application/json").use {
            assertThrows(CloudFailure::class.java) { CloudResponses.read(it,finalOnly=true) {} }
        }
        assertEquals("response_refused",rejected.code)
    }
    @Test fun robotReplyPreviewsFinalTextWithoutCommentary() {
        val updates = mutableListOf<String>()
        val narration = event("response.output_item.added", ""","output_index":0,"item":{"phase":"commentary"}""") +
            event("response.output_text.delta", ""","output_index":0,"delta":"Let me check." """)
        val speech = """{"speak":"Hej.","language":"sv"}"""
        val chunks = listOf(speech.take(9), speech.drop(9))
        val body = narration + chunks.joinToString("") {
            event("response.output_text.delta", ""","output_index":1,"delta":${JSONObject.quote(it)}""")
        } + event("response.completed", ""","response":${completed(speech)}""")
        val result = http(body).use { CloudResponses.read(it, finalOnly = true, onText = updates::add) }
        assertEquals(speech, result)
        assertEquals(listOf(chunks.first(), speech), updates)
    }
    @Test fun enforcesBodyEventAndTextBounds() {
        assertEquals("response_too_large",rejected("{"+"x".repeat(1048576)).code)
        assertEquals("response_event_too_large",rejected("data: "+"x".repeat(262145),"text/event-stream").code)
        assertEquals("reply_too_long",rejected(completed("x".repeat(24001)).toString()).code)
    }
    @Test fun actualHttpTransportHandlesChunkedMislabeledStreamAndBufferedJson() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setHeader("Content-Type","application/json").setChunkedBody(stream(),7))
            server.enqueue(MockResponse().setHeader("Content-Type","application/json").setBody(completed("Buffered").toString()))
            server.start()
            val client=OkHttpClient.Builder().callTimeout(5,TimeUnit.SECONDS).retryOnConnectionFailure(false).build()
            try {
                for(expected in listOf("Hello","Buffered")) {
                    val history=List(61) { CloudMessage(if(it%2==0) "user" else "assistant", "Turn $it " + "x".repeat(600)) }
                    val payload=CloudProtocol.request("gpt-6-luna",history)
                    client.newCall(Request.Builder().url(server.url("/v1/responses"))
                        .post(payload.toString().toRequestBody("application/json".toMediaType())).build()).execute().use {
                        assertEquals(expected,CloudResponses.read(it) {})
                    }
                    val sent=server.takeRequest(1,TimeUnit.SECONDS)!!
                    assertEquals("POST",sent.method);assertEquals("/v1/responses",sent.path)
                    val body=JSONObject(sent.body.readUtf8())
                    assertEquals("gpt-6-luna",body.getString("model"));assertTrue(body.getBoolean("stream"));assertFalse(body.getBoolean("store"))
                    assertEquals("none",body.getJSONObject("reasoning").getString("effort"))
                    assertEquals(61,body.getJSONArray("input").length())
                    assertEquals(history.first().text,body.getJSONArray("input").getJSONObject(0).getString("content"))
                    assertEquals(history.last().text,body.getJSONArray("input").getJSONObject(60).getString("content"))
                }
                assertEquals(2,server.requestCount)
            } finally { client.dispatcher.executorService.shutdown();client.connectionPool.evictAll() }
        }
    }
}
