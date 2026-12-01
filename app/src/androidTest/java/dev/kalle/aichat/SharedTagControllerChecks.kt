package dev.kalle.aichat

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

internal fun tagBatchDocument(value: Any?): JSONObject? = when(value) {
        is JSONObject -> if(value.has("target_id") && value.has("notes")) value else value.keys().asSequence().mapNotNull { tagBatchDocument(value.opt(it)) }.firstOrNull()
        is JSONArray -> (0 until value.length()).asSequence().mapNotNull { tagBatchDocument(value.opt(it)) }.firstOrNull()
        is String -> runCatching { tagBatchDocument(JSONObject(value)) }.getOrNull()
        else -> null
    }

internal fun sharedTagControllerChecks(context: Context,passed: (String)->Unit)=runBlocking {
    val first=Note(id="first",checklist=false,body="Blund needs a new Undo position",revision=1,summary="Blund · Change Undo position",summaryRevision=1)
    val special=Note(id="protected",checklist=true,listKind="shopping",title="Groceries",items=listOf(CheckItem(text="Milk")),tags=setOf("Food"),revision=1,summary="Groceries · Buy milk",summaryRevision=1)
    NoteStore(context).use { it.write(listOf(first,special).map { n->NoteChange(n.id,n) },emptyList()) }
    val account=JSONObject().put("client_id","fixture").put("label","Fixture").put("subject","fixture-user")
        .put("model",CloudProtocol.DEFAULT_MODEL).put("scope",CloudProtocol.SCOPES).put("access_token","fixture-access").put("expires_at",System.currentTimeMillis()+3600000)
    CloudCredentials(context).save(JSONObject().put("host","urn:uuid:${newId()}").put("active","fixture").put("accounts",JSONArray().put(account)))
    val requests=CopyOnWriteArrayList<JSONObject>(); val gate=AtomicReference<CountDownLatch?>()
    val http=okhttp3.OkHttpClient.Builder().addInterceptor { chain ->
        val request=chain.request()
        val body=if(request.url.encodedPath.endsWith("/models")) """{"models":[{"slug":"gpt-6-luna","display_name":"Fixture","visibility":"list"}]}""" else {
            val bytes=okio.Buffer(); request.body!!.writeTo(bytes)
            val input=checkNotNull(tagBatchDocument(JSONObject(bytes.readUtf8()))) { "No batch in the actual model request" }
            requests+=input
            check(gate.get()?.await(15,TimeUnit.SECONDS)!=false)
            val entries=input.getJSONArray("notes")
            val tag=if(requests.size>2) "Timer" else "Blund"
            val supported=entries.length()>=2
            val reply=JSONObject().put("tags",JSONArray()).put("new_tags",JSONArray(if(supported) listOf(tag) else emptyList<String>()))
                .put("evidence",JSONArray().apply { if(supported) put(JSONObject().put("tag",tag).put("note_ids",JSONArray(listOf("n1","n2")))) })
                .put("summary","Blund · Improve timer controls")
            JSONObject().put("object","response").put("status","completed").put("output",JSONArray().put(JSONObject().put("type","message")
                .put("role","assistant").put("status","completed").put("content",JSONArray().put(JSONObject().put("type","output_text").put("text",reply.toString()))))).toString()
        }
        okhttp3.Response.Builder().request(request).protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("Fixture").body(body.toResponseBody("application/json".toMediaType())).build()
    }.build()
    val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main)
    val cloud=withContext(Dispatchers.Main) { CloudWorkbench(context,scope,httpClient=http).also { it.foreground() } }
    val controller=withContext(Dispatchers.Main) { NotesController(context,scope,Inference(context,cloud)) }
    val model=ModelFile(Uri.parse("codex://fixture"),"Fixture",false)
    suspend fun main(action: ()->Unit)=withContext(Dispatchers.Main) { action() }
    suspend fun await(test: ()->Boolean)=withTimeout(15000) { while(!test()) delay(25) }
    fun note(id: String)=controller.ui.value.notes.first { it.id==id }
    try {
        withTimeout(10000) { controller.ui.first { it.ready }; cloud.state.first { it.modelReady } }
        main { controller.useKeepLinks(emptySet()); controller.useRuntime(model,false) }
        await { note(first.id).taggedRevision==first.revision && controller.ui.value.tagging==null }
        check(note(first.id).tags.isEmpty() && note(first.id).autoTagEmpty); passed("A lone note settles successfully without an invented tag")
        check(requests.single().getJSONArray("notes").length()==1); passed("Special lists stay outside shared-theme input")
        main { controller.create(false); controller.edit(controller.ui.value.editor!!) { it.copy(body="Blund should add a sleep timer") }; controller.leave() }
        await { controller.ui.value.notes.count { "Blund" in it.tags }==2 && controller.ui.value.tagging==null }
        val group=controller.ui.value.notes.filter { "Blund" in it.tags }
        check(group.size==2 && group.none { it.autoTagEmpty }); passed("A later matching note applies one shared theme to both notes")
        check(note(first.id).summary==first.summary && note(special.id)==special); passed("Shared tags preserve existing summaries and protected list metadata")
        check(requests.size==2 && requests.last().getJSONArray("notes").length()==2 && controller.ui.value.catalog.count { it.name=="Blund" }==1)
        passed("The batch creates one reusable catalog tag")
        main { controller.undo() }
        check(controller.ui.value.notes.none { "Blund" in it.tags }); passed("Undo restores the whole group together")
        delay(PREPARATION_SETTLE_MS+250); check(requests.size==2); passed("Undo does not immediately replay automatic tagging")
        main { controller.redo() }; check(controller.ui.value.notes.count { "Blund" in it.tags }==2); passed("Redo restores both tag assignments")
        withTimeout(5000) { while(NoteStore(context).use { it.load().first.count { n->"Blund" in n.tags } }!=2) delay(50) }
        passed("Both assignments persist through the ordinary note writer")
        gate.set(CountDownLatch(1)); main { controller.discoverTags(group.map { it.id }) }
        await { requests.size==3 }
        val targetId=controller.ui.value.tagging!!; val peer=group.first { it.id!=targetId }
        main { controller.edit(peer.id) { it.copy(body=it.body+" edited while tagging") } }
        gate.getAndSet(null)!!.countDown()
        await { controller.ui.value.tagging!=targetId }
        main { controller.useRuntime(null,false) }
        check(controller.ui.value.catalog.none { it.name=="Timer" }); passed("A changed supporting note invalidates the shared proposal")
        check(controller.ui.value.failed.isEmpty()); passed("No-tag and invalidated results are successful outcomes")
    } finally { gate.getAndSet(null)?.countDown(); main { controller.close() }; scope.cancel() }
}
