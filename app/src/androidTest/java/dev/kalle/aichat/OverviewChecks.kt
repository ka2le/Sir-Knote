package dev.kalle.aichat

import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import java.io.File

/** Real hold/drag/cancel gestures and persistence against isolated data; no inference or sync. */
internal fun Instrumentation.overviewChecks(context: Context, largeText: Boolean) = runBlocking {
    suspend fun main(block: () -> Unit) = withContext(Dispatchers.Main) { block() }
    suspend fun await(check: () -> Boolean) = withTimeout(7000) { while (!check()) delay(80) }
    val fixtures = listOf(
        Note(id = "p", checklist = false, title = "Pinned reference", body = "Keep this nearby", pinned = true, updated = 50),
        Note(id = "a", checklist = false, title = "A long note title that wraps across the overview tile", body = "A useful paragraph", color = starterTags[0].color, updated = 40),
        Note(id = "b", checklist = true, title = "Groceries", items = listOf(CheckItem(text = "Milk"), CheckItem(text = "Bread", checked = true)), updated = 30),
        Note(id = "c", checklist = false, title = "Copy and delete me", body = "Some text to copy", updated = 20),
        Note(id = "d", checklist = false, title = "Last note", body = "Last paragraph", updated = 10))
    NoteStore(context).use { it.write(fixtures.map { n -> NoteChange(n.id, n) }, emptyList()) }
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    val engine = Inference(context)
    lateinit var controller: NotesController
    main { controller = NotesController(context, scope, engine) }
    controller.ui.first { it.ready }
    val activity = startActivitySync(Intent(targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
    var stage = "overview"
    fun find(node: AccessibilityNodeInfo, text: String): AccessibilityNodeInfo? {
        if (node.text?.toString() == text || node.contentDescription?.toString() == text) return node
        for (i in 0 until node.childCount) node.getChild(i)?.let { find(it, text)?.let { found -> return found } }
        return null
    }
    suspend fun label(text: String): AccessibilityNodeInfo = withTimeout(7000) {
        var result: AccessibilityNodeInfo? = null
        while (result == null) {
            uiAutomation.clearCache()
            result = uiAutomation.rootInActiveWindow?.let { find(it, text) }
            if (result == null) delay(80)
        }
        result
    }
    fun bounds(node: AccessibilityNodeInfo) = Rect().also(node::getBoundsInScreen)
    fun pointer(action: Int, x: Float, y: Float, down: Long) =
        MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0).also { sendPointerSync(it); it.recycle() }
    suspend fun tap(text: String) {
        val rect = bounds(label(text)); val down = SystemClock.uptimeMillis()
        pointer(MotionEvent.ACTION_DOWN, rect.exactCenterX(), rect.exactCenterY(), down)
        pointer(MotionEvent.ACTION_UP, rect.exactCenterX(), rect.exactCenterY(), down)
        delay(250)
    }
    suspend fun hold(text: String) {
        val rect = bounds(label(text)); val down = SystemClock.uptimeMillis()
        pointer(MotionEvent.ACTION_DOWN, rect.exactCenterX(), rect.exactCenterY(), down)
        delay(800)
        pointer(MotionEvent.ACTION_UP, rect.exactCenterX(), rect.exactCenterY(), down)
        delay(300)
    }
    fun capture(name: String) {
        val dir = File(targetContext.getExternalFilesDir(null), "overview-checks").apply { mkdirs() }
        uiAutomation.takeScreenshot()?.let { bitmap ->
            File(dir, "$name.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
    }
    suspend fun drag(text: String, target: Rect, cancel: Boolean = false, hold: Long = 560) {
        val from = bounds(label(text)); val down = SystemClock.uptimeMillis()
        val x = target.left + target.width() * .2f; val y = target.exactCenterY()
        pointer(MotionEvent.ACTION_DOWN, from.exactCenterX(), from.exactCenterY(), down)
        delay(hold)
        for (step in 1..16) {
            pointer(MotionEvent.ACTION_MOVE, from.exactCenterX() + (x - from.exactCenterX()) * step / 16f,
                from.exactCenterY() + (y - from.exactCenterY()) * step / 16f, down)
            delay(25)
        }
        capture("dragging")
        pointer(if (cancel) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP, x, y, down)
        delay(350)
    }
    fun order() = controller.ui.value.notes.overviewOrder().map { it.id }
    try {
        main { activity.setContent { SirKnoteTheme {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, if (largeText) 1.3f else 1f)) {
                NotesScreen(controller, false, {}, null, {}, {}, { _, _ -> null }, {})
            }
        } } }
        label(fixtures[0].title); label("Pinned notes divider"); delay(300)
        capture("divider")
        stage = "holding opens menu without pinning or navigation"
        hold("Groceries")
        label("Pin"); label("Copy"); label("Delete")
        check(!controller.ui.value.notes.first { it.id == "b" }.pinned && controller.ui.value.editor == null)
        capture("menu")
        stage = "copy uses editor's list text"
        tap("Copy")
        main {
            check(context.getSystemService(android.content.ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString() == fixtures[2].playgroundText())
        }
        stage = "pin menu and undo"
        hold("Groceries"); tap("Pin")
        await { controller.ui.value.notes.first { it.id == "b" }.pinned }
        tap("Groceries"); await { controller.ui.value.editor == "b" }
        tap("Save and return to notes")
        tap("Undo · Pin · Groceries"); await { !controller.ui.value.notes.first { it.id == "b" }.pinned }
        tap("Redo · Pin · Groceries"); await { controller.ui.value.notes.first { it.id == "b" }.pinned }
        hold("Groceries"); tap("Unpin")
        stage = "hold and immediate movement reorders horizontally"
        drag("Groceries", bounds(label(fixtures[1].title)))
        check(order() == listOf("p", "b", "a", "c", "d")) { "Order after drag: ${order()}" }
        check(controller.ui.value.editor == null)
        capture("reordered")
        tap("Undo · Move · Groceries"); check(order() == listOf("p", "a", "b", "c", "d"))
        tap("Redo · Move · Groceries"); check(order() == listOf("p", "b", "a", "c", "d"))
        stage = "drag into pinned section pins"
        drag("Groceries", bounds(label("Pinned reference")), hold = 850)
        check(order().first() == "b" && controller.ui.value.notes.first { it.id == "b" }.pinned)
        waitForIdleSync(); delay(500)
        capture("drag-pinned")
        stage = "drag below divider unpins"
        drag("Groceries", bounds(label(fixtures[1].title)))
        check(order() == listOf("p", "b", "a", "c", "d") && !controller.ui.value.notes.first { it.id == "b" }.pinned)
        stage = "cancel leaves order and pin state intact"
        val beforeCancel = controller.ui.value.notes
        drag("Groceries", bounds(label("Pinned reference")), cancel = true)
        check(controller.ui.value.notes == beforeCancel)
        stage = "menu cancellation"
        hold("Groceries"); sendKeyDownUpSync(KeyEvent.KEYCODE_BACK); delay(250)
        check(controller.ui.value.editor == null && controller.ui.value.notes == beforeCancel)
        stage = "divider itself accepts pin and unpin drops"
        var divider = bounds(label("Pinned notes divider"))
        divider.bottom = divider.top + divider.height() / 3
        drag("Last note", divider)
        check(controller.ui.value.notes.first { it.id == "d" }.pinned)
        divider = bounds(label("Pinned notes divider"))
        divider.top += divider.height() * 2 / 3
        drag("Last note", divider)
        check(!controller.ui.value.notes.first { it.id == "d" }.pinned)
        stage = "filtered reordering retains hidden entries and the search"
        tap("Search")
        val search = label("Search").let { start ->
            var field = start
            while (!field.isEditable) field = field.parent ?: error("Search field missing")
            field
        }
        fun setSearch(text: String) = check(search.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, android.os.Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }))
        setSearch("note")
        sendKeyDownUpSync(KeyEvent.KEYCODE_BACK); delay(350)
        drag("Last note", bounds(label(fixtures[1].title)))
        check(controller.ui.value.notes.size == fixtures.size)
        label("note")
        // Clear through the same editor action after reacquiring its current node.
        var field = label("note")
        while (!field.isEditable) field = field.parent ?: error("Search field missing")
        check(field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, android.os.Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "")
        }))
        delay(350)
        stage = "delete from overview and undo"
        hold("Copy and delete me"); tap("Delete")
        await { controller.ui.value.notes.none { it.id == "c" } }
        val deletedOrder = order()
        tap("Groceries"); await { controller.ui.value.editor == "b" }
        sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        tap("Undo · Delete · Copy and delete me"); await { controller.ui.value.notes.any { it.id == "c" } }
        tap("Groceries"); await { controller.ui.value.editor == "b" }
        tap("Save and return to notes")
        tap("Redo · Delete · Copy and delete me"); await { order() == deletedOrder }
        tap("Undo · Delete · Copy and delete me"); await { controller.ui.value.notes.any { it.id == "c" } }
        stage = "saved order survives reload"
        await { NoteStore(context).use { it.load().first.overviewOrder() == controller.ui.value.notes.overviewOrder() } }
        stage = "tap still opens"
        tap("Groceries"); await { controller.ui.value.editor == "b" }
        main { controller.back() }
        stage = "ordinary scrolling and long drag edge scrolling"
        main { repeat(32) { index -> controller.createText("Scrolling body", "Scroll $index"); controller.back() } }
        delay(350)
        val first = bounds(label("Scroll 31"))
        var down = SystemClock.uptimeMillis()
        pointer(MotionEvent.ACTION_DOWN, first.exactCenterX(), first.exactCenterY(), down)
        repeat(10) { step ->
            delay(15)
            pointer(MotionEvent.ACTION_MOVE, first.exactCenterX(), first.exactCenterY() - (step + 1) * 35, down)
        }
        pointer(MotionEvent.ACTION_UP, first.exactCenterX(), first.exactCenterY() - 350, down)
        check(controller.ui.value.notes.none { it.overviewOrder != null && it.title.startsWith("Scroll") })
        // Return to the top using the grid's normal accessibility scroll action.
        main { activity.setContent {} }
        main { activity.setContent { SirKnoteTheme {
            NotesScreen(controller, false, {}, null, {}, {}, { _, _ -> null }, {})
        } } }
        delay(300)
        val from = bounds(label("Scroll 31"))
        val y = targetContext.resources.displayMetrics.heightPixels - 70f
        down = SystemClock.uptimeMillis()
        pointer(MotionEvent.ACTION_DOWN, from.exactCenterX(), from.exactCenterY(), down)
        delay(600)
        repeat(16) { step ->
            delay(25)
            pointer(MotionEvent.ACTION_MOVE, from.exactCenterX(), from.exactCenterY() + (y - from.exactCenterY()) * (step + 1) / 16f, down)
        }
        delay(1800)
        capture("edge-scroll")
        pointer(MotionEvent.ACTION_UP, from.exactCenterX(), y, down)
        delay(350)
        check(controller.ui.value.notes.overviewOrder().indexOfFirst { it.title == "Scroll 31" } > 10)
        await { NoteStore(context).use { it.load().first.overviewOrder() == controller.ui.value.notes.overviewOrder() } }
    } catch (error: Throwable) {
        capture("failure")
        throw IllegalStateException("Overview check failed during $stage", error)
    } finally { main { activity.finish(); controller.close(); scope.cancel() }; engine.release() }
}
