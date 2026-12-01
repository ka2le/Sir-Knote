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

internal fun taggingChecks(context: Context) = runBlocking {
    val special = listOf("shopping", "storage", "store_order").map { kind ->
        Note(checklist = true, title = kind, listKind = kind, tags = setOf("Organisation"), revision = 2,
            items = listOf(CheckItem(text = "Original row")))
    }
    val linked = Note(checklist = true, title = "Linked tagged", tags = setOf("Organisation"), revision = 2)
    val untagged = Note(checklist = true, title = "Linked groceries", body = "Milk and bread", revision = 1)
    val local = Note(checklist = true, title = "Local list", body = "Milk", tags = setOf("Work"), revision = 1, taggedRevision = 1)
    val ordinary = Note(checklist = false, body = "Milk", revision = 1)
    val all = (special + listOf(linked, untagged, local, ordinary)).map { n ->
        if (n.id == ordinary.id || n.id == untagged.id) n else n.copy(summary = "Existing context · Existing core point", summaryRevision = n.revision)
    }
    NoteStore(context).use { it.write(all.map { note -> NoteChange(note.id, note) }, emptyList()) }
    KeepVault(context).save(KeepAccount(links = listOf(linked, untagged).map {
        KeepLink("remote-${it.id}", it.id, it.keepContent())
    }))
    val account = JSONObject().put("client_id", "fixture").put("label", "Fixture").put("subject", "fixture-user")
        .put("model", CloudProtocol.DEFAULT_MODEL).put("scope", CloudProtocol.SCOPES).put("access_token", "fixture-access")
        .put("expires_at", System.currentTimeMillis() + 3600000)
    CloudCredentials(context).save(JSONObject().put("host", "urn:uuid:${newId()}").put("active", "fixture")
        .put("accounts", JSONArray().put(account)))
    val requests = CopyOnWriteArrayList<String>()
    val gate = AtomicReference<CountDownLatch?>()
    val http = okhttp3.OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        val body = if (request.url.encodedPath.endsWith("/models")) {
            """{"models":[{"slug":"gpt-6-luna","display_name":"Fixture","visibility":"list"}]}"""
        } else {
            val buffer = okio.Buffer(); request.body!!.writeTo(buffer); val raw=buffer.readUtf8(); requests+=raw
            val batch=checkNotNull(tagBatchDocument(JSONObject(raw)))
            val entries=batch.getJSONArray("notes")
            val evidence=JSONArray().put(JSONObject().put("tag","Food").put("note_ids",JSONArray((0 until entries.length()).map { entries.getJSONObject(it).getString("id") })))
            val answer=JSONObject().put("tags",JSONArray(listOf("Food"))).put("new_tags",JSONArray()).put("evidence",evidence).put("summary","Notes · Food and groceries").toString()
            check(gate.get()?.await(10, TimeUnit.SECONDS) != false)
            JSONObject().put("object", "response").put("status", "completed").put("output", JSONArray().put(JSONObject()
                .put("type", "message").put("role", "assistant").put("status", "completed").put("content", JSONArray().put(
                    JSONObject().put("type", "output_text").put("text", answer))))).toString()
        }
        okhttp3.Response.Builder().request(request).protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("Fixture")
            .body(body.toResponseBody("application/json".toMediaType())).build()
    }.build()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    val cloud = withContext(Dispatchers.Main) { CloudWorkbench(context, scope, httpClient = http).also { it.foreground() } }
    val engine = Inference(context, cloud)
    val notes = withContext(Dispatchers.Main) { NotesController(context, scope, engine) }
    val keep = withContext(Dispatchers.Main) { KeepSync(context, scope, notes) }
    val model = ModelFile(Uri.parse("codex://fixture"), "Codex", false)
    suspend fun main(block: () -> Unit) = withContext(Dispatchers.Main) { block() }
    suspend fun await(check: () -> Boolean) = withTimeout(10_000) { while (!check()) delay(20) }
    fun note(id: String) = notes.ui.value.notes.single { it.id == id }
    suspend fun idle() { delay(100); await { notes.ui.value.tagging == null }; check(notes.ui.value.failed.isEmpty()) }
    try {
        withTimeout(10_000) { notes.ui.first { it.ready }; keep.ui.first { it.ready }; cloud.state.first { it.modelReady } }
        main { notes.useRuntime(model, false) }
        await { note(ordinary.id).tags == setOf("Food") && note(untagged.id).tags == setOf("Food") }
        idle()
        check(requests.size == 2)
        check((special + linked).all { n -> note(n.id) == all.single { it.id == n.id } })
        check(note(ordinary.id).summary == "Notes · Food and groceries")
        val taggedId = notes.ui.value.undo!!.afterIds.single()
        val beforeTag = all.single { it.id == taggedId }
        check(notes.ui.value.undo!!.overview)
        main { notes.undo() }
        check(note(taggedId).tags == setOf("Food") && note(taggedId).body == beforeTag.body)
        check(!note(taggedId).needsTags && notes.ui.value.redo!!.overview)
        delay(PREPARATION_SETTLE_MS + 200)
        check(requests.size == 2) { "Undoing AI tags must not immediately tag the note again" }
        main { notes.redo() }
        check(note(taggedId).tags == setOf("Food") && notes.ui.value.undo!!.overview)

        // Completed notes stay untouched by bulk/replay, edits and prompt/runtime refreshes.
        val protected = notes.ui.value.notes.associateBy { it.id }
        main {
            val undo = notes.ui.value.undo
            notes.retagAll()
            check(notes.ui.value.notes.associateBy { it.id } == protected && notes.ui.value.undo == undo)
        }
        for (id in protected.keys) {
            main {
                notes.open(id)
                val undo = notes.ui.value.undo
                notes.retagLast()
                check(note(id) == protected.getValue(id) && notes.ui.value.undo == undo)
                notes.edit(id) { it.copy(title = it.title + " edited") }
                notes.leave()
            }
        }
        main { notes.refreshPrompt(); notes.useRuntime(null, false); notes.useRuntime(model, false) }
        delay(PREPARATION_SETTLE_MS + 200)
        idle(); check(requests.size == 2) { "Existing tags/summaries were processed again after edits or refresh" }
        check(protected.all { (id, before) -> note(id).tags == before.tags && note(id).summary == before.summary })

        // Tag-only completion preserves even an older-format summary and its revision.
        main {
            notes.useRuntime(model, true)
            notes.metadata(local.id) { it.copy(tags = emptySet(), taggedRevision = -1,
                summary = "An existing older-format summary", summaryRevision = 0) }
            notes.retagAll()
            notes.useRuntime(model, false)
        }
        await { note(local.id).tags == setOf("Food") }; idle()
        check(requests.size == 3)
        check(note(local.id).summary == "An existing older-format summary" && note(local.id).summaryRevision == 0L)
        main { notes.undo() }
        check(note(local.id).tags.isEmpty() && !note(local.id).needsTags)
        delay(PREPARATION_SETTLE_MS + 200)
        check(requests.size == 3)
        main { notes.redo() }
        check(note(local.id).tags == setOf("Food"))

        // A list becoming special, or becoming linked, invalidates a pending reply.
        for (becomeLinked in listOf(false, true)) {
            main {
                notes.useRuntime(model, true)
                notes.metadata(local.id) { it.copy(listKind = "plain", tags = emptySet(), taggedRevision = -1) }
            }
            val count = requests.size
            gate.set(CountDownLatch(1))
            main { notes.open(local.id); notes.retagLast(); notes.useRuntime(model, false) }
            await { requests.size == count + 1 }
            main {
                if (becomeLinked) {
                    notes.setTags(local.id, setOf("Work"))
                    notes.useKeepLinks(protected.keys + local.id)
                }
                else notes.metadata(local.id) { it.copy(listKind = "storage") }
            }
            gate.getAndSet(null)!!.countDown()
            idle(); check(note(local.id).tags == if (becomeLinked) setOf("Work") else emptySet<String>())
            check(note(local.id).summary == "An existing older-format summary")
        }
        main { notes.leave(); keep.forget() }
        await { keep.ui.value.links.isEmpty() && !keep.ui.value.busy }
        check(note(local.id).tags == setOf("Work"))
        idle()
        // A linked list with manually maintained tags still receives its missing summary.
        main { notes.useKeepLinks(setOf(linked.id)); notes.setTags(linked.id, setOf("Work")) }
        val protectedTags = note(linked.id).tags
        main { notes.metadata(linked.id) { it.copy(summary = "", summaryRevision = -1) }; notes.retry(linked.id) }
        await { note(linked.id).summary == "Notes · Food and groceries" }
        idle()
        check(note(linked.id).tags == protectedTags && !note(linked.id).needsSummary)
        val settledRequests = requests.size
        delay(PREPARATION_SETTLE_MS + 200)
        check(requests.size == settledRequests) { "Summary-only completion started another request" }
    } catch (e: Exception) {
        throw IllegalStateException("Tag/summary check failed after ${requests.size} requests; editor=${notes.ui.value.editor}; tagging=${notes.ui.value.tagging}; failures=${notes.ui.value.failed}; " +
            notes.ui.value.notes.joinToString { "${it.title}:${it.revision}/${it.taggedRevision}/${it.summaryRevision}" }, e)
    } finally {
        gate.getAndSet(null)?.countDown()
        main { notes.close(); cloud.close() }
        engine.release(); scope.cancel()
    }
}
