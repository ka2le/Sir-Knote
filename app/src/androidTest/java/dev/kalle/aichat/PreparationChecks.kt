package dev.kalle.aichat

import android.app.Application
import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.ViewModelStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/** Check the real collectors and Compose effect; no weights or remote requests. */
internal fun Instrumentation.preparationChecks(isolated: Context) = runBlocking {
    suspend fun main(block: () -> Unit) = withContext(Dispatchers.Main) { block() }
    val note = Note(checklist = false, title = "Timing fixture", body = "Some note text", revision = 1, taggedRevision = 1,
        summary = "Timing fixture · Some note text", summaryRevision = 1)
    NoteStore(isolated).use { it.write(listOf(NoteChange(note.id, note)), emptyList()) }
    isolated.getSharedPreferences("chat", 0).edit()
        .putString("uri", Uri.fromFile(File(isolated.filesDir, "missing.litertlm")).toString())
        .putString("name", "Timing fixture").putString("workspaceTab", "NOTES").commit()
    val app = object : Application() { init { attachBaseContext(isolated) } }
    val holder = ViewModelStore()
    lateinit var vm: ChatViewModel
    main { vm = ChatViewModel(app); holder.put("timing", vm); vm.foreground() }
    try {
        withTimeout(10000) { vm.notes.ui.first { it.ready }; vm.ui.first { !it.busy } }
        fun hasModelWork(): Boolean {
            val snapshot = vm.diagnostics.ledger.snapshot()
            return snapshot.totals.any { it.category in setOf("Model load", "Prompt warmup", "Page prefill", "Draft prefill", "Note tagging") } ||
                snapshot.running.isNotEmpty()
        }
        delay(PREPARATION_SETTLE_MS + 300)
        check(!hasModelWork()) { "The Notes overview warmed a model" }
        main { vm.notes.open(note.id) }
        delay(300)
        main { vm.notes.leave() }
        delay(PREPARATION_SETTLE_MS + 300)
        check(!hasModelWork()) { "A quick note visit started prefill" }
        main { vm.showTab(WorkspaceTab.CHAT); vm.writeDraft("Unfinished message") }
        delay(300)
        main { vm.showTab(WorkspaceTab.NOTES) }
        delay(PREPARATION_SETTLE_MS + 300)
        check(!hasModelWork()) { "A quick chat visit started warmup or draft prefill" }
        main { vm.notes.edit(note.id) { it.copy(body = "Edited text awaiting tags") } }
        delay(300)
        main { vm.background() }
        delay(PREPARATION_SETTLE_MS + 300)
        check(!hasModelWork()) { "Pending note tagging started after backgrounding" }
        main { vm.foreground(); vm.notes.open(note.id) }
        delay(300)
        check(!hasModelWork()) { "Page preparation started before settling" }
        withTimeout(7000) {
            while (vm.diagnostics.ledger.snapshot().totals.none { it.category == "Model load" }) delay(25)
        }
        check(vm.diagnostics.ledger.snapshot().totals.single { it.category == "Model load" }.calls == 1L)
        main { vm.showTab(WorkspaceTab.CHAT); vm.writeDraft("Stable autocomplete draft") }
        delay(100) // Draft preparation exists and is still in its settling delay.
        withContext(Dispatchers.Main) { vm.complete("Stable autocomplete draft", StopRequest()) }
        check(vm.diagnostics.ledger.snapshot().totals.any { it.category == "Autocomplete" && it.calls == 1L }) {
            "A pending draft prefill suppressed autocomplete instead of allowing it to queue"
        }
    } finally { main { holder.clear() } }

    val calls = CopyOnWriteArrayList<String>()
    val input = mutableStateOf("")
    val shown = mutableStateOf(true)
    val candidates = mutableStateOf(emptyList<String>())
    val complete: Complete = { value, _ -> calls += value; null }
    val activity = startActivitySync(Intent(targetContext, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
    try {
        main {
            activity.setContent {
                SirKnoteTheme {
                    if (shown.value) CompletionStrip(input.value, candidates.value, complete) { }
                }
            }
            input.value = "First draft"
        }
        delay(300)
        main { input.value = "Latest draft" }
        delay(1000)
        check(calls.isEmpty()) { "Autocomplete ran before the typing pause" }
        withTimeout(7000) { while (calls.isEmpty()) delay(25) }
        check(calls.toList() == listOf("Latest draft")) { "Autocomplete used an obsolete draft: $calls" }
        main { input.value = "Quick open" }
        delay(300)
        main { shown.value = false }
        delay(PREPARATION_SETTLE_MS + 300)
        check(calls.size == 1) { "Closing the editor left a completion scheduled" }
        main { input.value = "Saved"; candidates.value = listOf("Saved matching text"); shown.value = true }
        delay(PREPARATION_SETTLE_MS + 300)
        check(calls.size == 1) { "Saved-text candidates unnecessarily called the model" }
    } finally { main { activity.finish() } }
}
