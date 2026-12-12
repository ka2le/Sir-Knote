package dev.kalle.aichat

import android.app.Instrumentation
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

private const val TEXT_ID = "1a202000001.1111111111111111"
private const val LIST_ID = "1a202000002.2222222222222222"
private const val SECTION_ID = "1a202000101.1111111111111111"
private const val MILK_ID = "1a202000102.2222222222222222"
private const val BREAD_ID = "1a202000103.3333333333333333"
private const val PEAS_ID = "1a202000104.4444444444444444"

private class KeepFixture : KeepRemote {
    val documents = linkedMapOf(
        TEXT_ID to KeepContent("Keep fixture note", "Original text"),
        LIST_ID to KeepContent("Shopping with sections", "", listOf(KeepItem(SECTION_ID, "Frozen", false, true),
            KeepItem(MILK_ID, "Milk", false), KeepItem(BREAD_ID, "Bread", false))))
    var batchCalls = 0
    var catalogCalls = 0
    var limited = false
    var invalidToken = false
    var rejectCookie = false
    var failAfterUploadOnce = false
    var entryFailure: String? = null
    var forcedConflict: String? = null
    var entered: CompletableDeferred<Unit>? = null
    var release: CompletableDeferred<Unit>? = null
    private fun state(ids: List<String>) = JSONObject().put("scope", if (ids.size == 1) ids.single() else JSONArray(ids))
        .put("keep_version", "fixture-cursor").put("nodes", JSONArray()).put("labels", JSONArray())
    private suspend fun merged(base: JSONObject, local: JSONObject, remote: JSONObject): JSONObject = withContext(Dispatchers.IO) {
        JSONObject(Python.getInstance().getModule("keep_bridge").callAttr("merge_snapshots", "", "", "", base.toString(), local.toString(), remote.toString()).toString())
    }
    override suspend fun call(method: String, account: KeepAccount, vararg args: String): JSONObject {
        if (method == "exchange_token") return if (rejectCookie) JSONObject().put("error", "Cookie rejected") else JSONObject().put("token", "fixture-master")
        check(account.token == "fixture-master")
        if (method == "merge_snapshots") return merged(JSONObject(args[0]), JSONObject(args[1]), JSONObject(args[2]))
        if (method == "list_notes") catalogCalls++
        if (method == "sync_entries") batchCalls++
        if (invalidToken) return JSONObject().put("error", "Google Keep authentication failed; reconnect with a valid master token.").put("code", "authentication")
        if (limited) return JSONObject().put("error", "Google is limiting Keep requests.").put("code", "rate_limited").put("retry_after", 60)
        return when (method) {
            "list_notes" -> JSONObject().put("notes", JSONArray(documents.map { (id, content) -> content.json().put("id", id) }))
            "read_note" -> JSONObject().put("content", documents.getValue(args[0]).json()).put("state", state(
                listOf(args[0]) + List(JSONArray(args[1]).length()) { JSONArray(args[1]).getString(it) }))
            "sync_entries" -> {
                val entries = JSONArray(args[0]); val results = JSONObject()
                val ids = List(entries.length()) { entries.getJSONObject(it).getString("id") }
                for (index in 0 until entries.length()) {
                    val entry = entries.getJSONObject(index); val id = entry.getString("id")
                    if (entryFailure == id) { results.put(id, JSONObject().put("error", "Remote entry unavailable")); continue }
                    val local = KeepContent.read(entry.getJSONObject("local"))
                    val remote = documents[id]
                    if (remote == null && entry.optBoolean("create")) {
                        documents[id] = local; results.put(id, JSONObject().put("content", local.json()))
                    } else if (remote == null) results.put(id, JSONObject().put("error", "Remote entry missing"))
                    else {
                        var reply = if (forcedConflict == id && entry.optString("resolution").isBlank()) JSONObject().put("conflict", true)
                            else merged(entry.getJSONObject("base"), local.json(), remote.json())
                        if (reply.opt("conflict") == true && entry.optString("resolution").isNotBlank() &&
                            entry.optJSONObject("expected_remote")?.let(KeepContent::read) == remote)
                            reply = JSONObject().put("content", if (entry.getString("resolution") == "local") local.json() else remote.json())
                        val content = reply.optJSONObject("content")?.let(KeepContent::read)
                        if (content == null) results.put(id, JSONObject().put("conflict", remote.json()))
                        else { documents[id] = content; results.put(id, JSONObject().put("content", content.json())) }
                    }
                }
                entered?.complete(Unit); release?.await()
                if (failAfterUploadOnce) { failAfterUploadOnce = false; JSONObject().put("error", "Timed out after upload").put("code", "timeout") }
                else JSONObject().put("results", results).put("state", state(ids))
            }
            else -> error("Unexpected Keep operation: $method")
        }
    }
}

private suspend fun awaitKeep(check: () -> Boolean) = withTimeout(10_000) { while (!check()) delay(30) }
private suspend fun onMain(block: () -> Unit) = withContext(Dispatchers.Main) { block() }
private suspend fun idle(keep: KeepSync) { delay(80); awaitKeep { !keep.ui.value.busy && keep.ui.value.selection.isEmpty() } }

internal fun Instrumentation.keepIdentityChecks(isolated: Context, real: Context) = runBlocking {
    withContext(Dispatchers.IO) {
        if (!Python.isStarted()) Python.start(AndroidPlatform(real.applicationContext))
    }
    val remote = KeepFixture()
    val base = remote.documents.getValue(LIST_ID)
    val original = base.applyTo(Note(checklist = true, listKind = "shopping", revision = 5, updated = 123))
    val corrupt = original.copy(items = original.items + original.items[1])
    // Reproduce the persisted phone failure without normal application validation.
    NoteStore(isolated).use { store ->
        store.writableDatabase.execSQL("INSERT INTO note(id,data) VALUES(?,?)", arrayOf(corrupt.id, corrupt.encode()))
    }
    val repaired = NoteStore(isolated).use { it.load().first.single() }
    check(repaired.items.size == 4 && repaired.items.map { it.id }.toSet().size == 4)
    check(repaired.items.take(3) == original.items)
    check(repaired.items.last().copy(id = MILK_ID) == original.items[1])
    check(repaired.revision == original.revision && repaired.updated == original.updated)
    check(NoteStore(isolated).use { it.load().first.single() } == repaired)
    KeepVault(isolated).save(KeepAccount("fixture@example.com", "fixture-master",
        links = listOf(KeepLink(LIST_ID, original.id, base))))
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    val notes = NotesController(isolated, scope, Inference(isolated))
    val keep = withContext(Dispatchers.Main) { KeepSync(isolated, scope, notes, remote) }
    try {
        notes.ui.first { it.ready }; keep.ui.first { it.ready }
        onMain { keep.sync() }
        awaitKeep { remote.batchCalls >= 1 && !keep.ui.value.busy }
        check(keep.ui.value.conflicts.isEmpty() && keep.ui.value.entryErrors.isEmpty())
        val uploaded = remote.documents.getValue(LIST_ID)
        check(uploaded.items!!.size == 4 && uploaded.items.map { it.id }.toSet().size == 4)
        check(uploaded.items.count { it.text == "Milk" } == 2)
        val duplicateId = repaired.items.last().id
        onMain { notes.item(original.id, duplicateId) { it.copy(text = "Whole milk") }; keep.sync() }
        awaitKeep { remote.documents.getValue(LIST_ID).items!!.any { it.text == "Whole milk" } && !keep.ui.value.busy }
        check(remote.documents.getValue(LIST_ID).items!!.count { it.text == "Milk" } == 1)
        // A bad edit cannot reintroduce duplicate identities into the editor or stored note.
        onMain { notes.edit(original.id) { it.copy(items = it.items + it.items.last()) } }
        val edited = notes.ui.value.notes.single()
        check(edited.items.size == edited.items.map { it.id }.toSet().size)
        onMain { keep.sync() }
        awaitKeep { remote.documents.getValue(LIST_ID).items!!.size == 5 && !keep.ui.value.busy }
        val calls = remote.batchCalls
        onMain { keep.sync() }
        awaitKeep { remote.batchCalls > calls && !keep.ui.value.busy }
        check(remote.documents.getValue(LIST_ID).items!!.size == 5)
        awaitKeep { NoteStore(isolated).use { it.load().first.single() }.items == notes.ui.value.notes.single().items }
    } finally { notes.close(); scope.cancel() }
}

internal fun Instrumentation.keepChecks(isolated: Context, real: Context, checkUi: Boolean = true) = runBlocking {
    withContext(Dispatchers.IO) {
        if (!Python.isStarted()) Python.start(AndroidPlatform(real.applicationContext))
        val runtime = JSONObject(Python.getInstance().getModule("keep_bridge").callAttr("runtime_check").toString())
        check(runtime.getString("version") == "0.17.1" && runtime.getString("crypto").length == 64)
    }
    val root = File(isolated.cacheDir, "manager-vault-${newId()}").apply { mkdirs() }
    val context = object : ContextWrapper(isolated) { override fun getNoBackupFilesDir() = root }
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    val notes = NotesController(context, scope, Inference(context))
    val remote = KeepFixture()
    var now = System.currentTimeMillis()
    val ticks = Channel<Unit>(Channel.UNLIMITED)
    val waits = Channel<Long>(Channel.UNLIMITED)
    var keep = withContext(Dispatchers.Main) { KeepSync(context, scope, notes, remote, { now }, { waits.send(it); ticks.receive() }) }
    try {
        notes.ui.first { it.ready }; keep.ui.first { it.ready }
        onMain { keep.connect("fixture@example.com", "fixture-cookie", true) }
        awaitKeep { keep.ui.value.catalogLoaded && !keep.ui.value.busy }
        check(KeepVault(context).load().token == "fixture-master")
        onMain { keep.connect("fixture@example.com", "oauth2_cookie-in-wrong-field", false) }
        check(keep.ui.value.error?.contains("Sign-in cookie") == true)
        check(KeepVault(context).load().token == "fixture-master")
        check(!File(root, "google-keep.enc").readBytes().toString(Charsets.ISO_8859_1).contains("fixture-cookie"))
        onMain { keep.setSelected(TEXT_ID, true); keep.setSelected(LIST_ID, true) }
        awaitKeep { keep.ui.value.links.size == 2 && !keep.ui.value.busy && keep.ui.value.selection.isEmpty() }
        val textLink = keep.ui.value.links.first { it.remoteId == TEXT_ID }
        val listLink = keep.ui.value.links.first { it.remoteId == LIST_ID }
        val count = notes.ui.value.notes.size
        onMain { keep.setSelected(TEXT_ID, false) }
        awaitKeep { keep.ui.value.links.size == 1 && !keep.ui.value.busy }
        onMain { notes.edit(textLink.localId) { it.copy(title = "Local title") } }
        remote.documents[TEXT_ID] = remote.documents.getValue(TEXT_ID).copy(body = "Keep body edit")
        onMain { keep.setSelected(TEXT_ID, true) }
        awaitKeep { keep.ui.value.links.size == 2 && !keep.ui.value.busy }
        check(notes.ui.value.notes.size == count)
        check(notes.ui.value.notes.first { it.id == textLink.localId }.title == "Local title")
        check(notes.ui.value.notes.first { it.id == textLink.localId }.body == "Keep body edit")
        onMain { notes.item(listLink.localId, SECTION_ID) { it.copy(sectionColor = 0xFF91DBAD, colorBelow = true) }; notes.open(listLink.localId) }

        onMain { keep.setForeground(true) }
        check(withTimeout(5000) { waits.receive() } == 30_000L)
        idle(keep)
        val before = remote.batchCalls
        onMain { notes.item(listLink.localId, MILK_ID) { it.copy(checked = true) } }
        remote.documents[LIST_ID] = remote.documents.getValue(LIST_ID).let { it.copy(items = it.items!! + KeepItem(PEAS_ID, "Peas", false)) }
        delay(1700)
        check(remote.batchCalls == before) { "Editing triggered an extra fast sync" }
        now += 30_000
        ticks.send(Unit)
        check(withTimeout(5000) { waits.receive() } == 30_000L)
        awaitKeep { remote.batchCalls > before && !keep.ui.value.busy }
        check(notes.ui.value.editor == listLink.localId)
        val list = notes.ui.value.openNote!!
        check(list.items.any { it.id == PEAS_ID && it.text == "Peas" })
        check(list.items.first { it.id == MILK_ID }.checked)
        check(list.items.first().sectionColor == 0xFF91DBAD && list.items.first().colorBelow)
        onMain { keep.setForeground(false) }

        remote.entered = CompletableDeferred(); remote.release = CompletableDeferred()
        val concurrentId = "1a202000105.5555555555555555"
        remote.documents[LIST_ID] = remote.documents.getValue(LIST_ID).let { it.copy(items = it.items!! + KeepItem(concurrentId, "Added from Keep during edit", false)) }
        onMain { notes.edit(listLink.localId) { it.copy(items = it.items + CheckItem(id = "new-local", text = "Eggs")) }; keep.sync() }
        withTimeout(5000) { remote.entered!!.await() }
        val planned = KeepVault(context).load().links.first { it.remoteId == LIST_ID }.itemIds.getValue("new-local")
        check(planned.matches(Regex("[0-9a-f]{10,16}\\.[0-9a-f]{16}")))
        onMain { notes.item(listLink.localId, "new-local") { it.copy(text = "Two eggs", checked = true) } }
        remote.release!!.complete(Unit)
        idle(keep)
        check(notes.ui.value.openNote!!.items.any { it.id == "new-local" && it.text == "Two eggs" })
        check(notes.ui.value.openNote!!.items.any { it.id == concurrentId && it.text == "Added from Keep during edit" })
        remote.entered = null; remote.release = null
        onMain { keep.sync() }; idle(keep)
        check(remote.documents.getValue(LIST_ID).items!!.count { it.id == planned } == 1)
        check(remote.documents.getValue(LIST_ID).items!!.first { it.id == planned }.text == "Two eggs")

        val catalogCalls = remote.catalogCalls
        onMain { keep.ensureCatalogFresh() }; idle(keep)
        check(remote.catalogCalls == catalogCalls + 1) // Clock advanced by one interval.
        onMain { keep.ensureCatalogFresh(); keep.ensureCatalogFresh() }; idle(keep)
        check(remote.catalogCalls == catalogCalls + 1)
        now += 30_001
        onMain { keep.ensureCatalogFresh() }; idle(keep)
        check(remote.catalogCalls == catalogCalls + 2)

        remote.limited = true
        onMain { keep.sync() }; idle(keep)
        check(keep.ui.value.retryAt == now + 60_000)
        val limitedCalls = remote.batchCalls
        onMain { keep.sync(); keep.ensureCatalogFresh(true) }; idle(keep)
        check(remote.batchCalls == limitedCalls)
        remote.limited = false; now += 60_001
        onMain { keep.sync() }; idle(keep)
        check(keep.ui.value.retryAt == 0L)

        onMain { notes.createText("Exported text", "Local export") }
        val exportId = notes.ui.value.editor!!
        remote.failAfterUploadOnce = true
        onMain { keep.exportNote(exportId) }; idle(keep)
        val pending = keep.ui.value.links.first { it.localId == exportId }
        check(pending.pendingCreate && remote.documents.containsKey(pending.remoteId))
        now += 60_001
        onMain { keep.sync() }; idle(keep)
        check(!keep.ui.value.links.first { it.localId == exportId }.pendingCreate)
        check(remote.documents.keys.count { it == pending.remoteId } == 1)

        val restored = withContext(Dispatchers.Main) { KeepSync(context, scope, notes, remote, { now }) }
        restored.ui.first { it.ready }
        check(restored.ui.value.links.size == 3 && restored.ui.value.tokenSaved)
        check(KeepVault(context).load().links.first { it.remoteId == LIST_ID }.itemIds["new-local"] == planned)
        onMain { restored.setSelected(LIST_ID, false) }; idle(restored)
        check(notes.ui.value.notes.any { it.id == listLink.localId })
        check(restored.ui.value.links.size == 2)

        // An interrupted/failed selection remains saved and resumes without another local copy.
        remote.limited = true
        onMain { restored.setSelected(LIST_ID, true) }
        awaitKeep { !restored.ui.value.busy && restored.ui.value.pending.isEmpty() }
        check(context.getSharedPreferences("keep-selection-intents", 0).getBoolean(LIST_ID, false))
        val reloaded = withContext(Dispatchers.Main) { KeepSync(context, scope, notes, remote, { now }) }
        reloaded.ui.first { it.ready }
        awaitKeep { !reloaded.ui.value.busy && reloaded.ui.value.pending.isEmpty() }
        check(reloaded.ui.value.selection[LIST_ID] == true)
        remote.limited = false; now += 60_001
        val oldCount = notes.ui.value.notes.size
        onMain { reloaded.sync() }
        awaitKeep { reloaded.ui.value.links.size == 3 && reloaded.ui.value.selection.isEmpty() && !reloaded.ui.value.busy }
        check(notes.ui.value.notes.size == oldCount)
        keep = reloaded
    } finally { onMain { keep.setForeground(false); notes.close(); scope.cancel() }; root.deleteRecursively() }
    sendStatus(1, Bundle().apply { putString("stream", "\nPASS: multi-entry manager, cadence, merges, stable IDs, stale search, cooldown, export retry and persistence\n") })
    if (checkUi) keepManagerUiChecks(isolated, real)
}

internal fun Instrumentation.keepManagerUiChecks(context: Context, real: Context) = runBlocking {
    withContext(Dispatchers.IO) { if (!Python.isStarted()) Python.start(AndroidPlatform(real.applicationContext)) }
    val models = androidx.lifecycle.ViewModelStore()
    val app = object : android.app.Application() { init { attachBaseContext(context) } }
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    val remote = KeepFixture()
    lateinit var vm: ChatViewModel
    lateinit var keep: KeepSync
    onMain { vm = ChatViewModel(app); models.put("keep-manager", vm); keep = KeepSync(context, scope, vm.notes, remote) }
    vm.notes.ui.first { it.ready }; keep.ui.first { it.ready }
    val activity = startActivitySync(Intent(targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
    fun find(node: AccessibilityNodeInfo, match: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (match(node)) return node
        for (i in 0 until node.childCount) node.getChild(i)?.let { find(it, match)?.let { result -> return result } }
        return null
    }
    suspend fun label(text: String, field: Boolean = false): AccessibilityNodeInfo = try { withTimeout(8000) {
        while (true) {
            if (android.os.Build.VERSION.SDK_INT >= 33) uiAutomation.clearCache()
            uiAutomation.rootInActiveWindow?.let { root -> find(root) {
                (it.text?.toString() == text || it.contentDescription?.toString() == text) &&
                    (!field || generateSequence(it) { parent -> parent.parent }.any { parent -> parent.isEditable })
            } }?.let { return@withTimeout it }
            delay(80)
        }
        @Suppress("UNREACHABLE_CODE") error("Missing $text")
    } } catch (e: TimeoutCancellationException) { throw IllegalStateException("Missing Keep UI label: $text", e) }
    suspend fun tap(text: String) {
        val b = Rect().also(label(text)::getBoundsInScreen); val now = android.os.SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) MotionEvent.obtain(now, now + action * 50L, action, b.exactCenterX(), b.exactCenterY(), 0).also { sendPointerSync(it); it.recycle() }
        delay(180)
    }
    suspend fun type(text: String, value: String) {
        var node = label(text, true)
        while (!node.isEditable) node = node.parent ?: error("No field")
        check(node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
        }))
        delay(150)
    }
    suspend fun render(scale: Float) {
        onMain { activity.setContent { SirKnoteTheme {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale)) { Workspace(vm, 0, keep) }
        } } }
        waitForIdleSync(); delay(400)
    }
    suspend fun capture(name: String) {
        delay(300) // Let state collection/layout draw; busy icons keep animating, so do not wait for idle.
        val output = File(real.getExternalFilesDir(null), "keep-manager-checks").apply { mkdirs() }
        uiAutomation.takeScreenshot()?.let { bitmap -> File(output, "$name.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) } }
    }
    suspend fun pull(dp: Float) {
        waitForIdleSync(); delay(100)
        val metrics = real.resources.displayMetrics
        val x = metrics.widthPixels * .75f
        val y = metrics.heightPixels * .30f
        val end = minOf(y + dp * metrics.density, metrics.heightPixels * .88f)
        val down = android.os.SystemClock.uptimeMillis()
        fun pointer(action: Int, y: Float) {
            MotionEvent.obtain(down, android.os.SystemClock.uptimeMillis(), action, x, y, 0).also { sendPointerSync(it); it.recycle() }
        }
        pointer(MotionEvent.ACTION_DOWN, y)
        repeat(20) { index -> delay(18); pointer(MotionEvent.ACTION_MOVE, y + (end - y) * (index + 1) / 20) }
        pointer(MotionEvent.ACTION_UP, end)
        delay(250)
    }
    fun back() { sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK) }
    suspend fun hideKeyboard() {
        delay(350)
        var ime = 0
        onMain { ime = activity.window.decorView.rootWindowInsets?.getInsets(android.view.WindowInsets.Type.ime())?.bottom ?: 0 }
        if (ime > 0) { back(); delay(350) }
    }
    suspend fun checkUndo(keyboard: Boolean, name: String) {
        label("Save and return to notes")
        waitForIdleSync(); delay(200)
        val undo = Rect().also(label("Undo")::getBoundsInScreen)
        val metrics = real.resources.displayMetrics
        var ime = 0
        onMain { ime = activity.window.decorView.rootWindowInsets?.getInsets(android.view.WindowInsets.Type.ime())?.bottom ?: 0 }
        capture(name)
        check(!keyboard || ime > 0) { "Keyboard did not open" }
        // Undo can sit beside Redo in the same trailing group.
        check(undo.centerX() > metrics.widthPixels * .65f && undo.right <= metrics.widthPixels) { "Undo is not in the trailing action group: $undo" }
        check(undo.bottom <= metrics.heightPixels - ime && undo.bottom > metrics.heightPixels - ime - 130 * metrics.density) {
            "Undo is not at the visible bottom: $undo, ime=$ime"
        }
    }
    try {
        onMain { vm.showTab(WorkspaceTab.NOTES); vm.notes.leave() }
        render(1f)
        tap("Settings"); tap("Google Keep")
        label("Google email"); type("Google email", "fixture@example.com"); type("oauth_token cookie", "fixture-cookie")
        tap("Connect")
        awaitKeep { keep.ui.value.catalogLoaded && !keep.ui.value.busy }
        fun bounds(node: AccessibilityNodeInfo) = Rect().also(node::getBoundsInScreen)
        val noteBounds = bounds(label("Keep fixture note"))
        val listBounds = bounds(label("Shopping with sections"))
        check(noteBounds.left < listBounds.left && kotlin.math.abs(noteBounds.top - listBounds.top) < 12) { "Keep entries must use the notes overview's two columns" }
        tap("Keep fixture note"); tap("Shopping with sections")
        awaitKeep { keep.ui.value.links.size == 2 && keep.ui.value.selection.isEmpty() }
        label("Keep credentials"); capture("manager-normal")
        val root = uiAutomation.rootInActiveWindow!!
        for (unwanted in listOf("Open note", "Sync now", "Auto sync", "Unlink note", "Google email"))
            check(find(root) { it.text?.toString() == unwanted } == null) { "Unexpected manager control: $unwanted" }
        // Deselect/reselect without duplicating the imported local entry.
        val count = vm.notes.ui.value.notes.size
        tap("Keep fixture note"); awaitKeep { keep.ui.value.links.size == 1 }
        check(bounds(label("Keep fixture note")).left == noteBounds.left) { "Toggling sync moved the entry" }
        tap("Keep fixture note"); awaitKeep { keep.ui.value.links.size == 2 && !keep.ui.value.busy }
        check(vm.notes.ui.value.notes.size == count)
        type("Search Keep", "Shopping"); label("Shopping with sections"); capture("manager-search")
        type("Shopping", "no matching fixture"); label("No matching notes or lists")
        type("no matching fixture", "")
        tap("Close Google Keep"); label("Google Keep"); back()
        label("Linked to Google Keep"); capture("overview-sync-icons")
        val initialCalls = remote.batchCalls
        pull(60f); check(remote.batchCalls == initialCalls) { "A short pull triggered sync" }
        remote.entered = CompletableDeferred(); remote.release = CompletableDeferred()
        pull(230f)
        awaitKeep { remote.batchCalls == initialCalls + 1 }
        awaitKeep { keep.ui.value.entryActivity.values.count { it.phase == KeepPhase.SYNCING } == 2 }
        label("Linked to Google Keep"); capture("overview-pull-sync")
        onMain { remote.release!!.complete(Unit) }
        idle(keep)
        check(keep.ui.value.entryActivity.values.count { it.phase == KeepPhase.SUCCESS } == 2)
        if (android.os.Build.VERSION.SDK_INT >= 33) uiAutomation.clearCache()
        check(find(uiAutomation.rootInActiveWindow!!) { it.text?.toString() == "Keep synced" } == null)
        capture("overview-sync-success")
        remote.entered = null; remote.release = null
        check(remote.batchCalls == initialCalls + 1) { "One gesture synced more than once" }
        val textLocal = keep.ui.value.links.first { it.remoteId == TEXT_ID }.localId
        val listLocal = keep.ui.value.links.first { it.remoteId == LIST_ID }.localId
        onMain { remote.entryFailure = TEXT_ID; keep.sync() }
        idle(keep)
        check(keep.ui.value.entryActivity[textLocal]?.phase == KeepPhase.FAILED)
        check(keep.ui.value.entryActivity[listLocal]?.phase == KeepPhase.SUCCESS) { "One entry's failure colored a different note" }
        capture("overview-mixed-sync-results")
        onMain { remote.entryFailure = null; keep.sync() }; idle(keep)
        tap("Keep fixture note")
        onMain { remote.forcedConflict = TEXT_ID; keep.sync() }; idle(keep)
        tap("Linked to Google Keep"); capture("conflict-navigation"); label("Conflicting edits"); capture("direct-conflict-repair")
        onMain { remote.forcedConflict = null }
        tap("Use app version"); idle(keep); tap("Close Google Keep")
        check(keep.ui.value.entryActivity[textLocal]?.phase == KeepPhase.SUCCESS)
        tap("Save and return to notes")
        tap("Shopping with sections")
        checkUndo(false, "list-floating-undo")
        remote.documents[LIST_ID] = remote.documents.getValue(LIST_ID).let {
            it.copy(items = listOf(KeepItem("uncategorized", "Eggs", false)) + it.items!!)
        }
        val listCalls = remote.batchCalls
        pull(230f); awaitKeep { remote.batchCalls == listCalls + 1 && !keep.ui.value.busy }
        check(vm.notes.ui.value.openNote!!.items.first().text == "Eggs")
        tap("Add checklist item"); delay(500)
        checkUndo(true, "list-floating-undo-keyboard")
        tap("Undo"); hideKeyboard()
        render(1.3f)
        onMain { vm.notesActivity.value = NotesActivity("No change", noteId = vm.notes.ui.value.editor) }
        label("No change"); capture("list-no-change-large")
        checkUndo(false, "list-floating-undo-large")
        delay(5200)
        if (android.os.Build.VERSION.SDK_INT >= 33) uiAutomation.clearCache()
        check(find(uiAutomation.rootInActiveWindow!!) { it.text?.toString() == "No change" } == null)
        tap("Save and return to notes"); tap("Keep fixture note")
        waitForIdleSync(); delay(150)
        if (android.os.Build.VERSION.SDK_INT >= 33) uiAutomation.clearCache()
        check(find(uiAutomation.rootInActiveWindow!!) { it.text?.toString() == "No change" } == null) {
            "An expired message reappeared after navigation"
        }
        val noteCalls = remote.batchCalls
        pull(230f); awaitKeep { remote.batchCalls == noteCalls + 1 && !keep.ui.value.busy }
        tap("Original text"); delay(500)
        checkUndo(true, "note-floating-undo-keyboard-large")
        hideKeyboard()
        onMain { remote.invalidToken = true }
        pull(230f); awaitKeep { keep.ui.value.needsReconnect && !keep.ui.value.busy }
        label("Linked to Google Keep"); capture("note-invalid-token-large")
        val failedLocal = vm.notes.ui.value.editor!!
        check(keep.ui.value.entryActivity[failedLocal]?.phase == KeepPhase.FAILED)
        delay(5200)
        check(keep.ui.value.entryActivity[failedLocal]?.phase == KeepPhase.FAILED)
        tap("Linked to Google Keep"); label("Google email"); tap("Close Google Keep")
        check(keep.ui.value.activity?.message == "Invalid Keep token")
        onMain { remote.invalidToken = false; keep.connect("fixture@example.com", "fixture-master") }
        idle(keep)
        tap("Save and return to notes")
        render(1f)
        tap("Shopping with sections"); tap("Note options"); label("Google Keep")
        sendKeySync(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_BACK))
        sendKeySync(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_BACK))
        onMain { vm.notes.createText("Local note to export", "Export through menu") }
        label("Export through menu"); tap("Note options"); tap("Sync to Google Keep")
        awaitKeep { keep.ui.value.links.size == 3 && !keep.ui.value.busy }
        label("Export through menu"); capture("export-selected")
        tap("Close Google Keep")
        onMain { vm.notes.leave() }
        render(1.5f)
        tap("Settings"); tap("Google Keep")
        label("Keep credentials"); capture("manager-large")
        tap("Keep credentials"); label("Google email")
        tap("Close credentials"); label("Keep credentials")
        capture("manager-compact-credentials")
        // Exercise a larger mixed catalog, wrapping titles, body search and scrolling.
        onMain {
            repeat(18) { index ->
                remote.documents["packing-$index"] = if (index % 2 == 0)
                    KeepContent("Packing ${index.toString().padStart(2, '0')} for a long weekend away with friends", "Passport, tickets and a spare charger")
                else KeepContent("Packing ${index.toString().padStart(2, '0')}", "", listOf(KeepItem("packing-row-$index", "Spare charger", false)))
            }
            keep.ensureCatalogFresh(true)
        }
        awaitKeep { keep.ui.value.choices.size >= 21 && !keep.ui.value.busy }
        type("Search Keep", "Packing")
        label("Packing 00 for a long weekend away with friends")
        capture("manager-catalog-large")
        repeat(5) {
            if (android.os.Build.VERSION.SDK_INT >= 33) uiAutomation.clearCache()
            val scroll = find(uiAutomation.rootInActiveWindow!!) { node -> node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD } }
            scroll?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
            delay(200)
        }
        label("Packing 17"); capture("manager-catalog-scrolled")
        tap("Close Google Keep"); label("Google Keep"); back()
        onMain { vm.showTab(WorkspaceTab.PLAYGROUND) }
        render(1f)
        check(find(uiAutomation.rootInActiveWindow!!) { it.text?.toString() == "Google Keep" } == null)
    } catch (e: Throwable) { capture("failure"); throw e }
    finally { onMain { activity.finish(); models.clear(); scope.cancel() } }
}
