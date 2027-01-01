package dev.kalle.aichat

import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.view.KeyEvent
import android.os.SystemClock
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import androidx.activity.compose.setContent
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import java.io.File

internal fun Instrumentation.storageBoxChecks(context: Context) = runBlocking {
    val sample = suppliedLists().single { it.listKind == "storage" }
    val first = CheckItem(text = "23 - Skor, Boots")
    val fixture = sample.copy(items = listOf(first) + sample.items)
    val other = Note(checklist = true, title = "Other boxes", listKind = "storage",
        items = listOf(CheckItem(text = "1 - Tape, Glass")))
    NoteStore(context).use { it.write(listOf(fixture, other).map { note -> NoteChange(note.id, note) }, emptyList()) }
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    val engine = Inference(context)
    val controller = withContext(Dispatchers.Main) { NotesController(context, scope, engine) }
    controller.ui.first { it.ready }
    suspend fun main(block: () -> Unit) = withContext(Dispatchers.Main) { block() }
    main { controller.showBoxSections(fixture.id, false); controller.open(fixture.id) }
    val activity = startActivitySync(Intent(targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
    val output = File(targetContext.getExternalFilesDir(null), "storage-checks").apply { mkdirs() }
    var stage = "cards"
    fun capture(name: String) {
        waitForIdleSync()
        val bitmap = requireNotNull(uiAutomation.takeScreenshot())
        try { File(output, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        finally { bitmap.recycle() }
    }
    suspend fun node(matches: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo = withTimeout(18000) {
        fun find(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
            if (matches(node)) return node
            repeat(node.childCount) { node.getChild(it)?.let(::find)?.let { found -> return found } }
            return null
        }
        var result: AccessibilityNodeInfo? = null
        while (result == null) {
            if (android.os.Build.VERSION.SDK_INT >= 33) uiAutomation.clearCache()
            result = uiAutomation.rootInActiveWindow?.let(::find)
            if (result == null) delay(100)
        }
        result
    }
    suspend fun field(text: String) = node { it.isEditable && it.text?.toString() == text }
    suspend fun tap(target: AccessibilityNodeInfo) {
        val bounds = Rect().also(target::getBoundsInScreen)
        val down = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, bounds.exactCenterX(), bounds.exactCenterY(), 0)
                .also { sendPointerSync(it); it.recycle() }
        }
        delay(350)
    }
    suspend fun hideKeyboard() {
        main { activity.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(activity.window.decorView.windowToken, 0) }
        delay(350)
    }
    suspend fun switchView(action: String) {
        hideKeyboard()
        tap(node { it.contentDescription?.toString() == "Note options".ui() })
        tap(node { it.text?.toString() == action.ui() })
    }
    suspend fun ime(action: InputConnection.() -> Unit) = main {
        requireNotNull(activity.currentFocus?.onCreateInputConnection(EditorInfo())).action()
    }
    suspend fun expectBox(text: String) = withTimeout(12000) {
        controller.ui.first { it.openNote?.items?.firstOrNull()?.let { row -> row.id == first.id && row.text == text } == true }
    }
    suspend fun renumber(from: String, to: String) {
        tap(field(from))
        node { it.isEditable && it.isFocused }
        sendKeyDownUpSync(KeyEvent.KEYCODE_MOVE_END)
        waitForIdleSync()
        for (length in from.lastIndex downTo 0) {
            stage = "deleting digit ${length + 1} of $from"
            ime { check(deleteSurroundingText(1, 0)) }
            expectBox("${from.take(length)} - Skor, Boots")
            waitForIdleSync()
        }
        // Let the blank field recompose before the next keystroke. Never tap to refocus it.
        stage = "keeping the blank box focused after deleting $from"
        node { it.isEditable && it.isFocused }
        stage = "entering $to in the same box"
        ime {
            check(getTextBeforeCursor(20, 0).isNullOrEmpty() && getTextAfterCursor(20, 0).isNullOrEmpty())
            check(commitText(to, 1))
        }
        expectBox("$to - Skor, Boots")
        node { it.isEditable && it.isFocused && it.text?.toString() == to }
    }
    try {
        main { activity.setContent { SirKnoteTheme {
            NotesScreen(controller, false, {}, null, {}, {}, { _, _ -> null }, {})
        } } }
        field("Skor, Boots")
        capture("cards")
        stage = "renumbering a card"
        renumber("23", "16")
        stage = "showing boxes as sections"
        switchView("Show boxes as sections")
        field("Skor")
        field("Boots")
        capture("sections")
        stage = "view retained for this list only"
        main { controller.open(other.id) }
        field("Tape, Glass")
        main { controller.open(fixture.id) }
        field("Boots")
        stage = "renumbering a section"
        renumber("16", "17")
        stage = "editing a child"
        hideKeyboard()
        tap(field("Boots"))
        node { it.isEditable && it.isFocused && it.text?.toString() == "Boots" }
        ime {
            check(beginBatchEdit())
            check(setSelection(0, 5))
            check(commitText("Sandals", 1))
            endBatchEdit()
        }
        expectBox("17 - Skor, Sandals")
        field("Sandals")
        capture("sections-keyboard")
        stage = "returning to cards"
        switchView("Show boxes as cards")
        field("17")
        field("Skor, Sandals")
        check(controller.ui.value.openNote!!.items.drop(1) == sample.items)
    } catch (error: Throwable) {
        capture("failure")
        throw IllegalStateException("Storage check failed during $stage (first row ${controller.ui.value.openNote?.items?.firstOrNull()?.text})", error)
    } finally { main { activity.finish(); controller.close(); scope.cancel() }; engine.release() }
}
