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
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import java.io.File

/** Real editor and input connections, isolated notes, no model or remote calls. */
internal fun Instrumentation.backspaceChecks(context: Context) = runBlocking {
    suspend fun main(block: () -> Unit) = withContext(Dispatchers.Main) { block() }
    suspend fun await(check: () -> Boolean) = withTimeout(7000) { while (!check()) delay(80) }
    val first = CheckItem(text = "First ")
    val second = CheckItem(text = "second")
    val tail = CheckItem(text = "Tail")
    val fixture = Note(checklist = true, title = "Merge fixture", items = listOf(first, second, tail),
        tags = setOf("Work"), summary = "List · Merge items")
    NoteStore(context).use { it.write(listOf(NoteChange(fixture.id, fixture)), emptyList()) }
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    val engine = Inference(context)
    lateinit var controller: NotesController
    main { controller = NotesController(context, scope, engine) }
    controller.ui.first { it.ready }
    main { controller.open(fixture.id) }
    val activity = startActivitySync(Intent(targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
    var stage = "rendering"
    lateinit var clearEditorFocus: () -> Unit
    fun items() = controller.ui.value.openNote!!.items
    fun find(node: AccessibilityNodeInfo, predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (predicate(node)) return node
        for (i in 0 until node.childCount) node.getChild(i)?.let { find(it, predicate)?.let { found -> return found } }
        return null
    }
    suspend fun node(predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo = withTimeout(7000) {
        var found: AccessibilityNodeInfo? = null
        while (found == null) {
            uiAutomation.clearCache()
            found = uiAutomation.rootInActiveWindow?.let { find(it, predicate) }
            if (found == null) delay(100)
        }
        found
    }
    suspend fun select(text: String, start: Int, end: Int = start) {
        val field = node { it.isEditable && it.text?.toString().orEmpty() == text }
        val bounds = Rect().also(field::getBoundsInScreen)
        val down = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, bounds.exactCenterX(), bounds.exactCenterY(), 0).also {
                sendPointerSync(it); it.recycle()
            }
        }
        delay(250)
        if (text.isNotEmpty()) check(node { it.isEditable && it.isFocused }.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, start)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, end)
        }))
        delay(150)
    }
    suspend fun connection(action: (InputConnection) -> Unit) = main {
        val view = requireNotNull(activity.currentFocus)
        action(requireNotNull(view.onCreateInputConnection(EditorInfo())))
    }
    suspend fun merged() {
        await { items() == listOf(first.copy(text = "First second"), tail) }
        node { it.isEditable && it.isFocused && it.text?.toString() == "First second" }
        connection {
            check(it.getTextBeforeCursor(1000, 0)?.toString() == first.text) { "Cursor is not at the join" }
            check(it.getTextAfterCursor(1000, 0)?.toString() == second.text) { "Cursor is not before the merged text" }
        }
    }
    suspend fun reset(blank: Boolean = false) {
        // End the previous input session before reusing its row IDs. In
        // particular a delayed IME commit must not modify the next fixture.
        main { clearEditorFocus() }
        waitForIdleSync()
        main { controller.edit(fixture.id) { it.copy(listKind = "plain", items = if (blank) listOf(first, second.copy(text = ""), tail) else fixture.items) } }
        waitForIdleSync(); delay(200)
    }
    fun capture(name: String) {
        val dir = File(targetContext.getExternalFilesDir(null), "backspace-checks").apply { mkdirs() }
        uiAutomation.takeScreenshot()?.let { bitmap ->
            File(dir, "$name.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
    }
    try {
        main { activity.setContent { SirKnoteTheme {
            val state by controller.ui.collectAsState()
            val focus = LocalFocusManager.current
            clearEditorFocus = { focus.clearFocus(force = true) }
            Column(Modifier.fillMaxSize().background(Night).windowInsetsPadding(WindowInsets.safeDrawing).imePadding()) {
                state.openNote?.let { NoteEditor(it, state, controller, {}, { _, _ -> null }) }
            }
        } } }
        stage = "hardware Backspace at the start"
        select("second", 0)
        capture("before")
        sendKeyDownUpSync(KeyEvent.KEYCODE_DEL)
        merged()
        capture("merged")
        stage = "Enter at the join splits and focuses the suffix"
        sendKeyDownUpSync(KeyEvent.KEYCODE_ENTER)
        await { items().map { it.text } == fixture.items.map { it.text } && items()[1].id != second.id }
        node { it.isEditable && it.isFocused && it.text?.toString() == second.text }
        main { controller.undo() }
        stage = "Enter at the end creates and focuses a blank row"
        select("First second", 0)
        sendKeyDownUpSync(KeyEvent.KEYCODE_MOVE_END)
        connection { check(it.getTextBeforeCursor(1000, 0).toString() == "First second") }
        sendKeyDownUpSync(KeyEvent.KEYCODE_ENTER)
        await { items().size == 3 && items()[0].text == "First second" && items()[1].text.isEmpty() && items()[2] == tail }
        node { it.isEditable && it.isFocused && it.text.isNullOrEmpty() }
        main { controller.undo() }
        stage = "Undo and Redo restore both occurrences"
        main { controller.undo() }; await { items() == fixture.items }
        main { controller.redo() }; await { items() == listOf(first.copy(text = "First second"), tail) }
        stage = "phone keyboard deleteSurroundingText and caret at the join"
        reset(); select("second", 0)
        connection { check(it.deleteSurroundingText(1, 0)) }
        merged()
        connection { check(it.commitText("X", 1)) }
        await { items().first().text == "First Xsecond" }
        stage = "phone keyboard code-point deletion"
        reset(); select("second", 0)
        connection { check(it.deleteSurroundingTextInCodePoints(1, 0)) }
        merged()
        stage = "ordinary character deletion stays within the row"
        reset(); select("second", 2)
        sendKeyDownUpSync(KeyEvent.KEYCODE_DEL)
        await { items() == listOf(first, second.copy(text = "scond"), tail) }
        stage = "a selection starting at zero deletes only the selected text"
        reset(); select("second", 0, 3)
        sendKeyDownUpSync(KeyEvent.KEYCODE_DEL)
        await { items() == listOf(first, second.copy(text = "ond"), tail) }
        stage = "empty row Backspace focuses the previous item"
        reset(blank = true); select("", 0)
        connection { check(it.deleteSurroundingText(1, 0)) }
        await { items() == listOf(first, tail) }
        node { it.isEditable && it.isFocused && it.text?.toString() == first.text }
        connection { check(it.getTextBeforeCursor(1000, 0)?.toString() == first.text) }
        stage = "the first item remains unchanged"
        reset(); select(first.text, 0)
        connection { check(it.deleteSurroundingText(1, 0)) }
        delay(200); check(items() == fixture.items)
        stage = "storage cards merge from the box number into the previous contents"
        val boxOne = first.copy(text = "1 - First ")
        val boxTwo = second.copy(text = "2 - second")
        main { controller.edit(fixture.id) { it.copy(listKind = "storage", items = listOf(boxOne, boxTwo, tail.copy(text = "3 - Tail"))) } }
        select("2", 0)
        connection { check(it.deleteSurroundingText(1, 0)) }
        await { items().size == 2 && items().first() == boxOne.copy(text = "1 - First 2 - second") }
        node { it.isEditable && it.isFocused && it.text?.toString() == "First 2 - second" }
        connection { check(it.getTextBeforeCursor(1000, 0)?.toString() == "First ") }
        stage = "merged rows persist"
        reset()
        select("second", 0)
        connection { check(it.deleteSurroundingText(1, 0)) }
        merged()
        val expected = controller.ui.value.openNote!!
        await { NoteStore(context).use { it.load().first.single() == expected } }
    } catch (error: Throwable) {
        capture("failure")
        uiAutomation.clearCache()
        val focused = uiAutomation.rootInActiveWindow?.let { find(it) { it.isEditable && it.isFocused } }
        throw IllegalStateException("Backspace check failed during $stage; rows=${items().map { it.text }}; " +
            "focused=${focused?.text}; selection=${focused?.textSelectionStart}..${focused?.textSelectionEnd}", error)
    } finally { main { activity.finish(); controller.close(); scope.cancel() }; engine.release() }
}
