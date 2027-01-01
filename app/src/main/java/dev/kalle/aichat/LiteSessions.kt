package dev.kalle.aichat

import android.util.Log
import com.google.ai.edge.litertlm.*
import org.json.JSONArray
import org.json.JSONObject

internal object LiteNative {
    init { System.loadLibrary("aichat_litert") }
    external fun open(path: ByteArray, gpu: Boolean, capacity: Int, threads: Int, mtp: Boolean, vision: Int = 0, cache: ByteArray? = null): Long
    external fun closeEngine(engine: Long)
    external fun engineCount(): Int
    external fun renderer(engine: Long, systemJson: ByteArray, historyJson: ByteArray, thinking: Boolean, limit: Int = 0): Long
    external fun render(renderer: Long, questionJson: ByteArray): ByteArray
    external fun closeRenderer(renderer: Long)
    external fun session(engine: Long, limit: Int, greedy: Boolean, cpu: Boolean = false,
                         adapter: ByteArray? = null, disableMtp: Boolean = false): Long
    external fun checkpoint(session: Long, save: Boolean)
    external fun cloneSession(session: Long): Long
    external fun closeSession(session: Long)
    external fun prefill(session: Long, text: ByteArray): Int
    external fun decode(session: Long, callback: GgufStream)
    external fun metrics(session: Long): DoubleArray
    external fun tokenize(engine: Long, text: ByteArray): IntArray
    external fun sendImages(conversation: Long, message: ByteArray, callback: LiteMessageStream): DoubleArray
    external fun cancelConversation(conversation: Long)
}

/** Conversation chunks contain JSON messages; session chunks are plain text. */
internal class LiteMessageStream(private val stop: StopRequest, private val output: (String) -> Unit) {
    private val answer = StringBuilder()
    @Suppress("unused") fun isStopped() = stop.stopped
    @Suppress("unused") fun onText(bytes: ByteArray) {
        val message = JSONObject(bytes.decodeToString())
        if (message.optString("channel") == "analysis") return
        when (val content = message.opt("content")) {
            is String -> answer.append(content)
            is JSONArray -> for (i in 0 until content.length()) {
                val part = content.optJSONObject(i) ?: continue
                if (part.optString("type") == "text") answer.append(part.optString("text"))
            }
        }
        output(answer.toString())
    }
}

internal data class DraftPrefillTarget(val chat: Long?, val turns: List<Turn>, val model: ModelFile,
    val system: String, val input: String, val suggested: Boolean)
internal data class DraftPrefillResult(val historyTokens: Int, val draftTokens: Int,
    val checkpointReused: Boolean, val appended: Boolean, val readyToDecode: Boolean) {
    val inputTokens get() = historyTokens + draftTokens
    fun rate(elapsedNanos: Long): Double? =
        if (inputTokens > 0 && elapsedNanos > 0) (inputTokens * 1_000_000_000.0 / elapsedNanos).validRate() else null
}
internal data class PreparedDraft(val target: DraftPrefillTarget, val result: DraftPrefillResult)

internal fun tokenPrefix(prefix: IntArray, whole: IntArray): Boolean =
    prefix.size <= whole.size && prefix.indices.all { prefix[it] == whole[it] }
internal enum class DraftReuse { READY, APPEND, RESTORE }
internal fun draftReuse(exists: Boolean, sealed: Boolean, before: String, after: String,
                       beforeTokens: IntArray, afterTokens: IntArray): DraftReuse = when {
    exists && sealed && before == after -> DraftReuse.READY
    exists && !sealed && after.startsWith(before) && tokenPrefix(beforeTokens, afterTokens) -> DraftReuse.APPEND
    else -> DraftReuse.RESTORE
}

/** These handles all belong to ONE engine. The stable session never receives unsent text. */
@OptIn(ExperimentalApi::class)
internal class Lite private constructor(private val engine: Long, private val capacity: Int,
    private val thinking: Boolean, internal val backend: String, internal val mtpEnabled: Boolean,
    private val specialists: Map<Specialist, String>) : Loaded {
    val hasSpecialists get() = specialists.isNotEmpty()
    private val main = Lane(PromptMode.CHAT)
    private data class LaneKey(val mode: PromptMode, val system: String, val context: String)
    private val auxiliary = RetainedCache<LaneKey, Lane>(4, PROMPT_IDLE_MS,
        android.os.SystemClock::elapsedRealtime, Lane::close)

    override val idleCache: RetainedCache<*, *> get() = auxiliary

    private inner class Lane(val mode: PromptMode, private val context: String = "") : AutoCloseable {
        var system: String? = null
        private var history: List<PairText>? = null
        private var prefix = ""
        private var suffix = ""
        private var stableText = ""
        private var stableTokens = intArrayOf()
        private var stable = 0L
        private var working = 0L
        private var workingBody = ""
        private var workingTokens = intArrayOf()
        private var sealed = false
        private val specialist get() = if (hasSpecialists) Specialist.select(mode, system.orEmpty()) else null
        private val limit get() = minOf(specialist?.limit ?: mode.limit, capacity / 4)
        private val rewind get() = specialist == Specialist.SORT && mtpEnabled

        private fun newSession() = LiteNative.session(engine, limit, mode != PromptMode.CHAT, backend == "CPU",
            specialist?.let { specialists.getValue(it).encodeToByteArray() }, hasSpecialists && specialist != Specialist.SORT)
        private fun tokens(text: String) = LiteNative.tokenize(engine, text.encodeToByteArray())
        private fun user(text: String) = JSONObject().put("role", "user").put("content", text).toString().encodeToByteArray()
        private fun template(nextSystem: String, nextHistory: List<PairText>) {
            if (system == nextSystem && history == nextHistory) return
            val messages = JSONArray(nextHistory.flatMap { listOf(
                JSONObject().put("role", "user").put("content", it.user),
                JSONObject().put("role", "assistant").put("content", it.assistant)) }).toString()
            val renderer = LiteNative.renderer(engine, JSONObject.quote(nextSystem).encodeToByteArray(), messages.encodeToByteArray(), thinking)
            try {
                // Two probes avoid a boundary accidentally matching text in the history.
                val marker = "SIR_KNOTE_INPUT_9f634d71877e4d21857d"
                val rendered = LiteNative.render(renderer, user(marker)).decodeToString()
                val position = rendered.lastIndexOf(marker)
                check(position >= 0 && rendered.indexOf(marker) == position) { "Unsupported model prompt template." }
                val left = rendered.substring(0, position)
                val right = rendered.substring(position + marker.length)
                val probe = "Another input boundary 819fc2"
                check(LiteNative.render(renderer, user(probe)).decodeToString() == left + probe + right) {
                    "This model transforms user text; incremental prefill is unavailable."
                }
                prefix = left + context; suffix = right; system = nextSystem; history = nextHistory.toList()
            } finally { LiteNative.closeRenderer(renderer) }
        }
        private fun prefill(session: Long, text: String, stop: StopRequest): Int {
            // Use the training boundary. Splitting a token between calls changes the prefix.
            if (specialist != null) {
                stop.check()
                return LiteNative.prefill(session, text.encodeToByteArray()).also { stop.check() }
            }
            var offset = 0
            var count = 0
            while (offset < text.length) {
                stop.check()
                // Bounded native calls let a keystroke or Send supersede a long preparation.
                // Cut at whitespace when possible, and never split a UTF-16 surrogate pair.
                var end = minOf(offset + 512, text.length)
                if (end < text.length) {
                    val boundary = text.lastIndexOfAny(charArrayOf(' ', '\n', '\t'), end - 1)
                    if (boundary > offset) end = boundary
                    else {
                        // A long word or template marker must stay intact. Splitting
                        // a control token across native calls would change its meaning.
                        val next = text.indexOfAny(charArrayOf(' ', '\n', '\t'), end)
                        end = if (next >= 0) next else text.length
                    }
                }
                count += LiteNative.prefill(session, text.substring(offset, end).encodeToByteArray())
                offset = end
            }
            stop.check()
            return count
        }
        private fun discardWorking() {
            if (working != 0L && working == stable) {
                try { LiteNative.checkpoint(stable, false) }
                catch (e: Throwable) {
                    LiteNative.closeSession(stable)
                    stable = 0; working = 0
                    throw e
                }
            } else if (working != 0L) LiteNative.closeSession(working)
            working = 0; workingBody = ""; workingTokens = intArrayOf(); sealed = false
        }
        fun prepare(nextSystem: String, nextHistory: List<PairText>, fullQuestion: String,
                    seal: Boolean, stop: StopRequest): DraftPrefillResult {
            require(fullQuestion.startsWith(context))
            val question = fullQuestion.removePrefix(context)
            stop.check()
            template(nextSystem, nextHistory)
            val fullTokens = tokens(prefix + question + suffix)
            check(fullTokens.size + limit + 16 < capacity) { "This message is too long for the model context." }
            var historyAdded = 0
            val checkpointReused = stable != 0L && prefix.startsWith(stableText) && tokenPrefix(stableTokens, tokens(prefix))
            if (stable == 0L || stableText != prefix) {
                val candidate = if (checkpointReused) LiteNative.cloneSession(stable) else newSession()
                try {
                    historyAdded = prefill(candidate, if (checkpointReused) prefix.removePrefix(stableText) else prefix, stop)
                    if (rewind) LiteNative.checkpoint(candidate, true)
                    stop.check()
                } catch (e: Throwable) { LiteNative.closeSession(candidate); throw e }
                discardWorking()
                if (stable != 0L) LiteNative.closeSession(stable)
                stable = candidate; stableText = prefix; stableTokens = tokens(prefix)
            }
            if (question.isEmpty() && !seal) return DraftPrefillResult(historyAdded, 0, checkpointReused, false, false)
            val bodyTokens = tokens(prefix + question)
            val reuse = draftReuse(working != 0L, sealed, workingBody, question, workingTokens, bodyTokens)
            val appended = reuse == DraftReuse.APPEND
            if (reuse == DraftReuse.READY) {
                return DraftPrefillResult(historyAdded, 0, checkpointReused, false, true)
            }
            if (!appended) {
                discardWorking()
                // MTP's verify graph cannot restore a clone of a previously swapped KV buffer.
                working = if (rewind) stable else LiteNative.cloneSession(stable)
            }
            var added = 0
            try {
                // One short native prefill instead of two, only at an exact token boundary.
                val join = seal && !appended && (mode == PromptMode.TAGS || mode == PromptMode.SORT) &&
                    (specialist != null || question.length + suffix.length <= 512) && tokenPrefix(stableTokens, fullTokens) &&
                    tokens(question + suffix).contentEquals(fullTokens.copyOfRange(stableTokens.size, fullTokens.size))
                val body = if (appended) question.removePrefix(workingBody) else question
                added += prefill(working, if (join) body + suffix else body, stop)
                workingBody = question; workingTokens = bodyTokens
                if (seal && !join) added += prefill(working, suffix, stop)
                sealed = seal
                stop.check()
                Log.d("AIChatCache", "LiteRT draft: history=$historyAdded draft=$added checkpoint=$checkpointReused append=$appended sealed=$sealed")
                return DraftPrefillResult(historyAdded, added, checkpointReused, appended, sealed)
            } catch (e: Throwable) { discardWorking(); throw e }
        }
        fun canExtend(question: String): Boolean = context.isEmpty() ||
            (stable != 0L && question.startsWith(context) && tokenPrefix(stableTokens, tokens(stableText + question.removePrefix(context))))

        fun decode(stop: StopRequest, input: Int, prefillRate: Double?, output: (String) -> Unit): Rates {
            check(working != 0L && sealed)
            val active = working
            try {
                stop.check()
                LiteNative.decode(active, GgufStream(stop, output))
                stop.check()
                val m = LiteNative.metrics(active)
                return Rates(prefillRate, m[3].validRate(), input, m[1].toInt(), m[1] >= limit)
            } finally {
                // Restore the prefix even after cancellation. Discard a failed checkpoint.
                discardWorking()
            }
        }
        override fun close() {
            discardWorking()
            if (stable != 0L) LiteNative.closeSession(stable)
            stable = 0; stableText = ""; stableTokens = intArrayOf(); system = null; history = null
        }
    }

    private fun auxiliary(mode: PromptMode, system: String, question: String): Lane {
        val key = auxiliary.keys().filter { it.mode == mode && it.system == system && question.startsWith(it.context) }
            .maxByOrNull { it.context.length } ?: LaneKey(mode, system, "")
        val retained = auxiliary[key]
        if (retained != null && retained.canExtend(question)) return retained
        val fallback = LaneKey(mode, system, "")
        return auxiliary[fallback] ?: Lane(mode).also { auxiliary.put(fallback, it) }
    }
    fun prefillPage(mode: PromptMode, system: String, context: String, stop: StopRequest): DraftPrefillResult {
        val key = LaneKey(mode, system, context)
        val lane = auxiliary[key] ?: Lane(mode, context).also { auxiliary.put(key, it) }
        return prepare(lane, emptyList(), context, system, false, stop)
    }
    override suspend fun warm(mode: PromptMode, system: String, stop: StopRequest) {
        // An idle system-prefix warm must not replace a richer main conversation checkpoint.
        if (mode == PromptMode.CHAT && main.system == system) return
        val lane = if (mode == PromptMode.CHAT) main else auxiliary(mode, system, "")
        lane.prepare(system, emptyList(), "", false, stop)
    }
    fun prefillDraft(history: List<PairText>, question: String, system: String, suggested: Boolean, stop: StopRequest): DraftPrefillResult =
        prepare(main, history, question, system, suggested, stop)

    private fun prepare(lane: Lane, history: List<PairText>, question: String, system: String,
                        seal: Boolean, stop: StopRequest): DraftPrefillResult {
        var recent = history.takeLast(64)
        while (true) {
            try { return lane.prepare(system, recent, question, seal, stop) }
            catch (e: Exception) {
                stop.check()
                if (!isContextLimit(e) || recent.isEmpty()) throw e
                recent = recent.drop(maxOf(1, recent.size / 3))
            }
        }
    }
    override suspend fun run(history: List<PairText>, question: String, mode: PromptMode, system: String,
                             stop: StopRequest, grammar: String?, output: (String) -> Unit): Rates {
        val lane = if (mode == PromptMode.CHAT) main else auxiliary(mode, system, question)
        val started = System.nanoTime()
        val prepared = prepare(lane, history, question, system, true, stop)
        // Measure this request's complete preparation, across both sessions and
        // every chunk. Native benchmark history may be inherited by a clone or
        // end with just the generation suffix; it is not a request-wide rate.
        val elapsedNanos = System.nanoTime() - started
        return lane.decode(stop, prepared.inputTokens, prepared.rate(elapsedNanos), output)
    }
    fun runImages(context: android.content.Context, expandedTurns: List<Turn>, expandedQuestion: String,
                  attachments: List<ChatAttachment>, system: String, stop: StopRequest, output: (String) -> Unit): Rates {
        var recent = expandedTurns
        fun message(text: String, files: List<ChatAttachment>) = attachmentMessage(text, files) { it.images(context) }
        while (true) {
            stop.check()
            val history = JSONArray(recent.flatMap { turn -> listOf(
                message(turn.question, turn.attachments),
                JSONObject().put("role", "assistant").put("content", turn.answer)) })
            var conversation = 0L
            try {
                conversation = LiteNative.renderer(engine, JSONObject.quote(system).encodeToByteArray(),
                    history.toString().encodeToByteArray(), thinking, minOf(PromptMode.CHAT.limit, capacity / 4))
                val handle = conversation
                stop.listen { LiteNative.cancelConversation(handle) }
                stop.check()
                val metrics = LiteNative.sendImages(handle, message(expandedQuestion, attachments).toString().encodeToByteArray(),
                    LiteMessageStream(stop, output))
                stop.check()
                return Rates(metrics[2].validRate(), metrics[3].validRate(), metrics[0].toInt(), metrics[1].toInt(),
                    metrics[1] >= minOf(PromptMode.CHAT.limit, capacity / 4))
            } catch (e: Exception) {
                stop.check()
                if (!isContextLimit(e) || recent.isEmpty()) throw e
                recent = recent.drop(maxOf(1, recent.size / 3))
            } finally {
                stop.listen(null)
                if (conversation != 0L) LiteNative.closeRenderer(conversation)
            }
        }
    }
    override fun close() {
        try { main.close(); auxiliary.clear() }
        finally { LiteNative.closeEngine(engine) }
    }
    companion object {
        fun open(path: String, stop: StopRequest, mtp: Boolean, specialists: Map<Specialist, String> = emptyMap(),
                 includeVision: Boolean = true, cache: String? = null): Lite {
            ModelInfo.from(path).use { info ->
                require(info is ModelInfo.Llm) { "Choose a LiteRT-LM language model." }
                val window = if (specialists.isEmpty()) WINDOW else 4096
                val capacity = info.maxContextTokens().takeIf { it > 0 }?.coerceAtMost(window) ?: window
                val supported = info.supportedBackends(Modality.TEXT)
                val useMtp = mtp && info.hasSpeculativeDecodingSupport()
                val vision = if (includeVision && info.inputModalities().vision) info.supportedBackends(Modality.VISION).firstOrNull {
                    it == BackendType.GPU || it == BackendType.CPU
                }?.let { if (it == BackendType.GPU) 2 else 1 } ?: 0 else 0
                var failure: Exception? = null
                for (size in listOf(capacity, minOf(capacity, 4096)).distinct()) {
                    for (gpu in listOf(true, false).filter { if (it) specialists.isEmpty() && BackendType.GPU in supported else BackendType.CPU in supported }) {
                        stop.check()
                        try {
                            val handle = LiteNative.open(path.encodeToByteArray(), gpu, size,
                                Runtime.getRuntime().availableProcessors().coerceIn(1, 4), useMtp, vision, cache?.encodeToByteArray())
                            try {
                                val probe = LiteNative.session(handle, minOf(PromptMode.CHAT.limit, size / 4), false)
                                val actual = try { LiteNative.metrics(probe)[4].toInt() } finally { LiteNative.closeSession(probe) }
                                val effective = if (actual > 0) minOf(size, actual) else size
                                Log.d("AIChatCache", "One LiteRT C engine created: ${if (gpu) "GPU" else "CPU"}, MTP=$useMtp, capacity=$effective")
                                return Lite(handle, effective, info.supportsThinking(), if (gpu) "GPU" else "CPU", useMtp, specialists)
                            } catch (e: Throwable) { LiteNative.closeEngine(handle); throw e }
                        } catch (e: Exception) { failure = e }
                    }
                }
                throw IllegalStateException(failure?.message ?: "Could not initialize LiteRT.", failure)
            }
        }
    }
}
