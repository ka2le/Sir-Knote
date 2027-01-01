package dev.kalle.aichat

import android.app.Instrumentation
import android.content.Intent
import android.graphics.Rect
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import kotlinx.coroutines.*
import java.io.File
import java.util.concurrent.CountDownLatch

/** Checks the real top bar while the intercepted sort request is held in flight. */
internal suspend fun Instrumentation.shoppingUndoChecks(vm: ChatViewModel, original: Note, gate: CountDownLatch) {
    suspend fun main(block: () -> Unit) = withContext(Dispatchers.Main) { block() }
    val activity = startActivitySync(Intent(targetContext, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
    fun find(node: AccessibilityNodeInfo, label: String): AccessibilityNodeInfo? {
        if (node.contentDescription?.toString() == label || node.text?.toString() == label) return node
        for (i in 0 until node.childCount) node.getChild(i)?.let { find(it, label)?.let { found -> return found } }
        return null
    }
    fun root(): AccessibilityNodeInfo? {
        if (android.os.Build.VERSION.SDK_INT >= 33) uiAutomation.clearCache()
        return uiAutomation.rootInActiveWindow
    }
    fun visible(text: String) = root()?.let { find(it, text) }
    suspend fun label(text: String): AccessibilityNodeInfo = withTimeout(7000) {
        var found = visible(text)
        while (found == null) { delay(100); found = visible(text) }
        found
    }
    fun tap(node: AccessibilityNodeInfo) {
        val rect = Rect().also(node::getBoundsInScreen)
        val now = android.os.SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            MotionEvent.obtain(now, now + action * 50L, action, rect.exactCenterX(), rect.exactCenterY(), 0).also {
                sendPointerSync(it); it.recycle()
            }
        }
    }
    suspend fun capture(name: String) {
        waitForIdleSync()
        delay(200)
        val directory = File(targetContext.getExternalFilesDir(null), "shopping-undo-checks").apply { mkdirs() }
        uiAutomation.takeScreenshot()?.let { bitmap ->
            File(directory, "$name.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
    }
    try {
        main { activity.setContent { SirKnoteTheme { Workspace(vm, 0) } }; vm.notes.dismissUndo() }
        check(!label("Undo").isEnabled)
        capture("before")
        tap(label("Sort with AI"))
        val spinner = label("Sorting list")
        val bounds = Rect().also(spinner::getBoundsInScreen)
        val sort = Rect().also(label("Sort with AI")::getBoundsInScreen)
        val copy = Rect().also(label("Copy note")::getBoundsInScreen)
        // The editor centers activity in the free space between the two toolbar groups.
        check(bounds.top < 200 && bounds.left >= sort.right && bounds.right <= copy.left &&
            kotlin.math.abs(bounds.exactCenterX() - (sort.right + copy.left) / 2f) < 3 &&
            kotlin.math.abs(bounds.exactCenterY() - sort.exactCenterY()) < 3) {
            "Sort spinner should be centered between Sort and Copy: $sort, $bounds, $copy"
        }
        check(vm.ui.value.busy && vm.taskRunning.value)
        check(vm.notes.ui.value.openNote!!.items == original.items)
        check(visible("Done") == null && visible("Stop") == null)
        capture("sorting")
        gate.countDown()
        withTimeout(10000) { while (vm.ui.value.busy) delay(50) }
        check(vm.ui.value.error == null) { vm.ui.value.error.orEmpty() }
        check(label("Undo").isEnabled)
        check(vm.actionPage.value == null && !vm.taskRunning.value)
        check(visible("Sorting list") == null && visible("Done") == null)
        check(visible("AI edit applied") == null && visible("Sorted by My store.") == null)
        capture("sorted")
    } finally { gate.countDown(); main { activity.finish() } }
}
