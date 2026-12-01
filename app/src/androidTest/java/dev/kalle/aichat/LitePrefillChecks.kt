package dev.kalle.aichat

import android.app.Instrumentation
import android.net.Uri
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withTimeout

/** Real LiteRT/MTP with synthetic requests; controller writes use an isolated fixture store. */
internal fun Instrumentation.litePrefillChecks(uri: String?, isolate: (File) -> android.content.Context) = runBlocking {
    val prefs = targetContext.getSharedPreferences("chat", 0)
    val modelUri = uri ?: requireNotNull(prefs.getString("uri", null)) { "Select a LiteRT model on the phone first." }
    require(!modelUri.endsWith(".gguf")) { "These checks require a LiteRT bundle." }
    val model = ModelFile(Uri.parse(modelUri), "LiteRT prefill checks", false, mtp = true)
    val inference = Inference(targetContext)
    val rows = JSONArray()
    val file = File(targetContext.cacheDir, "lite-prefill-checks.json")
    fun status(message: String) { sendStatus(1, android.os.Bundle().apply { putString("stream", "\n$message\n") }) }
    val system = "Answer the user's question directly and briefly. Use the supplied conversation."
    val history = listOf(Turn(101, "My project codename is Cedar. I am building a notes app. ".repeat(30),
        "Understood.", "complete", "Fixture", null))
    fun target(text: String, suggested: Boolean = false, turns: List<Turn> = history, prompt: String = system) =
        DraftPrefillTarget(91, turns, model, prompt, text, suggested)
    fun record(name: String, result: DraftPrefillResult) {
        rows.put(JSONObject().put("case", name).put("history_tokens", result.historyTokens).put("draft_tokens", result.draftTokens)
            .put("checkpoint_reused", result.checkpointReused).put("appended", result.appended).put("ready", result.readyToDecode))
        file.writeText(rows.toString(2))
    }
    suspend fun prepare(name: String, input: DraftPrefillTarget): DraftPrefillResult {
        status("RUN $name")
        return requireNotNull(inference.prefillDraft(input, StopRequest())).also { record(name, it) }
    }
    suspend fun answer(question: String, turns: List<Turn> = history, prompt: String = system): Result =
        inference.generate(model, turns, question, StopRequest(), {}, {}, system = prompt)
    try {
        val suggestion = "Which codename did I give you? Answer with just the name."
        val suggested = prepare("suggested question", target(suggestion, true))
        check(suggested.historyTokens > 0 && suggested.readyToDecode)
        val runtime = requireNotNull(inference.liteRuntimeInfo())
        check(runtime.second && runtime.third == 1) { "Expected one engine and enabled MTP, got $runtime" }
        status("RUNTIME ${runtime.first}, MTP=${runtime.second}, engines=${runtime.third}")
        val sent = answer(suggestion)
        check(sent.answer.contains("Cedar", true)) { sent.answer }
        check(sent.metrics.inputTokens == 0) { "Sending an unchanged suggestion reprocessed ${sent.metrics.inputTokens} tokens" }
        check(sent.metrics.prefillRate == null) { "A prepared suggestion reported a stale prefill rate: ${sent.metrics.prefillRate}" }
        rows.put(JSONObject().put("case", "send suggested question").put("answer", sent.answer)
            .put("fresh_input_tokens", sent.metrics.inputTokens).put("decode_tps", sent.metrics.generationRate)
            .put("prefill_tps", sent.metrics.prefillRate ?: JSONObject.NULL)
            .put("time_to_first_text_ms", sent.metrics.prepMs).put("total_ms", sent.metrics.totalMs))

        val typed = prepare("typing", target("Which"))
        check(typed.historyTokens == 0 && typed.checkpointReused)
        val appended = prepare("append words", target("Which codename did I give you? Answer with just the name."))
        check(appended.historyTokens == 0 && appended.checkpointReused && appended.appended)
        val replacementText = "What kind of app am I building? Answer briefly."
        val replacement = prepare("replace all text", target(replacementText))
        check(replacement.historyTokens == 0 && replacement.checkpointReused && !replacement.appended)
        val replaced = answer(replacementText)
        check(replaced.answer.contains("note", true)) { replaced.answer }
        check(requireNotNull(replaced.metrics.inputTokens) > 0 && requireNotNull(replaced.metrics.prefillRate) > 0)
        rows.put(JSONObject().put("case", "send replacement").put("answer", replaced.answer).put("fresh_input_tokens", replaced.metrics.inputTokens)
            .put("prefill_tps", replaced.metrics.prefillRate))

        val canceled = StopRequest().apply { stop() }
        check(runCatching { inference.prefillDraft(target("Discard this draft"), canceled) }.isFailure)
        val restored = prepare("after canceled preparation", target(suggestion, true))
        check(restored.historyTokens == 0 && restored.checkpointReused)
        val interrupted = StopRequest()
        check(runCatching {
            inference.generate(model, history, "Give me twenty ideas for my notes app.", interrupted, {}, { interrupted.stop() }, system = system)
        }.isFailure)
        val recovered = prepare("after canceled decode", target(suggestion, true))
        check(recovered.historyTokens == 0 && recovered.checkpointReused)
        check(answer(suggestion).answer.contains("Cedar", true))

        val extendedHistory = history + Turn(102, suggestion, "Cedar", "complete", "Fixture", null)
        val next = prepare("next conversation turn", target(replacementText, turns = extendedHistory))
        check(next.checkpointReused && next.historyTokens < suggested.historyTokens / 2) { "The whole conversation was recomputed: $next" }
        val changed = prepare("changed system prompt", target(suggestion, prompt = "$system Keep the response in English."))
        check(!changed.checkpointReused && changed.historyTokens > 0)

        status("RUN cold multi-chunk prefill measurement")
        val cold = answer(suggestion, prompt = "$system This is a fresh measurement request.")
        check(cold.answer.contains("Cedar", true)) { cold.answer }
        check(requireNotNull(cold.metrics.inputTokens) > 400)
        check(requireNotNull(cold.metrics.prefillRate) > 0)
        // Preparation is part of time to first text; rate must include every
        // history/body/suffix token, rather than measuring only the suffix.
        val measuredMs = cold.metrics.inputTokens * 1000.0 / cold.metrics.prefillRate
        check(measuredMs <= cold.metrics.prepMs + 2) { "Prefill timing exceeds time to first text: $measuredMs > ${cold.metrics.prepMs}" }
        rows.put(JSONObject().put("case", "cold multi-chunk prefill measurement").put("fresh_input_tokens", cold.metrics.inputTokens)
            .put("prefill_tps", cold.metrics.prefillRate).put("measured_preparation_ms", measuredMs)
            .put("time_to_first_text_ms", cold.metrics.prepMs))

        status("RUN retained note context")
        val document = Note(checklist = false, title = "Project", body = "The project codename is Cedar. ".repeat(60)).actionDocument(false)
        val pageTarget = PagePrefillTarget(model, document.promptPrefix(), mapOf(
            PromptMode.ASK to "Answer questions about the provided page briefly.",
            PromptMode.TASK to "Edit the provided page as requested. Return JSON fields."))
        val initialPage = inference.prefillPage(pageTarget, StopRequest())
        check(initialPage.values.all { it.historyTokens > 0 })
        inference.warm(model, PromptMode.TAGS, "Assign tags to notes.", StopRequest())
        val secondDocument = Note(checklist = false, title = "Other", body = "A different note.").actionDocument(false)
        inference.prefillPage(PagePrefillTarget(model, secondDocument.promptPrefix(),
            mapOf(PromptMode.ASK to pageTarget.systems.getValue(PromptMode.ASK))), StopRequest())
        val reopenedPage = inference.prefillPage(pageTarget, StopRequest())
        check(reopenedPage.values.all { it.inputTokens == 0 }) { "Reopening reprocessed note context: $reopenedPage" }
        val pageReply = inference.generate(model, emptyList(), document.prompt("What is the codename? Reply with just the name."),
            StopRequest(), {}, {}, PromptMode.ASK, pageTarget.systems.getValue(PromptMode.ASK))
        check(pageReply.answer.contains("Cedar", true)) { pageReply.answer }
        check(requireNotNull(pageReply.metrics.inputTokens) < 60) { "Page action reprocessed the note: ${pageReply.metrics}" }
        check(inference.prefillPage(pageTarget, StopRequest()).values.all { it.inputTokens == 0 })
        rows.put(JSONObject().put("case", "retained note context").put("fresh_action_tokens", pageReply.metrics.inputTokens)
            .put("reopened_tokens", reopenedPage.values.sumOf { it.inputTokens }).put("passed", true))

        check(inference.liteRuntimeInfo()?.third == 1)
        rows.put(JSONObject().put("case", "runtime").put("backend", runtime.first).put("mtp", true).put("engine_count", 1).put("passed", true))
        file.writeText(rows.toString(2))
        status("PASS LiteRT prepared suggestions, incremental typing, replacement, cancellation, history/prompt invalidation; one engine with MTP")
    } finally {
        inference.release()
        check(LiteNative.engineCount() == 0) { "LiteRT engine leaked after closing sessions" }
    }

    status("RUN automatic chat-controller prefill")
    val root = File(targetContext.cacheDir, "lite-prefill-vm-${newId()}").apply { mkdirs() }
    val context = isolate(root)
    val chatId = ChatStore(context).use { store ->
        val (chat, turn) = store.begin(null, history.single().question, "Fixture")
        store.finish(turn, history.single().answer, "complete", "Fixture", null)
        chat
    }
    context.getSharedPreferences("chat", 0).edit().putString("uri", modelUri).putString("name", model.name)
        .putBoolean("gguf", false).putBoolean("codex", false).putLong("chat", chatId).putString("workspaceTab", "CHAT").commit()
    PromptSettings(context).save(PromptTemplate.CHAT, PromptTemplate.CHAT.system + "\nAnswer briefly.")
    val app = object : android.app.Application() { init { attachBaseContext(context) } }
    val holder = androidx.lifecycle.ViewModelStore()
    val vm = withContext(Dispatchers.Main) { ChatViewModel(app).also { holder.put("fixture", it); it.foreground() } }
    try {
        val auto = withTimeout(120000) { vm.preparedDraft.first { it?.target?.suggested == true } }!!
        val proposed = auto.target.input
        check(proposed.isNotBlank())
        check(auto.result.readyToDecode && LiteNative.engineCount() == 1)
        withContext(Dispatchers.Main) { vm.send(proposed) }
        val sent = withTimeout(60000) { vm.ui.first { !it.busy && it.turns.size == 2 } }
        check(sent.turns.last().question == proposed && sent.turns.last().answer.isNotBlank())
        check(sent.turns.last().metrics?.inputTokens == 0 && sent.turns.last().metrics?.prefillRate == null)
        withContext(Dispatchers.Main) { vm.writeDraft("What kind of app") }
        val typed = withTimeout(60000) { vm.preparedDraft.first { it?.target?.input == "What kind of app" } }!!
        check(!typed.target.suggested)
        withContext(Dispatchers.Main) { vm.writeDraft("What kind of app are we building?") }
        val more = withTimeout(60000) { vm.preparedDraft.first { it?.target?.input == "What kind of app are we building?" } }!!
        check(more.result.checkpointReused && more.result.historyTokens == 0 && more.result.appended)
        withContext(Dispatchers.Main) { vm.writeDraft("What is the codename? Answer with just the name.") }
        val edited = withTimeout(60000) { vm.preparedDraft.first { it?.target?.input == "What is the codename? Answer with just the name." } }!!
        check(edited.result.checkpointReused && edited.result.historyTokens == 0 && !edited.result.appended)
        withContext(Dispatchers.Main) { vm.send(vm.ui.value.draft) }
        val replied = withTimeout(60000) { vm.ui.first { !it.busy && it.turns.size == 3 } }
        check(replied.turns.last().answer.contains("Cedar", true))
        check((replied.turns.last().metrics?.inputTokens ?: 9999) < 10)
        rows.put(JSONObject().put("case", "automatic controller prefill").put("suggestion_fresh_tokens", sent.turns[1].metrics?.inputTokens)
            .put("typed_history_tokens", more.result.historyTokens).put("edited_history_tokens", edited.result.historyTokens).put("passed", true))
        file.writeText(rows.toString(2))
        status("PASS automatic suggested-question and typed-draft preparation through ChatViewModel")
    } finally {
        withContext(Dispatchers.Main) { holder.clear() }
        withTimeout(30000) { while (LiteNative.engineCount() != 0) kotlinx.coroutines.delay(50) }
        root.deleteRecursively()
    }
}
