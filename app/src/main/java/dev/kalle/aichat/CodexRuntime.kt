package dev.kalle.aichat

import android.net.Uri
import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal val codexModel = ModelFile(Uri.parse("codex://chatgpt"), "Codex", false)

internal suspend fun CloudWorkbench.infer(turns: List<Turn>, question: String, system: String, stop: StopRequest,
                                         status: (String) -> Unit, text: (String) -> Unit, allowEmpty: Boolean = false,
                                         continueInBackground: Boolean = false, thinking: (String) -> Unit = {}): Result = withContext(Dispatchers.Main.immediate) {
    stop.check()
    val current = state.value
    check(current.modelReady) { "Continue with ChatGPT and choose an available model in Settings → Codex." }
    val history = turns.filter { it.answer.isNotBlank() }.takeLast(32).flatMap {
        listOf(CloudMessage("user", it.question), CloudMessage("assistant", it.answer))
    } + CloudMessage("user", question)
    val start = SystemClock.elapsedRealtime()
    var first: Long? = null
    stop.listen { this@infer.stop() }
    try {
        status("Codex is working…")
        val answer = generate(current.active, current.model, history, system, allowEmpty = allowEmpty,
            continueInBackground = continueInBackground, onThinking = thinking) { snapshot ->
            if (first == null && snapshot.isNotBlank()) first = SystemClock.elapsedRealtime()
            text(snapshot)
        }
        stop.check()
        val done = SystemClock.elapsedRealtime()
        val initial = first ?: done
        Result(answer, Metrics(null, null, null, null, initial - start, done - initial, done - start), false)
    } finally { stop.listen(null) }
}
