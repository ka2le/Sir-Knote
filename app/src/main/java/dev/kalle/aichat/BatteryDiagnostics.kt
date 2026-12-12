package dev.kalle.aichat

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.TrafficStats
import android.os.BatteryManager
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.os.Trace
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal fun diagnosticDuration(ms: Long): String = String.format(AppLanguage.locale, "%.2f s", ms / 1000.0)
internal fun diagnosticDate(ms: Long): String = SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.ROOT).format(Date(ms))
internal fun ModelFile.diagnosticRuntime() = if (uri.scheme == "codex") "Codex (remote)" else
    "${name.take(100)} · ${if (gguf) "GGUF" else "LiteRT"} · MTP requested ${if (mtp) "on" else "off"}" +
        if (gguf && mtp) " · draft $draftTokens" else ""

/** Event-driven recording only: no timer, network calls or battery polling. */
internal class BatteryDiagnostics(private val context: Context, scope: CoroutineScope) {
    private val prefs = context.getSharedPreferences("battery-diagnostics", Context.MODE_PRIVATE)
    private val saves = Channel<Unit>(Channel.CONFLATED)
    val ledger = DiagnosticsLedger(SystemClock::elapsedRealtime, System::currentTimeMillis, prefs.getString("ledger", null),
        changed = { publish() }, trace = { id, category, begin ->
            if (Build.VERSION.SDK_INT >= 29) {
                if (begin) Trace.beginAsyncSection("SirKnote: $category", id.toInt())
                else Trace.endAsyncSection("SirKnote: $category", id.toInt())
            }
        })
    private val mutable = MutableStateFlow(ledger.snapshot())
    val state = mutable.asStateFlow()
    private val samples = ArrayDeque<JSONObject>()
    private val mutableSample = MutableStateFlow("")
    val latestSample = mutableSample.asStateFlow()
    private var cpuAt = Process.getElapsedCpuTime()
    private var cpuMs = prefs.getLong("cpuMs", 0)

    init {
        try { JSONArray(prefs.getString("samples", "[]")).let { rows ->
            for (i in 0 until rows.length()) samples.addLast(rows.getJSONObject(i))
        } } catch (_: Exception) { samples.clear() }
        scope.launch(Dispatchers.IO) {
            for (ignored in saves) {
                delay(1500)
                while (saves.tryReceive().isSuccess) { /* Coalesce writes during activity. */ }
                flush()
            }
        }
        refresh("process start")
    }
    private fun publish() { mutable.value = ledger.snapshot(); saves.trySend(Unit) }
    @Synchronized fun flush() {
        prefs.edit().putString("ledger", ledger.encode()).putString("samples", JSONArray(samples.toList()).toString())
            .putLong("cpuMs", cpuMs).apply()
    }
    fun foreground(active: Boolean) {
        ledger.foreground(active)
        refresh(if (active) "foreground" else "background")
    }
    fun recording(enabled: Boolean) {
        refresh(if (enabled) "resume" else "pause")
        ledger.recording(enabled)
        cpuAt = Process.getElapsedCpuTime()
        flush()
    }
    fun reset() {
        ledger.reset()
        synchronized(this) { samples.clear(); cpuMs = 0; cpuAt = Process.getElapsedCpuTime() }
        refresh("reset"); flush()
    }
    @Synchronized fun refresh(reason: String = "refresh") {
        val s = ledger.snapshot()
        val nowCpu = Process.getElapsedCpuTime()
        if (s.recording) cpuMs += (nowCpu - cpuAt).coerceAtLeast(0)
        cpuAt = nowCpu
        val battery = context.getSystemService(BatteryManager::class.java)
        val status = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = status?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = status?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val percent = if (level >= 0 && scale > 0) level * 100 / scale else null
        val charge = battery?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)?.takeIf { it > 0 }
        val current = battery?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)?.takeUnless { it == Int.MIN_VALUE }
        val plugged = status?.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1)?.takeIf { it >= 0 }?.let { it != 0 }
        val temperature = status?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)?.takeUnless { it == Int.MIN_VALUE }
        mutableSample.value = listOfNotNull(percent?.let { "$it%" }, plugged?.let { if (it) "plugged in" else "unplugged" },
            temperature?.let { String.format(AppLanguage.locale, "%.1f °C", it / 10.0) }).joinToString(" · ").ifEmpty { "Battery readings unavailable" }
        if (s.recording) {
            samples.addLast(JSONObject().put("at", System.currentTimeMillis()).put("reason", reason).put("pid", Process.myPid())
                .put("percent", percent ?: JSONObject.NULL).put("plugged", plugged ?: JSONObject.NULL)
                .put("charge_uAh", charge ?: JSONObject.NULL).put("current_uA", current ?: JSONObject.NULL)
                .put("temperature_tenths_C", temperature ?: JSONObject.NULL).put("observed_process_cpu_ms", cpuMs)
                .put("uid_rx_bytes", TrafficStats.getUidRxBytes(Process.myUid()).takeIf { it >= 0 } ?: JSONObject.NULL)
                .put("uid_tx_bytes", TrafficStats.getUidTxBytes(Process.myUid()).takeIf { it >= 0 } ?: JSONObject.NULL))
            while (samples.size > 60) samples.removeFirst()
        }
        publish()
    }
    fun report(model: ModelFile?): String {
        refresh("copy report")
        val s = ledger.snapshot()
        val gauges = synchronized(this) { samples.map { it.toString() } }
        val version = context.packageManager.getPackageInfo(context.packageName, 0).versionName
        return buildString {
            appendLine("Sir Knote battery diagnostics v1".ui())
            appendLine(ui("Exported: @1", diagnosticDate(System.currentTimeMillis())))
            appendLine(ui("App: @1 · Android @2 (API @3) · @4 @5", version, Build.VERSION.RELEASE, Build.VERSION.SDK_INT, Build.MANUFACTURER, Build.MODEL))
            appendLine(ui("Selected: @1", model?.diagnosticRuntime()?.displayRuntime() ?: "no model".ui()))
            appendLine(ui("Since: @1 · recording: @2", diagnosticDate(s.since), s.recording))
            appendLine(ui("Observed process lifetime: foreground @1, background @2", diagnosticDuration(s.foregroundMs), diagnosticDuration(s.backgroundMs)))
            appendLine(ui("Process CPU time observed while recording: @1", diagnosticDuration(synchronized(this@BatteryDiagnostics) { cpuMs })))
            appendLine("Durations are elapsed work, not CPU time or measured energy. Nested/parallel work overlaps; do not add rows to estimate battery share.".ui())
            appendLine("Background means Activity stopped. Time while the process is dead or recording is paused is excluded. Tokens are reported by completed model calls; cancelled calls may have unreported tokens.".ui())
            appendLine("Battery gauges describe the whole phone, not this app. UID byte counters include all app traffic since boot. HTTP body sizes exclude headers/TLS; received bodies are decoded, not wire bytes. Sizes may be unavailable for failures.".ui())
            appendLine(ui("Keep policy in this build: foreground sync; linked-note changes wait 900 ms; no periodic polling; catalog freshness @1 min. Retry cooldowns depend on failures/server response.", KEEP_SYNC_INTERVAL / 60_000))
            appendLine(ui("Preparation policy in this build: optional model work settles @1 s; started shopping sorts finish across navigation/backgrounding and save results for 7 days; explicit actions start immediately.", PREPARATION_SETTLE_MS / 1000))
            appendLine("No prompts, note content, note IDs, account addresses, URLs, credentials or raw errors are recorded.".ui())
            appendLine("\nTOTALS (completed/stopped operations; includes zero-work cache/outcome events)".ui())
            appendLine("category | runtime | calls | cancelled | failed | interrupted | work_ms | background_ms | wait_ms | input_tokens | output_tokens | http_calls | http_ms | body_sent | body_received")
            s.totals.sortedByDescending { it.workMs }.forEach { t -> appendLine(listOf(t.category.ui(), t.runtime.displayRuntime(), t.calls,
                t.cancelled, t.failed, t.interrupted, t.workMs, t.backgroundMs, t.waitMs, t.input, t.output,
                t.httpCalls, t.httpMs, t.sent, t.received).joinToString(" | ")) }
            appendLine("\nRUNNING".ui())
            s.running.forEach { appendLine(it.json().toString()) }
            appendLine("\nRECENT OPERATIONS (last 160; cumulative totals survive history eviction)".ui())
            s.recent.forEach { appendLine(it.json().toString()) }
            appendLine("\nBATTERY / PROCESS SAMPLES (last 60, sampled on lifecycle changes and manual refresh)".ui())
            gauges.forEach(::appendLine)
        }
    }
}

internal suspend fun <T> BatteryDiagnostics?.measure(category: String, reason: String, runtime: String = "",
    stop: StopRequest? = null, block: suspend (DiagnosticsLedger.Span?) -> T): T {
    val span = this?.ledger?.begin(category, reason, runtime)
    try {
        return block(span).also { span?.finish(if (stop?.stopped == true) "cancelled" else "complete") }
    } catch (t: Throwable) {
        span?.finish(if (t is CancellationException || stop?.stopped == true) "cancelled" else "failed")
        throw t
    }
}
