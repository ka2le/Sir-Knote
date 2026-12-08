package dev.kalle.aichat

import android.content.Context
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class CloudAccount(val client: String, val label: String, val signedIn: Boolean)
data class CloudState(
    val accounts: List<CloudAccount> = emptyList(), val active: String = "", val models: List<CloudModel> = emptyList(),
    val model: String = CloudProtocol.DEFAULT_MODEL, val text: String = "", val messages: List<CloudMessage> = emptyList(),
    val busy: Boolean = false, val signingIn: Boolean = false, val allowed: Boolean = false,
    val status: String = "", val error: String = "", val welcome: Boolean = false, val retryClient: String = ""
) {
    val modelReady get() = allowed && models.any { it.slug == model }
}

class CloudWorkbench(context: Context, private val scope: CoroutineScope,
    private val onOutput: (String, String) -> Unit = { _, _ -> },
    httpClient: OkHttpClient? = null,
) {
    val state = MutableStateFlow(CloudState())
    private val storage=CloudCredentials(context)
    private var records=JSONObject()
    private var ready=false
    private var foreground=false
    private val loginForeground=MutableStateFlow(false)
    private var work: Job?=null
    private var workContinuesInBackground = false
    private var login: Job?=null
    private var epoch=0
    private val storageGate=Mutex()
    private val http=httpClient ?: OkHttpClient.Builder().followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
        .connectTimeout(20,TimeUnit.SECONDS).readTimeout(45,TimeUnit.SECONDS).callTimeout(120,TimeUnit.SECONDS).build()
    init {
        scope.launch {
            try {
                records=withContext(Dispatchers.IO) { storage.load().also(storage::save) }; ready=true
                publishAccounts()
                if(foreground && state.value.allowed) refreshModels()
            } catch(_: Exception) { state.value=state.value.copy(error="Cannot open protected ChatGPT credentials") }
        }
    }
    private fun accounts()=records.getJSONArray("accounts")
    private fun account(client: String=state.value.active): JSONObject? = (0 until accounts().length()).map { accounts().getJSONObject(it) }.firstOrNull { it.getString("client_id")==client }
    private fun publishAccounts() {
        val active=records.optString("active")
        val a=account(active)
        state.value=state.value.copy(accounts=(0 until accounts().length()).map { i ->
            val row=accounts().getJSONObject(i)
            CloudAccount(row.getString("client_id"),row.getString("label"),row.optString("access_token").isNotBlank())
        },active=active,allowed=a?.let { permitted(it) && it.optString("access_token").isNotBlank() }==true,
            model=a?.optString("model",CloudProtocol.DEFAULT_MODEL) ?: CloudProtocol.DEFAULT_MODEL,retryClient=records.optString("pending_login"))
    }
    private fun permitted(a: JSONObject)=a.optString("scope").split(' ').contains("chatgpt.tokens.use.direct")
    private suspend fun save() = withContext(NonCancellable) {
        storageGate.withLock { val snapshot=JSONObject(records.toString()); withContext(Dispatchers.IO) { storage.save(snapshot) } }
    }
    private fun failureMessage(t: Throwable): String {
        // Never show arbitrary response bodies, URLs, headers, tokens, or prompts in diagnostics.
        return when(t) {
            is CloudFailure -> if (t.param in listOf("reasoning", "reasoning.effort") &&
                t.code in listOf("unsupported_value", "unsupported_parameter", "invalid_parameter", "invalid_value"))
                "Thinking off is unavailable for ${state.value.model} · choose a compatible model"
                else t.message.orEmpty()
            is java.net.SocketTimeoutException -> "Connection timed out; try again"
            is java.net.UnknownHostException -> "DNS lookup failed; check the connection and try again"
            is javax.net.ssl.SSLException -> "Secure connection failed; check the connection and try again"
            is java.net.ConnectException -> "Cannot reach OpenAI; check the connection and try again"
            is IOException -> "Connection failed; try again"
            is IllegalArgumentException, is IllegalStateException -> t.message.orEmpty().take(180)
            else -> "ChatGPT request failed"
        }
    }
    private fun failure(t: Throwable) {
        state.value=state.value.copy(error=failureMessage(t),status="Failed")
    }
    private suspend fun <T> loginStep(name: String, block: suspend ()->T): T {
        state.value=state.value.copy(status=name)
        try { return block() }
        catch(t: CancellationException) { throw t }
        catch(t: Throwable) {
            failure(t)
            state.value=state.value.copy(error="$name · ${state.value.error}")
            throw LoginStepFailure()
        }
    }
    private class LoginStepFailure: Exception()
    private suspend fun <T> request(req: Request, body: (Response)->T): T = suspendCancellableCoroutine { pending ->
        val call=http.newCall(req)
        pending.invokeOnCancellation { call.cancel() }
        call.enqueue(object: Callback {
            override fun onFailure(call: Call,e: IOException) { if(pending.isActive) pending.resumeWithException(e) }
            override fun onResponse(call: Call,response: Response) {
                try { val result=response.use(body); if(pending.isActive) pending.resume(result) }
                catch(t: Throwable) { if(pending.isActive) pending.resumeWithException(t) }
            }
        })
    }
    private fun json(response: Response): JSONObject {
        val source=response.body?.source() ?: error("Empty response")
        require(!source.request(1048577)) { "Response too large" }
        val content=source.readUtf8()
        val parsed=runCatching { JSONObject(content) }.getOrElse { JSONObject() }
        if(!response.isSuccessful) {
            val code=parsed.optJSONObject("error")?.optString("code").orEmpty().ifBlank { parsed.optString("error").takeIf { !it.startsWith("{") }.orEmpty() }
            throw CloudFailure(response.code,code.filter { it.isLetterOrDigit() || it=='_' }.take(100),response.header("x-request-id").orEmpty().take(100))
        }
        return parsed
    }
    private suspend fun get(url: String, token: String?=null): JSONObject = request(Request.Builder().url(url).apply { if(token!=null) header("Authorization","Bearer $token") }.build(),::json)
    private suspend fun form(url: String, values: Map<String,String>): JSONObject = request(Request.Builder().url(url)
        .post(FormBody.Builder().apply { values.forEach { (k,v)->add(k,v) } }.build()).build(),::json)
    private suspend fun discovery(): JSONObject = get("${CloudProtocol.ISSUER}/.well-known/openid-configuration").also {
        require(it.getString("issuer")==CloudProtocol.ISSUER) { "Invalid identity provider" }
        listOf("jwks_uri","revocation_endpoint").forEach { field ->
            val url=it.getString(field).toHttpUrl()
            require(url.scheme=="https" && url.host=="auth.openai.com" && url.port==443 && url.username.isEmpty() && url.password.isEmpty()) { "Invalid identity endpoint" }
        }
    }
    private suspend fun identity(token: String, client: String, nonce: String?, subject: String?=null): JSONObject {
        val discovery=discovery()
        return CloudProtocol.validateIdentity(token,get(discovery.getString("jwks_uri")),client,nonce,subject)
    }
    private fun updateTokens(a: JSONObject,tokens: JSONObject) {
        require(tokens.getString("token_type").equals("Bearer",true)) { "Unsupported token type" }
        require(tokens.getString("access_token").isNotBlank()) { "Missing access token" }
        a.put("access_token",tokens.getString("access_token"))
        if(tokens.has("refresh_token")) a.put("refresh_token",tokens.getString("refresh_token"))
        if(tokens.has("id_token")) a.put("id_token",tokens.getString("id_token"))
        if(tokens.has("scope")) a.put("scope",tokens.getString("scope"))
        a.put("expires_at",System.currentTimeMillis()+tokens.getLong("expires_in")*1000)
        a.put("earliest_refresh_at",tokens.optLong("earliest_refresh_at",0))
    }
    private suspend fun access(): String {
        val a=account() ?: throw ActionProblem("Continue with ChatGPT first", NoteRepair.CODEX)
        if (!permitted(a)) throw ActionProblem("ChatGPT plan permission needed; continue with ChatGPT", NoteRepair.CODEX)
        if (a.optString("access_token").isBlank()) throw ActionProblem("Continue with ChatGPT again", NoteRepair.CODEX)
        if(a.optLong("expires_at") < System.currentTimeMillis()+60000) {
            if (a.optString("refresh_token").isBlank()) throw ActionProblem("Continue with ChatGPT again", NoteRepair.CODEX)
            try {
                val tokens=form("${CloudProtocol.ISSUER}/api/accounts/oauth/token",mapOf("grant_type" to "refresh_token","client_id" to a.getString("client_id"),"refresh_token" to a.getString("refresh_token"),"resource" to CloudProtocol.RESOURCE))
                if(tokens.has("id_token")) identity(tokens.getString("id_token"),a.getString("client_id"),null,a.getString("subject"))
                updateTokens(a,tokens); save(); publishAccounts()
            } catch(t: CloudFailure) {
                if(t.code in listOf("invalid_grant","invalid_refresh_token","token_expired","refresh_token_expired","refresh_token_invalidated","refresh_token_reused")) {
                    clearTokens(a); save(); publishAccounts()
                }
                throw t
            }
        }
        check(permitted(a)) { "ChatGPT plan usage is not enabled" }
        return a.getString("access_token")
    }
    private fun clearTokens(a: JSONObject) { listOf("access_token","refresh_token","id_token","expires_at","scope").forEach(a::remove) }
    fun text(value: String) { state.value=state.value.copy(text=value.take(4000)) }
    fun foreground() { foreground=true; loginForeground.value=true; if(ready && state.value.allowed && state.value.models.isEmpty()) refreshModels() }
    fun background() {
        foreground=false; loginForeground.value=false
        if (!workContinuesInBackground) stop()
    }
    fun stop() {
        workContinuesInBackground = false
        epoch++; work?.cancel()
        state.value=state.value.copy(busy=false,messages=state.value.messages.map { if(it.status=="streaming") it.copy(status="stopped") else it },status=if(state.value.busy) "Stopped" else state.value.status)
    }
    fun cancelLogin() {
        if(!state.value.signingIn) return
        login?.cancel(); state.value=state.value.copy(signingIn=false,status="Sign-in canceled")
    }
    private fun persist(block: ()->Unit = {}) { scope.launch { try { save(); block() } catch(t: Exception) { failure(t) } } }
    fun welcomeSeen() { records.put("welcome_seen",true); state.value=state.value.copy(welcome=false); persist() }
    fun select(client: String) {
        if(!ready || state.value.signingIn || state.value.busy || work?.isActive==true) return
        stop(); records.put("active",client); publishAccounts()
        state.value=state.value.copy(models=emptyList(),messages=emptyList(),error="",status="")
        persist { if(state.value.allowed) refreshModels() }
    }
    fun model(slug: String) {
        if(state.value.busy || state.value.models.none { it.slug==slug }) return
        account()?.put("model",slug); state.value=state.value.copy(model=slug)
        persist()
    }
    fun clear() { if(!state.value.busy) state.value=state.value.copy(messages=emptyList(),error="",status="") }
    private fun run(block: suspend ()->Unit): Boolean {
        if(!ready || !foreground || state.value.busy || state.value.signingIn || work?.isActive==true) return false
        state.value=state.value.copy(busy=true,error="")
        val generation=epoch
        work=scope.launch {
            try { block() } catch(t: CancellationException) { throw t } catch(t: Throwable) { failure(t) }
            finally { if(epoch==generation) state.value=state.value.copy(busy=false) }
        }
        return true
    }
    fun refreshModels() = run {
        state.value=state.value.copy(status="Loading models…")
        val choices=CloudProtocol.models(get("${CloudProtocol.RESOURCE}/models",access()))
        val selected=state.value.model.takeIf { wanted -> choices.any { it.slug==wanted } }
            ?: choices.firstOrNull { it.slug==CloudProtocol.DEFAULT_MODEL }?.slug.orEmpty()
        state.value=state.value.copy(models=choices,model=selected,status=if(choices.isEmpty()) "No models available" else if(selected.isEmpty()) "Choose a model · GPT-6 Luna unavailable" else "Models loaded")
    }
    fun send() {
        if(state.value.text.isBlank() || state.value.models.none { it.slug==state.value.model }) return
        run {
            val previous=state.value.messages.filter { it.status=="completed" }
            val input=CloudMessage("user",state.value.text.trim())
            val history=previous+input
            val payload=CloudProtocol.request(state.value.model,history)
            val token=access()
            val generation=epoch
            state.value=state.value.copy(text="",messages=(history+CloudMessage("assistant","","streaming")),status="Sent")
            try {
                val reply=reply(payload,token) { text ->
                    scope.launch(Dispatchers.Main) {
                        if(epoch==generation && state.value.messages.lastOrNull()?.status=="streaming") {
                            state.value=state.value.copy(status="Received",messages=state.value.messages.dropLast(1)+state.value.messages.last().copy(text=text))
                        }
                    }
                }
                state.value=state.value.copy(status="Completed",messages=state.value.messages.dropLast(1)+state.value.messages.last().copy(text=reply,status="completed"))
            } catch(t: Throwable) {
                state.value=state.value.copy(messages=state.value.messages.map { if(it.status=="streaming") it.copy(status="failed") else it })
                throw t
            }
        }
    }
    internal suspend fun generate(
        client: String, model: String, history: List<CloudMessage>, instructions: String,
        allowEmpty: Boolean = false,
        continueInBackground: Boolean = false,
        onThinking: (String) -> Unit = {},
        onText: (String) -> Unit,
    ): String {
        val current = state.value
        check(ready && (foreground || continueInBackground) && !current.busy && !current.signingIn && work?.isActive != true) {
            "ChatGPT is busy or unavailable."
        }
        check(current.allowed && current.active == client && current.models.any { it.slug == model }) {
            "Choose an available ChatGPT model."
        }
        val generation = epoch
        work = currentCoroutineContext().job
        workContinuesInBackground = continueInBackground
        state.value = current.copy(busy = true, error = "")
        try {
            val payload = CloudProtocol.request(model, history, instructions)
            return reply(payload, access(), finalOnly = true, allowEmpty = allowEmpty, onThinking = onThinking, onText = onText)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            throw IllegalStateException(failureMessage(failure), failure)
        } finally {
            if (epoch == generation) {
                work = null
                workContinuesInBackground = false
                state.value = state.value.copy(busy = false)
            }
        }
    }

    private suspend fun reply(payload: JSONObject, token: String, finalOnly: Boolean=false, allowEmpty: Boolean=false,
                              onThinking: (String)->Unit = {}, onText: (String)->Unit): String =
        request(Request.Builder().url("${CloudProtocol.RESOURCE}/responses").header("Authorization","Bearer $token")
            .header("Accept","text/event-stream").post(payload.toString().toRequestBody("application/json".toMediaType())).build()) { response ->
            var raw = ""
            var status = "partial"
            try {
                CloudResponses.read(response, finalOnly, allowEmpty, onThinking) { text -> raw = text; onText(text) }.also {
                    raw = it; status = "completed"
                }
            } finally { onOutput(raw, status) }
        }
    fun signIn(client: String?, openBrowser: (String)->Unit) {
        if(!ready || state.value.busy || state.value.signingIn || !foreground || work?.isActive==true || login?.isActive==true) return
        state.value=state.value.copy(signingIn=true,error="",status="Continue in browser; return here after sign-in")
        login=scope.launch {
            try {
                withTimeout(300000) {
                    val selected=client?.let { account(it) }
                    val verifier=CloudProtocol.random(); val nonce=CloudProtocol.random(); val antiCsrf=CloudProtocol.random()
                    val listener=withContext(Dispatchers.IO) { CloudLoginHandoff() }
                    val redirect=listener.redirect
                    try {
                        val url="${CloudProtocol.ISSUER}/api/accounts/authorize".toHttpUrl().newBuilder()
                            .addQueryParameter("client_id",client ?: "dynamic_agent_client").addQueryParameter("ext_agent_host_id",records.getString("host"))
                            .addQueryParameter("response_type","code").addQueryParameter("redirect_uri",redirect).addQueryParameter("scope",CloudProtocol.SCOPES)
                            .addQueryParameter("resource",CloudProtocol.RESOURCE).addQueryParameter("state",antiCsrf).addQueryParameter("nonce",nonce)
                            .addQueryParameter("code_challenge_method","S256").addQueryParameter("code_challenge",CloudProtocol.challenge(verifier))
                        if(client==null) url.addQueryParameter("agent_name_hint","Sir Knote")
                        else if(selected?.optString("id_token").orEmpty().isNotBlank()) url.addQueryParameter("id_token_hint",selected!!.getString("id_token"))
                        if(selected!=null && !permitted(selected)) url.addQueryParameter("prompt","consent")
                        openBrowser(url.build().toString())
                        val (code,issued)=listener.awaitReturn(antiCsrf,client,loginForeground) {
                            state.value=state.value.copy(status="Authorization received · return to app to finish")
                        }
                        // Retain the issued registration even if code exchange requires a fresh sign-in.
                        val a=selected ?: JSONObject().put("client_id",issued).put("label","Registration ${accounts().length()+1}").also { accounts().put(it) }
                        records.put("pending_login",issued)
                        save(); publishAccounts()
                        val tokens=loginStep("Exchanging sign-in code") { form("${CloudProtocol.ISSUER}/api/accounts/oauth/token",mapOf("grant_type" to "authorization_code","client_id" to issued,"code" to code,"code_verifier" to verifier,"redirect_uri" to redirect,"resource" to CloudProtocol.RESOURCE)) }
                        val claims=loginStep("Verifying ChatGPT identity") { identity(tokens.getString("id_token"),issued,nonce,selected?.optString("subject")?.takeIf { it.isNotBlank() }) }
                        if(!a.has("subject") || a.getString("label").startsWith("Registration ")) a.put("label", "${claims.optString("email").ifBlank { "ChatGPT account" }} · ${accounts().length().coerceAtLeast(1)}")
                        a.put("subject",claims.getString("sub"))
                        a.put("scope",tokens.optString("scope"))
                        updateTokens(a,tokens); records.put("active",issued); records.remove("pending_login"); save(); publishAccounts()
                        state.value=state.value.copy(models=emptyList(),messages=emptyList(),status=if(permitted(a)) "Signed in · refresh models" else "Signed in · ChatGPT plan permission not enabled",welcome=permitted(a) && !records.optBoolean("welcome_seen"))
                    } finally { listener.close() }
                }
            } catch(_: TimeoutCancellationException) { state.value=state.value.copy(error="Sign-in timed out; try again") }
            catch(t: CancellationException) { throw t }
            catch(_: LoginStepFailure) { /* The failed step already supplied a safe, actionable error. */ }
            catch(t: Throwable) { failure(t) }
            finally {
                state.value=state.value.copy(signingIn=false)
                if(foreground && state.value.allowed && state.value.models.isEmpty()) refreshModels()
            }
        }
    }
    fun signOut() = run {
        val a=account() ?: return@run
        var revoked=a.optString("refresh_token").isBlank()
        if(!revoked) {
            repeat(3) { attempt ->
                if(!revoked) try {
                    val endpoint=discovery().getString("revocation_endpoint")
                    form(endpoint,mapOf("token" to a.getString("refresh_token"),"token_type_hint" to "refresh_token","client_id" to a.getString("client_id")))
                    revoked=true
                } catch(t: CancellationException) { throw t } catch(_: Exception) { if(attempt<2) delay(500L*(attempt+1)) }
            }
        }
        clearTokens(a); save(); publishAccounts()
        state.value=state.value.copy(models=emptyList(),messages=emptyList(),status=if(revoked) "Signed out" else "Signed out locally · remote revocation unconfirmed; disconnect in ChatGPT settings")
    }
    fun close() { stop(); cancelLogin(); http.dispatcher.executorService.shutdown(); http.connectionPool.evictAll() }
}
