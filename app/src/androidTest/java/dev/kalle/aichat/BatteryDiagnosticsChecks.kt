package dev.kalle.aichat

import android.app.Instrumentation
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

internal fun Instrumentation.batteryDiagnosticsChecks(isolated: Context, largeText: Boolean) = runBlocking {
    val app = object : android.app.Application() { init { attachBaseContext(isolated) } }
    val models = androidx.lifecycle.ViewModelStore()
    val vm = withContext(Dispatchers.Main) { ChatViewModel(app).also { models.put("battery", it) } }
    val diagnostics = vm.diagnostics
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    val activity = startActivitySync(Intent(targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
    suspend fun main(block: () -> Unit) = withContext(Dispatchers.Main) { block() }
    fun find(node: AccessibilityNodeInfo, text: String): AccessibilityNodeInfo? {
        if (node.text?.toString() == text || node.contentDescription?.toString() == text) return node
        for (i in 0 until node.childCount) node.getChild(i)?.let { find(it, text)?.let { found -> return found } }
        return null
    }
    suspend fun label(text: String): AccessibilityNodeInfo {
        sendStatus(1, Bundle().apply { putString("stream", "\nBattery UI: $text\n") })
        return withTimeout(15000) {
        var found: AccessibilityNodeInfo? = null
        while (found == null) {
            if (android.os.Build.VERSION.SDK_INT >= 33) uiAutomation.clearCache()
            found = uiAutomation.rootInActiveWindow?.let { find(it, text) }
            if (found == null) delay(80)
        }
        found
        }
    }
    fun tap(node: AccessibilityNodeInfo) {
        val r = Rect().also(node::getBoundsInScreen)
        val at = android.os.SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            MotionEvent.obtain(at, at + action * 40L, action, r.exactCenterX(), r.exactCenterY(), 0).also {
                sendPointerSync(it); it.recycle()
            }
        }
    }
    suspend fun capture(name: String) {
        waitForIdleSync(); delay(150)
        val root = File(targetContext.getExternalFilesDir(null), "battery-checks").apply { mkdirs() }
        uiAutomation.takeScreenshot()?.let { bitmap ->
            File(root, "$name.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
    }
    try {
        withTimeout(10000) { vm.notes.ui.first { it.ready }; vm.ui.first { !it.busy } }
        diagnostics.reset(); diagnostics.foreground(true)
        // Exercise the actual inference boundary without native loading or sending any request.
        val engine = Inference(isolated, diagnostics = diagnostics)
        val missing = ModelFile(Uri.fromFile(File(isolated.filesDir, "missing.gguf")), "Diagnostic fixture", true, mtp = false)
        check(runCatching { engine.generate(missing, emptyList(), "PRIVATE NOTE BODY", StopRequest(), {}, {}) }.isFailure)
        check(diagnostics.state.value.totals.any { it.category == "Chat reply" && it.failed == 1L })
        check(diagnostics.state.value.totals.any { it.category == "Model load" && it.failed == 1L })
        val cancelled = StopRequest().also { it.stop() }
        check(runCatching { engine.generate(missing, emptyList(), "PRIVATE NOTE BODY", cancelled, {}, {}, PromptMode.TAGS) }.isFailure)
        check(diagnostics.state.value.totals.first { it.category == "Note tagging" }.cancelled == 1L)

        val remote = object : KeepRemote {
            override suspend fun call(method: String, account: KeepAccount, vararg args: String): JSONObject {
                check(method == "list_notes")
                delay(25)
                return JSONObject().put("notes", JSONArray()).put("_diagnostics", JSONObject().put("calls", 3)
                    .put("duration_ms", 19).put("sent", 120).put("received", 460))
            }
        }
        val keep = KeepSync(isolated, scope, vm.notes, remote, diagnostics = diagnostics)
        withTimeout(5000) { keep.ui.first { it.ready } }
        main { keep.connect("private-fixture@example.com", "PRIVATE MASTER TOKEN") }
        withTimeout(7000) { keep.ui.first { it.catalogLoaded && !it.busy } }
        check(diagnostics.state.value.totals.first { it.category == "Keep catalog" }.httpCalls == 3L)
        val span = diagnostics.ledger.begin("Shopping sort", "preparing shopping list", "Fixture · LiteRT")!!
        delay(20); span.executing(); delay(30); diagnostics.foreground(false); delay(30); span.tokens(250, 20); span.finish()
        diagnostics.foreground(true)
        diagnostics.ledger.note("Shopping cache hit", "preparing shopping list", "hit", "Fixture · LiteRT")
        diagnostics.flush()
        val saved = DiagnosticsLedger(android.os.SystemClock::elapsedRealtime, System::currentTimeMillis,
            isolated.getSharedPreferences("battery-diagnostics", 0).getString("ledger", null)).snapshot()
        check(saved.totals == diagnostics.state.value.totals)

        main { activity.setContent {
            SirKnoteTheme {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, if (largeText) 1.3f else 1f)) {
                    PlaygroundScreen(vm, {}, {}, {})
                }
            }
        } }
        tap(label("Battery diagnostics"))
        label("WORK OVERVIEW"); label("Copy battery report")
        capture(if (largeText) "overview-large" else "overview")
        tap(label("Copy battery report"))
        var copied = ""
        main { copied = activity.getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.text.toString() }
        check(copied.startsWith("Sir Knote battery diagnostics v1"))
        check(copied.contains("Keep catalog") && copied.contains("Shopping sort"))
        check(!copied.contains("PRIVATE") && !copied.contains("private-fixture") && !copied.contains("missing.gguf"))
        check(copied.contains("not CPU time or measured energy"))
        File(targetContext.getExternalFilesDir(null), "battery-checks/report.txt").writeText(copied)
        tap(label("Pause")); label("PAUSED")
        check(!diagnostics.state.value.recording)
        val before = diagnostics.state.value.totals
        diagnostics.ledger.note("Chat reply", "paused fixture", "complete")
        check(diagnostics.state.value.totals == before)
        tap(label("Resume")); label("RECORDING")
        tap(label("Reset")); label("No completed operations recorded yet. Use chat or notes, then return here.")
        check(diagnostics.state.value.totals.isEmpty())
        capture(if (largeText) "empty-large" else "empty")
        tap(label("Back to Playground")); label("Playground"); label("Battery diagnostics")
    } catch (t: Throwable) {
        capture(if (largeText) "failure-large" else "failure")
        throw t
    } finally {
        scope.cancel()
        main { activity.finish(); models.clear() }
    }
}
