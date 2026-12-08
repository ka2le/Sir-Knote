package dev.kalle.aichat

import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import java.io.File

internal fun Instrumentation.thinkingChecks(context: Context) = runBlocking {
    // Upgrade an existing v2 database without losing its messages or attachments.
    val path = context.getDatabasePath("chats.db").apply { parentFile!!.mkdirs() }
    SQLiteDatabase.openOrCreateDatabase(path, null).use { db ->
        db.execSQL("CREATE TABLE chat(id INTEGER PRIMARY KEY, title TEXT NOT NULL, updated INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE turn(id INTEGER PRIMARY KEY, chat_id INTEGER NOT NULL REFERENCES chat(id) ON DELETE CASCADE, question TEXT NOT NULL, answer TEXT NOT NULL DEFAULT '', state TEXT NOT NULL DEFAULT 'interrupted', model TEXT NOT NULL, metrics TEXT, attachments TEXT NOT NULL DEFAULT '[]')")
        db.execSQL("INSERT INTO chat VALUES(1,'Existing conversation',1)")
        db.execSQL("INSERT INTO turn(id,chat_id,question,answer,state,model) VALUES(1,1,'Question','Existing answer','complete','Fixture')")
        db.version = 2
    }
    ChatStore(context).use { store ->
        check(store.turns(1).single().let { it.answer == "Existing answer" && it.thinking.isEmpty() })
        store.finish(1, "42", "complete", "Fixture", null, "Check the numbers.")
    }
    val saved = ChatStore(context).use { it.turns(1).single() }
    check(saved.thinking == "Check the numbers." && saved.answer == "42")

    val activity = startActivitySync(Intent(targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
    runOnMainSync {
        activity.setShowWhenLocked(true)
        activity.setTurnScreenOn(true)
        activity.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }
    val state = mutableStateOf(ChatUi(null, false, current = 1, turns = listOf(saved), running = 1,
        busy = true, liveThinking = saved.thinking))
    val compact = mutableStateOf(false)
    val list = LazyListState()
    suspend fun main(block: () -> Unit) = withContext(Dispatchers.Main) { block() }
    fun nodes(node: AccessibilityNodeInfo?): List<AccessibilityNodeInfo> = if (node == null) emptyList() else
        listOf(node) + (0 until node.childCount).flatMap { nodes(node.getChild(it)) }
    fun visible(text: String) = nodes(uiAutomation.rootInActiveWindow).any { it.text?.toString()?.contains(text) == true }
    suspend fun await(test: () -> Boolean) = withTimeout(5000) { while (!test()) delay(60) }
    suspend fun toggle() {
        await { nodes(uiAutomation.rootInActiveWindow).any { it.isClickable && it.stateDescription != null } }
        check(nodes(uiAutomation.rootInActiveWindow).first { it.isClickable && it.stateDescription != null }
            .performAction(AccessibilityNodeInfo.ACTION_CLICK))
        waitForIdleSync()
    }
    fun screenshot(name: String) {
        waitForIdleSync()
        android.os.SystemClock.sleep(200)
        uiAutomation.takeScreenshot()?.let { bitmap ->
            File(targetContext.cacheDir, name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
    var stage = "render collapsed thinking"
    try {
        main { activity.setContent { SirKnoteTheme {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, if (compact.value) 1.4f else 1f)) {
                ChatTranscript(state.value, Modifier.widthIn(max = if (compact.value) 320.dp else 600.dp).fillMaxSize(), list = list)
            }
        } } }
        await { visible("Thinking") }
        check(!visible("Check the numbers."))
        screenshot("thinking-collapsed.png")
        stage = "expand thinking"
        toggle()
        await { visible("Check the numbers.") }
        main { state.value = state.value.copy(liveThinking = "Check the numbers.\n\nCompare both totals.") }
        await { visible("Compare both totals.") }
        screenshot("thinking-expanded.png")
        stage = "retain scroll while thinking streams"
        // Expanding must stop auto-follow before a long streamed update arrives.
        main { state.value = state.value.copy(liveThinking = state.value.liveThinking + "\n\nMore detail.".repeat(60)) }
        delay(300)
        val offset = withContext(Dispatchers.Main) { list.firstVisibleItemScrollOffset }
        check(offset == 0) { "Expanding thinking jumped to its bottom: $offset" }
        toggle()
        await { !visible("Compare both totals.") }
        stage = "retain collapse on completion"
        main { state.value = state.value.copy(running = null, busy = false) }
        await { visible("Thoughts") && visible("42") }
        check(!visible("Check the numbers."))
        toggle()
        await { visible("Check the numbers.") }
        stage = "retain expansion in compact layout"
        main { compact.value = true }
        await { visible("Check the numbers.") && visible("42") }
        screenshot("thinking-compact.png")
        toggle()
        await { !visible("Check the numbers.") && visible("42") }
    } catch (failure: Throwable) {
        screenshot("thinking-failed.png")
        throw IllegalStateException("Thinking check failed at $stage", failure)
    } finally { main { activity.finish() } }
}
