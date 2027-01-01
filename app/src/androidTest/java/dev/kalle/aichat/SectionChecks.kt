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
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import java.io.File

internal fun Instrumentation.sectionChecks(context: Context) = runBlocking {
    suspend fun main(block: () -> Unit) = withContext(Dispatchers.Main) { block() }
    suspend fun await(check: () -> Boolean) = withTimeout(7000) { while (!check()) delay(100) }
    val pantry = CheckItem(section = true, text = "Pantry", sectionColor = starterTags[0].color, colorBelow = true)
    val frozen = CheckItem(section = true, text = "Frozen", sectionColor = starterTags[3].color, colorBelow = false)
    val fixture = Note(checklist = true, title = "Sections fixture", items = listOf(CheckItem(text = "Loose"), pantry,
        CheckItem(text = "Milk", checked = true), CheckItem(text = "Bread"), frozen, CheckItem(text = "Peas")))
    NoteStore(context).use { it.write(listOf(NoteChange(fixture.id, fixture)), emptyList()) }
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    val engine = Inference(context)
    lateinit var controller: NotesController
    main { controller = NotesController(context, scope, engine) }
    controller.ui.first { it.ready }
    main { controller.open(fixture.id) }
    val activity = startActivitySync(Intent(targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
    var stage = "initial rendering"
    fun find(node: AccessibilityNodeInfo, predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (predicate(node)) return node
        for (i in 0 until node.childCount) node.getChild(i)?.let { find(it, predicate)?.let { found -> return found } }
        return null
    }
    suspend fun node(predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo = withTimeout(7000) {
        var result: AccessibilityNodeInfo? = null
        while (result == null) {
            if (android.os.Build.VERSION.SDK_INT >= 33) uiAutomation.clearCache()
            result = uiAutomation.rootInActiveWindow?.let { find(it, predicate) }
            if (result == null) delay(100)
        }
        result
    }
    suspend fun label(text: String) = node { it.text?.toString() == text || it.contentDescription?.toString() == text }
    fun bounds(node: AccessibilityNodeInfo) = Rect().also(node::getBoundsInScreen)
    fun pointer(action: Int, x: Float, y: Float, down: Long) {
        MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0).also { sendPointerSync(it); it.recycle() }
    }
    suspend fun tap(text: String) {
        waitForIdleSync(); delay(200)
        val b = bounds(label(text)); val down = SystemClock.uptimeMillis()
        pointer(MotionEvent.ACTION_DOWN, b.exactCenterX(), b.exactCenterY(), down)
        pointer(MotionEvent.ACTION_UP, b.exactCenterX(), b.exactCenterY(), down)
        delay(300)
    }
    suspend fun setFocused(value: String) {
        val field = node { it.isEditable && it.isFocused }
        check(field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
        }))
        delay(250)
    }
    fun capture(name: String) {
        val dir = File(targetContext.getExternalFilesDir(null), "section-checks").apply { mkdirs() }
        uiAutomation.takeScreenshot()?.let { bitmap ->
            File(dir, "$name.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
    }
    try {
        main { activity.setContent { SirKnoteTheme {
            val state by controller.ui.collectAsState()
            Column(Modifier.fillMaxSize().background(Night).windowInsetsPadding(WindowInsets.safeDrawing).imePadding()) {
                state.openNote?.let { NoteEditor(it, state, controller, {}, { _, _ -> null }) }
            }
        } } }
        check(bounds(label("Reorder Pantry")).height() < bounds(label("Reorder Milk")).height())
        check(bounds(label("Reorder Milk")).top > bounds(label("Add section")).bottom)
        check(bounds(label("Reorder Milk")).top > bounds(label("Reorder Peas")).bottom)
        capture("sections")
        stage = "checking moves rows to the bottom and unchecking restores their section"
        tap("Uncheck Milk")
        await { controller.ui.value.openNote!!.items.none { it.checked } }
        check(bounds(label("Reorder Milk")).top < bounds(label("Reorder Bread")).top)
        tap("Undo")
        check(bounds(label("Reorder Milk")).top > bounds(label("Add section")).bottom)
        stage = "checked rows cannot be dragged into open sections"
        main { controller.move(fixture.id, fixture.items[2].id, pantry.id, false) }
        check(controller.ui.value.openNote!!.items == fixture.items)
        stage = "add and name section"
        tap("Add section")
        await { controller.ui.value.openNote!!.items.size == 7 }
        setFocused("Weekend")
        val added = controller.ui.value.openNote!!.items.last()
        check(added.section && added.text == "Weekend" && !added.checked && added.colorBelow)
        stage = "immediate color and scope settings"
        tap("Section settings")
        tap("Section color 3")
        await { controller.ui.value.openNote!!.items.last().let { it.sectionColor == starterTags[2].color && it.colorBelow } }
        tap("Color rows below")
        await { !controller.ui.value.openNote!!.items.last().colorBelow }
        tap("Color rows below")
        await { controller.ui.value.openNote!!.items.last().let { it.sectionColor == starterTags[2].color && it.colorBelow } }
        capture("settings")
        sendKeyDownUpSync(KeyEvent.KEYCODE_BACK); delay(350)
        stage = "Enter adds ordinary row below divider"
        tap("Weekend")
        sendKeyDownUpSync(KeyEvent.KEYCODE_ENTER)
        await { controller.ui.value.openNote!!.items.size == 8 }
        setFocused("Saturday")
        val saturday = controller.ui.value.openNote!!.items.last()
        check(!saturday.section && !saturday.checked)
        check(controller.ui.value.openNote!!.items.sectionColors()[saturday.id] == starterTags[2].color)
        sendKeyDownUpSync(KeyEvent.KEYCODE_BACK); delay(300)
        stage = "drag Weekend between Pantry and Frozen with all three sections intact"
        val beforeMove = controller.ui.value.openNote!!.items
        val from = bounds(label("Reorder Weekend")); val to = bounds(label("Reorder Frozen"))
        val down = SystemClock.uptimeMillis()
        pointer(MotionEvent.ACTION_DOWN, from.exactCenterX(), from.exactCenterY(), down)
        for (step in 1..16) {
            delay(35)
            pointer(MotionEvent.ACTION_MOVE, from.exactCenterX(), from.exactCenterY() + (to.top + 2 - from.exactCenterY()) * step / 16, down)
        }
        pointer(MotionEvent.ACTION_UP, from.exactCenterX(), to.top + 2f, down)
        val expectedOrder = fixture.items.take(4) + beforeMove.takeLast(2) + fixture.items.drop(4)
        await { controller.ui.value.openNote!!.items == expectedOrder }
        check(controller.ui.value.openNote!!.items.sectionColors() == beforeMove.sectionColors())
        waitForIdleSync(); delay(300)
        capture("reordered")
        stage = "bulk checkbox changes skip dividers"
        tap("Note options"); tap("Check all")
        check(controller.ui.value.openNote!!.items.all { if (it.section) !it.checked else it.checked })
        check(bounds(label("Reorder Loose")).top > bounds(label("Add section")).bottom)
        capture("all-checked")
        tap("Undo")
        check(controller.ui.value.openNote!!.items.single { it.text == "Milk" }.checked)
        stage = "delete all checked retains dividers and supports Undo"
        val beforeDelete = controller.ui.value.openNote!!.items
        tap("Note options")
        capture("checked-menu")
        tap("Delete all checked")
        await { controller.ui.value.openNote!!.items == beforeDelete.filter { it.section || !it.checked } }
        tap("Note options")
        tap("Delete all checked")
        label("Copy list") // The disabled action leaves the menu open and retains Undo.
        sendKeyDownUpSync(KeyEvent.KEYCODE_BACK); delay(250)
        tap("Undo")
        await { controller.ui.value.openNote!!.items == beforeDelete }
        check(bounds(label("Reorder Milk")).top > bounds(label("Add section")).bottom)
        stage = "delete divider and undo"
        tap("Weekend"); tap("Delete section")
        await { controller.ui.value.openNote!!.items.none { it.id == added.id } }
        tap("Undo")
        await { controller.ui.value.openNote!!.items.any { it.id == added.id } }
        check(controller.ui.value.openNote!!.items.single { it.id == added.id }.sectionColor == starterTags[2].color)
        main { context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
            .hideSoftInputFromWindow(activity.window.decorView.windowToken, 0) }; delay(300)
        stage = "storage filters retain boundaries"
        main { controller.metadata(fixture.id) { it.copy(listKind = "storage") } }
        tap("Search boxes"); setFocused("No matching box")
        label("No matching boxes"); label("Pantry"); label("Frozen")
        sendKeyDownUpSync(KeyEvent.KEYCODE_BACK); delay(300)
        capture("storage-filter")
        stage = "saved settings and row order survive reload"
        val expected = controller.ui.value.openNote!!
        await { NoteStore(context).use { it.load().first.single() == expected } }
        stage = "long list and wrapping section name"
        main { controller.metadata(fixture.id) { it.copy(listKind = "plain") } }
        // Recreate the editor to clear the storage search, then exercise the insertion at its end.
        main { activity.setContent { SirKnoteTheme {
            val state by controller.ui.collectAsState()
            Column(Modifier.fillMaxSize().background(Night).windowInsetsPadding(WindowInsets.safeDrawing).imePadding()) {
                state.openNote?.let { NoteEditor(it, state, controller, {}, { _, _ -> null }) }
            }
        } }; controller.edit(fixture.id) { it.copy(items = it.items + List(35) { n -> CheckItem(text = "Extra item $n") }) } }
        repeat(8) {
            if (android.os.Build.VERSION.SDK_INT >= 33) uiAutomation.clearCache()
            val root = uiAutomation.rootInActiveWindow
            if (root != null && find(root) { it.contentDescription?.toString() == "Add section" } == null) {
                node { it.actionList.any { action -> action.id == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD } }
                    .performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                delay(200)
            }
        }
        tap("Add section")
        setFocused("A longer section name that wraps comfortably across several lines")
        tap("Section settings"); label("Color rows below")
        sendKeyDownUpSync(KeyEvent.KEYCODE_BACK); delay(300)
        capture("long-section")
    } catch (error: Throwable) {
        capture("failure")
        throw IllegalStateException("Section check failed during $stage", error)
    } finally { main { activity.finish(); controller.close(); scope.cancel() }; engine.release() }
}
