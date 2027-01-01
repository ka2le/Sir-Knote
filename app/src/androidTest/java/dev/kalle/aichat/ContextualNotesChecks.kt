package dev.kalle.aichat

import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import java.io.File
import java.io.FileInputStream

/** Isolated controller and rendered workflow checks: no model, account or real notebook. */
internal fun Instrumentation.contextualNotesChecks(context: Context, large: Boolean) = runBlocking {
    suspend fun main(block: () -> Unit) = withContext(Dispatchers.Main) { block() }
    val a = Note(checklist = false, title = "Design thoughts", body = "A useful idea", tags = setOf("Work", "Idea"))
    val b = Note(checklist = true, title = "Weekend list", tags = setOf("Food"), items = listOf(CheckItem(text = "Bread")))
    val rows = (0..3).flatMap { section -> listOf(CheckItem(text = when (section) { 0 -> ""; 1, 2 -> "Supplies"; else -> "Area $section" }, section = true)) +
        (1..15).map { CheckItem(text = "Task $section.$it") } }
    val long = Note(checklist = true, title = "Workshop inventory", items = rows)
    val timestamp = Note(checklist = true, title = "Field diary", listKind = TimestampedList.KIND,
        items = listOf(TimestampedList.edit(CheckItem(text = "Evening walk"), "2026-03-04 12:37")))
    NoteStore(context).use { it.write(listOf(a, b, long, timestamp).map { NoteChange(it.id, it) }, emptyList()) }
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    val engine = Inference(context)
    val controller = withContext(Dispatchers.Main) { NotesController(context, scope, engine) }
    controller.ui.first { it.ready }
    fun note(id: String) = controller.ui.value.notes.first { it.id == id }
    val output = File(targetContext.getExternalFilesDir(null), "contextual-${if (large) "large" else "normal"}").apply { mkdirs() }
    var stage = "controller contracts"
    val textScale = mutableStateOf(if (large) 1.3f else 1f)
    val activity = startActivitySync(Intent(targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
    fun nodes(): List<AccessibilityNodeInfo> {
        uiAutomation.clearCache()
        val result = mutableListOf<AccessibilityNodeInfo>()
        fun walk(node: AccessibilityNodeInfo) { result += node; repeat(node.childCount) { node.getChild(it)?.let(::walk) } }
        uiAutomation.rootInActiveWindow?.let(::walk)
        return result
    }
    suspend fun node(predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo = withTimeout(7000) {
        var found: AccessibilityNodeInfo? = null
        while (found == null) { found = nodes().firstOrNull(predicate); if (found == null) delay(100) }
        found
    }
    suspend fun label(text: String) = node { it.text?.toString() == text || it.contentDescription?.toString() == text }
    fun described(root: AccessibilityNodeInfo, name: String): Boolean = root.contentDescription?.toString() == name ||
        (0 until root.childCount).any { root.getChild(it)?.let { child -> described(child, name) } == true }
    suspend fun field(name: String) = node { it.isEditable && described(it, name) }
    suspend fun tapNode(field: AccessibilityNodeInfo) {
        val r = Rect().also(field::getBoundsInScreen)
        File(output, "actions.txt").appendText("$stage: tap text=${field.text} description=${field.contentDescription} bounds=$r\n")
        val t = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) MotionEvent.obtain(t, SystemClock.uptimeMillis(), action,
            r.exactCenterX(), r.exactCenterY(), 0).also { sendPointerSync(it); it.recycle() }
        delay(300)
    }
    suspend fun tap(text: String) = tapNode(label(text))
    suspend fun focusDate() {
        // The description node has the field's layout bounds; its editable ancestor has expanded text semantics bounds.
        tapNode(label("Date"))
    }
    suspend fun setText(field: AccessibilityNodeInfo, text: String) {
        check(field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }))
        delay(250)
    }
    fun capture(name: String) {
        waitForIdleSync()
        uiAutomation.executeShellCommand("screencap -p").use { p -> FileInputStream(p.fileDescriptor).use { input ->
            File(output, "$name.png").outputStream().use { input.copyTo(it) } } }
    }
    try {
        val loose = withContext(Dispatchers.Main) { controller.addLooseTag("Workshop", 0xFFECAA7E)!! }
        val looseId = controller.ui.value.catalog.first { it.name == loose }.id
        val workId = controller.ui.value.catalog.first { it.name == "Work" }.id
        main { controller.create(false, setOf(workId, looseId, "not-a-tag")) }
        val draft = controller.ui.value.editor!!
        check(note(draft).tags == setOf("Work", loose))
        main { controller.leave() }; check(controller.ui.value.notes.none { it.id == draft })
        main { controller.create(true, setOf(workId, looseId)); controller.edit(controller.ui.value.editor!!) { it.copy(title = "Created in context") } }
        val created = controller.ui.value.editor!!
        main {
            val tag = controller.ui.value.catalog.first { it.id == looseId }
            controller.updateTag(tag.copy(name = "Workshop ideas")); controller.leave()
        }
        check(note(created).tags == setOf("Work", "Workshop ideas"))
        main { controller.create(false) }; check(controller.ui.value.openNote!!.tags.isEmpty()); main { controller.leave() }
        main { controller.tagSelected(setOf(a.id, b.id), looseId, true) }
        check(note(a.id).tags == a.tags + "Workshop ideas" && note(b.id).tags == b.tags + "Workshop ideas")
        // Simulate content arriving after tagging; Undo must touch only this membership.
        main { controller.metadata(b.id) { it.copy(title = "Updated elsewhere", tags = it.tags + "App") } }
        main { controller.undo() }; main { controller.undo() } // undo metadata, then tag transaction
        check(note(a.id).tags == a.tags && note(b.id).tags == b.tags)
        main { controller.redo() }; check("Workshop ideas" in note(a.id).tags)
        main { controller.tagSelected(setOf(a.id, b.id), workId, false) }
        check(note(a.id).tags == setOf("Idea", "Workshop ideas") && note(b.id).tags == setOf("Food", "Workshop ideas"))
        main { controller.undo() }; check("Work" in note(a.id).tags && "Work" !in note(b.id).tags)
        val books = BooksRepository.get(context)
        val linked = withContext(Dispatchers.IO) { books.connect(newId(), listOf(BooksWire.Row("fixture-book", "A book", false)))!! }
        withTimeout(7000) { controller.ui.first { it.notes.any { n -> n.id == linked.id } } }
        main { controller.tagSelected(setOf(a.id, linked.id), looseId, true) }
        withContext(Dispatchers.IO) { books.apply(newId(), linked.rows(), listOf(BooksWire.Row("fixture-book", "A book, revised elsewhere", false))) }
        withTimeout(7000) { controller.ui.first { it.notes.any { n -> n.id == linked.id && n.items.single().text.endsWith("elsewhere") } } }
        check(controller.ui.value.undo?.tagId == looseId)
        main { controller.undo() }
        check(note(linked.id).items.single().text.endsWith("elsewhere") && "Workshop ideas" !in note(linked.id).tags)
        check("Books" in note(linked.id).tags)
        main { controller.dismissUndo() }
        main { activity.setContent { SirKnoteTheme {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, textScale.value)) {
                NotesScreen(controller, false, {}, null, {}, {}, { _, _ -> null }, {})
            }
        } } }
        stage = "tile selection and batch tagging"
        tap("Notes options"); tap("Select notes"); tap("Design thoughts"); tap("Weekend list")
        label("2 selected"); capture("selected-tiles")
        main { textScale.value = if (large) 1f else 1.3f }; delay(400)
        label("2 selected"); capture("selected-text-transition")
        main { textScale.value = if (large) 1.3f else 1f }; delay(300)
        tap("Tags"); setText(field("Find tag"), "App")
        tap("Add"); check("App" in note(a.id).tags && "App" in note(b.id).tags)
        label("2 selected"); tap("Undo · Add tag App · 2 notes"); check("App" !in note(a.id).tags && "App" !in note(b.id).tags)
        stage = "selection scope after search changes"
        tap("Weekend list")
        setText(field("Search"), "Weekend")
        label("0 selected"); label("Selection updated for the changed view"); capture("changed-view")
        tap("Weekend list")
        setText(field("Search"), "Week")
        label("1 selected")
        check(nodes().none { it.text?.toString() == "Selection updated for the changed view" })
        setText(field("Search"), "Weekend")
        label("1 selected")
        tap("Clear"); label("0 selected"); tap("Done")
        stage = "creation from actual AND filters"
        tap("Filter")
        for (tag in listOf("Work", "Idea")) {
            // The configured tags can be below the list types on a phone.
            setText(field("Find tag"), tag.take(3))
            tap(tag)
        }
        sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        label("Filter · 2")
        tap("New note")
        setText(field("Title"), "UI context note")
        check(controller.ui.value.openNote!!.tags == setOf("Work", "Idea"))
        tap("Save and return to notes"); label("UI context note"); capture("inherited-tags")
        tap("Filter · 2"); tap("Clear filters"); sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        stage = "long list section reveal"
        main { controller.open(long.id) }; delay(400)
        tap("Note options"); tap("Sections"); label("Supplies · 2"); label("Untitled section · 1"); capture("sections")
        tap("Area 3"); label("Task 3.1"); capture("revealed-section")
        check(note(long.id).items == rows)
        stage = "stable checklist actions and conversion warning"
        fun centerY(node: AccessibilityNodeInfo) = Rect().also(node::getBoundsInScreen).centerY()
        tap("Note options")
        val floatingY = centerY(label("Floating checklist"))
        check(nodes().none { it.contentDescription?.contains("Clears checkmarks") == true })
        tap("Check all")
        tap("Note options")
        val resetY = centerY(label("Uncheck all"))
        check(centerY(label("Floating checklist")) == floatingY)
        label("Convert to note. Clears checkmarks")
        sendKeyDownUpSync(KeyEvent.KEYCODE_BACK); delay(300)
        main { controller.item(long.id, rows[1].id) { it.copy(checked = false) } }
        tap("Note options")
        check(centerY(label("Uncheck all")) == resetY)
        check(centerY(label("Floating checklist")) == floatingY)
        tap("Uncheck all")
        check(note(long.id).items == rows)
        stage = "short list has no index"
        main { controller.open(b.id) }; delay(300); tap("Note options")
        check(nodes().none { it.text?.toString() == "Sections" }); sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        stage = "optional pickers preserve drafts and cancel"
        main { controller.open(timestamp.id) }; delay(350)
        stage = "date-time-item Enter and Tab sequence"
        focusDate()
        stage = "date focus before Enter"
        node { it.isEditable && it.isFocused && it.text?.toString() == "2026-03-04" }
        stage = "date Enter to time"
        sendKeyDownUpSync(KeyEvent.KEYCODE_ENTER)
        node { it.isEditable && it.isFocused && it.text?.toString() == "12:37" }
        stage = "time Enter to item"
        sendKeyDownUpSync(KeyEvent.KEYCODE_ENTER)
        node { it.isEditable && it.isFocused && it.text?.toString() == "Evening walk" }
        focusDate()
        stage = "date focus before Tab"
        node { it.isEditable && it.isFocused && it.text?.toString() == "2026-03-04" }
        stage = "date Tab to time"
        sendKeyDownUpSync(KeyEvent.KEYCODE_TAB)
        node { it.isEditable && it.isFocused && it.text?.toString() == "12:37" }
        stage = "time Tab to item"
        sendKeyDownUpSync(KeyEvent.KEYCODE_TAB)
        node { it.isEditable && it.isFocused && it.text?.toString() == "Evening walk" }
        stage = "optional pickers preserve drafts and cancel"
        focusDate()
        tap("Pick…"); tap("Pick date"); capture("date-picker"); tap("Cancel")
        check(note(timestamp.id).items.single() == timestamp.items.single())
        setText(node { it.isEditable && it.text?.toString() == "2026-03-04" }, "2026-")
        tap("Pick…"); tap("Pick time"); capture("time-picker"); tap("Use time")
        check(note(timestamp.id).items.single().timestampDraft == "2026- 12:37")
        tap("Pick…"); tap("Pick date"); tap("Use date")
        check(TimestampedList.display(note(timestamp.id).items.single()).endsWith("12:37"))
        check(note(timestamp.id).items.single().timestampDraft == null)
        capture("timestamp-repaired")
        stage = "persistence"
        withTimeout(7000) { while (NoteStore(context).use { it.load().first.firstOrNull { it.id == created }?.tags } != setOf("Work", "Workshop ideas")) delay(100) }
    } catch (e: Throwable) {
        runCatching { capture("failure") }
        File(output, "failure.txt").writeText("Stage: $stage\n" + nodes().joinToString("\n") { "text=${it.text} description=${it.contentDescription} editable=${it.isEditable} focused=${it.isFocused}" })
        throw AssertionError("Contextual checks failed: $stage", e)
    } finally { main { controller.close(); activity.finish() }; scope.cancel(); engine.release() }
}
