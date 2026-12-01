package dev.kalle.aichat

import org.json.JSONArray
import org.json.JSONObject

internal data class DiagnosticEvent(
    val id: Long, val category: String, val reason: String, val runtime: String,
    val at: Long, val outcome: String, val waitMs: Long = 0, val workMs: Long = 0,
    val backgroundMs: Long = 0, val input: Long = 0, val output: Long = 0,
    val httpCalls: Long = 0, val httpMs: Long = 0, val sent: Long = 0, val received: Long = 0,
) {
    fun json() = JSONObject().put("id", id).put("category", category).put("reason", reason).put("runtime", runtime)
        .put("at", at).put("outcome", outcome).put("waitMs", waitMs).put("workMs", workMs).put("backgroundMs", backgroundMs)
        .put("input", input).put("output", output).put("httpCalls", httpCalls).put("httpMs", httpMs)
        .put("sent", sent).put("received", received)
    companion object {
        fun read(j: JSONObject) = DiagnosticEvent(j.getLong("id"), j.getString("category"), j.getString("reason"),
            j.getString("runtime"), j.getLong("at"), j.getString("outcome"), j.optLong("waitMs"), j.optLong("workMs"),
            j.optLong("backgroundMs"), j.optLong("input"), j.optLong("output"), j.optLong("httpCalls"), j.optLong("httpMs"),
            j.optLong("sent"), j.optLong("received"))
    }
}

internal data class DiagnosticTotal(val category: String, val runtime: String, val calls: Long = 0,
    val cancelled: Long = 0, val failed: Long = 0, val interrupted: Long = 0, val waitMs: Long = 0,
    val workMs: Long = 0, val backgroundMs: Long = 0, val input: Long = 0, val output: Long = 0,
    val httpCalls: Long = 0, val httpMs: Long = 0, val sent: Long = 0, val received: Long = 0) {
    fun plus(e: DiagnosticEvent) = copy(calls = calls + 1, cancelled = cancelled + if (e.outcome == "cancelled") 1 else 0,
        failed = failed + if (e.outcome == "failed") 1 else 0, interrupted = interrupted + if (e.outcome == "interrupted") 1 else 0,
        waitMs = waitMs + e.waitMs, workMs = workMs + e.workMs, backgroundMs = backgroundMs + e.backgroundMs,
        input = input + e.input, output = output + e.output, httpCalls = httpCalls + e.httpCalls,
        httpMs = httpMs + e.httpMs, sent = sent + e.sent, received = received + e.received)
    fun json() = DiagnosticEvent(calls, category, "$cancelled,$failed,$interrupted", runtime, 0, "total", waitMs, workMs,
        backgroundMs, input, output, httpCalls, httpMs, sent, received).json()
    companion object {
        fun read(j: JSONObject): DiagnosticTotal {
            val e = DiagnosticEvent.read(j)
            val counts = e.reason.split(',').map { it.toLong() }
            return DiagnosticTotal(e.category, e.runtime, e.id, counts[0], counts[1], counts[2], e.waitMs, e.workMs,
                e.backgroundMs, e.input, e.output, e.httpCalls, e.httpMs, e.sent, e.received)
        }
    }
}

internal data class DiagnosticSnapshot(val recording: Boolean, val since: Long, val foregroundMs: Long,
    val backgroundMs: Long, val totals: List<DiagnosticTotal>, val recent: List<DiagnosticEvent>, val running: List<DiagnosticEvent>)

/** Monotonic durations, bounded history, cumulative totals; contains no prompts, note IDs or error text. */
internal class DiagnosticsLedger(private val clock: () -> Long, private val wall: () -> Long,
    saved: String? = null, private val changed: () -> Unit = {}, private val trace: (Long, String, Boolean) -> Unit = { _, _, _ -> }) {
    private var recording = true
    private var since = wall()
    private var epoch = 0L
    private var next = 0L
    private var foreground = false
    private var observedAt = clock()
    private var foregroundMs = 0L
    private var backgroundMs = 0L
    private val totals = linkedMapOf<Pair<String, String>, DiagnosticTotal>()
    private val recent = ArrayDeque<DiagnosticEvent>()
    private val active = linkedMapOf<Long, Span>()

    init {
        try {
            saved?.let { raw ->
                val j = JSONObject(raw)
                require(j.getInt("version") == 1)
                recording = j.getBoolean("recording"); since = j.getLong("since"); next = j.getLong("next")
                foregroundMs = j.getLong("foregroundMs"); backgroundMs = j.getLong("backgroundMs")
                val rows = j.getJSONArray("totals")
                for (i in 0 until rows.length()) DiagnosticTotal.read(rows.getJSONObject(i)).let { totals[it.category to it.runtime] = it }
                val history = j.getJSONArray("recent")
                for (i in 0 until history.length()) recent.addLast(DiagnosticEvent.read(history.getJSONObject(i)))
                val pending = j.getJSONArray("running")
                for (i in 0 until pending.length()) add(DiagnosticEvent.read(pending.getJSONObject(i)).copy(outcome = "interrupted"))
                while (recent.size > 160) recent.removeFirst()
            }
        } catch (_: Exception) {
            recording = true; since = wall(); next = 0; foregroundMs = 0; backgroundMs = 0; totals.clear(); recent.clear()
        }
    }
    private fun tick() {
        val now = clock()
        if (recording) {
            if (foreground) foregroundMs += (now - observedAt).coerceAtLeast(0)
            else backgroundMs += (now - observedAt).coerceAtLeast(0)
        }
        observedAt = now
    }
    @Synchronized fun foreground(value: Boolean) { tick(); foreground = value; changed() }
    @Synchronized fun snapshot(): DiagnosticSnapshot {
        tick()
        return DiagnosticSnapshot(recording, since, foregroundMs, backgroundMs, totals.values.toList(), recent.toList(),
            active.values.map { it.event("running") })
    }
    @Synchronized fun encode(): String {
        val s = snapshot()
        return JSONObject().put("version", 1).put("recording", recording).put("since", since).put("next", next)
            .put("foregroundMs", s.foregroundMs).put("backgroundMs", s.backgroundMs)
            .put("totals", JSONArray(s.totals.map { it.json() })).put("recent", JSONArray(s.recent.map { it.json() }))
            .put("running", JSONArray(s.running.map { it.json() })).toString()
    }
    @Synchronized fun recording(value: Boolean) {
        if (recording == value) return
        tick()
        if (!value) active.values.toList().forEach { it.finish("paused") }
        recording = value; epoch++; changed()
    }
    @Synchronized fun reset() {
        active.values.toList().forEach { it.finish("reset") }
        epoch++; totals.clear(); recent.clear(); since = wall(); foregroundMs = 0; backgroundMs = 0; observedAt = clock(); changed()
    }
    @Synchronized fun begin(category: String, reason: String, runtime: String = ""): Span? {
        if (!recording) return null
        tick()
        return Span(++next, epoch, category, reason, runtime).also { active[it.id] = it; trace(it.id, category, true); changed() }
    }
    @Synchronized fun note(category: String, reason: String, outcome: String, runtime: String = "") {
        begin(category, reason, runtime)?.finish(outcome)
    }
    private fun add(e: DiagnosticEvent) {
        val key = e.category to e.runtime
        totals[key] = (totals[key] ?: DiagnosticTotal(e.category, e.runtime)).plus(e)
        recent.addLast(e)
        while (recent.size > 160) recent.removeFirst()
    }
    internal inner class Span(val id: Long, private val generation: Long, private val category: String,
        private val reason: String, private val runtime: String) {
        private val at = wall()
        private val start = clock()
        private var execution: Long? = null
        private var backgroundAt = 0L
        private var input = 0L; private var output = 0L
        private var httpCalls = 0L; private var httpMs = 0L; private var sent = 0L; private var received = 0L
        private fun valid() = generation == epoch && active[id] === this
        fun executing() = synchronized(this@DiagnosticsLedger) {
            if (valid() && execution == null) { tick(); execution = clock(); backgroundAt = backgroundMs; changed() }
        }
        fun tokens(inputTokens: Int?, outputTokens: Int?) = synchronized(this@DiagnosticsLedger) {
            input = (inputTokens ?: 0).toLong().coerceAtLeast(0); output = (outputTokens ?: 0).toLong().coerceAtLeast(0)
        }
        fun http(j: JSONObject?) = synchronized(this@DiagnosticsLedger) {
            if (j != null) { httpCalls = j.optLong("calls").coerceAtLeast(0); httpMs = j.optLong("duration_ms").coerceAtLeast(0)
                sent = j.optLong("sent").coerceAtLeast(0); received = j.optLong("received").coerceAtLeast(0) }
        }
        internal fun event(outcome: String): DiagnosticEvent {
            val now = clock()
            val work = execution?.let { (now - it).coerceAtLeast(0) } ?: 0
            return DiagnosticEvent(id, category, reason, runtime, at, outcome,
                ((execution ?: now) - start).coerceAtLeast(0), work, if (execution == null) 0 else (backgroundMs - backgroundAt).coerceIn(0, work),
                input, output, httpCalls, httpMs, sent, received)
        }
        fun finish(outcome: String = "complete") = synchronized(this@DiagnosticsLedger) {
            if (valid()) { tick(); add(event(outcome)); active.remove(id); trace(id, category, false); changed() }
        }
    }
}
