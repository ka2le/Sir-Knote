package dev.kalle.aichat

import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import java.io.File
import java.io.FileInputStream

internal fun Instrumentation.noteVersionChecks(context: Context, large: Boolean) = runBlocking {
    // Exercise a real v4 database upgrade and preserve the original note as the baseline.
    val original = Note(id = "history-note", checklist = false, title = "Weekend plans",
        body = "Walk by the river\nBring coffee\nMeet at ten", summary = "Weekend · Walk and coffee", updated = 1_700_000_000_000)
    context.getDatabasePath("notes.db").parentFile!!.mkdirs()
    SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath("notes.db"), null).use { db ->
        db.execSQL("CREATE TABLE note(id TEXT PRIMARY KEY,data TEXT NOT NULL)")
        db.execSQL("CREATE TABLE tag(id TEXT PRIMARY KEY,name TEXT NOT NULL UNIQUE COLLATE NOCASE,color INTEGER NOT NULL,description TEXT NOT NULL DEFAULT '',shorthand TEXT NOT NULL,title_draft TEXT,loose INTEGER NOT NULL DEFAULT 0)")
        db.execSQL("INSERT INTO note(id,data) VALUES(?,?)", arrayOf(original.id, original.encode()))
        db.version = 4
    }
    NoteStore(context).use { store ->
        check(store.load().first.single() == original)
        check(store.versions(original.id).isEmpty())
        val first = original.copy(body = "Walk by the lake\nBring coffee\nMeet at ten")
        val second = first.copy(body = "Walk by the lake\nBring tea\nMeet at ten")
        store.write(listOf(NoteChange(original.id, first, session = "session-one"),
            NoteChange(original.id, second, session = "session-one")), emptyList())
        check(store.versions(original.id).map { it.note.body } == listOf(second.body, original.body))
        // A no-op save has no version; returning to the session baseline removes its entry.
        store.write(listOf(NoteChange(original.id, second.copy(revision = 99), session = "session-two")), emptyList())
        check(store.versions(original.id).size == 2)
        store.write(listOf(NoteChange(original.id, second.copy(title = "Changed"), session = "session-two"),
            NoteChange(original.id, second, session = "session-two")), emptyList())
        check(store.versions(original.id).size == 2)
        // Separate sessions in one drained writer batch must not collapse.
        store.write(listOf(NoteChange(original.id, second.copy(title = "Saturday plans"), session = "session-three"),
            NoteChange(original.id, second.copy(title = "Weekend plans", body = "Walk by the lake\nBring tea\nMeet at eleven"), session = "session-four")), emptyList())
        check(store.versions(original.id).size == 4)
        val checklist = Note(id = "version-list", checklist = true, items = listOf(CheckItem(id = "one", text = "Milk")))
        store.write(listOf(NoteChange(checklist.id, checklist)), emptyList())
        store.write(listOf(NoteChange(checklist.id, checklist.copy(items = checklist.items.map { it.copy(checked = true) }))), emptyList())
        check(store.versions(checklist.id).size == 2)
        val interleaved = Note(id = "interleaved", checklist = false, body = "Original")
        store.write(listOf(NoteChange(interleaved.id, interleaved),
            NoteChange(interleaved.id, interleaved.copy(body = "Local"), session = "local"),
            NoteChange(interleaved.id, interleaved.copy(body = "Remote"), session = "remote"),
            NoteChange(interleaved.id, interleaved.copy(body = "Continued"), session = "local"),
            NoteChange(interleaved.id, interleaved.copy(body = "Continued editing"), session = "local")), emptyList())
        check(store.versions(interleaved.id).map { it.note.body } == listOf("Continued editing", "Remote", "Local", "Original"))
        val photo = Photo("historic-photo", "A saved attachment")
        val illustrated = Note(id = "illustrated", checklist = false, body = "With image", photos = listOf(photo))
        store.image(photo).parentFile!!.mkdirs(); store.image(photo).writeBytes(byteArrayOf(1, 2, 3))
        store.write(listOf(NoteChange(illustrated.id, illustrated), NoteChange(illustrated.id,
            illustrated.copy(photos = emptyList()), discarded = listOf(photo))), emptyList())
        check(store.image(photo).exists() && store.versions(illustrated.id).last().note.photos == listOf(photo))
    }
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    val engine = Inference(context)
    val controller = withContext(Dispatchers.Main) { NotesController(context, scope, engine) }
    controller.ui.first { it.ready }
    suspend fun main(action: () -> Unit) = withContext(Dispatchers.Main) { action() }
    main { controller.open(original.id) }
    val count = controller.versions(original.id).size
    main {
        controller.edit(original.id, "body") { it.copy(body = it.body + "\nB") }
        controller.edit(original.id, "body") { it.copy(body = it.body + "ring biscuits") }
        controller.edit(original.id, "title") { it.copy(title = "Weekend plans together") }
    }
    check(controller.versions(original.id).size == count + 1)
    main { controller.back(); controller.open(original.id) }
    check(controller.versions(original.id).size == count + 1)
    main { controller.edit(original.id) { it.copy(body = it.body + "\nCheck the weather") } }
    check(controller.versions(original.id).size == count + 2)
    main { controller.checkpointVersions(); controller.editSummary(original.id, "Weekend · Walk, tea and biscuits") }
    val saved = controller.ui.value.openNote!!
    check(saved.summary == "Weekend · Walk, tea and biscuits" && saved.summaryRevision == saved.revision)
    check(controller.versions(original.id).size == count + 3)
    main { controller.editSummary(original.id, ""); controller.editSummary(original.id, saved.summary) }
    check(controller.versions(original.id).size == count + 3)
    NoteStore(context).use { store ->
        check(store.versions(original.id).first().note.summary == saved.summary)
        check(store.load().first.single { it.id == original.id }.summary == saved.summary)
    }
    // Both linked transaction writers use the same session contract.
    val books = Note(id = BooksWire.NOTE_ID, checklist = true, listKind = BooksWire.KIND, title = "Books")
    val reading = Note(id = "version-reading", checklist = true, listKind = BookNotesWire.KIND, title = "Reading")
    NoteStore(context).use { it.write(listOf(NoteChange(books.id, books), NoteChange(reading.id, reading)), emptyList()) }
    val br = BooksRepository.get(context)
    val b1 = br.edit(books, books.copy(title = "Books one"), "books-session")!!
    br.edit(b1, b1.copy(title = "Books two"), "books-session")
    val rr = ReadingNotesRepository.get(context)
    val r1 = rr.edit(reading, reading.copy(title = "Reading one"), "reading-session")!!
    rr.edit(r1, r1.copy(title = "Reading two"), "reading-session")
    NoteStore(context).use { check(it.versions(books.id).size == 2); check(it.versions(reading.id).size == 2) }
    val activity = startActivitySync(Intent(targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
    val output = File(targetContext.cacheDir, "note-history-${if (large) "large" else "normal"}").apply { mkdirs() }
    fun nodes(): List<AccessibilityNodeInfo> {
        val result = mutableListOf<AccessibilityNodeInfo>()
        fun visit(n: AccessibilityNodeInfo) { result += n; for (i in 0 until n.childCount) n.getChild(i)?.let(::visit) }
        uiAutomation.clearCache(); uiAutomation.rootInActiveWindow?.let(::visit)
        return result
    }
    suspend fun label(text: String): AccessibilityNodeInfo = withTimeout(7000) {
        var node: AccessibilityNodeInfo? = null
        while (node == null) { node = nodes().firstOrNull { it.text?.toString() == text || it.contentDescription?.toString() == text }; if (node == null) delay(100) }
        node
    }
    suspend fun tapNode(node: AccessibilityNodeInfo) {
        val rect = Rect().also(node::getBoundsInScreen); val down = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) MotionEvent.obtain(down, down + action * 40L, action,
            rect.exactCenterX(), rect.exactCenterY(), 0).also { sendPointerSync(it); it.recycle() }
        delay(350)
    }
    suspend fun tap(text: String) { tapNode(label(text)) }
    fun capture(name: String) {
        waitForIdleSync()
        uiAutomation.executeShellCommand("screencap -p").use { descriptor ->
            FileInputStream(descriptor.fileDescriptor).use { input -> File(output, "$name.png").outputStream().use { input.copyTo(it) } }
        }
        check(File(output, "$name.png").length() > 0) { "Screenshot capture failed: $name" }
    }
    try {
        main { activity.setContent { SirKnoteTheme {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, if (large) 1.3f else 1f)) {
                NotesScreen(controller, false, {}, null, {}, {}, { _, _ -> null }, {})
            }
        } } }
        tap("Note options"); label("History"); capture("note-menu"); tap("History")
        label("AI summary"); label(saved.summary); label("Return to note"); delay(600); capture("history")
        nodes().first { it.text?.toString()?.startsWith("Compared with ") == true }.let { comparison ->
            tapNode(comparison); label("Choose an earlier version"); capture("comparison-picker")
            tap("Cancel"); check(nodes().none { it.text?.toString() == "Choose an earlier version" })
            tapNode(nodes().first { it.text?.toString()?.startsWith("Compared with ") == true })
            label("Choose an earlier version")
            tap("First saved version")
            delay(400); check(nodes().none { it.text?.toString() == "Choose an earlier version" }); capture("comparison-changed")
        }
        tap("Show full version"); label("Show changes"); label("Check the weather"); capture("full-version")
        tap("Show changes"); label("Show full version")
        repeat(3) {
            if (nodes().none { it.isEditable }) {
                nodes().firstOrNull { it.isScrollable }?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
                delay(350)
            }
        }
        // Edit through the real field and Android's accessibility input connection.
        val field = nodes().first { it.isEditable && it.text?.toString() == saved.summary }
        tapNode(field)
        check(field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "Weekend · Edited in history")
        }))
        withTimeout(5000) { controller.ui.first { it.openNote?.summary == "Weekend · Edited in history" } }
        delay(800); capture("summary-keyboard")
        tap("Undo summary edit")
        withTimeout(5000) { controller.ui.first { it.openNote?.summary == saved.summary } }
        check(controller.ui.value.openNote!!.revision == saved.revision)
        tap("Redo summary edit")
        withTimeout(5000) { controller.ui.first { it.openNote?.summary == "Weekend · Edited in history" } }
        check(controller.ui.value.openNote!!.revision == saved.revision)
        tap("Return to note"); label("Note options")
        tap("Note options"); tap("History"); label("Weekend · Edited in history"); delay(700); capture("summary-persisted")
        tap("Return to note")
        NoteStore(context).use { check(it.load().first.single { it.id == original.id }.summary == "Weekend · Edited in history") }
    } finally { main { controller.close(); activity.finish() }; scope.cancel(); engine.release() }
}
