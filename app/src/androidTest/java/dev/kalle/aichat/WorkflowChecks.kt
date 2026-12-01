package dev.kalle.aichat

import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.lifecycle.ViewModelStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import java.io.File

/** Isolated fixtures only. No model, account, live sync or inference is used. */
internal fun Instrumentation.workflowChecks(context: Context, large: Boolean) = runBlocking {
    suspend fun main(block: () -> Unit) = withContext(Dispatchers.Main) { block() }
    suspend fun await(check: () -> Boolean) = withTimeout(8000) { while (!check()) delay(60) }
    val deep = Note(id = "deep", checklist = false, title = "Deep note",
        body = (1..70).joinToString("\n") { "Earlier paragraph $it." } + "\nNeedle passage found here.\nFinal line.")
    val route = Note(id = "route", checklist = true, title = "Market route", listKind = "store_order",
        items = listOf(CheckItem(id = "produce", text = "Produce"), CheckItem(text = "Dairy")))
    val shopping = Note(id = "shopping", checklist = true, title = "Shopping fixture", listKind = "shopping", storeOrderId = route.id,
        items = listOf(CheckItem(text = "Milk"), CheckItem(text = "Apples")))
    val checked = Note(id = "checked", checklist = true, title = "Checked match", items =
        (1..45).map { CheckItem(text = "Unchecked row $it") } + CheckItem(id = "target", text = "Checked needle", checked = true))
    NoteStore(context).use { it.write(listOf(deep, route, shopping, checked).map { n -> NoteChange(n.id, n) }, emptyList()) }
    val app = object : android.app.Application() { init { attachBaseContext(context) } }
    lateinit var vm: ChatViewModel
    val models = ViewModelStore()
    main { vm = ChatViewModel(app); models.put("fixture", vm); vm.showTab(WorkspaceTab.NOTES) }
    vm.notes.ui.first { it.ready }
    val activity = startActivitySync(Intent(targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
    var stage = "render"
    fun find(node: AccessibilityNodeInfo, predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (predicate(node)) return node
        for (i in 0 until node.childCount) node.getChild(i)?.let { find(it, predicate)?.let { result -> return result } }
        return null
    }
    suspend fun node(predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo = withTimeout(8000) {
        while (true) {
            if (android.os.Build.VERSION.SDK_INT >= 33) uiAutomation.clearCache()
            uiAutomation.rootInActiveWindow?.let { find(it, predicate) }?.let { return@withTimeout it }
            delay(100)
        }
        @Suppress("UNREACHABLE_CODE") error("unreachable")
    }
    suspend fun label(text: String) = node { it.text?.toString() == text || it.contentDescription?.toString() == text }
    suspend fun tap(text: String) {
        waitForIdleSync(); delay(150)
        val bounds = Rect().also(label(text)::getBoundsInScreen)
        val time = android.os.SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) MotionEvent.obtain(time, time + 50, action,
            bounds.exactCenterX(), bounds.exactCenterY(), 0).also { sendPointerSync(it); it.recycle() }
        delay(250)
    }
    suspend fun set(text: String, value: String) {
        var field = label(text)
        while (!field.isEditable) field = field.parent ?: error("No editable parent for $text")
        check(field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
        }))
        delay(200)
    }
    fun capture(name: String) {
        val dir = File(targetContext.getExternalFilesDir(null), "workflow-checks").apply { mkdirs() }
        uiAutomation.takeScreenshot()?.let { image -> File(dir, "$name-${if (large) "large" else "normal"}.png").outputStream().use {
            image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        } }
    }
    suspend fun hideKeyboard() {
        var shown = false
        main { shown = (activity.window.decorView.rootWindowInsets?.getInsets(android.view.WindowInsets.Type.ime())?.bottom ?: 0) > 0 }
        if (shown) { sendKeyDownUpSync(KeyEvent.KEYCODE_BACK); delay(250) }
    }
    try {
        main { activity.setContent { SirKnoteTheme {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, if (large) 1.3f else 1f)) { Workspace(vm, 0) }
        } } }
        stage = "search opens body passage without keyboard"
        set("Search", "needle passage"); tap("Deep note")
        await { vm.notes.ui.value.match?.field == "body" }
        delay(600); capture("deep-search-match")
        var keyboard = 0
        main { keyboard = activity.window.decorView.rootWindowInsets?.getInsets(android.view.WindowInsets.Type.ime())?.bottom ?: 0 }
        check(keyboard == 0) { "Search opening must not focus the editor keyboard" }
        tap("Save and return to notes")
        set("Search", "Checked needle"); tap("Checked match")
        delay(700)
        val checkedBounds = Rect().also(label("Checked needle")::getBoundsInScreen)
        waitForIdleSync(); delay(400)
        println("Checked match bounds: $checkedBounds; visible=${label("Checked needle").isVisibleToUser}")
        check(checkedBounds.top >= 0 && checkedBounds.bottom <= targetContext.resources.displayMetrics.heightPixels &&
            checkedBounds.width() > 0 && checkedBounds.height() > 0) { "Checked search match is outside the viewport: $checkedBounds" }
        capture("checked-search-match")
        check(vm.notes.ui.value.match?.field == "item:target")

        stage = "AI instruction retained after Back"
        main { vm.notes.open(deep.id) }
        tap("Ask AI about this note")
        val input = node { it.isEditable }
        check(input.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "Keep my unfinished instruction")
        }))
        delay(200)
        tap("Keep my unfinished instruction")
        delay(500)
        var draftIme = 0
        main { draftIme = activity.window.decorView.rootWindowInsets?.getInsets(android.view.WindowInsets.Type.ime())?.bottom ?: 0 }
        check(draftIme > 0) { "Draft keyboard did not open" }
        val repairBounds = Rect().also(label("Choose a local model")::getBoundsInScreen)
        check(repairBounds.bottom <= targetContext.resources.displayMetrics.heightPixels - draftIme) { "Model chooser hidden by keyboard" }
        capture("instruction-keyboard")
        hideKeyboard(); sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        await { vm.actionPage.value == null }
        tap("Ask AI about this note"); label("Keep my unfinished instruction"); capture("retained-instruction")
        check(ActionDrafts(context.getSharedPreferences("chat", 0).getString("action-drafts", "{}").orEmpty())
            .get(ActionPage.NoteEditor(deep.id)) == "Keep my unfinished instruction")
        sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)

        stage = "open route, edit it and return to shopping"
        main { vm.notes.open(shopping.id); vm.notes.showTags(shopping.id) }
        node { it.text?.toString() == "Store order" }
        // Scroll the sheet to its selected route if its color/type section fills the viewport.
        repeat(3) {
            val root = uiAutomation.rootInActiveWindow
            if (root?.let { find(it) { n -> n.contentDescription == "Open Market route" && n.isVisibleToUser } } == null)
                root?.let { find(it) { n -> n.isScrollable } }?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
            delay(150)
        }
        tap("Open Market route"); await { vm.notes.ui.value.editor == route.id }
        set("Produce", "Fresh produce"); hideKeyboard(); capture("route-editor")
        tap("Save and return to notes"); await { vm.notes.ui.value.editor == shopping.id }
        check(vm.notes.ui.value.notes.first { it.id == route.id }.items.first().text == "Fresh produce")

        stage = "missing-model failure remains actionable"
        tap("Sort with AI")
        await { vm.noteFailures.value[shopping.id]?.repair == NoteRepair.MODEL }
        delay(5200); label("Choose model"); capture("retained-model-error")
        tap("Choose model"); label("Models"); sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        check(vm.notes.ui.value.openNote!!.items.map { it.text } == listOf("Milk", "Apples"))
        check(!vm.ui.value.busy)
    } catch (e: Throwable) { capture("failed-$stage"); throw IllegalStateException("Workflow check failed: $stage", e) }
    finally { main { activity.finish(); models.clear() } }
}
