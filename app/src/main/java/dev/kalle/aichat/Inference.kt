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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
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
    val idleCache: RetainedCache<*, *>? get() = null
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
    val requests = MutableStateFlow<Map<PromptMode, ModelRequest>>(emptyMap())
    private val gate = Mutex()
    private var selected: ModelFile? = null
    private var access: ModelAccess? = null
    private var draftAccess: ModelAccess? = null
    private val loaded = MutableStateFlow<Loaded?>(null)
    private val engine get() = loaded.value
    private val preferences = context.getSharedPreferences("chat", 0)
    private val enabled = MutableStateFlow(preferences.getStringSet("prefixModels", null).orEmpty().toSet())
    val prefixModels: kotlinx.coroutines.flow.StateFlow<Set<String>> get() = enabled

    suspend fun setPrefix(model: ModelFile, on: Boolean, stop: StopRequest) = withContext(Dispatchers.IO) {
        gate.withLock {
            val id = model.prefixId
            if (on) {
                require(model.prefixCandidate)
                load(model, stop, disk = true)
                stop.check()
            } else {
                if (selected?.uri == model.uri && engine is DiskGemma) {
                    (engine as DiskGemma).discardSnapshots()
                    unload()
                }
                check(context.prefixFolder(model).deleteRecursively()) { "Could not delete the prompt cache." }
            }
            val ids = if (on) enabled.value + id else enabled.value - id
            preferences.edit().putStringSet("prefixModels", ids).apply()
            enabled.value = ids
        }
    }

    private fun unload() {
        try { engine?.close() } finally {
            loaded.value = null
            selected = null
            try { draftAccess?.close() } finally {
                draftAccess = null
                access?.close()
                access = null
            }
        }
    }
    suspend fun release() = withContext(Dispatchers.IO) { gate.withLock { unload() } }

    private var loadedWithVision = false
    private fun load(model: ModelFile, stop: StopRequest, status: (String) -> Unit = {}, disk: Boolean = false,
                     images: Boolean = false) {
        stop.check()
        if (selected == model && (engine is DiskGemma) == disk && (!images || loadedWithVision)) return
        unload()
        status("Loading model…")
        val span = diagnostics?.ledger?.begin("Model load", "model required", model.diagnosticRuntime())
        span?.executing()
        try {
            if (disk) {
                loaded.value = DiskGemma.open(context, model, stop)
                selected = model
                diagnostics?.ledger?.note("Local runtime", if ((engine as DiskGemma).sortingMtp)
                    "CPU · Gemma KV · sort MTP" else "CPU · Gemma KV · MTP off", "loaded", model.diagnosticRuntime())
                span?.finish()
                return
            }
            val opened = ModelAccess.open(context, model, stop, status).also { access = it }
            val file = opened.file
            stop.check()
            NativeModelFiles.prepare(if (model.gguf) "libaichat.so" else "liblitert-lm.so")
            if (!model.gguf) NativeModelFiles.prepare("liblitertlm_jni.so")
            val draft = if (model.gguf && model.mtp && model.draftUri != null) {
                ModelAccess.open(context, ModelFile(model.draftUri, model.draftName ?: "MTP companion.gguf", true), stop, status)
                    .also { draftAccess = it }.file.absolutePath
            } else null
            val packageInfo = specialistPackage(model.name)
            loadedWithVision = images || packageInfo == null
            loaded.value = if (model.gguf) Gguf(file.absolutePath, draft, model.draftTokens) else Lite.open(
                file.absolutePath, stop, model.mtp, loadSpecialists(context, model, opened, stop, status),
                includeVision = loadedWithVision, cache = if (packageInfo?.small == false) opened.weightCache() else null)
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

    suspend fun maintainCaches(): Nothing = loaded.collectLatest { active ->
        val cache = active?.idleCache ?: return@collectLatest
        cache.maintain {
            withContext(Dispatchers.IO) {
                diagnostics.measure("Cache maintenance", "one-minute timer") { span -> gate.withLock {
                    if (engine === active) {
                        span?.executing()
                        cache.prune()
                    }
                } }
            }
        }
    }

    suspend fun liteRuntimeInfo(): Triple<String, Boolean, Int>? = withContext(Dispatchers.IO) {
        gate.withLock { (engine as? Lite)?.let { Triple(it.backend, it.mtpEnabled, LiteNative.engineCount()) } }
    }

    suspend fun generate(model: ModelFile, turns: List<Turn>, question: String, stop: StopRequest,
                         status: (String) -> Unit, text: (String) -> Unit, mode: PromptMode = PromptMode.CHAT,
                         system: String = prompts.system(mode, emptyList()), grammar: String? = null,
                         followUpWarmup: FollowUpWarmup? = null, diagnosticReason: String = "request",
                         attachments: List<ChatAttachment> = emptyList(), promptEnd: Int = system.length,
                         thinking: (String) -> Unit = {}): Result = withContext(Dispatchers.IO) {
        val currentImages = attachments.any { it.needsVision }
        val selected = recentChatTurns(turns, model.uri.scheme == "codex", currentImages)
        val hasImages = currentImages || selected.any { t -> t.attachments.any { it.needsVision } }
        require(!hasImages || model.vision) { "Choose a LiteRT model with vision for this conversation's images." }
        val input = attachmentQuestion(question, attachments) { file -> file.readContent(true) { it.content(context) } }
        val recent = expandChatHistory(selected) { stop.check(); it.content(context) }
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
            selected.forEach { appendLine("User: ${it.question}\nAssistant: ${it.answer}\n") }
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
            checkNotNull(cloud) { "Open Codex settings and continue with ChatGPT." }.infer(recent, input, system, stop, status, text,
                allowEmpty = mode == PromptMode.TASK || mode == PromptMode.SORT,
                continueInBackground = mode == PromptMode.SORT, thinking = thinking).also {
                    recordReply(it); span?.tokens(it.metrics.inputTokens, it.metrics.outputTokens)
                }
        }
        gate.withLock { coroutineScope {
            span?.executing()
            stop.check()
            val start = SystemClock.elapsedRealtime()
            val disk = (mode == PromptMode.TAGS || mode == PromptMode.SORT) && turns.isEmpty() &&
                attachments.isEmpty() && grammar == null && promptEnd > 0 && model.prefixCandidate && model.prefixId in enabled.value &&
                (specialistPackage(model.name) == null || Specialist.select(mode, system) != null)
            var first: Long? = null
            var answer = ""
            val cached = if (!disk) null else try {
                load(model, stop, status, disk = true)
                stop.check()
                recordRequest()
                status("Preparing reply…")
                (engine as DiskGemma).runPrefix(input, mode, system, promptEnd, stop) { snapshot ->
                    if (first == null && snapshot.isNotBlank()) first = SystemClock.elapsedRealtime()
                    answer = snapshot
                }
            } catch (e: Throwable) {
                if (e !is Exception && e !is LinkageError) throw e
                unload()
                stop.check()
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.w("AIChatCache", "KV unavailable, using LiteRT-LM", e)
                first = null
                answer = ""
                null
            }
            if (cached == null) {
                load(model, stop, status, images = hasImages)
                stop.check()
                recordRequest()
                status("Preparing reply…")
            } else {
                stop.check()
                text(answer)
            }
            val active = checkNotNull(engine)
            val streaming = java.util.concurrent.atomic.AtomicBoolean(true)
            var warming: Job? = null
            val publish: (String) -> Unit = { snapshot ->
                if (first == null && snapshot.isNotBlank()) first = SystemClock.elapsedRealtime()
                answer = snapshot
                text(snapshot)
                if (mode == PromptMode.CHAT && active is Lite && !active.hasSpecialists && warming == null && followUpWarmup != null &&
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
            val rates = cached ?: if (hasImages) {
                check(active is Lite) { "This runtime cannot read images." }
                active.runImages(context, recent, input, attachments, system, stop, publish)
            } else active.run(recent.map { PairText(it.question, it.answer) }, input, mode, system, stop, grammar, publish)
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
