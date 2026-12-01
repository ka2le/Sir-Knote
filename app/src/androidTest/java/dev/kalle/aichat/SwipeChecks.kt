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
import androidx.lifecycle.ViewModelStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import java.io.File

/** Exercises actual gestures with an isolated store and no model requests. */
internal fun Instrumentation.swipeChecks(context: Context) = runBlocking {
    suspend fun main(block: () -> Unit) = withContext(Dispatchers.Main) { block() }
    suspend fun await(check: () -> Boolean) = withTimeout(7000) { while (!check()) delay(100) }
    val fixtures = listOf(
        Note(checklist = true, title = "Newest shopping", items = listOf(CheckItem(text = "Milk")), listKind = "shopping", updated = 30),
        Note(checklist = false, title = "Middle note", body = "Keep this text", updated = 20),
        Note(checklist = false, title = "Oldest note", body = "Old text", updated = 10))
    NoteStore(context).use { it.write(fixtures.map { n -> NoteChange(n.id, n) }, emptyList()) }
    val chats = ChatStore(context).use { store ->
        (1..3).map { i ->
            val (id, turn) = store.begin(null, "Swipe chat $i", "Fixture")
            store.finish(turn, if (i == 3) "```\n${"wide code ".repeat(30)}\n```" else "Saved answer $i", "complete", "Fixture", null)
            id
        }
    }
    context.getSharedPreferences("chat", 0).edit().putLong("chat", chats.last()).putString("workspaceTab", "NOTES").commit()
    val models = ViewModelStore()
    val app = object : android.app.Application() { init { attachBaseContext(context) } }
    lateinit var vm: ChatViewModel
    main { vm = ChatViewModel(app); models.put("swipe", vm) }
    vm.notes.ui.first { it.ready }
    await { vm.ui.value.current == chats.last() && !vm.ui.value.busy }
    val activity = startActivitySync(Intent(targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
    var stage = "render"
    fun find(n: AccessibilityNodeInfo, predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (predicate(n)) return n
        for (i in 0 until n.childCount) n.getChild(i)?.let { find(it, predicate)?.let { found -> return found } }
        return null
    }
    suspend fun node(predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo = withTimeout(7000) {
        var found: AccessibilityNodeInfo? = null
        while (found == null) {
            if (android.os.Build.VERSION.SDK_INT >= 33) uiAutomation.clearCache()
            found = uiAutomation.rootInActiveWindow?.let { find(it, predicate) }
            if (found == null) delay(100)
        }
        found
    }
    suspend fun label(text: String) = node { it.text?.toString() == text || it.contentDescription?.toString() == text ||
        it.actionList.any { action -> action.label?.toString() == text } }
    fun bounds(n: AccessibilityNodeInfo) = Rect().also(n::getBoundsInScreen)
    fun pointer(action: Int, x: Float, y: Float, down: Long) {
        MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0).also { sendPointerSync(it); it.recycle() }
    }
    suspend fun tap(text: String) {
        waitForIdleSync(); delay(150)
        val b = bounds(label(text)); val down = SystemClock.uptimeMillis()
        pointer(MotionEvent.ACTION_DOWN, b.exactCenterX(), b.exactCenterY(), down)
        pointer(MotionEvent.ACTION_UP, b.exactCenterX(), b.exactCenterY(), down)
        delay(300)
    }
    suspend fun swipe(newer: Boolean, y: Float = 440f, vertical: Float = 0f) {
        waitForIdleSync(); delay(150)
        val width = context.resources.displayMetrics.widthPixels.toFloat()
        val from = width * if (newer) .82f else .18f
        val to = width - from
        val down = SystemClock.uptimeMillis()
        pointer(MotionEvent.ACTION_DOWN, from, y, down)
        for (i in 1..12) {
            delay(20)
            pointer(MotionEvent.ACTION_MOVE, from + (to - from) * i / 12, y + vertical * i / 12, down)
        }
        pointer(MotionEvent.ACTION_UP, to, y + vertical, down)
        delay(300)
    }
    suspend fun setFocused(value: String) {
        val field = node { it.isEditable && it.isFocused }
        check(field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
        }))
        delay(200)
    }
    fun capture(name: String) {
        val dir = File(targetContext.getExternalFilesDir(null), "swipe-checks").apply { mkdirs() }
        uiAutomation.takeScreenshot()?.let { bitmap ->
            File(dir, "$name.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
    }
    suspend fun cancelSwipe(name: String, y: Float = 440f) {
        waitForIdleSync(); delay(200)
        val width = context.resources.displayMetrics.widthPixels.toFloat()
        val from = width * .2f
        val down = SystemClock.uptimeMillis()
        pointer(MotionEvent.ACTION_DOWN, from, y, down)
        for (i in 1..12) {
            delay(25)
            pointer(MotionEvent.ACTION_MOVE, from + width * .5f * i / 12, y, down)
        }
        delay(150)
        label("Release to open")
        capture(name)
        for (i in 12 downTo 0) {
            delay(25)
            pointer(MotionEvent.ACTION_MOVE, from + width * .5f * i / 12, y, down)
        }
        pointer(MotionEvent.ACTION_UP, from, y, down)
        delay(350)
    }
    try {
        main { activity.setContent { SirKnoteTheme { Workspace(vm, 0) } } }
        stage = "notes older/newer and stable order after editing"
        tap("Middle note")
        main { vm.notes.edit(fixtures[1].id) { it.copy(body = "Edited before the first swipe") } }
        cancelSwipe("note-preview-cancel")
        check(vm.notes.ui.value.editor == fixtures[1].id) { "Pulling back changed notes" }
        swipe(false, vertical = 500f)
        check(vm.notes.ui.value.editor == fixtures[1].id) { "A vertical gesture navigated away" }
        swipe(false)
        await { vm.notes.ui.value.editor == fixtures[2].id }
        main { vm.notes.edit(fixtures[2].id) { it.copy(body = "Edited old text") } }
        swipe(true)
        await { vm.notes.ui.value.editor == fixtures[1].id }
        swipe(false)
        await { vm.notes.ui.value.editor == fixtures[2].id }
        swipe(false)
        check(vm.notes.ui.value.editor == fixtures[2].id)
        swipe(true); swipe(true)
        await { vm.notes.ui.value.editor == fixtures[0].id }
        stage = "left boundary creates general list from shopping"
        swipe(true)
        await { vm.notes.ui.value.openNote?.let { it.id !in fixtures.map { f -> f.id } && it.checklist && it.listKind == "plain" } == true }
        val blank = vm.notes.ui.value.editor!!
        label("Switch to note")
        await { activity.window.decorView.rootWindowInsets?.isVisible(android.view.WindowInsets.Type.ime()) == true }
        delay(500) // Insets report visibility at the start of the keyboard animation.
        capture("blank-list-keyboard")
        stage = "blank conversion preserves identity and color and focuses text"
        main { vm.notes.metadata(blank) { it.copy(color = starterTags[1].color) } }
        tap("Switch to note")
        await { vm.notes.ui.value.openNote?.let { it.id == blank && !it.checklist && it.color == starterTags[1].color } == true }
        label("Switch to list"); node { it.isEditable && it.isFocused }
        await { activity.window.decorView.rootWindowInsets?.isVisible(android.view.WindowInsets.Type.ime()) == true }
        delay(500)
        capture("blank-note-keyboard")
        tap("Switch to list")
        await { vm.notes.ui.value.openNote!!.checklist }
        node { it.isEditable && it.isFocused }
        stage = "leaving blank removes it and returning to newer creates correct type"
        swipe(false, y = bounds(label("Switch to note")).exactCenterY() + 65)
        await { vm.notes.ui.value.editor == fixtures[0].id }
        check(vm.notes.ui.value.notes.none { it.id == blank })
        main { vm.notes.open(fixtures[2].id) }
        swipe(true); swipe(true); swipe(true)
        await { vm.notes.ui.value.openNote?.let { !it.hasContent && !it.checklist } == true }
        val textBlank = vm.notes.ui.value.editor!!
        label("Switch to list")
        setFocused("Keep this new note")
        main { vm.notes.swapBlank(textBlank) }
        check(!vm.notes.ui.value.openNote!!.checklist)
        stage = "immediate colors, clearing, Undo and persistence"
        tap("Edit tags")
        tap("Note color 3")
        await { vm.notes.ui.value.openNote!!.color == starterTags[2].color }
        capture("color-picker")
        tap("No note color")
        check(vm.notes.ui.value.openNote!!.color == null)
        sendKeyDownUpSync(KeyEvent.KEYCODE_BACK); delay(300)
        tap("Undo")
        check(vm.notes.ui.value.openNote!!.color == starterTags[2].color)
        await { NoteStore(context).use { it.load().first.find { n -> n.id == textBlank }?.color == starterTags[2].color } }
        tap("Save and return to notes")
        capture("colored-overview")
        stage = "chat swipes retain drafts and oldest boundary"
        main { vm.showTab(WorkspaceTab.CHAT); vm.writeDraft("Newest draft") }
        cancelSwipe("chat-preview-cancel")
        check(vm.ui.value.current == chats.last() && vm.ui.value.draft == "Newest draft")
        swipe(false)
        await { vm.ui.value.current == chats[1] && !vm.ui.value.busy }
        main { vm.writeDraft("Middle draft") }
        swipe(false)
        await { vm.ui.value.current == chats[0] && !vm.ui.value.busy }
        swipe(false)
        check(vm.ui.value.current == chats[0])
        swipe(true)
        await { vm.ui.value.current == chats[1] && vm.ui.value.draft == "Middle draft" }
        swipe(true)
        await { vm.ui.value.current == chats[2] && vm.ui.value.draft == "Newest draft" }
        stage = "horizontal code scrolling does not switch chat"
        capture("populated-chat-button")
        val code = bounds(node { it.text?.contains("wide code") == true })
        swipe(true, code.exactCenterY())
        check(vm.ui.value.current == chats[2])
        stage = "left boundary opens blank chat and right returns to latest"
        swipe(true, y = code.bottom + 130f)
        await { vm.ui.value.current == null && !vm.ui.value.busy }
        main { vm.writeDraft("Blank draft") }
        swipe(true)
        check(vm.ui.value.current == null && vm.ui.value.draft == "Blank draft")
        swipe(false)
        await { vm.ui.value.current == chats[2] && vm.ui.value.draft == "Newest draft" }
        swipe(true)
        await { vm.ui.value.current == null && vm.ui.value.draft == "Blank draft" }
        capture("new-chat")
    } catch (e: Throwable) {
        capture("failure")
        throw IllegalStateException("Swipe check failed during $stage", e)
    } finally { main { activity.finish(); models.clear() } }
}
