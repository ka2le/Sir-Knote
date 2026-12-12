package dev.kalle.aichat

import org.json.JSONArray
import org.json.JSONObject
import java.math.BigInteger
import java.net.URI
import java.net.URLDecoder
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.RSAPublicKeySpec
import java.util.Base64

data class CloudModel(val slug: String, val name: String)
data class CloudMessage(val role: String, val text: String, val status: String = "completed")
class CloudAuthorizationDeclined: IllegalStateException("Sign-in declined or failed")

/** Text sign-in and inference protocol. Credentials never enter diagnostics. */
object CloudProtocol {
    const val RESOURCE = "https://api.openai.com/v1"
    const val ISSUER = "https://auth.openai.com"
    const val SCOPES = "openid profile email offline_access resource.invoke chatgpt.tokens.use.direct"
    const val DEFAULT_MODEL = "gpt-6-luna"
    const val RETURN_URI = "dev.kalle.aichat://chatgpt/return"
    fun callbackPage(accepted: Boolean): String = """<!doctype html><html lang="${AppLanguage.locale.language}"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>${"Return to app".ui()}</title><style>body{background:#121315;color:#ececef;font:18px system-ui;margin:0;padding:32px;line-height:1.5}main{max-width:32rem;margin:15vh auto}a{display:block;background:#ececef;color:#121315;padding:16px 24px;border-radius:8px;text-align:center;text-decoration:none;margin-top:24px}</style><main><p>${if(accepted) "Authorization received. Return to the app to finish signing in.".ui() else "Callback rejected. Return to the app to retry or cancel.".ui()}</p><a href="intent://chatgpt/return#Intent;scheme=dev.kalle.aichat;package=dev.kalle.aichat;end">${"Return to app".ui()}</a></main></html>"""
    fun random(): String = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also { SecureRandom().nextBytes(it) })
    fun challenge(verifier: String): String = Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))

    fun callback(target: String, state: String, client: String?): Pair<String,String> {
        val uri = URI(target)
        require(uri.path == "/auth/callback" && !uri.isAbsolute && uri.rawAuthority == null) { "Invalid callback path" }
        val params = mutableMapOf<String,String>()
        uri.rawQuery.orEmpty().split('&').filter { it.isNotEmpty() }.forEach {
            val kv = it.split('=', limit=2)
            val key = URLDecoder.decode(kv[0], "UTF-8")
            require(!params.containsKey(key)) { "Duplicate callback field" }
            params[key] = URLDecoder.decode(kv.getOrElse(1) { "" }, "UTF-8")
        }
        require(params["state"] == state) { "Invalid sign-in state" }
        if(params.containsKey("error")) throw CloudAuthorizationDeclined()
        val issued = params["client_id"] ?: client
        require(!issued.isNullOrBlank() && issued != "dynamic_agent_client") { "Registration did not return a client ID" }
        require(client == null || issued == client) { "Sign-in client changed" }
        val code = params["code"].orEmpty()
        require(code.isNotBlank()) { "Missing authorization code" }
        return code to issued
    }

    fun validateIdentity(jwt: String, jwks: JSONObject, client: String, nonce: String?, subject: String? = null, now: Long = System.currentTimeMillis()/1000): JSONObject {
        val parts = jwt.split('.')
        require(parts.size == 3) { "Invalid identity token" }
        fun decode(s: String) = Base64.getUrlDecoder().decode(s)
        val header = JSONObject(String(decode(parts[0]), Charsets.UTF_8))
        require(header.getString("alg") == "RS256") { "Unsupported identity signature" }
        require(!header.has("crit")) { "Unsupported identity header" }
        val keys = jwks.getJSONArray("keys")
        val matches = (0 until keys.length()).map { keys.getJSONObject(it) }.filter { it.optString("kid") == header.getString("kid") && it.optString("kty") == "RSA" && it.optString("use", "sig") == "sig" }
        require(matches.size == 1) { "Unknown identity signing key" }
        val key = matches.single()
        val pub = KeyFactory.getInstance("RSA").generatePublic(RSAPublicKeySpec(BigInteger(1,decode(key.getString("n"))),BigInteger(1,decode(key.getString("e")))))
        val signature = Signature.getInstance("SHA256withRSA")
        signature.initVerify(pub); signature.update("${parts[0]}.${parts[1]}".toByteArray(Charsets.US_ASCII))
        require(signature.verify(decode(parts[2]))) { "Invalid identity signature" }
        val claims = JSONObject(String(decode(parts[1]),Charsets.UTF_8))
        val aud = claims.get("aud")
        val audiences = if(aud is JSONArray) (0 until aud.length()).map { aud.getString(it) } else listOf(aud as String)
        require(claims.getString("iss") == ISSUER && client in audiences) { "Invalid identity issuer or audience" }
        require((audiences.size == 1 && !claims.has("azp")) || claims.optString("azp") == client) { "Invalid identity authorized party" }
        require(claims.getLong("exp") > now && claims.optLong("iat",now) <= now+60 && claims.optLong("nbf",0) <= now+60) { "Identity token expired or not yet valid" }
        if(nonce != null) require(claims.optString("nonce") == nonce) { "Invalid identity nonce" }
        require(claims.getString("sub").isNotBlank() && (subject == null || claims.getString("sub") == subject)) { "Signed-in identity changed" }
        return claims
    }

    fun models(json: JSONObject): List<CloudModel> {
        val array = json.getJSONArray("models")
        return (0 until array.length()).map { array.getJSONObject(it) }.filter { it.optString("visibility") == "list" }
            .map { CloudModel(it.getString("slug"),it.getString("display_name")) }.filter { it.slug.isNotBlank() }.distinctBy { it.slug }
    }
    fun request(model: String, history: List<CloudMessage>, instructions: String = CHAT_INSTRUCTIONS): JSONObject {
        require(model.isNotBlank() && history.isNotEmpty())
        require(history.all { it.role in listOf("user","assistant") && it.status == "completed" })
        return JSONObject().put("model",model).put("store",false).put("stream",true)
            .put("instructions",instructions)
            .put("input",JSONArray(history.map { JSONObject().put("role",it.role).put("content",it.text) }))
            .apply {
                // Non-reasoning GPT-4/3.5 models have no reasoning parameter. Other models must
                // explicitly honor off or fail visibly; never retry with thinking enabled.
                if (!model.startsWith("gpt-4") && !model.startsWith("gpt-3.5") && !model.startsWith("chatgpt-4o"))
                    put("reasoning",JSONObject().put("effort","none"))
            }
    }
    private const val CHAT_INSTRUCTIONS = "You are a concise assistant in Sir Knote, a personal notes and chat app."
}

/** Bounded SSE framing; a closed socket is never a successful response. */
class CloudEvents(private val event: (JSONObject)->Unit) {
    private val data = StringBuilder()
    var terminal = false; private set
    var completed = false; private set
    fun line(line: String) {
        require(line.length <= 262144 && data.length+line.length <= 262144) { "Response event too large" }
        if(line.isEmpty()) {
            if(data.isNotEmpty()) {
                val value = data.toString().trimEnd('\n'); data.setLength(0)
                if(value != "[DONE]") {
                    check(!terminal) { "Unexpected event after completion" }
                    val json = JSONObject(value)
                    val type = json.optString("type")
                    if(type in listOf("response.completed","response.failed","response.incomplete","error")) {
                        terminal=true; completed=type == "response.completed"
                    }
                    event(json)
                }
            }
        } else if(line.startsWith("data:")) data.append(line.substring(5).removePrefix(" ")).append('\n')
    }
    fun finish() { line(""); check(completed) { "Response interrupted before completion" } }
}
