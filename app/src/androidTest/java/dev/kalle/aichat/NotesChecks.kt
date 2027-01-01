package dev.kalle.aichat

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.content.ContextWrapper
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlinx.coroutines.flow.first
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody

/** Device checks without an additional test framework dependency. */
class NotesChecks : GemmaModelChecks() {
    private var args = Bundle()
    override fun onCreate(arguments: Bundle) {
        args = arguments
        if (args.getString("realGemma") == "true") super.onCreate(arguments) else start()
    }
    override fun onStart() {
        if (args.getString("realGemma") == "true") { super.onStart(); return }
        val passed = mutableListOf<String>()
        try {
            if (args.containsKey("packageCheck")) {
                val summary = checkModelPackage(targetContext, args.getString("packageCheck")!!)
                finish(Activity.RESULT_OK, Bundle().apply { putString("stream", "\n$summary\n") })
                return
            }
            if (args.containsKey("prefixCheck")) {
                val summary = prefixCheck(targetContext, args.getString("prefixCheck")!!, args.getString("phase") ?: "write")
                finish(Activity.RESULT_OK, Bundle().apply { putString("stream", "\n$summary\n") })
                return
            }
            if (args.containsKey("basketBenchmark")) {
                val summary = basketBenchmark(args.getString("basketBenchmark")!!, args.getString("selectAfter") == "true")
                finish(Activity.RESULT_OK, Bundle().apply { putString("stream", "\n$summary\n") })
                return
            }
            if (args.getString("thinkingOnly") == "true") {
                val root = File(targetContext.cacheDir, "thinking-${newId()}").apply { mkdirs() }
                try { thinkingChecks(isolatedContext(root)) } finally { root.deleteRecursively() }
                finish(Activity.RESULT_OK, Bundle().apply { putString("stream", "\nPASS: thinking migration, saved history, expand/collapse, streaming, completion, compact layout and scroll retention.\n") })
                return
            }
            if (args.getString("chatAttachmentsOnly") == "true") {
                val root = File(targetContext.cacheDir, "chat-attachments-${newId()}").apply { mkdirs() }
                try { chatAttachmentChecks(isolatedContext(root), args.getString("renderOnly") != "true") }
                finally { root.deleteRecursively() }
                finish(Activity.RESULT_OK, Bundle().apply { putString("stream", "\nPASS: attachment import, history, draft persistence, removal and chat UI.\n") })
                return
            }
            if (args.getString("contextualOnly") == "true") {
                val root = File(targetContext.cacheDir, "contextual-${newId()}").apply { mkdirs() }
                try { contextualNotesChecks(isolatedContext(root), args.getString("largeText") == "true") }
                finally { root.deleteRecursively() }
                finish(Activity.RESULT_OK, Bundle().apply { putString("stream", "\nPASS: contextual creation, selected tagging and Undo, filter scope, section reveal, optional timestamp pickers and drafts.\n") })
                return
            }
            if (args.getString("timestampedOnly") == "true") {
                val root = File(targetContext.cacheDir, "timestamped-${newId()}").apply { mkdirs() }
                try { timestampedListChecks(isolatedContext(root), args.getString("largeText") == "true") }
                finally { root.deleteRecursively() }
                finish(Activity.RESULT_OK, Bundle().apply { putString("stream", "\nPASS: list pen and shared type picker, timestamp creation/editing, Enter focus, local chronological sorting, Undo/Redo, invalid drafts and persistence; consistent note and system-prompt pens open the existing tag editors.\n") })
                return
            }
            if (args.getString("noteHistoryOnly") == "true") {
                val root = File(targetContext.cacheDir, "note-history-${newId()}").apply { mkdirs() }
                try { noteVersionChecks(isolatedContext(root), args.getString("largeText") == "true") }
                finally { root.deleteRecursively() }
                finish(Activity.RESULT_OK, Bundle().apply { putString("stream", "\nPASS: history migration, session grouping, no-op saves, baseline recovery, restart, linked writers, summary editing and history UI.\n") })
                return
            }
            if(args.getString("sharedTagsOnly")=="true") {
                val root=File(targetContext.cacheDir,"shared-tags-${newId()}").apply { mkdirs() }
                try { sharedTagControllerChecks(isolatedContext(root)) { name -> passed.add(name); sendStatus(0,Bundle().apply { putString("stream","PASS $name\n") }) } }
                finally { root.deleteRecursively() }
                finish(Activity.RESULT_OK,Bundle().apply { putString("stream","\n${passed.size} shared-tag controller checks passed.\n") }); return
            }
            if (args.getString("looseTagsOnly") == "true") {
                val root = File(targetContext.cacheDir, "loose-tags-${newId()}").apply { mkdirs() }
                val render = args.getString("backendOnly") != "true"
                try { looseTagChecks(isolatedContext(root), args.getString("largeText") == "true", render) }
                finally { root.deleteRecursively() }
                finish(Activity.RESULT_OK, Bundle().apply { putString("stream", if (render)
                    "\nPASS: configured/loose tag migration, discovery, shared matches, preservation, Undo/Redo, searchable filtering, sorting and persistence.\n"
                    else "\nPASS: isolated tag migration, discovery, shared matches, protection, Undo/Redo and persistence (no UI).\n") })
                return
            }
            if (args.getString("noteGrammarOnly") != null) {
                val handle = GgufNative.open(args.getString("noteGrammarOnly")!!.encodeToByteArray(), 2)
                try {
                    for (catalog in listOf(emptyList(), starterTags)) GgufNative.generate(handle,
                        arrayOf("Return tags and a short summary.".encodeToByteArray(), "Milk and bread".encodeToByteArray()),
                        48, true, GgufStream(StopRequest(), {}), noteSuggestionsGrammar(catalog).encodeToByteArray())
                } finally { GgufNative.close(handle) }
                finish(Activity.RESULT_OK, Bundle().apply { putString("stream", "\nPASS: native GGUF tags+summary grammars, empty and populated catalog.\n") })
                return
            }
            if (args.getString("summariesOnly") == "true") {
                val root = File(targetContext.cacheDir, "summaries-${newId()}").apply { mkdirs() }
                try { summaryChecks(isolatedContext(root), args.getString("largeText") == "true") }
                finally { root.deleteRecursively() }
                finish(Activity.RESULT_OK, Bundle().apply { putString("stream", "\nPASS: taller untitled overview, summary toggle, full 11-word summaries, tags, persistence and linked-note summary writes.\n") })
                return
            }
            if (args.getString("storageOnly") == "true") {
                val root = File(targetContext.cacheDir, "storage-${newId()}").apply { mkdirs() }
                try { storageBoxChecks(isolatedContext(root)) } finally { root.deleteRecursively() }
                finish(Activity.RESULT_OK, Bundle().apply { putString("stream", "\nPASS: storage number replacement, per-list views and shared contents.\n") })
                return
            }
            if (args.getString("backspaceOnly") == "true") {
                val root = File(targetContext.cacheDir, "backspace-${newId()}").apply { mkdirs() }
                try { backspaceChecks(isolatedContext(root)) } finally { root.deleteRecursively() }
                finish(Activity.RESULT_OK, Bundle().apply { putString("stream", "\nPASS: list Backspace merge, hardware and phone input connections, join caret, Undo/Redo, selection, empty/first rows and persistence.\n") })
                return
            }
            if (args.getString("seedFileUi") == "true") {
                val id=seedFileUiFixtures(targetContext)
                finish(Activity.RESULT_OK,Bundle().apply { putString("stream","PASS file upload UI fixtures prepared: $id\n") }); return
            }
            if (args.getString("verifyFileUi") == "true") {
                val fixture=JSONObject(File(targetContext.filesDir,"file-ui-fixture.json").readText())
                startActivitySync(Intent(targetContext,MainActivity::class.java).setAction("dev.kalle.aichat.OPEN_BOOK_NOTE")
                    .putExtra("book_note",fixture.getString("note")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                android.os.SystemClock.sleep(700)
                verifyFileUi(targetContext) { name,ok -> check(ok) { name };passed.add(name);sendStatus(0,Bundle().apply { putString("stream","PASS $name\n") }) }
                finish(Activity.RESULT_OK,Bundle().apply { putString("stream","\n${passed.size} upload/copy UI checks passed.\n") }); return
            }
            if (args.getString("fileNotesOnly") == "true") {
                val root = File(targetContext.cacheDir,"file-notes-${newId()}").apply { mkdirs() }
                try { fileNotesChecks(isolatedContext(root)) { name,ok -> check(ok) { name }; passed.add(name); sendStatus(0,Bundle().apply { putString("stream","PASS $name\n") }) } }
                finally { root.deleteRecursively() }
                finish(Activity.RESULT_OK,Bundle().apply { putString("stream","\n${passed.size} file-note checks passed.\n") }); return
            }
            if (args.getString("receivedClipsOnly") == "true") {
                receivedPodcastClipChecks(targetContext) { name,ok -> check(ok) { name }; passed.add(name); sendStatus(0,Bundle().apply { putString("stream","PASS $name\n") }) }
                finish(Activity.RESULT_OK,Bundle().apply { putString("stream","\n${passed.size} received-clip checks passed.\n") }); return
            }
            if (args.getString("podcastNotesOnly") == "true") {
                val root = File(targetContext.cacheDir, "podcast-notes-${newId()}").apply { mkdirs() }
                try {
                    val isolated = isolatedContext(root)
                    val result: (String, Boolean) -> Unit = { name, ok ->
                        check(ok) { name }; passed.add(name); sendStatus(0, Bundle().apply { putString("stream", "PASS $name\n") })
                    }
                    checkReadingNotes(isolated, result)
                    checkPodcastNotes(isolated, result)
                } finally { root.deleteRecursively() }
                finish(Activity.RESULT_OK, Bundle().apply { putString("stream", "\n${passed.size} reading and podcast-note checks passed.\n") }); return
            }
            if (args.getString("readingNotesOnly") == "true") {
                val root=File(targetContext.cacheDir,"reading-notes-${newId()}").apply { mkdirs() }
                try { checkReadingNotes(isolatedContext(root)) { name,ok ->
                    check(ok) { name }; passed.add(name); sendStatus(0,Bundle().apply { putString("stream","PASS $name\n") })
                } } finally { root.deleteRecursively() }
                finish(Activity.RESULT_OK,Bundle().apply { putString("stream","\n${passed.size} reading-note checks passed.\n") }); return
            }
            if (args.getString("booksOnly") == "true") {
                val root = File(targetContext.cacheDir, "books-${newId()}").apply { mkdirs() }
                try { checkBooksConnection(isolatedContext(root)) { name, ok ->
                    check(ok) { name }; passed.add(name)
                    sendStatus(0, Bundle().apply { putString("stream", "PASS $name\n") })
                } } finally { root.deleteRecursively() }
                finish(Activity.RESULT_OK, Bundle().apply { putString("stream", "\n${passed.size} books connection checks passed.\n") })
                return
            }
            if (args.getString("overviewOnly") == "true") {
                val root = File(targetContext.cacheDir, "overview-${newId()}").apply { mkdirs() }
                try { overviewChecks(isolatedContext(root), args.getString("largeText") == "true") }
                finally { root.deleteRecursively() }
                finish(Activity.RESULT_OK, Bundle().apply { putString("stream", "\nPASS: overview hold menu, copy, pin/unpin, drag reorder, divider crossing, cancellation, deletion, Undo/Redo and saved order\n") })
                return
            }
            if (args.getString("workflowOnly") == "true") {
                val root = File(targetContext.cacheDir, "workflow-${newId()}").apply { mkdirs() }
                try { workflowChecks(isolatedContext(root), args.getString("largeText") == "true") }
                finally { root.deleteRecursively() }
                finish(Activity.RESULT_OK, Bundle().apply { putString("stream", "\nPASS: retained AI instructions, contextual route editor, search passage and direct repair\n") })
                return
            }
            if (args.getString("keepUiOnly") == "true") {
                val root = File(targetContext.cacheDir, "keep-ui-${newId()}").apply { mkdirs() }
                try { keepManagerUiChecks(isolatedContext(root), targetContext) }
                finally { root.deleteRecursively() }
                finish(Activity.RESULT_OK, Bundle().apply { putString("stream", "\nPASS: per-note Keep indicators, sync rotation/success/failure, retained errors and direct account repair\n") })
                return
            }
            if (args.getString("oneSendOnly") == "true") {
                val root = File(targetContext.cacheDir, "onesend-${newId()}").apply { mkdirs() }
                try { oneSendChecks(isolatedContext(root), args.getString("largeText") == "true") }
                finally { root.deleteRecursively() }
                finish(Activity.RESULT_OK, Bundle().apply { putString("stream", "\nPASS: OneSend full-screen navigation, people, linked groups, expense entry, settlement, paid tally, persistence, editing lock, forwarding order, copy and scrolling\n") })
                return
            }
            if (args.getString("settlingOnly") == "true") {
                val root = File(targetContext.cacheDir, "settling-${newId()}").apply { mkdirs() }
                try { preparationChecks(isolatedContext(root)) } finally { root.deleteRecursively() }
                finish(Activity.RESULT_OK, Bundle().apply { putString("stream", "\nPASS: Notes overview stays cold, quick navigation starts no model work, settled page prefill and autocomplete debounce\n") })
                return
            }
            if (args.getString("batteryOnly") == "true") {
                val root = File(targetContext.cacheDir, "battery-${newId()}").apply { mkdirs() }
                try { batteryDiagnosticsChecks(isolatedContext(root), args.getString("largeText") == "true") }
                finally { root.deleteRecursively() }
                finish(Activity.RESULT_OK, Bundle().apply { putString("stream", "\nPASS: battery diagnostics overview, model/Keep accounting, privacy, copy, pause/resume/reset and persistence\n") })
                return
            }
            if (args.getString("keepLiveSmoke") == "true") {
                val report = kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
                    val account = KeepVault(targetContext).load()
                    check(account.token.isNotBlank())
                    if (!com.chaquo.python.Python.isStarted()) com.chaquo.python.Python.start(com.chaquo.python.android.AndroidPlatform(targetContext))
                    com.chaquo.python.Python.getInstance().getModule("keep_smoke").callAttr("run", account.email, account.token,
                        account.device, account.syncState?.toString() ?: "null").toString()
                }
                finish(Activity.RESULT_OK, Bundle().apply { putString("stream", "\nKeep live smoke: $report\n") })
                return
            }
            if (args.getString("keepSyncOnce") == "true") {
                val report = kotlinx.coroutines.runBlocking {
                    val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main)
                    val notes = NotesController(targetContext, scope, Inference(targetContext))
                    val keep = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { KeepSync(targetContext, scope, notes) }
                    try {
                        notes.ui.first { it.ready }; keep.ui.first { it.ready }
                        check(keep.ui.value.links.isNotEmpty() && keep.ui.value.tokenSaved)
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { keep.sync("explicit phone repair verification") }
                        val state = kotlinx.coroutines.withTimeout(90_000) {
                            keep.ui.first { state -> !state.busy && state.links.all { link ->
                                state.entryActivity[link.localId]?.phase?.let { it != KeepPhase.SYNCING } == true
                            } }
                        }
                        JSONObject().put("linked", state.links.size).put("success", state.entryActivity.values.count { it.phase == KeepPhase.SUCCESS })
                            .put("conflicts", state.conflicts.size).put("entry_errors", JSONObject(state.entryErrors)).put("error", state.error ?: JSONObject.NULL)
                    } finally {
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { notes.close() }
                        scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
                    }
                }
                finish(Activity.RESULT_OK, Bundle().apply { putString("stream", "\nKeep sync: $report\n") })
                return
            }
            if (args.getString("keepIdentityOnly") == "true") {
                val root = File(targetContext.cacheDir, "keep-identity-${newId()}").apply { mkdirs() }
                try { keepIdentityChecks(isolatedContext(root), targetContext) } finally { root.deleteRecursively() }
                finish(Activity.RESULT_OK, Bundle().apply { putString("stream", "\nPASS: duplicate row identity repair, durable reload, Keep merge, independent edits and repeat sync\n") })
                return
            }
            if (args.getString("keepInspect") == "true") {
                val report = kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
                    val account = KeepVault(targetContext).load()
                    val local = NoteStore(targetContext).use { it.load().first }.associateBy { it.id }
                    val entries = JSONArray(account.links.mapNotNull { link -> local[link.localId]?.let { note ->
                        JSONObject().put("id", link.remoteId).put("kind", note.effectiveKind()).put("create", link.pendingCreate)
                            .put("raw_duplicate_ids", note.items.size - note.items.map { it.id }.toSet().size)
                            .put("mapped_id_count", note.items.count { it.id in link.itemIds })
                            .put("base", link.base.json()).put("local", note.keepContent(link.itemIds).json())
                    } })
                    if (!com.chaquo.python.Python.isStarted()) com.chaquo.python.Python.start(com.chaquo.python.android.AndroidPlatform(targetContext))
                    val python = com.chaquo.python.Python.getInstance()
                    val builtins = python.getModule("builtins")
                    val namespace = builtins.callAttr("dict")
                    builtins.callAttr("exec", context.assets.open("keep_inspect.py").bufferedReader().use { it.readText() }, namespace)
                    namespace.callAttr("__getitem__", "inspect").call(account.email, account.token, account.device,
                        entries.toString(), account.syncState?.toString() ?: "null").toString()
                }
                finish(Activity.RESULT_OK, Bundle().apply { putString("stream", "\nKeep comparison: $report\n") })
                return
            }
            if (args.getString("keepDiagnose") == "true") {
                val report = kotlinx.coroutines.runBlocking {
                    val account = KeepVault(targetContext).load()
                    JSONObject().put("saved", account.token.isNotBlank()).put("linked", account.link != null)
                        .put("looksLikeCookie", account.token.startsWith("oauth2_")).apply {
                            if (account.token.isNotBlank()) {
                                val result = PhoneKeepRemote(targetContext).call("diagnose", account,
                                    JSONArray(account.links.map { it.remoteId }).toString(), account.syncState?.toString() ?: "null")
                                val checkpoint = result.optJSONObject("state")
                                // Persist only the linked checkpoint locally. Never print account content.
                                val savedIds = checkpoint?.optJSONArray("scope")?.let { ids -> (0 until ids.length()).map { ids.getString(it) }.toSet() }
                                    ?: checkpoint?.optString("scope")?.let { setOf(it) }.orEmpty()
                                if (result.optBoolean("ok") && checkpoint != null && savedIds == account.links.map { it.remoteId }.toSet()) {
                                    KeepVault(targetContext).save(account.copy(syncState = checkpoint))
                                    put("checkpoint_saved", true)
                                }
                                result.remove("state")
                                put("probe", result)
                            }
                        }
                }
                finish(Activity.RESULT_OK, Bundle().apply { putString("stream", "\nKeep diagnostic: $report\n") })
                return
            }
            if (args.getString("taggingOnly") == "true") {
                val root = File(targetContext.cacheDir, "tagging-${newId()}").apply { mkdirs() }
                try { taggingChecks(isolatedContext(root)) } finally { root.deleteRecursively() }
                finish(Activity.RESULT_OK, Bundle().apply { putString("stream", "\nPASS: special-list exclusions, synced tag preservation, initial tagging, bulk/replay, manual tags and pending reply invalidation\n") })
                return
            }
            if (args.getString("keepOnly") == "true") {
                val root = File(targetContext.cacheDir, "keep-${newId()}").apply { mkdirs() }
                try { keepChecks(isolatedContext(root), targetContext, args.getString("keepUi") != "false") } finally { root.deleteRecursively() }
                finish(Activity.RESULT_OK, Bundle().apply { putString("stream", "\nPASS: Keep manager, multi-selection, migration, 30-second auto sync, concurrent merges, export, stale search, badges and credentials\n") })
                return
            }
            if (args.getString("swipeOnly") == "true") {
                val root = File(targetContext.cacheDir, "swipes-${newId()}").apply { mkdirs() }
                try { swipeChecks(isolatedContext(root)) } finally { root.deleteRecursively() }
                finish(Activity.RESULT_OK, Bundle().apply { putString("stream", "\nPASS: note and chat swipes, creation boundaries, stable order, blank conversion, keyboard visibility, colors, Undo and persistence\n") })
                return
            }
            if (args.getString("sectionsOnly") == "true") {
                val root = File(targetContext.cacheDir, "sections-${newId()}").apply { mkdirs() }
                try { sectionChecks(isolatedContext(root)) } finally { root.deleteRecursively() }
                finish(Activity.RESULT_OK, Bundle().apply { putString("stream", "\nPASS: section creation, editing, color scope, dragging, check-all, deletion, Undo, storage filtering and persistence\n") })
                return
            }
            if (args.getString("workspaceOnly") == "true" || args.getString("undoOnly") == "true") {
                promptTemplateChecks()
                storageChecks()
                val root = File(targetContext.cacheDir, "workspace-${newId()}").apply { mkdirs() }
                val undoOnly = args.getString("undoOnly") == "true"
                try { workspaceChecks(isolatedContext(root), undoOnly) } finally { root.deleteRecursively() }
                finish(Activity.RESULT_OK, Bundle().apply { putString("stream", if (undoOnly) "\nPASS: contextual overview pin/unpin Undo/Redo, hidden editor history, repeated Undo/Redo, checkbox, item, text, deletion, multi-note edits, new-edit/navigation invalidation and persistence\n"
                    else "\nPASS: workspace navigation, history creation, two columns, prompt note editing, tags, persistence, validation, resets and Undo\n") })
                return
            }
            if (args.getString("litePrefillSelected") == "true" || args.getString("litePrefill") != null) {
                litePrefillChecks(args.getString("litePrefill"), ::isolatedContext)
                finish(Activity.RESULT_OK, Bundle().apply { putString("stream", "\nPASS: LiteRT draft-prefill checks\n") })
                return
            }
            if (args.getString("streamingOnly") == "true") {
                followUpChecks()
                chatScrollChecks()
                finish(Activity.RESULT_OK, Bundle().apply { putString("stream", "\nPASS: follow-up composer and manual/automatic stream scrolling\n") })
                return
            }
            if (args.getString("phoneCodexOnly") == "true") {
                phoneCodexChecks()
                finish(Activity.RESULT_OK, Bundle().apply { putString("stream", "\nPASS: phone account, reply retention, tag evidence, page action policy, explicit shopping sorts, background caching, navigation, reuse, input invalidation and Undo\n") })
                return
            }
            modelLibraryChecks(targetContext); passed += "model library migration, pairing, MTP persistence and companion filtering"
            for (invalid in listOf(0, 17)) {
                val rejected = runCatching { GgufNative.open(byteArrayOf(), 1, draftTokens = invalid) }.exceptionOrNull()
                check(rejected?.message?.contains("draft tokens") == true) { "Native MTP count was not validated" }
            }
            passed += "native MTP count validation and per-model draft-count persistence"
            args.getString("sharedModel")?.let { scopedModelChecks(targetContext, android.net.Uri.parse(it)); passed += "shared-folder GGUF inference, no private weight copy, fresh independent authorized descriptors" }
            args.getString("modelFolder")?.let { modelTransferChecks(targetContext, android.net.Uri.parse(it)); passed += "direct folder download, stored checksum, atomic publish, existing-file adoption and corrupt-download cleanup (tiny offline fixture)" }
            promptChecks(); passed += "catalog, descriptions, multi-tag parsing, note-only payload"
            promptTemplateChecks(); passed += "complete prompt templates, customization, reset, legacy migration, full context"
            storageChecks(); passed += "v1 migration, saved notes, default/custom descriptions, restart, no duplicate tags"
            playgroundChecks(); passed += "calculator, experiment responses, checklist input"
            featureChecks(); passed += "shared context, sample lists, sorting, autocomplete, guarded AI edits"
            followUpChecks(); passed += "follow-up prompt isolation, selected draft replacement, typing cancellation, dismissal, existing chats only"
            chatScrollChecks(); passed += "stream follows the end, manual scrolling holds position through output and completion, end/new-message resumes"
            controllerChecks(); passed += "immediate tags, empty-note cleanup, pinning, undo"
            phoneCodexChecks(); passed += "phone account persistence, scoped page actions, chat drafts, persisted edits and Undo"
            args.getString("gguf")?.let { cacheChecks(it); passed += "GGUF prewarm, tab switching, description invalidation, cancellation" }
            args.getString("tagModel")?.let { path ->
                val engine = Inference(targetContext)
                val model = ModelFile(android.net.Uri.fromFile(File(path)), File(path).name, true)
                val grocery = Note(checklist = true, title = "Groceries", items = listOf(CheckItem(text = "Milk"), CheckItem(text = "Bread")))
                val tags = kotlinx.coroutines.runBlocking {
                    try {
                        val result = engine.generate(model, emptyList(), tagPrompt(grocery), StopRequest(), {}, {}, PromptMode.TAGS,
                            notesSystemPrompt(PromptMode.TAGS.system, starterTags), tagGrammar(starterTags))
                        parseTags(result.answer, starterTags, result.limited)
                    } finally { engine.release() }
                }
                check("Food" in tags) { "Groceries classified as $tags" }
                passed += "local model tagged a grocery checklist: $tags"
            }
            args.getString("pageModel")?.let { path ->
                val engine = Inference(targetContext)
                val model = ModelFile(android.net.Uri.fromFile(File(path)), File(path).name, true)
                val doc = Note(checklist = false, title = "Reminder", body = "Call on Friday").actionDocument(false)
                val conversation = ChatUi(model, false, chats = listOf(Chat(1, "Plans", 1)), current = 1,
                    turns = listOf(Turn(4, "Which day?", "Friday", "complete", "Local", null))).chatDocument()
                kotlinx.coroutines.runBlocking {
                    suspend fun edit(page: PageDocument, instruction: String): Map<String, String> {
                        val result = engine.generate(model, emptyList(), page.prompt(instruction), StopRequest(),
                            {}, {}, PromptMode.TASK, page.system(true), page.grammar())
                        check(!result.limited)
                        return page.parseEdit(result.answer)
                    }
                    try {
                        val noteEdit = edit(doc, "Change the body to exactly: Call on Monday")
                        check(noteEdit.keys == setOf("body") && noteEdit.getValue("body").contains("Monday", true)) { "Local note edit: $noteEdit" }
                        val chatEdit = edit(conversation, "Rewrite the last assistant reply to say Monday instead of Friday.")
                        check(chatEdit.keys == setOf("reply_4") && chatEdit.getValue("reply_4").contains("Monday", true)) { "Local chat edit: $chatEdit" }
                    } finally { engine.release() }
                }
                passed += "local instruction model rewrote a note body and an existing chat reply"
            }
            args.getString("instruct")?.let { path -> passed += exerciseModel(path) }
            finish(Activity.RESULT_OK, Bundle().apply { putString("stream", "\nPASS: ${passed.joinToString("\nPASS: ")}\n") })
        } catch (error: Throwable) {
            finish(Activity.RESULT_CANCELED, Bundle().apply { putString("stream", "\n${passed.joinToString("\n") { "PASS: $it" }}\nFAIL: ${error.stackTraceToString()}\n") })
        }
    }

    private fun playgroundChecks() {
        check(Arithmetic(repairExpression("9²*(4+6")).evaluate() == "810")
        check(Arithmetic(repairExpression("roten ur 12")).evaluate().startsWith("3.464101615137754"))
        check(Arithmetic(repairExpression("kvadratroten ur (9 plus 7")).evaluate() == "4")
        check(Arithmetic(repairExpression("12,5 gånger 2")).evaluate() == "25")
        check(Arithmetic(repairExpression("20 procent av 150")).evaluate() == "30")
        check(Arithmetic("2^3^2").evaluate() == "512")
        check(Arithmetic("-2^2").evaluate() == "-4")
        check(Arithmetic("2^-3").evaluate() == "0.125")
        check(Arithmetic("50%*20").evaluate() == "10")
        check(runCatching { Arithmetic("sqrt(-1)").evaluate() }.isFailure)
        check(runCatching { Arithmetic("2^1001").evaluate() }.isFailure)
        check(Arithmetic(" (2 × 12.50 + 8) ÷ 3 ").evaluate() == "11")
        check(Arithmetic("0.1 + 0.2 * -(-1)").evaluate() == "0.3")
        for (invalid in listOf("1/0", "2 +", "6 7", "(.4", "2) + 3", "2.1.2", "1 + call()", "")) {
            check(runCatching { Arithmetic(invalid).evaluate() }.isFailure)
        }
        check(Arithmetic(directCalculation("3.20\n-1\n5")!!.front).evaluate() == "7.2")
        check(directCalculation("Split lunch between us") == null)
        check(unusedNumbers("2 at 12.50 and 8", "2 * 12.5") == listOf("8"))
        val guessed = Finding("(2 * 8) / 2", "Shared bill")
        check(reviewCalculation("Split two pizzas at 8 each between us", guessed).front.isEmpty())
        check(reviewCalculation("Split two pizzas at 8 each between two people", guessed) == guessed)
        check(Experiment.CALCULATOR.parse("""[{"expression":"","detail":"How many people?"}]""", "Split lunch").single().front.isEmpty())
        check(runCatching { Experiment.CALCULATOR.parse("[]", "") }.isFailure)
        check(runCatching { Experiment.ACTIONS.parse("""[{"task":"Book room"}]""", "Book room") }.isFailure)
        for (tool in listOf(Experiment.CALCULATOR, Experiment.RULES)) {
            val json = JSONArray(tool.worked.map { JSONObject().put(tool.frontKey, it.front).put(tool.backKey, it.back) })
            check(tool.parse(json.toString(), tool.example) == tool.worked)
        }
        val list = "[x] Bought paper\n[ ] Print maps"
        check(Experiment.ACTIONS.parse("""[{"task":"Print maps","source_id":"1"}]""", list).single().back == "[ ] Print maps")
        check(runCatching { Experiment.RECALL.parse("""[{"question":"What?","source_id":"7"}]""", list) }.isFailure)
        check(Note(checklist = true, items = listOf(CheckItem(text = "Print maps"), CheckItem(text = "Book room", checked = true)))
            .playgroundText() == "[ ] Print maps\n[x] Book room")
    }

    private fun featureChecks() {
        val samples = suppliedLists()
        val storage = samples.single { it.effectiveKind() == "storage" }
        check(storage.items.size == 37)
        check(storage.items.map { it.id }.distinct().size == 37)
        check(storage.items.count { storageBox(it.text)?.label == "7" } == 2)
        check(storageBox("79 (gammal låda) - böcker") == StorageBox("79 (gammal låda)", "böcker"))
        val numbered = sortedItems(storage, "number", emptyList())
        check(numbered.first().text.startsWith("2 -"))
        check(numbered.map { it.id }.toSet() == storage.items.map { it.id }.toSet())
        val shop = samples.single { it.effectiveKind() == "shopping" }
        // Titles and item contents must never select a specialised view.
        for (list in listOf(shop, storage)) {
            check(list.copy(listKind = Note(checklist = true).listKind).effectiveKind() == "plain")
            check(list.copy(listKind = "auto").effectiveKind() == "plain")
        }
        check(Note(checklist = true).listKind == "plain")
        check(theme("Edamame", "shopping") == "Fryst")
        check(theme("Skolåda - vinterskor, barnskor, extra vinterskor", "storage") == "Skor")
        check(theme("SÄSONGSLÅDA, mössor, jackor stl 86, stl 92, stl 104", "storage") == "Vinter & säsong")
        val route = Note(checklist = false, title = "Store order", body = "Fryst, Mejeri & ägg, Frukt & grönt, Skafferi", alwaysContext = true)
        check(sortedItems(shop, "store", listOf(route)).first().text == "Edamame")
        check(completionCandidates("Mj", samples) == listOf("Mjölk"))
        check(completionCandidates("Mjölk", samples).isEmpty())
        check(completionCandidates("s", samples).isEmpty())
        check(completionCandidates("How", emptyList(), listOf("How does this work?")) == listOf("How does this work?"))
        check(contextText(listOf(route)).contains(route.body))
        check(contextText(listOf(route), route.id).isEmpty())
        check(contextText(listOf(route.copy(alwaysContext = false))).isEmpty())
        val attached = JSONArray(contextText(List(50) { route.copy(id = "$it", body = "x".repeat(4000)) }))
        check(attached.length() == 50)
        check((0 until attached.length()).all { attached.getJSONObject(it).getString("body").length == 4000 })
        val page = shop.actionDocument(false)
        val reversed = shop.items.indices.reversed().joinToString(",") { (it + 1).toString() }
        val edit = page.parseEdit(JSONObject().put("set", JSONObject().put("order", reversed)
            .put("checked_2", "true").put("add_items", "More milk")).toString())
        val changed = shop.applyFields(edit)
        check(changed.items.dropLast(1).map { it.id } == shop.items.reversed().map { it.id })
        check(changed.items.single { it.id == shop.items[1].id }.checked && changed.items.last().text == "More milk")
        for (bad in listOf("1,1", "1,100", "1")) check(runCatching { shop.applyFields(mapOf("order" to bad)) }.isFailure)
        check(runCatching { page.parseEdit("""{"set":{"other_page":"oops"}}""") }.isFailure)
    }

    private fun controllerChecks() = kotlinx.coroutines.runBlocking {
        val root = File(targetContext.cacheDir, "controller-check-${newId()}").apply { mkdirs() }
        val isolated = isolatedContext(root)
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main)
        val controller = NotesController(isolated, scope, Inference(isolated))
        try {
            kotlinx.coroutines.withTimeout(5000) { controller.ui.firstReady() }
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                controller.create(false)
                val empty = controller.ui.value.editor!!
                controller.setTags(empty, setOf("Food"))
                controller.metadata(empty) { it.copy(pinned = true, alwaysContext = true) }
                controller.leave()
                check(controller.ui.value.notes.none { it.id == empty })
                controller.createText("Keep this", "A note")
                val id = controller.ui.value.editor!!
                controller.toggleTag(id, "Food")
                check(controller.ui.value.openNote!!.tags == setOf("Food"))
                controller.toggleTag(id, "Food")
                check(controller.ui.value.openNote!!.tags.isEmpty())
                controller.metadata(id) { it.copy(pinned = true, alwaysContext = true) }
                check(controller.ui.value.openNote!!.pinned)
                check(controller.ui.value.systemPrompt.contains("Keep this"))
                controller.delete(id)
                check(controller.ui.value.notes.none { it.id == id })
                controller.undo()
                check(controller.ui.value.notes.single { it.id == id }.body == "Keep this")
                controller.open(id)
                controller.edit(id) { it.copy(title = " ", body = "\n ") }
                controller.leave()
                check(controller.ui.value.notes.none { it.id == id })
                controller.createChecklist(listOf("Z", "A"))
                val list = controller.ui.value.openNote!!
                check(list.effectiveKind() == "plain")
                controller.metadata(list.id) { it.copy(listKind = "shopping") }
                check(controller.ui.value.openNote == list.copy(listKind = "shopping"))
                controller.edit(list.id) { it.copy(title = "Boxes") }
                check(controller.ui.value.openNote!!.effectiveKind() == "shopping")
                controller.metadata(list.id) { it.copy(listKind = "plain") }
                controller.edit(list.id) { it.copy(title = "") }
                controller.sort(list.id, "alpha")
                check(controller.ui.value.openNote!!.items.first().text == "A")
                controller.undo()
                check(controller.ui.value.openNote!!.items == list.items)
                check(controller.ui.value.undo == null)
                val first = list.items.first().id
                controller.item(list.id, first) { it.copy(checked = true) }
                check(controller.ui.value.undo != null)
                controller.undo()
                check(controller.ui.value.openNote!!.items == list.items && controller.ui.value.undo == null)
                controller.move(list.id, first, list.items.last().id, true)
                check(controller.ui.value.openNote!!.items == list.items.reversed())
                controller.undo()
                check(controller.ui.value.openNote!!.items == list.items)
                controller.item(list.id, first) { it.copy(text = "Edited") }
                controller.item(list.id, first) { it.copy(text = "Edited twice") }
                controller.undo()
                check(controller.ui.value.openNote!!.items == list.items) { "Undo should restore the whole typing group" }
                val temporary = controller.addItem(list.id)!!
                check(controller.ui.value.openNote!!.items.any { it.id == temporary })
                controller.undo()
                check(controller.ui.value.openNote!!.items == list.items)
                controller.metadata(list.id) { it.copy(pinned = true) }
                controller.undo()
                check(!controller.ui.value.openNote!!.pinned)
                controller.toggleTag(list.id, "Food")
                controller.undo()
                check(controller.ui.value.openNote!!.tags.isEmpty())
                val inserted = controller.addItem(list.id, first)!!
                val next = controller.addItem(list.id, inserted)!!
                check(controller.ui.value.openNote!!.items.map { it.id } == listOf(first, inserted, next, list.items.last().id))
                controller.item(list.id, first) { it.copy(checked = true) }
                val checked = controller.addItem(list.id, first)!!
                check(controller.ui.value.openNote!!.items.filter { it.checked }.map { it.id } == listOf(first, checked))
                val appended = controller.addItem(list.id)!!
                check(controller.ui.value.openNote!!.items.last().let { it.id == appended && !it.checked })
                check(controller.addItem(list.id, "missing") == null)
                controller.edit(list.id) { it.copy(items = it.items.map { item -> item.copy(text = " ") }) }
                controller.leave()
                check(controller.ui.value.notes.none { it.id == list.id })
            }
        } finally {
            controller.close()
            scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
            // The writer drains accepted edits independently of the UI scope.
            kotlinx.coroutines.delay(200)
            root.deleteRecursively()
        }
    }

    private fun chatScrollChecks() = kotlinx.coroutines.runBlocking {
        val activity = startActivitySync(android.content.Intent(targetContext, MainActivity::class.java)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val first = Turn(91, "Show a long answer", "", "interrupted", "Fixture", null)
        val state = androidx.compose.runtime.mutableStateOf(ChatUi(null, false, current = 81,
            turns = listOf(first), running = first.id, busy = true,
            live = (1..55).joinToString("\n\n") { "Paragraph $it: this is the streamed answer." }))
        val list = androidx.compose.foundation.lazy.LazyListState()
        suspend fun main(block: () -> Unit) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { block() }
        suspend fun await(test: () -> Boolean) = kotlinx.coroutines.withTimeout(5000) {
            while (!kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { test() }) kotlinx.coroutines.delay(50)
        }
        fun drag(from: Float, to: Float) {
            val bounds = android.graphics.Rect().also { activity.window.decorView.getGlobalVisibleRect(it) }
            val x = bounds.exactCenterX()
            val now = android.os.SystemClock.uptimeMillis()
            for (i in 0..12) {
                val action = when (i) { 0 -> android.view.MotionEvent.ACTION_DOWN; 12 -> android.view.MotionEvent.ACTION_UP; else -> android.view.MotionEvent.ACTION_MOVE }
                val y = bounds.top + bounds.height() * (from + (to - from) * i / 12)
                android.view.MotionEvent.obtain(now, now + i * 24L, action, x, y, 0).also { sendPointerSync(it); it.recycle() }
                android.os.SystemClock.sleep(24)
            }
        }
        try {
            main { activity.setContent { SirKnoteTheme { ChatTranscript(state.value,
                androidx.compose.ui.Modifier.fillMaxSize(), list = list) } } }
            await { list.layoutInfo.totalItemsCount == 1 && !list.canScrollForward && list.firstVisibleItemScrollOffset > 0 }
            val initialOffset = list.firstVisibleItemScrollOffset
            main { state.value = state.value.copy(live = state.value.live + "\n\nMore streamed text.".repeat(15)) }
            await { !list.canScrollForward && list.firstVisibleItemScrollOffset > initialOffset }
            drag(.35f, .78f)
            await { !list.isScrollInProgress && list.canScrollForward }
            val reading = list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset
            main { state.value = state.value.copy(live = state.value.live + "\n\nStill arriving below.".repeat(20)) }
            kotlinx.coroutines.delay(350)
            check(reading == (list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset)) { "Streaming moved the user's reading position" }
            repeat(14) {
                if (list.canScrollForward) { drag(.8f, .2f); kotlinx.coroutines.delay(100) }
            }
            await { !list.canScrollForward && !list.isScrollInProgress }
            val resumedOffset = list.firstVisibleItemScrollOffset
            main { state.value = state.value.copy(live = state.value.live + "\n\nResumed following.".repeat(10)) }
            await { !list.canScrollForward && list.firstVisibleItemScrollOffset > resumedOffset }
            drag(.35f, .78f)
            await { !list.isScrollInProgress && list.canScrollForward }
            val paused = list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset
            main { state.value = state.value.copy(running = null, busy = false, turns = listOf(first.copy(answer = state.value.live, state = "complete"))) }
            kotlinx.coroutines.delay(300)
            check(paused == (list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset)) { "Completing the reply resumed scrolling" }
            val second = Turn(92, "Next message", "", "interrupted", "Fixture", null)
            main { state.value = state.value.copy(turns = state.value.turns + second, running = second.id, busy = true,
                live = "This is the new reply.\n\n".repeat(45)) }
            await { !list.canScrollForward && list.layoutInfo.visibleItemsInfo.lastOrNull()?.key == second.id }
        } finally { main { activity.finish() } }
    }

    private fun followUpChecks() = kotlinx.coroutines.runBlocking {
        val root = File(targetContext.cacheDir, "follow-up-${newId()}").apply { mkdirs() }
        val isolated = isolatedContext(root)
        val account = JSONObject().put("client_id", "fixture").put("label", "Fixture").put("subject", "fixture-user")
            .put("model", CloudProtocol.DEFAULT_MODEL).put("scope", CloudProtocol.SCOPES).put("access_token", "fixture-access")
            .put("expires_at", System.currentTimeMillis() + 3600000)
        CloudCredentials(isolated).save(JSONObject().put("host", "urn:uuid:${newId()}").put("active", "fixture")
            .put("accounts", JSONArray().put(account)))
        val chatId = ChatStore(isolated).use {
            val (chat, turn) = it.begin(null, "How can we improve this app?", "Codex")
            it.finish(turn, "Try a compact toolbar.", "complete", "Codex", null)
            chat
        }
        isolated.getSharedPreferences("chat", 0).edit().putLong("chat", chatId).putBoolean("codex", true)
            .putString("workspaceTab", "CHAT").commit()
        val secret = Note(checklist = false, body = "UNRELATED ATTACHED SECRET", alwaysContext = true, revision = 1, taggedRevision = 1)
        NoteStore(isolated).use { it.write(listOf(NoteChange(secret.id, secret)), emptyList()) }
        val requests = java.util.concurrent.CopyOnWriteArrayList<JSONObject>()
        val blockNext = java.util.concurrent.atomic.AtomicBoolean(false)
        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val suggestion = "Could you give me more ideas?"
        val http = okhttp3.OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val result = if (request.url.encodedPath.endsWith("/models")) {
                """{"models":[{"slug":"gpt-6-luna","display_name":"Fixture","visibility":"list"}]}"""
            } else {
                val buffer = okio.Buffer(); request.body!!.writeTo(buffer)
                val payload = JSONObject(buffer.readUtf8()); requests += payload
                val followUp = payload.getString("instructions").startsWith(PromptTemplate.FOLLOW_UP.system)
                if (followUp && blockNext.compareAndSet(true, false)) {
                    entered.countDown()
                    check(release.await(10, java.util.concurrent.TimeUnit.SECONDS))
                }
                val answer = if (followUp) suggestion else "Implementation needs a selected text field."
                JSONObject().put("object", "response").put("status", "completed").put("output", JSONArray().put(JSONObject()
                    .put("type", "message").put("role", "assistant").put("status", "completed").put("content", JSONArray().put(
                        JSONObject().put("type", "output_text").put("text", answer))))).toString()
            }
            okhttp3.Response.Builder().request(request).protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("Fixture")
                .body(result.toResponseBody("application/json".toMediaType())).build()
        }.build()
        val models = androidx.lifecycle.ViewModelStore()
        val app = object : android.app.Application() { init { attachBaseContext(isolated) } }
        val vm = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
            ChatViewModel(app) { context, scope -> CloudWorkbench(context, scope, httpClient = http) }
                .also { models.put("fixture", it); it.foreground() }
        }
        var activity: MainActivity? = null
        var stage = "initial suggestion"
        suspend fun main(block: () -> Unit) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { block() }
        suspend fun suggested() = kotlinx.coroutines.withTimeout(10000) { vm.ui.first { it.followUp == suggestion && !it.followUpRunning } }
        try {
            val state = suggested()
            check(state.draft.isEmpty() && state.turns.single().answer == "Try a compact toolbar.")
            val wire = requests.single { it.getString("instructions").startsWith(PromptTemplate.FOLLOW_UP.system) }
            check(!wire.toString().contains(secret.body))
            check(wire.toString().contains("compact toolbar"))
            check(vm.previewPrompt(PromptTemplate.FOLLOW_UP, "Custom follow-up prompt").system == followUpSystem("Custom follow-up prompt", state.turns))
            check(followUpTarget(state.copy(current = null), true, WorkspaceTab.CHAT, null, "", null) == null)
            check(followUpTarget(state.copy(draft = "Mine"), true, WorkspaceTab.CHAT, null, "", null) == null)
            check(followUpTarget(state.copy(turns = listOf(state.turns.single().copy(state = "stopped"))), true, WorkspaceTab.CHAT, null, "", null) == null)
            check(followUpTarget(state, false, WorkspaceTab.CHAT, null, "", null) == null)
            check(followUpTarget(state, true, WorkspaceTab.NOTES, null, "", null) == null)
            check(followUpTarget(state, true, WorkspaceTab.CHAT, ActionPage.Conversation(chatId), "", null) == null)

            activity = startActivitySync(android.content.Intent(targetContext, MainActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
            main { activity.setContent { SirKnoteTheme { ChatScreen(vm, {}, {}, {}) } } }
            waitForIdleSync()
            suspend fun composer(): android.view.accessibility.AccessibilityNodeInfo {
                fun find(node: android.view.accessibility.AccessibilityNodeInfo): android.view.accessibility.AccessibilityNodeInfo? {
                    if (node.isEditable) return node
                    for (i in 0 until node.childCount) node.getChild(i)?.let { find(it)?.let { found -> return found } }
                    return null
                }
                return kotlinx.coroutines.withTimeout(5000) {
                    var field = uiAutomation.rootInActiveWindow?.let(::find)
                    while (field == null) {
                        kotlinx.coroutines.delay(100)
                        field = uiAutomation.rootInActiveWindow?.let(::find)
                    }
                    field
                }
            }
            fun tap(node: android.view.accessibility.AccessibilityNodeInfo) {
                val bounds = android.graphics.Rect().also(node::getBoundsInScreen)
                val now = android.os.SystemClock.uptimeMillis()
                for (action in listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) {
                    android.view.MotionEvent.obtain(now, now + action * 40L, action, bounds.exactCenterX(), bounds.exactCenterY(), 0).also {
                        sendPointerSync(it); it.recycle()
                    }
                }
            }
            check(composer().text.toString() == suggestion)
            tap(composer())
            waitForIdleSync()
            kotlinx.coroutines.delay(250)
            uiAutomation.takeScreenshot()?.let { bitmap ->
                File(targetContext.cacheDir, "follow-up-selected.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            }
            stage = "typing over suggestion"
            sendStringSync("Mine")
            waitForIdleSync()
            kotlinx.coroutines.withTimeout(3000) { vm.ui.first { it.draft == "Mine" && it.followUp == null } }
            main { vm.writeDraft(""); vm.showTab(WorkspaceTab.NOTES); vm.showTab(WorkspaceTab.CHAT) }
            kotlinx.coroutines.delay(600)
            check(vm.ui.value.followUp == null && requests.count { it.getString("instructions").startsWith(PromptTemplate.FOLLOW_UP.system) } == 1)

            stage = "opening blank chat"
            main { vm.open(null) }
            kotlinx.coroutines.withTimeout(3000) { vm.ui.first { !it.busy && it.current == null } }
            kotlinx.coroutines.delay(500)
            check(vm.ui.value.followUp == null)
            stage = "returning to existing chat"
            main { vm.open(chatId) }
            kotlinx.coroutines.withTimeout(3000) { vm.ui.first { !it.busy && it.current == chatId } }
            blockNext.set(true)
            main { vm.send("What would implementation require?") }
            check(kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { entered.await(5, java.util.concurrent.TimeUnit.SECONDS) })
            main { vm.writeDraft("My direction") }
            release.countDown()
            kotlinx.coroutines.delay(600)
            check(vm.ui.value.draft == "My direction" && vm.ui.value.followUp == null && !vm.ui.value.followUpRunning)
            check(vm.ui.value.turns.size == 2 && vm.ui.value.error == null)
            main { vm.writeDraft(""); vm.send("Continue with more ideas.") }
            suggested()
            suspend fun click(description: String) {
                kotlinx.coroutines.withTimeout(3000) {
                    fun find(node: android.view.accessibility.AccessibilityNodeInfo): android.view.accessibility.AccessibilityNodeInfo? {
                        if (node.contentDescription?.toString() == description) return node
                        for (i in 0 until node.childCount) node.getChild(i)?.let { find(it)?.let { found -> return found } }
                        return null
                    }
                    var node = uiAutomation.rootInActiveWindow?.let(::find)
                    while (node == null) { kotlinx.coroutines.delay(100); node = uiAutomation.rootInActiveWindow?.let(::find) }
                    tap(node)
                }
            }
            stage = "clearing suggestion"
            click("Clear follow-up suggestion")
            kotlinx.coroutines.withTimeout(3000) { vm.ui.first { it.followUp == null && it.draft.isEmpty() } }
            main { vm.send("What else could we add?") }
            suggested()
            stage = "sending suggestion"
            click("Send message")
            kotlinx.coroutines.withTimeout(5000) { vm.ui.first { !it.busy && it.turns.size == 5 && it.turns.last().question == suggestion } }
            suggested()
            stage = "moving cursor to edit"
            check(composer().performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply {
                putInt(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 3)
                putInt(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, 3)
            }))
            kotlinx.coroutines.withTimeout(3000) { vm.ui.first { it.followUp == null && it.draft == suggestion } }
            stage = "typing at selected cursor"
            sendStringSync("X")
            kotlinx.coroutines.withTimeout(3000) { vm.ui.first { it.draft == suggestion.take(3) + "X" + suggestion.drop(3) } }
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            throw IllegalStateException("Follow-up UI timed out while $stage: draft=${vm.ui.value.draft}, suggestion=${vm.ui.value.followUp}, busy=${vm.ui.value.busy}", e)
        } finally {
            release.countDown()
            main { activity?.finish(); models.clear() }
            root.deleteRecursively()
        }
    }

    private fun phoneCodexChecks() = kotlinx.coroutines.runBlocking {
        val root = File(targetContext.cacheDir, "phone-codex-${newId()}").apply { mkdirs() }
        val isolated = isolatedContext(root)
        val account = JSONObject().put("client_id", "fixture").put("label", "Fixture account").put("subject", "fixture-user")
            .put("model", CloudProtocol.DEFAULT_MODEL).put("scope", CloudProtocol.SCOPES).put("access_token", "fixture-access")
            .put("expires_at", System.currentTimeMillis() + 3600000)
        CloudCredentials(isolated).save(JSONObject().put("host", "urn:uuid:${newId()}").put("active", "fixture").put("accounts", JSONArray().put(account)))
        check(CloudCredentials(isolated).load().getString("active") == "fixture")
        val app = object : android.app.Application() { init { attachBaseContext(isolated) } }
        val chatId = ChatStore(isolated).use { store ->
            val (chat, turn) = store.begin(null, "Reply with exactly replay-ok.", "Previous model")
            store.finish(turn, "previous-answer", "complete", "Previous model", Metrics(null, null, 4, 6, 12, 14, 26), "Previous thoughts")
            chat
        }
        isolated.getSharedPreferences("chat", 0).edit().putLong("chat", chatId).putString("workspaceTab", "CHAT").commit()
        val grocery = Note(checklist = false, body = "Buy milk and eggs", revision = 1, taggedRevision = 1)
        val recipe = Note(checklist = false, body = "Whisk eggs and milk for pancakes", tags = setOf("Food"),
            summary = "Pancakes · Whisk eggs and milk")
        NoteStore(isolated).use { it.write(listOf(grocery, recipe).map { note -> NoteChange(note.id, note) }, emptyList()) }
        val requests = java.util.concurrent.CopyOnWriteArrayList<JSONObject>()
        val actionReply = java.util.concurrent.atomic.AtomicReference<String>()
        val sortGate = java.util.concurrent.atomic.AtomicReference<java.util.concurrent.CountDownLatch?>()
        val interceptReply = java.util.concurrent.atomic.AtomicReference<(() -> Unit)?>()
        val http = okhttp3.OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            check(request.url.host == "api.openai.com")
            check(request.header("Authorization") == "Bearer fixture-access")
            val result = if (request.url.encodedPath.endsWith("/models")) {
                """{"models":[{"slug":"gpt-6-luna","display_name":"Fixture Luna","visibility":"list"}]}"""
            } else {
                check(request.url.encodedPath.endsWith("/responses"))
                val buffer = okio.Buffer(); request.body!!.writeTo(buffer)
                val payload = JSONObject(buffer.readUtf8()); requests += payload
                check(!payload.getBoolean("store") && payload.getBoolean("stream"))
                check(!payload.has("max_output_tokens") && !payload.has("previous_response_id"))
                if (!payload.getString("instructions").startsWith(PromptTemplate.FOLLOW_UP.system)) {
                    interceptReply.getAndSet(null)?.invoke()
                }
                val answer = if (payload.getString("instructions").contains("Available tags")) {
                    """{"tags":["Food"],"new_tags":[],"evidence":[{"tag":"Food","note_ids":["n1","n2"]}],"summary":"Groceries · Buy milk and eggs"}"""
                } else actionReply.get() ?: "replay-ok"
                if (payload.getString("instructions").contains("MY SORT INSTRUCTIONS")) {
                    check(sortGate.getAndSet(null)?.await(10, java.util.concurrent.TimeUnit.SECONDS) != false)
                }
                JSONObject().put("object", "response").put("status", "completed").put("output", JSONArray().put(JSONObject()
                    .put("type", "message").put("role", "assistant").put("status", "completed").put("content", JSONArray().put(
                        JSONObject().put("type", "output_text").put("text", answer))))).toString()
            }
            okhttp3.Response.Builder().request(request).protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("Fixture")
                .body(result.toResponseBody("application/json".toMediaType())).build()
        }.build()
        val models = androidx.lifecycle.ViewModelStore()
        val vm = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
            ChatViewModel(app) { context, scope -> CloudWorkbench(context, scope, httpClient = http) }.also { models.put("test", it); it.foreground() }
        }
        try {
            kotlinx.coroutines.withTimeout(10000) { vm.ui.first { !it.busy && it.current == chatId } }
            kotlinx.coroutines.withTimeout(10000) { vm.notes.ui.first { it.ready } }
            kotlinx.coroutines.withTimeout(10000) { vm.cloud.state.first { it.modelReady && !it.busy } }
            fun savedReply() = ChatStore(isolated).use { it.turns(chatId).single() }
            val original = savedReply()
            for (reason in listOf("offline", "stop", "background")) {
                val started = kotlinx.coroutines.CompletableDeferred<Unit>()
                val resume = java.util.concurrent.CountDownLatch(1)
                interceptReply.set {
                    started.complete(Unit)
                    if (reason == "offline") throw java.io.IOException("Offline fixture")
                    check(resume.await(10, java.util.concurrent.TimeUnit.SECONDS))
                }
                try {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { vm.setCodexEnabled(true) }
                    kotlinx.coroutines.withTimeout(10000) { started.await() }
                    check(savedReply() == original && vm.ui.value.replyUndo == null)
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                        if (reason == "stop") vm.stop()
                        if (reason == "background") vm.background()
                    }
                } finally { resume.countDown() }
                val after = kotlinx.coroutines.withTimeout(10000) { vm.ui.first { !it.busy } }
                check(after.replyUndo == null && after.turns.single() == original && savedReply() == original)
                if (reason == "offline") check(after.error != null)
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                    vm.setCodexEnabled(false)
                    if (reason == "background") vm.foreground()
                }
            }
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { vm.setCodexEnabled(true) }
            val replied = kotlinx.coroutines.withTimeout(10000) { vm.ui.first { !it.busy && it.turns.lastOrNull()?.model == "Codex" } }
            check(replied.turns.last().answer == "replay-ok")
            check(replied.replyUndo == original && savedReply() == replied.turns.single())
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { vm.undoReply() }
            kotlinx.coroutines.withTimeout(10000) { vm.ui.first { !it.busy && it.turns.last().answer == "previous-answer" } }
            check(savedReply() == original)
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                vm.setCodexEnabled(false); vm.showTab(WorkspaceTab.NOTES); vm.notes.open(grocery.id); vm.setCodexEnabled(true)
            }
            val tagged = kotlinx.coroutines.withTimeout(10000) {
                vm.notes.ui.first { it.lastTagged == grocery.id || grocery.id in it.failed }
            }
            check(tagged.lastTagged == grocery.id && grocery.id !in tagged.failed) { "Grocery tagging failed" }
            val tagRequest = requests.single { it.getString("instructions").contains("Available tags") }
            val batch = JSONObject(tagRequest.getJSONArray("input").getJSONObject(0).getString("content"))
            check(batch.getString("target_id") == "n1")
            val evidence = batch.getJSONArray("notes")
            check(evidence.length() == 2)
            check(evidence.getJSONObject(0).let { it.getString("id") == "n1" && it.getString("text") == grocery.body })
            check(evidence.getJSONObject(1).let { it.getString("id") == "n2" && it.getString("text") == recipe.body })
            val taggedGrocery = tagged.notes.single { it.id == grocery.id }
            check(taggedGrocery.tags == setOf("Food") && taggedGrocery.summary == "Groceries · Buy milk and eggs")
            check(tagged.notes.single { it.id == recipe.id } == recipe)
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { vm.notes.undo() }
            val restored = vm.notes.ui.value.notes
            check(restored.single { it.id == grocery.id }.let { it.tags.isEmpty() && it.summary.isEmpty() })
            check(restored.single { it.id == recipe.id } == recipe)
            check(requests.count { !it.getString("instructions").startsWith(PromptTemplate.FOLLOW_UP.system) } == 5)
            suspend fun checkPaused(vararg pages: ActionPage) {
                val count = requests.size
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                    for (page in pages) {
                        vm.openTask(page)
                        vm.runTask("Make this change", edit = true)
                        vm.runTask("Ask about this page", edit = false)
                        check(vm.actionPage.value == null && !vm.taskRunning.value && !vm.ui.value.busy)
                    }
                }
                check(requests.size == count && vm.taskResult.value == null)
            }
            suspend fun pageRun(page: ActionPage, response: String, edit: Boolean = true): JSONObject {
                val count = requests.size
                actionReply.set(response)
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { vm.openTask(page); vm.runTask("Make this change", edit) }
                val state = kotlinx.coroutines.withTimeout(10000) { vm.ui.first { !it.busy } }
                check(state.error == null) { state.error.orEmpty() }
                val wire = requests.drop(count).single { it.getString("instructions").contains(if (edit) "one tool use to apply" else "using the supplied page data") }
                return JSONObject(wire.getJSONArray("input").getJSONObject(0).getString("content"))
            }
            suspend fun undoPage() {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { vm.undoTask() }
                val state = kotlinx.coroutines.withTimeout(10000) { vm.ui.first { !it.busy } }
                check(state.error == null) { state.error.orEmpty() }
            }
            if (ModelFeatures.PAGE_ACTIONS) {
                val notePayload = pageRun(ActionPage.NoteEditor(grocery.id), """{"set":{"body":"Buy bread"}}""")
                check(notePayload.getJSONObject("editable_fields").getString("body") == grocery.body)
                check(vm.notes.ui.value.openNote!!.body == "Buy bread")
                undoPage()
                check(vm.notes.ui.value.openNote!!.body == grocery.body)
                val subset = pageRun(ActionPage.Notes(listOf(grocery.id)), """{"set":{"title_1":"Market"}}""")
                check(subset.getString("reference").contains(grocery.body) && vm.notes.ui.value.openNote!!.title == "Market")
                undoPage()
            } else {
                checkPaused(ActionPage.NoteEditor(grocery.id), ActionPage.Notes(listOf(grocery.id)))
                check(vm.notes.ui.value.openNote!!.body == grocery.body)
            }
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { vm.showTab(WorkspaceTab.CHAT); vm.writeDraft("unsent draft") }
            val turn = vm.ui.value.turns.single()
            if (ModelFeatures.PAGE_ACTIONS) {
                val chatPayload = pageRun(ActionPage.Conversation(chatId), """{"set":{"reply_${turn.id}":"Edited history","draft":"follow up"}}""")
                check(!chatPayload.toString().contains(grocery.body))
                check(chatPayload.getJSONObject("editable_fields").getString("draft") == "unsent draft")
                check(ChatStore(isolated).use { it.turns(chatId).single().answer } == "Edited history")
                undoPage()
                check(vm.ui.value.turns.single() == turn && vm.ui.value.draft == "unsent draft")
                pageRun(ActionPage.History, """{"set":{"title_$chatId":"Renamed"}}""")
                check(vm.ui.value.chats.single().title == "Renamed")
                undoPage()
            } else {
                checkPaused(ActionPage.Conversation(chatId), ActionPage.History)
                check(savedReply() == turn && vm.ui.value.draft == "unsent draft")
            }
            suspend fun openChat(id: Long?) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { vm.open(id) }
                kotlinx.coroutines.withTimeout(10000) { vm.ui.first { !it.busy && it.current == id } }
            }
            openChat(null)
            check(vm.ui.value.draft.isEmpty())
            openChat(chatId)
            check(vm.ui.value.draft == "unsent draft")
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { vm.showTab(WorkspaceTab.PLAYGROUND) }
            if (ModelFeatures.PAGE_ACTIONS) {
                pageRun(ActionPage.Playground(null), """{"set":{"tool":"Calculator","input":"2+2"}}""")
                check(vm.selectedTool.value == Experiment.CALCULATOR)
                val calc = pageRun(ActionPage.Playground(Experiment.CALCULATOR), """{"set":{"input":"3+3"}}""")
                check(calc.getString("reference").contains("4"))
                check(vm.trials.value.getValue(Experiment.CALCULATOR).input == "3+3")
                undoPage()
                pageRun(ActionPage.Playground(Experiment.CALCULATOR), "Four", edit = false)
                check(vm.taskResult.value?.answer == true && vm.trials.value.getValue(Experiment.CALCULATOR).input == "2+2")
            } else {
                checkPaused(ActionPage.Playground(null), ActionPage.Playground(Experiment.CALCULATOR))
                check(vm.selectedTool.value == null)
            }
            // A single toolbar action must include the selected route and complete attached notes.
            lateinit var shopping: Note
            lateinit var route: Note
            val background = "Context line\n".repeat(800) + "CONTEXT END"
            actionReply.set("""{"item_1":"Dairy","item_2":"Fruit"}""")
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                vm.showTab(WorkspaceTab.NOTES)
                vm.notes.useRuntime(null, false)
                val contextId = vm.notes.createText(background, "Family preferences")!!
                vm.notes.setTags(contextId, emptySet())
                vm.notes.metadata(contextId) { it.copy(alwaysContext = true) }
                val routeId = vm.notes.createChecklist(listOf("Fruit", "Bakery", "Dairy"))!!
                vm.notes.setTags(routeId, emptySet())
                vm.notes.metadata(routeId) { it.copy(title = "My store", listKind = "store_order") }
                route = vm.notes.ui.value.openNote!!
                val shoppingId = vm.notes.createChecklist(listOf("Milk", "Apples", "Milk"))!!
                vm.notes.metadata(shoppingId) { it.copy(listKind = "shopping", storeOrderId = routeId,
                    items = it.items.mapIndexed { i, row -> row.copy(checked = i == 2) }) }
                vm.notes.setTags(shoppingId, emptySet())
                shopping = vm.notes.ui.value.openNote!!
                vm.savePrompt(PromptTemplate.SORT, PromptTemplate.SORT.system + "\nMY SORT INSTRUCTIONS")
                vm.savePrompt(PromptTemplate.SHARED, PromptTemplate.SHARED.system + "\nMY SHARED INSTRUCTIONS")
            }
            var sortAttempt = 0
            suspend fun onePressSort(response: String): ChatUi {
                actionReply.set(response)
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                    vm.notes.edit(shopping.id) { it.copy(title = "Sort attempt ${++sortAttempt}") }
                    vm.sortShoppingList(shopping.id)
                }
                return kotlinx.coroutines.withTimeout(10000) { vm.ui.first { !it.busy } }
            }
            check(onePressSort("""{"item_1":"Dairy","item_2":"Fruit"}""").error == null) { vm.ui.value.error.orEmpty() }
            val sorted = vm.notes.ui.value.openNote!!
            check(sorted.items == listOf(shopping.items[1], shopping.items[0], shopping.items[2]))
            val wire = requests.last { it.getString("instructions").contains("MY SORT INSTRUCTIONS") }
            val system = wire.getString("instructions")
            check(system.contains("CONTEXT END") && system.contains("MY SHARED INSTRUCTIONS"))
            check(!route.alwaysContext)
            val input = JSONObject(wire.getJSONArray("input").getJSONObject(0).getString("content"))
            check(input.getString("instruction").isNotBlank())
            check(!input.has("editable_fields"))
            check(input.getJSONObject("products").length() == 2)
            check(!input.getJSONObject("products").has("item_3"))
            check(!input.getJSONObject("preserved_rows").has("item_3"))
            check(input.getJSONObject("store_note").getString("title") == "My store")
            check(input.getJSONArray("store_sections").getString(0) == "Fruit")
            check(vm.modelRequests.value.getValue(PromptMode.SORT).system == system)
            undoPage()
            check(vm.notes.ui.value.openNote!!.items == shopping.items)
            val beforeCachedRedo = requests.count { it.getString("instructions").contains("MY SORT INSTRUCTIONS") }
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                vm.notes.leave()
                vm.notes.open(shopping.id)
                vm.sortShoppingList(shopping.id)
            }
            kotlinx.coroutines.withTimeout(10000) { vm.ui.first { !it.busy } }
            check(vm.notes.ui.value.openNote!!.items == sorted.items) { "Undo/reopen lost the saved sort" }
            check(requests.count { it.getString("instructions").contains("MY SORT INSTRUCTIONS") } == beforeCachedRedo) {
                "Sorting an unchanged restored list issued another model request"
            }
            undoPage()
            for (empty in listOf("", "{}", """{"item_1":"","item_2":""}""")) {
                check(onePressSort(empty).error == null)
                check(vm.notesActivity.value?.message == "No change")
                check(vm.notes.ui.value.openNote!!.items == shopping.items)
            }
            for (bad in listOf("""{"order":"1,2,3"}""", """{"item_1":"Dairy"}""", """{"item_1":"Dairy","item_2":"Fruit","item_3":"Dairy"}""", """{"item_1":"","item_2":"","item_3":""}""")) {
                check(onePressSort(bad).error == null)
                check(vm.notesActivity.value?.failed == true)
                check(vm.notes.ui.value.openNote!!.items == shopping.items)
                check(vm.taskResult.value == null)
            }
            check(onePressSort("""{"item_1":"Dairy","item_2":"Fruit"}""").error == null)
            check(vm.taskResult.value?.text?.startsWith("Sorted by") == true)
            check(onePressSort("""{"item_1":"Fruit","item_2":"Dairy"}""").error == null)
            check(vm.taskResult.value?.text?.startsWith("No rows moved.") == true)
            check(vm.taskResult.value?.details?.contains("Apples → Fruit") == true)

            // Only explicit sorting starts inference. A started request can finish into the cache.
            fun sortCount(title: String) = requests.count {
                it.getString("instructions").contains("MY SORT INSTRUCTIONS") &&
                    JSONObject(it.getJSONArray("input").getJSONObject(0).getString("content"))
                        .getJSONObject("shopping_note").getString("title") == title
            }
            suspend fun nextSort(after: Int, title: String) = kotlinx.coroutines.withTimeout(10000) {
                while (sortCount(title) <= after) kotlinx.coroutines.delay(10)
            }
            suspend fun main(block: () -> Unit) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { block() }
            suspend fun finished() {
                val state = kotlinx.coroutines.withTimeout(10000) { vm.ui.first { !it.busy } }
                check(state.error == null) { state.error.orEmpty() }
            }
            suspend fun prepare(title: String, start: Boolean = true): Pair<Int, java.util.concurrent.CountDownLatch> {
                val count = sortCount(title)
                val gate = java.util.concurrent.CountDownLatch(1)
                sortGate.set(gate)
                actionReply.set("""{"item_1":"Dairy","item_2":"Fruit"}""")
                main {
                    vm.closeTask()
                    vm.notes.edit(shopping.id) { it.copy(title = title, items = shopping.items) }
                    vm.notes.open(shopping.id)
                }
                if (!start) kotlinx.coroutines.delay(PREPARATION_SETTLE_MS + 300)
                check(sortCount(title) == count) { "Opening a list started shopping inference" }
                check(vm.notes.ui.value.openNote!!.items == shopping.items)
                check(!vm.ui.value.busy && !vm.taskRunning.value && vm.actionPage.value == null)
                if (start) {
                    main { vm.sortShoppingList(shopping.id) }
                    nextSort(count, title)
                    check(vm.ui.value.busy && vm.taskRunning.value)
                    check(vm.notes.ui.value.openNote!!.items == shopping.items)
                }
                return count to gate
            }
            // A quick visit must not start a model request after the editor is gone.
            main {
                vm.closeTask()
                vm.notes.edit(shopping.id) { it.copy(title = "Quick visit", items = shopping.items) }
                vm.notes.open(shopping.id)
            }
            kotlinx.coroutines.delay(300)
            check(sortCount("Quick visit") == 0)
            main { vm.notes.leave() }
            kotlinx.coroutines.delay(PREPARATION_SETTLE_MS + 300)
            check(sortCount("Quick visit") == 0) { "A quick visit started shopping inference" }

            val (readyCount, readyGate) = prepare("Reuse detached request")
            main { vm.closeTask() }
            finished()
            readyGate.countDown()
            kotlinx.coroutines.withTimeout(10000) {
                vm.modelRequests.first { it[PromptMode.SORT]?.let { request ->
                    request.input.contains("Reuse detached request") && !request.answer.isNullOrBlank()
                } == true }
            }
            kotlinx.coroutines.delay(100) // Let the parsed result return to the main dispatcher.
            main {
                check(vm.notes.ui.value.openNote!!.items == shopping.items)
                vm.sortShoppingList(shopping.id)
                check(!vm.ui.value.busy && !vm.taskRunning.value) { "A prepared sort should apply immediately" }
                check(vm.notes.ui.value.openNote!!.items == listOf(shopping.items[1], shopping.items[0], shopping.items[2]))
            }
            check(sortCount("Reuse detached request") == readyCount + 1)

            val (runningCount, runningGate) = prepare("Explicit sort from toolbar", start = false)
            shoppingUndoChecks(vm, shopping, runningGate)
            check(sortCount("Explicit sort from toolbar") == runningCount + 1) { "The button started a duplicate request" }
            check(vm.notes.ui.value.openNote!!.items == listOf(shopping.items[1], shopping.items[0], shopping.items[2]))
            undoPage()
            check(vm.notes.ui.value.openNote!!.items == shopping.items)

            val (editCount, oldGate) = prepare("Edit during preparation")
            val freshGate = java.util.concurrent.CountDownLatch(1)
            sortGate.set(freshGate)
            main { vm.notes.item(shopping.id, shopping.items[0].id) { it.copy(text = "Yoghurt") } }
            oldGate.countDown()
            finished()
            check(vm.notes.ui.value.openNote!!.items.first().text == "Yoghurt")
            check(sortCount("Edit during preparation") == editCount + 1)
            main { vm.sortShoppingList(shopping.id) }
            nextSort(editCount + 1, "Edit during preparation")
            freshGate.countDown()
            finished()
            check(vm.notes.ui.value.openNote!!.items.map { it.text } == listOf("Apples", "Yoghurt", "Milk"))
            check(sortCount("Edit during preparation") == editCount + 2)

            val (routeCount, oldRouteGate) = prepare("Route changes during preparation")
            val newRouteGate = java.util.concurrent.CountDownLatch(1)
            sortGate.set(newRouteGate)
            main { vm.notes.edit(route.id) { it.copy(items = it.items.reversed()) } }
            oldRouteGate.countDown()
            finished()
            check(vm.notes.ui.value.openNote!!.items == shopping.items)
            check(sortCount("Route changes during preparation") == routeCount + 1)
            main { vm.sortShoppingList(shopping.id) }
            nextSort(routeCount + 1, "Route changes during preparation")
            newRouteGate.countDown()
            finished()
            check(vm.notes.ui.value.openNote!!.items == shopping.items) {
                "The updated store route was not applied"
            }
            check(sortCount("Route changes during preparation") == routeCount + 2)

            val (backgroundCount, backgroundGate) = prepare("Finish in background")
            val savedBefore = JSONArray(isolated.getSharedPreferences("saved_sorts", 0).getString("results", "[]")).length()
            main { vm.notes.leave(); vm.background() }
            backgroundGate.countDown()
            kotlinx.coroutines.withTimeout(10000) {
                while (JSONArray(isolated.getSharedPreferences("saved_sorts", 0).getString("results", "[]")).length() <= savedBefore)
                    kotlinx.coroutines.delay(20)
            }
            finished()
            check(vm.notes.ui.value.notes.single { it.id == shopping.id }.items == shopping.items)
            check(vm.actionPage.value == null && !vm.taskRunning.value)
            main { vm.foreground(); vm.notes.open(shopping.id) }
            kotlinx.coroutines.delay(PREPARATION_SETTLE_MS + 300)
            check(sortCount("Finish in background") == backgroundCount + 1) { "Reopening duplicated the saved background sort" }
            main {
                vm.sortShoppingList(shopping.id)
                check(!vm.ui.value.busy && !vm.taskRunning.value) { "A background result should apply immediately" }
            }
            val appliedItems = vm.notes.ui.value.openNote!!.items
            main { vm.notes.leave() }
            kotlinx.coroutines.delay(100)
            main { vm.notes.open(shopping.id) }
            kotlinx.coroutines.delay(PREPARATION_SETTLE_MS + 300)
            check(sortCount("Finish in background") == backgroundCount + 1) { "The applied order was not cached" }
            check(vm.notes.ui.value.openNote!!.items == appliedItems)

            // Leaving an explicit sort detaches its UI without stopping preparation.
            val (detachedCount, detachedGate) = prepare("Leave requested sort")
            main { vm.showTab(WorkspaceTab.CHAT) }
            detachedGate.countDown()
            finished()
            kotlinx.coroutines.delay(200)
            main { vm.showTab(WorkspaceTab.NOTES); vm.notes.open(shopping.id) }
            kotlinx.coroutines.delay(PREPARATION_SETTLE_MS + 300)
            check(sortCount("Leave requested sort") == detachedCount + 1) { "Navigation cancelled an explicitly requested sort" }
            main {
                vm.sortShoppingList(shopping.id)
                check(!vm.ui.value.busy && !vm.taskRunning.value)
            }
            main { vm.notes.open(shopping.id); vm.openTask(ActionPage.NoteEditor(shopping.id, sort = true)) }
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                vm.notes.delete(route.id, offerUndo = false)
            }
            val requestCount = requests.count { it.getString("instructions").contains("MY SORT INSTRUCTIONS") }
            check(onePressSort("""{"item_1":"Dairy","item_2":"Fruit"}""").error == null)
            check(vm.notesActivity.value?.message == "Choose store order" && vm.notesActivity.value?.failed == true)
            check(requests.count { it.getString("instructions").contains("MY SORT INSTRUCTIONS") } == requestCount)
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                vm.resetPrompts()
                check(vm.prompts.value.all { (key, text) -> text == key.system })
                vm.undoPromptReset()
                check(vm.prompts.value.getValue(PromptTemplate.SORT).contains("MY SORT INSTRUCTIONS"))
                check(vm.prompts.value.getValue(PromptTemplate.SHARED).contains("MY SHARED INSTRUCTIONS"))
            }

        } finally {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { models.clear() }
        }
    }

    private suspend fun kotlinx.coroutines.flow.StateFlow<NotesUi>.firstReady() =
        first { it.ready }

    private fun isolatedContext(root: File) = object : ContextWrapper(targetContext) {
        override fun getNoBackupFilesDir() = File(root, "no-backup").apply { mkdirs() }
        override fun getSharedPreferences(name: String, mode: Int) = super.getSharedPreferences("${root.name}-$name", mode)
        override fun getFilesDir() = File(root, "files").apply { mkdirs() }
        override fun getDatabasePath(name: String) = File(root, name)
        override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?) =
            SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name), factory)
        override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?, errorHandler: DatabaseErrorHandler?) =
            SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name).path, factory, errorHandler)
    }

    private fun exerciseModel(path: String): List<String> = kotlinx.coroutines.runBlocking {
        val engine = Inference(targetContext)
        val model = ModelFile(android.net.Uri.fromFile(File(path)), File(path).name, true)
        try {
            val outcomes = Experiment.entries.map { tool ->
                val result = engine.generate(model, emptyList(), tool.prompt(tool.example), StopRequest(), {}, {},
                    PromptMode.PLAYGROUND, grammar = tool.grammar())
                val rows = try { tool.parse(result.answer, tool.example) }
                    catch (e: IllegalArgumentException) { throw AssertionError("${tool.title}: ${result.answer}", e) }
                sendStatus(1, Bundle().apply { putString("stream", "\n${tool.title}: $rows\n") })
                check(rows.isNotEmpty()) { "${tool.title} returned no results" }
                if (tool == Experiment.CALCULATOR) check(Arithmetic(rows.single().front).evaluate() == "11") { rows.toString() }
                "${tool.title}: ${rows.first()}"
            }
            val calc = Experiment.CALCULATOR
            val ambiguous = "Split a 30 euro dinner equally. I have not said how many people ate."
            val reply = engine.generate(model, emptyList(), calc.prompt(ambiguous), StopRequest(), {}, {},
                PromptMode.PLAYGROUND, grammar = calc.grammar())
            val clarification = calc.parse(reply.answer, ambiguous).single()
            check(clarification.front.isEmpty()) { "Expected a request for the group size: $clarification" }
            outcomes + "Missing group size: ${clarification.back}"
        } finally { engine.release() }
    }

    private fun promptTemplateChecks() {
        val root = File(targetContext.cacheDir, "prompt-check-${newId()}").apply { mkdirs() }
        val isolated = isolatedContext(root)
        try {
            val settings = PromptSettings(isolated)
            isolated.getSharedPreferences("system_prompts", 0).edit().putString("CHAT", "My old preference").commit()
            check(settings.get(PromptMode.CHAT).contains("My old preference"))
            check(settings.get(PromptMode.CHAT).contains("{{shared}}"))
            val context = Note(checklist = false, title = "Attached", body = "Line\n".repeat(2000) + "TAIL", alwaysContext = true)
            val route = Note(checklist = true, listKind = "store_order", items = listOf(CheckItem(text = "Fruit")))
            for (mode in PromptMode.entries) {
                settings.save(mode.template, mode.system + "\nCUSTOM ${mode.name}")
                val actual = settings.system(mode, listOf(context), pageRules = PromptTemplate.LIST_PAGE, storeOrder = route)
                check(actual.contains("CUSTOM ${mode.name}"))
                if (mode == PromptMode.FOLLOW_UP) check(!actual.contains("TAIL") && !actual.contains("Attached"))
                else check(actual.contains("TAIL") && actual.contains("Attached"))
                check(!actual.contains("{{shared}}") && !actual.contains("{{context}}"))
                settings.save(mode.template, mode.system)
                check(settings.get(mode) == mode.system)
            }
            settings.save(PromptTemplate.SHARED, PromptTemplate.SHARED.system + "\nSHARED CUSTOM")
            check(settings.system(PromptMode.CHAT, listOf(context)).contains("SHARED CUSTOM"))
            settings.save(PromptTemplate.LIST_PAGE, PromptTemplate.LIST_PAGE.system + "\nLIST CUSTOM")
            check(settings.system(PromptMode.TASK, listOf(context), pageRules = PromptTemplate.LIST_PAGE).contains("LIST CUSTOM"))
            for (template in PromptTemplate.entries) {
                check(template.system.isNotBlank())
                if (template.slots.isNotEmpty()) check(runCatching { settings.save(template, "Only one line") }.isFailure)
                settings.save(template, template.system)
                check(PromptSettings(isolated).get(template) == template.system)
            }
            check(!settings.get(PromptMode.CHAT).contains("My old preference"))
            val oldChatRules = "Edit draft, title or individual question_ID and reply_ID fields. question is the user; reply is the assistant. draft is unsent."
            isolated.getSharedPreferences("system_prompts", 0).edit().remove("default_CHAT_PAGE")
                .putString("v2_CHAT_PAGE", oldChatRules + "\nKeep my preferred wording.").commit()
            check(settings.get(PromptTemplate.CHAT_PAGE).contains("last assistant reply"))
            check(settings.get(PromptTemplate.CHAT_PAGE).endsWith("Keep my preferred wording."))
            settings.save(PromptTemplate.CHAT_PAGE, PromptTemplate.CHAT_PAGE.system)
            check(settings.get(PromptTemplate.CHAT_PAGE) == PromptTemplate.CHAT_PAGE.system)
            val previous = JSONObject(this.context.assets.open("previous-defaults.json").bufferedReader().use { it.readText() })
            for (template in listOf(PromptTemplate.SHARED, PromptTemplate.CHAT)) {
                val old = previous.getJSONObject(template.name).getString("text")
                val preferences = isolated.getSharedPreferences("system_prompts", 0)
                for (suffix in listOf("", "\nKeep my preferred wording.")) {
                    preferences.edit().remove("default_${template.name}").putString("v2_${template.name}", old + suffix).commit()
                    check(settings.get(template) == template.system + suffix)
                    check(PromptSettings(isolated).get(template) == template.system + suffix)
                }
                val custom = "Custom instructions\n" + old
                preferences.edit().putString("v2_${template.name}", custom).commit()
                check(settings.get(template) == custom)
                settings.save(template, template.system)
            }
            val oldSort = previous.getJSONObject("SORT").getString("text")
            isolated.getSharedPreferences("system_prompts", 0).edit().remove("default_SORT")
                .putString("v2_SORT", oldSort + "\nKeep duplicates separate.").commit()
            check(settings.get(PromptTemplate.SORT).contains("same item keys"))
            check(settings.get(PromptTemplate.SORT).endsWith("Keep duplicates separate."))
            settings.save(PromptTemplate.SORT, PromptTemplate.SORT.system)
            check(settings.get(PromptTemplate.SORT) == PromptTemplate.SORT.system)
        } finally { root.deleteRecursively() }
    }

    private fun promptChecks() {
        val catalog = listOf(NoteTag("Game", 1, "Board games"), NoteTag("Idea \"new\"", 2, "Inventions"))
        val instructions = "My instructions\n" + PromptTemplate.TAGS.system
        val system = notesSystemPrompt(instructions, catalog)
        check(system.startsWith("My instructions"))
        check("Choose all tags" in system && "\"summary\"" in system)
        val tags = JSONArray(system.substringAfter("Available tags (JSON):\n"))
        check(tags.getJSONObject(1).getString("name") == catalog[1].name)
        check(tags.getJSONObject(1).getString("description") == "Inventions")
        check(system != notesSystemPrompt(instructions, catalog.map { it.copy(meaning = "Changed") }))
        check(parseTags("```json\n[\"game\",\"Idea \\\"new\\\"\",\"Game\"]\n```", catalog) == catalog.map { it.name }.toSet())
        check(parseTags("[]", catalog).isEmpty())
        check(runCatching { parseTags("[\"Unknown\"]", catalog) }.isFailure)
        check(parseTags("""Here are the tags: {"tags":[{"name":"GAME"},"invented"]}""", catalog) == setOf("Game"))
        check(parseTags("- **Game** — board game\n- #Unknown", catalog) == setOf("Game"))
        check(parseTags("Tags: none.", catalog).isEmpty())
        check(parseTags("<think>Maybe []</think>[\"Game\"]", catalog, limited = true) == setOf("Game"))
        for (bad in listOf("maybe Game is irrelevant", "[\"Game\"", "[] [\"Game\"]", """{"examples":["Game"]}""")) {
            check(runCatching { parseTags(bad, catalog) }.isFailure)
        }
        check(runCatching { parseTags("Game", catalog, limited = true) }.isFailure)
        val special = NoteTag("Food [home], \"quick\"", 3)
        check(parseTags(JSONArray(listOf(special.name)).toString(), listOf(special)) == setOf(special.name))
        val long = Note(checklist = true, items = List(500) { CheckItem(text = "Grocery item $it") })
        val longText = long.items.joinToString("\n") { it.text }
        check(JSONObject(tagPrompt(long)).getJSONArray("notes").getJSONObject(0).getString("text") == longText)
        check(JSONObject(tagPrompt(long, 2400)).getJSONArray("notes").getJSONObject(0).getString("text").endsWith("Grocery item 499"))
        val payload = JSONObject(tagPrompt(Note(checklist = true, title = "Dinner", items = listOf(CheckItem(text = "Milk")),
            photos = listOf(Photo("photo", "recipe.jpg")))))
        check(!payload.has("catalog"))
        val note = payload.getJSONArray("notes").getJSONObject(0)
        check(note.getString("title") == "Dinner" && note.getString("text") == "Milk")
        check(note.getJSONArray("image_names").getString(0) == "recipe.jpg")
    }

    private fun storageChecks() {
        val root = File(targetContext.cacheDir, "notes-check-${newId()}").apply { mkdirs() }
        val isolated = object : ContextWrapper(targetContext) {
            override fun getFilesDir() = File(root, "files").apply { mkdirs() }
            override fun getDatabasePath(name: String) = File(root, name)
            override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?) =
                SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name), factory)
            override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?, errorHandler: DatabaseErrorHandler?) =
                SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name).path, factory, errorHandler)
        }
        try {
            SQLiteDatabase.openOrCreateDatabase(isolated.getDatabasePath("notes.db"), null).use { db ->
                db.execSQL("CREATE TABLE note(id TEXT PRIMARY KEY, data TEXT NOT NULL)")
                db.execSQL("CREATE TABLE tag(name TEXT PRIMARY KEY COLLATE NOCASE, color INTEGER NOT NULL)")
                db.execSQL("INSERT INTO tag VALUES('Custom', 123)")
                db.execSQL("INSERT INTO note VALUES('legacy', ?)", arrayOf(
                    """{"list":false,"title":"Saved","body":"Keep me","items":[],"photos":[],"tags":["Custom"],"rev":1,"tagRev":1,"updated":1}"""))
                db.version = 1
            }
            NoteStore(isolated).use { store ->
                val (notes, tags) = store.load()
                check(notes.single().body == "Keep me" && notes.single().tags == setOf("Custom"))
                check(notes.single().listKind == "plain")
                check(tags.size == starterTags.size + 1)
                check(tags.single { it.name == "Custom" }.meaning.isEmpty())
                store.write(emptyList(), listOf(tags.first().copy(meaning = "My new description"),
                    tags.last().copy(meaning = "My custom description")))
            }
            NoteStore(isolated).use { store ->
                val (_, tags) = store.load()
                check(tags.first().meaning == "My new description")
                check(tags.last().meaning == "My custom description")
                check(tags.map { it.name.lowercase() }.distinct().size == tags.size)
                store.write(emptyList(), listOf(tags.first().copy(meaning = "")))
            }
            NoteStore(isolated).use { store ->
                val tags = store.load().second
                check(tags.first().meaning.isEmpty())
                check(tags.first().shorthand == "Projects")
                check(tags.single { it.name == "Philosophy / Shower Thought" }.shorthand == "Phil")
                store.write(emptyList(), listOf(tags.first().copy(name = "My board game", shorthand = "MBG", titleDraft = "Draft title")))
            }
            NoteStore(isolated).use { store ->
                val tags = store.load().second
                check(tags.size == starterTags.size + 1)
                check(tags.none { it.name == "Projects" })
                val renamed = tags.single { it.id == "Projects" }
                check(renamed.name == "My board game" && renamed.shorthand == "MBG" && renamed.titleDraft == "Draft title")
            }
            val custom = Note(checklist = true, title = "Boxes", items = listOf(CheckItem(text = "7 - shoes")),
                pinned = true, alwaysContext = true, listKind = "storage", cardView = true)
            NoteStore(isolated).use { it.write(listOf(NoteChange(custom.id, custom)), emptyList()) }
            NoteStore(isolated).use { check(it.load().first.single { n -> n.id == custom.id } == custom) }
            val lists = listOf(
                custom.copy(id = "legacy-auto", title = "Shopping", listKind = "auto"),
                custom.copy(id = "general", listKind = "plain"),
                custom.copy(id = "shopping", listKind = "shopping", storeOrderId = "route"),
                custom.copy(id = "route", listKind = "store_order"),
            )
            NoteStore(isolated).use { store -> store.write(lists.map { NoteChange(it.id, it) }, emptyList()) }
            NoteStore(isolated).use { store ->
                val saved = store.load().first.associateBy { it.id }
                check(saved.getValue("legacy-auto") == lists[0].copy(listKind = "plain"))
                check(saved.getValue("general") == lists[1])
                check(saved.getValue("shopping") == lists[2])
                check(saved.getValue("route") == lists[3])
            }
        } finally { root.deleteRecursively() }
    }

    private fun cacheChecks(path: String) {
        val chat = "Be concise. " + "Help me write about plans. ".repeat(8)
        val tags = "Multiple tags are allowed. " + "Pick Work for work and Food for groceries. ".repeat(8)
        val handle = GgufNative.open(path.encodeToByteArray(), 2)
        fun warm(system: String, slot: Int, stop: StopRequest = StopRequest()) =
            GgufNative.warm(handle, system.encodeToByteArray(), slot, 16, GgufStream(stop, {}))
        fun run(system: String, question: String) = GgufNative.generate(handle,
            arrayOf(system.encodeToByteArray(), question.encodeToByteArray()), 4, true, GgufStream(StopRequest(), {}))[0]
        try {
            val coldHandle = GgufNative.open(path.encodeToByteArray(), 2)
            val cold = try {
                GgufNative.generate(coldHandle, arrayOf(tags.encodeToByteArray(), "Milk".encodeToByteArray()),
                    4, true, GgufStream(StopRequest(), {}))[0]
            } finally { GgufNative.close(coldHandle) }
            warm(tags, 1)
            val first = run(tags, "Milk")
            check(first < cold / 2) { "First request did not reuse prewarm: $first vs cold $cold" }
            warm(chat, 0); run(chat, "Hello")
            val cachedChat = run(chat, "Hello")
            warm(PromptMode.FOLLOW_UP.system, PromptMode.FOLLOW_UP.ordinal)
            GgufNative.generate(handle, arrayOf(PromptMode.FOLLOW_UP.system.encodeToByteArray(), "Suggest a next question.".encodeToByteArray()),
                4, true, GgufStream(StopRequest(), {}), followUp = true)
            check(run(chat, "Hello") == cachedChat) { "Follow-up replaced the main conversation KV cache" }
            val canceledFollowUp = StopRequest()
            check(runCatching {
                GgufNative.generate(handle, arrayOf(PromptMode.FOLLOW_UP.system.encodeToByteArray(), "Suggest another question.".encodeToByteArray()),
                    20, true, GgufStream(canceledFollowUp) { canceledFollowUp.stop() }, followUp = true)
            }.isFailure)
            check(run(chat, "Hello") == cachedChat) { "Canceled follow-up damaged the main conversation KV cache" }
            warm("Complete a short sentence.", 3)
            warm("Apply an edit and return JSON.", 4)
            warm("Answer a question about a note.", 5)
            warm("Sort shopping rows and return a complete order.", 6)
            warm(tags, 1)
            val switched = run(tags, "Bread")
            check(switched < cold / 2) { "Tab switch lost the prefix: $switched vs cold $cold" }
            val changed = tags.replace("groceries", "recipes")
            warm(changed, 1)
            check(run(changed, "Soup") < cold / 2)
            val stop = StopRequest().apply { stop() }
            check(runCatching { warm("Canceled", 1, stop) }.isFailure)
            warm(changed, 1)
            check(run(changed, "Rice") < cold / 2)
        } finally { GgufNative.close(handle) }
    }
}
