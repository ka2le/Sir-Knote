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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import java.io.File
import java.io.FileInputStream

/** Real editor interactions with isolated notes and no inference or remote account. */
internal fun Instrumentation.timestampedListChecks(context: Context, large: Boolean) = runBlocking {
    suspend fun main(block: () -> Unit) = withContext(Dispatchers.Main) { block() }
    val first = CheckItem(text = "An evening walk through the neighbourhood")
    val second = CheckItem(text = "Morning coffee and a few thoughts for tomorrow")
    val fixture = Note(checklist = true, title = "Walks and everyday observations", tags = setOf("Work"),
        summary = "Diary · Everyday observations", items = listOf(first, second))
    NoteStore(context).use { it.write(listOf(NoteChange(fixture.id, fixture)), emptyList()) }
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    val engine = Inference(context)
    val controller = withContext(Dispatchers.Main) { NotesController(context, scope, engine) }
    controller.ui.first { it.ready }
    main { controller.open(fixture.id) }
    val activity = startActivitySync(Intent(targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
    val output = File(targetContext.getExternalFilesDir(null), "timestamped-${if (large) "large" else "normal"}").apply { mkdirs() }
    var aiRequests = 0
    var stage = "rendering"
    fun note() = controller.ui.value.openNote!!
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
    suspend fun tapNode(field: AccessibilityNodeInfo) {
        val rect = Rect().also(field::getBoundsInScreen)
        val time = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) MotionEvent.obtain(time,
            SystemClock.uptimeMillis(), action, rect.exactCenterX(), rect.exactCenterY(), 0).also { sendPointerSync(it); it.recycle() }
        delay(300)
    }
    suspend fun tap(text: String) = tapNode(label(text))
    suspend fun hideKeyboard() {
        main { activity.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
            .hideSoftInputFromWindow(activity.window.decorView.windowToken, 0) }
        delay(350)
    }
    suspend fun change(field: AccessibilityNodeInfo, text: String) {
        tapNode(field)
        check(field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }))
        delay(200)
    }
    fun capture(name: String) {
        waitForIdleSync()
        uiAutomation.executeShellCommand("screencap -p").use { descriptor ->
            FileInputStream(descriptor.fileDescriptor).use { input -> File(output, "$name.png").outputStream().use { input.copyTo(it) } }
        }
    }
    try {
        main { activity.setContent { SirKnoteTheme {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, if (large) 1.3f else 1f)) {
                NotesScreen(controller, false, {}, null, {}, { aiRequests++ }, { _, _ -> null }, {})
            }
        } } }
        stage = "pen and shared type picker"
        val pen = label("Edit list")
        val title = node { it.isEditable && it.text?.toString() == fixture.title }
        val penRect = Rect().also(pen::getBoundsInScreen)
        val titleRect = Rect().also(title::getBoundsInScreen)
        check(penRect.left >= titleRect.right && penRect.top < titleRect.bottom)
        tapNode(pen); label("List type"); label("Tags"); capture("list-editor")
        val before = System.currentTimeMillis()
        tap("Time stamped")
        controller.ui.first { it.openNote?.effectiveKind() == TimestampedList.KIND }
        check(note().items.all { it.timestamp!! in before..System.currentTimeMillis() })
        sendKeyDownUpSync(KeyEvent.KEYCODE_BACK); label("Sort oldest first")
        delay(400); capture("timestamped")
        stage = "tags open the same editor"
        tapNode(node { it.actionList.any { action -> action.label?.toString() == "Edit tags and list type" } })
        label("List type"); label("Time stamped"); sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        stage = "inline date and time editing"
        val initialDate = TimestampedList.display(note().items.first()).substringBefore(' ')
        val initialTime = TimestampedList.display(note().items.first()).substringAfter(' ')
        change(node { it.isEditable && it.text?.toString() == initialDate }, "2026-01-01")
        change(node { it.isEditable && it.text?.toString() == initialTime }, "00:01")
        change(node { it.isEditable && it.text?.toString() == initialDate }, "2025-12-31")
        change(node { it.isEditable && it.text?.toString() == initialTime }, "23:59")
        check(TimestampedList.display(note().items[0]) == "2026-01-01 00:01")
        check(TimestampedList.display(note().items[1]) == "2025-12-31 23:59")
        capture("editing-keyboard")
        hideKeyboard()
        stage = "oldest-first sort without AI and Undo/Redo"
        tap("Sort oldest first")
        check(note().items.map { it.id } == listOf(second.id, first.id))
        check(aiRequests == 0)
        main { controller.undo() }; check(note().items.map { it.id } == listOf(first.id, second.id))
        main { controller.redo() }; check(note().items.map { it.id } == listOf(second.id, first.id))
        delay(350); capture("sorted")
        stage = "Enter assigns now and focuses the new entry"
        val entry = node { it.isEditable && it.text?.toString() == second.text }
        tapNode(entry)
        node { it.isEditable && it.isFocused }.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, second.text.length)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, second.text.length)
        })
        val entered = System.currentTimeMillis()
        sendKeyDownUpSync(KeyEvent.KEYCODE_ENTER)
        controller.ui.first { it.openNote?.items?.size == 3 }
        check(note().items[1].timestamp!! in entered..System.currentTimeMillis())
        node { it.isEditable && it.isFocused && it.text.isNullOrEmpty() }
        capture("new-entry-keyboard")
        hideKeyboard()
        stage = "invalid drafts survive navigation and reload"
        change(node { it.isEditable && it.text?.toString() == "2025-12-31" }, "2025-")
        check(note().items.first().timestampDraft == "2025- 23:59")
        capture("date-draft")
        hideKeyboard()
        main { controller.back(); controller.open(fixture.id) }
        label("2025-")
        check(note().items.first().timestampDraft == "2025- 23:59")
        change(node { it.isEditable && it.text?.toString() == "2025-" }, "2025-12-31")
        check(note().items.first().timestampDraft == null)
        hideKeyboard()
        main { controller.checkpointVersions() }
        NoteStore(context).use { store -> check(store.load().first.single { it.id == fixture.id }.items == note().items) }
        delay(350); capture("saved")
        stage = "the same pen on ordinary text notes"
        main { controller.edit(fixture.id) { it.copy(checklist = false, listKind = "plain", items = emptyList(), body = "A regular note uses the same title-row pen for tags and color.") } }
        label("Edit note"); capture("note-editor-pen")
        tap("Edit note"); label("Tags"); label("Color"); tap("App")
        check("App" in note().tags)
        capture("note-tags-from-pen")
        sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        tapNode(node { it.actionList.any { action -> action.label?.toString() == "Edit tags" } })
        label("Tags"); sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        stage = "the same pen on system prompts beside the existing reset"
        val prompt = mutableStateOf(PromptSettings(context).note(PromptTemplate.CHAT).let {
            it.copy(title = "Replies with practical examples and useful details", body = it.body + "\nPrefer concrete examples.")
        })
        main { activity.setContent { SirKnoteTheme {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, if (large) 1.3f else 1f)) {
                Column(Modifier.fillMaxSize().background(Night).windowInsetsPadding(WindowInsets.safeDrawing).imePadding()) {
                    PromptEditor(prompt.value, starterTags, preview = { error("No inference in this fixture") }, requests = emptyMap(),
                        leave = {}, change = { prompt.value = it }, reset = {}, addTag = { _, _ -> null })
                }
            }
        } } }
        label("Edit system prompt"); label("Reset ${prompt.value.heading}"); capture("prompt-editor-pen")
        tap("Edit system prompt"); label("System prompt"); label("Tags"); tap("Work")
        check("Work" in prompt.value.tags)
        capture("prompt-tags-from-pen")
        sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        tapNode(node { it.actionList.any { action -> action.label?.toString() == "Edit tags" } })
        label("System prompt"); label("Tags"); sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
    } catch (e: Throwable) {
        runCatching { capture("failure") }
        File(output, "failure.txt").writeText("Stage: $stage\n" + nodes().joinToString("\n") {
            "editable=${it.isEditable} focused=${it.isFocused} text=${it.text} description=${it.contentDescription}"
        })
        throw AssertionError("Timestamped list checks failed while $stage", e)
    } finally { main { controller.close(); activity.finish() }; scope.cancel(); engine.release() }
}
