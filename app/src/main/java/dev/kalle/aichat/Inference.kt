package dev.kalle.aichat

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.google.ai.edge.litertlm.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.update
import java.io.Closeable

internal enum class PromptMode(val template: PromptTemplate, val limit: Int) {
    CHAT(PromptTemplate.CHAT, 768), TAGS(PromptTemplate.TAGS, 512),
    PLAYGROUND(PromptTemplate.PLAYGROUND, 640), COMPLETE(PromptTemplate.COMPLETE, 40),
    TASK(PromptTemplate.TASK, 1400), ASK(PromptTemplate.ASK, 1400), SORT(PromptTemplate.SORT, 4096),
    FOLLOW_UP(PromptTemplate.FOLLOW_UP, 96);
    val system get() = template.system
}
internal const val WINDOW = 28 * 1024
private val threads get() = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)

internal class StopRequest {
    @Volatile var stopped = false
        private set
    private var cancel: (() -> Unit)? = null
    @Synchronized fun stop() {
        stopped = true
        cancel?.invoke()
    }
    @Synchronized fun listen(action: (() -> Unit)?) {
        cancel = action
        if (stopped) action?.invoke()
    }
    fun check() { check(!stopped) { "Stopped" } }
}

internal fun isContextLimit(error: Throwable): Boolean {
    val message = error.message.orEmpty()
    return listOf("context window is full", "RESOURCE_EXHAUSTED", "maximum number of tokens",
        "too long for the model context").any { message.contains(it, ignoreCase = true) }
}

internal data class Rates(val prefill: Double?, val decode: Double?, val input: Int?, val output: Int?, val limited: Boolean)
internal data class Result(val answer: String, val metrics: Metrics, val limited: Boolean)
internal data class PagePrefillTarget(val model: ModelFile, val prefix: String, val systems: Map<PromptMode, String>)
internal data class PairText(val user: String, val assistant: String)

internal object GgufNative {
    init { System.loadLibrary("aichat") }
    external fun open(path: ByteArray, threads: Int, window: Int = WINDOW, draft: ByteArray? = null,
                      draftTokens: Int = DEFAULT_MTP_DRAFT_TOKENS): Long
    external fun warm(handle: Long, system: ByteArray, slot: Int, limit: Int, callback: GgufStream)
    external fun generate(handle: Long, messages: Array<ByteArray>, limit: Int, classify: Boolean, callback: GgufStream, grammar: ByteArray? = null,
                          followUp: Boolean = false): DoubleArray
    external fun close(handle: Long)
}
internal class GgufStream(private val stop: StopRequest, private val text: (String) -> Unit) {
    @Suppress("unused") fun isStopped() = stop.stopped
    @Suppress("unused") fun onText(bytes: ByteArray) = text(bytes.decodeToString())
}

internal interface Loaded : Closeable {
    suspend fun warm(mode: PromptMode, system: String, stop: StopRequest)
    suspend fun run(history: List<PairText>, question: String, mode: PromptMode, system: String, stop: StopRequest, grammar: String?,
                    output: (String) -> Unit): Rates
}

private class Gguf(path: String, draftPath: String?, draftTokens: Int) : Loaded {
    private val handle = GgufNative.open(path.encodeToByteArray(), threads, draft = draftPath?.encodeToByteArray(), draftTokens = draftTokens)
    override suspend fun warm(mode: PromptMode, system: String, stop: StopRequest) =
        GgufNative.warm(handle, system.encodeToByteArray(), mode.ordinal, mode.limit, GgufStream(stop, {}))
    override suspend fun run(history: List<PairText>, question: String, mode: PromptMode, system: String, stop: StopRequest, grammar: String?,
                             output: (String) -> Unit): Rates {
        warm(mode, system, stop)
        val messages = buildList {
            add(system)
            history.forEach { add(it.user); add(it.assistant) }
            add(question)
        }.map(String::encodeToByteArray).toTypedArray()
        val m = GgufNative.generate(handle, messages, mode.limit, mode != PromptMode.CHAT, GgufStream(stop, output), grammar?.encodeToByteArray(),
            followUp = mode == PromptMode.FOLLOW_UP)
        return Rates(m[2].validRate(), m[3].validRate(), m[0].toInt(), m[1].toInt(), m[4] == 1.0)
    }
    override fun close() = GgufNative.close(handle)
}

internal fun Double.validRate() = takeIf { it.isFinite() && it > 0 }

internal class Inference(private val context: Context, private val cloud: CloudWorkbench? = null,
    private val diagnostics: BatteryDiagnostics? = null) {
    private val prompts = PromptSettings(context)
    val requests = kotlinx.coroutines.flow.MutableStateFlow<Map<PromptMode, ModelRequest>>(emptyMap())
    private val gate = Mutex()
    private var selected: ModelFile? = null
    private var access: ModelAccess? = null
    private var draftAccess: ModelAccess? = null
    private var engine: Loaded? = null

    private fun unload() {
        try { engine?.close() } finally {
            engine = null
            selected = null
            try { draftAccess?.close() } finally {
                draftAccess = null
                access?.close()
                access = null
            }
        }
    }
    suspend fun release() = withContext(Dispatchers.IO) { gate.withLock { unload() } }

    private fun load(model: ModelFile, stop: StopRequest, status: (String) -> Unit = {}) {
        stop.check()
        if (selected == model) return
        unload()
        status("Loading model…")
        val span = diagnostics?.ledger?.begin("Model load", "model required", model.diagnosticRuntime())
        span?.executing()
        try {
            val file = ModelAccess.open(context, model, stop, status).also { access = it }.file
            stop.check()
            NativeModelFiles.prepare(if (model.gguf) "libaichat.so" else "liblitert-lm.so")
            if (!model.gguf) NativeModelFiles.prepare("liblitertlm_jni.so")
            val draft = if (model.gguf && model.mtp && model.draftUri != null) {
                ModelAccess.open(context, ModelFile(model.draftUri, model.draftName ?: "MTP companion.gguf", true), stop, status)
                    .also { draftAccess = it }.file.absolutePath
            } else null
            engine = if (model.gguf) Gguf(file.absolutePath, draft, model.draftTokens) else Lite.open(file.absolutePath, stop, model.mtp)
            selected = model
            diagnostics?.ledger?.note("Local runtime", if (engine is Lite) "${(engine as Lite).backend} · MTP ${(engine as Lite).mtpEnabled}" else "llama.cpp CPU", "loaded", model.diagnosticRuntime())
            span?.finish()
        } catch (e: Throwable) { span?.finish(if (stop.stopped) "cancelled" else "failed"); unload(); throw e }
    }

    suspend fun warm(model: ModelFile, mode: PromptMode, system: String, stop: StopRequest) = withContext(Dispatchers.IO) {
        if (model.uri.scheme == "codex") return@withContext
        diagnostics.measure("Prompt warmup", mode.name, model.diagnosticRuntime(), stop) { span -> gate.withLock {
            span?.executing()
            load(model, stop)
            checkNotNull(engine).warm(mode, system, stop)
            stop.check()
        } }
    }

    suspend fun prefillDraft(target: DraftPrefillTarget, stop: StopRequest): DraftPrefillResult? = withContext(Dispatchers.IO) {
        if (target.model.gguf || target.model.uri.scheme == "codex") return@withContext null
        diagnostics.measure("Draft prefill", if (target.suggested) "suggested follow-up" else "typing chat draft", target.model.diagnosticRuntime(), stop) { span -> gate.withLock {
            span?.executing()
            stop.check()
            load(target.model, stop)
            checkNotNull(engine as? Lite).prefillDraft(target.turns.filter { it.answer.isNotBlank() }.takeLast(64)
                .map { PairText(it.question, it.answer) }, target.input.trim(), target.system, target.suggested, stop)
        } }
    }

    suspend fun prefillPage(target: PagePrefillTarget, stop: StopRequest): Map<PromptMode, DraftPrefillResult> = withContext(Dispatchers.IO) {
        if (target.model.gguf || target.model.uri.scheme == "codex") return@withContext emptyMap()
        diagnostics.measure("Page prefill", "viewing or editing note", target.model.diagnosticRuntime(), stop) { span -> gate.withLock {
            span?.executing()
            stop.check()
            load(target.model, stop)
            target.systems.mapValues { (mode, system) ->
                stop.check()
                checkNotNull(engine as? Lite).prefillPage(mode, system, target.prefix, stop)
            }
        } }
    }

    suspend fun pruneCaches() = withContext(Dispatchers.IO) {
        // No event when there is no LiteRT engine to maintain.
        if (engine is Lite) diagnostics.measure("Cache maintenance", "one-minute timer") { span -> gate.withLock {
            span?.executing(); (engine as? Lite)?.pruneCaches()
        } }
        Unit
    }

    suspend fun liteRuntimeInfo(): Triple<String, Boolean, Int>? = withContext(Dispatchers.IO) {
        gate.withLock { (engine as? Lite)?.let { Triple(it.backend, it.mtpEnabled, LiteNative.engineCount()) } }
    }

    suspend fun generate(model: ModelFile, turns: List<Turn>, question: String, stop: StopRequest,
                         status: (String) -> Unit, text: (String) -> Unit, mode: PromptMode = PromptMode.CHAT,
                         system: String = prompts.system(mode, emptyList()), grammar: String? = null,
                         followUpWarmup: FollowUpWarmup? = null, diagnosticReason: String = "request",
                         attachments: List<ChatAttachment> = emptyList(), thinking: (String) -> Unit = {}): Result = withContext(Dispatchers.IO) {
        val hasImages = attachments.any { it.needsVision } || turns.any { t -> t.answer.isNotBlank() && t.attachments.any { it.needsVision } }
        require(!hasImages || model.vision) { "Choose a LiteRT model with vision for this conversation's images." }
        val input = attachmentQuestion(context, question, attachments)
        val expandedTurns = turns.map { it.copy(question = attachmentQuestion(context, it.question, it.attachments), answer = chatReply(it.answer).answer) }
        val category = when (mode) {
            PromptMode.CHAT -> "Chat reply"
            PromptMode.TAGS -> "Note tagging"
            PromptMode.SORT -> "Shopping sort"
            PromptMode.COMPLETE -> "Autocomplete"
            PromptMode.FOLLOW_UP -> "Follow-up suggestion"
            PromptMode.PLAYGROUND -> "Experiment"
            PromptMode.TASK, PromptMode.ASK -> "AI action"
        }
        diagnostics.measure(category, diagnosticReason, model.diagnosticRuntime(), stop) { span ->
        val inspectedInput = if (turns.isEmpty()) question else buildString {
            turns.filter { it.answer.isNotBlank() }.takeLast(64).forEach { appendLine("User: ${it.question}\nAssistant: ${it.answer}\n") }
            append("User: $question")
        }
        fun recordRequest() = requests.update { it + (mode to ModelRequest(mode, system, inspectedInput, model.name)) }
        fun recordReply(result: Result) = requests.update { recorded ->
            val request = recorded[mode] ?: return@update recorded
            recorded + (mode to request.copy(answer = result.answer, limited = result.limited))
        }
        if (model.uri.scheme == "codex") return@measure gate.withLock {
            span?.executing()
            stop.check()
            recordRequest()
            checkNotNull(cloud) { "Open Codex settings and continue with ChatGPT." }.infer(expandedTurns, input, system, stop, status, text,
                allowEmpty = mode == PromptMode.TASK || mode == PromptMode.SORT,
                continueInBackground = mode == PromptMode.SORT, thinking = thinking).also {
                    recordReply(it); span?.tokens(it.metrics.inputTokens, it.metrics.outputTokens)
                }
        }
        gate.withLock { coroutineScope {
            span?.executing()
            stop.check()
            val start = SystemClock.elapsedRealtime()
            load(model, stop, status)
            stop.check()
            recordRequest()
            status("Preparing reply…")
            val history = expandedTurns.asSequence().filter { it.answer.isNotBlank() }.map { PairText(it.question, it.answer) }.toList().takeLast(64)
            var first: Long? = null
            var answer = ""
            val active = checkNotNull(engine)
            val streaming = java.util.concurrent.atomic.AtomicBoolean(true)
            var warming: Job? = null
            val publish: (String) -> Unit = { snapshot ->
                if (first == null && snapshot.isNotBlank()) first = SystemClock.elapsedRealtime()
                answer = snapshot
                text(snapshot)
                if (mode == PromptMode.CHAT && active is Lite && warming == null && followUpWarmup != null &&
                    !stop.stopped && !followUpWarmup.stop.stopped) {
                    warming = launch(Dispatchers.IO) {
                        try {
                            diagnostics.measure("Follow-up warmup", "chat reply streaming", model.diagnosticRuntime(), followUpWarmup.stop) { warm ->
                                warm?.executing()
                                active.warm(PromptMode.FOLLOW_UP, followUpWarmup.system, followUpWarmup.stop)
                            }
                            Log.d("AIChatCache", "Follow-up prompt/history prewarm finished; main streaming=${streaming.get()}")
                        } catch (_: Exception) { followUpWarmup.stop.stop() }
                    }
                }
            }
            val rates = if (hasImages) {
                check(active is Lite) { "This runtime cannot read images." }
                active.runImages(context, turns.filter { it.answer.isNotBlank() }.takeLast(64), question, attachments, system, stop, publish)
            } else active.run(history, input, mode, system, stop, grammar, publish)
            streaming.set(false)
            val done = SystemClock.elapsedRealtime()
            warming?.join()
            stop.check()
            check(answer.isNotBlank() || mode == PromptMode.TASK || mode == PromptMode.SORT) { "The model returned an empty reply." }
            val firstText = first ?: done
            Result(answer, Metrics(rates.prefill, rates.decode, rates.input, rates.output,
                firstText - start, done - firstText, done - start), rates.limited).also {
                    recordReply(it); span?.tokens(rates.input, rates.output)
                }
        } }
        }
    }
}
