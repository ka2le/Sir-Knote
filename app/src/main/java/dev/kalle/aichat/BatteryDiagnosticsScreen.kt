package dev.kalle.aichat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
internal fun BatteryDiagnosticsScreen(diagnostics: BatteryDiagnostics) {
    val state by diagnostics.state.collectAsStateWithLifecycle()
    val battery by diagnostics.latestSample.collectAsStateWithLifecycle()
    DisposableEffect(diagnostics) { diagnostics.refresh(); onDispose {} }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 20.dp),
        contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Caps(if (state.recording) "Recording" else "Paused", color = if (state.recording) Mint else Muted)
            Text("Since ${diagnosticDate(state.since)}", Modifier.padding(top = 4.dp), color = Muted, style = Type.small)
            Text(battery, Modifier.padding(top = 4.dp), color = Ink, style = Type.small)
            Text("Observed · foreground ${diagnosticDuration(state.foregroundMs)} · background ${diagnosticDuration(state.backgroundMs)}",
                Modifier.padding(top = 4.dp), color = Muted, style = Type.small)
        }
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                QuietButton(if (state.recording) "Pause" else "Resume") { diagnostics.recording(!state.recording) }
                QuietButton("Reset") { diagnostics.reset() }
                QuietButton("Refresh") { diagnostics.refresh() }
            }
        }
        item {
            Text("Work time does not measure battery share. Nested operations can overlap. Battery readings cover the whole phone.",
                color = Muted, style = Type.small)
            Text("Totals survive restarts. Copy the full report above.",
                Modifier.padding(top = 6.dp), color = Faint, style = Type.small)
            Hairline(Modifier.padding(top = 12.dp))
        }
        if (state.running.isNotEmpty()) {
            item { Caps("Running", color = Mint) }
            items(state.running, key = { "running-${it.id}" }) { event ->
                Text("${event.category} · ${diagnosticDuration(event.workMs)} work · ${diagnosticDuration(event.waitMs)} waiting",
                    color = Ink, style = Type.small)
            }
        }
        item { Caps("Work overview") }
        if (state.totals.isEmpty()) item {
            Text("No completed operations recorded yet. Use chat or notes, then return here.", color = Muted, style = Type.small)
        }
        items(state.totals.sortedByDescending { it.workMs }, key = { "${it.category}\n${it.runtime}" }) { total ->
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                    Text(total.category, Modifier.weight(1f), color = Ink, style = Type.item)
                    Text("${total.calls} ${if (total.calls == 1L) "call" else "calls"}", Modifier.padding(start = 8.dp), color = Mint, style = Type.number)
                }
                if (total.runtime.isNotEmpty()) Text(total.runtime, color = Faint, style = Type.meta)
                Text("${diagnosticDuration(total.workMs)} work · ${diagnosticDuration(total.backgroundMs)} in background · ${diagnosticDuration(total.waitMs)} waiting",
                    color = Muted, style = Type.small)
                if (total.input + total.output > 0) Text("${total.input} input / ${total.output} output tokens", color = Muted, style = Type.small)
                if (total.cancelled + total.failed + total.interrupted > 0)
                    Text("${total.cancelled} cancelled · ${total.failed} failed · ${total.interrupted} interrupted", color = Muted, style = Type.small)
                if (total.httpCalls > 0) Text("${total.httpCalls} HTTP requests · ${diagnosticDuration(total.httpMs)} · ${total.sent} B sent / ${total.received} B received (bodies)",
                    color = Muted, style = Type.small)
                Hairline(Modifier.padding(top = 6.dp))
            }
        }
        if (state.recent.isNotEmpty()) {
            item { Caps("Recent operations") }
            items(state.recent.takeLast(16).reversed(), key = { "recent-${it.id}" }) { event ->
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text("${event.category} · ${event.outcome}", color = Ink, style = Type.small)
                    Text("${diagnosticDate(event.at)} · ${event.reason}", color = Faint, style = Type.meta)
                    Text("${diagnosticDuration(event.workMs)} work · ${diagnosticDuration(event.backgroundMs)} background",
                        color = Muted, style = Type.small)
                }
            }
        }
    }
}
