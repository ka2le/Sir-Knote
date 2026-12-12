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
            Caps(if (state.recording) "Recording".ui() else "Paused".ui(), color = if (state.recording) Mint else Muted)
            Text(ui("Since @1", diagnosticDate(state.since)), Modifier.padding(top = 4.dp), color = Muted, style = Type.small)
            Text(battery.split(" · ").joinToString(" · ") { it.ui().decimalDisplay() }, Modifier.padding(top = 4.dp), color = Ink, style = Type.small)
            Text(ui("Observed · foreground @1 · background @2", diagnosticDuration(state.foregroundMs), diagnosticDuration(state.backgroundMs)),
                Modifier.padding(top = 4.dp), color = Muted, style = Type.small)
        }
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                QuietButton(if (state.recording) "Pause".ui() else "Resume".ui()) { diagnostics.recording(!state.recording) }
                QuietButton("Reset".ui()) { diagnostics.reset() }
                QuietButton("Refresh".ui()) { diagnostics.refresh() }
            }
        }
        item {
            Text("Work time does not measure battery share. Nested operations can overlap. Battery readings cover the whole phone.".ui(),
                color = Muted, style = Type.small)
            Text("Totals survive restarts. Copy the full report above.".ui(),
                Modifier.padding(top = 6.dp), color = Faint, style = Type.small)
            Hairline(Modifier.padding(top = 12.dp))
        }
        if (state.running.isNotEmpty()) {
            item { Caps("Running".ui(), color = Mint) }
            items(state.running, key = { "running-${it.id}" }) { event ->
                Text(ui("@1 · @2 work · @3 waiting", event.category.ui(), diagnosticDuration(event.workMs), diagnosticDuration(event.waitMs)),
                    color = Ink, style = Type.small)
            }
        }
        item { Caps("Work overview".ui()) }
        if (state.totals.isEmpty()) item {
            Text("No completed operations recorded yet. Use chat or notes, then return here.".ui(), color = Muted, style = Type.small)
        }
        items(state.totals.sortedByDescending { it.workMs }, key = { "${it.category}\n${it.runtime}" }) { total ->
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                    Text(total.category.ui(), Modifier.weight(1f), color = Ink, style = Type.item)
                    Text("${total.calls} ${if (total.calls == 1L) "call".ui() else "calls".ui()}", Modifier.padding(start = 8.dp), color = Mint, style = Type.number)
                }
                if (total.runtime.isNotEmpty()) Text(total.runtime.displayRuntime(), color = Faint, style = Type.meta)
                Text(ui("@1 work · @2 in background · @3 waiting", diagnosticDuration(total.workMs), diagnosticDuration(total.backgroundMs), diagnosticDuration(total.waitMs)),
                    color = Muted, style = Type.small)
                if (total.input + total.output > 0) Text(ui("@1 input / @2 output tokens", total.input, total.output), color = Muted, style = Type.small)
                if (total.cancelled + total.failed + total.interrupted > 0)
                    Text(ui("@1 cancelled · @2 failed · @3 interrupted", total.cancelled, total.failed, total.interrupted), color = Muted, style = Type.small)
                if (total.httpCalls > 0) Text(ui("@1 HTTP requests · @2 · @3 B sent / @4 B received (bodies)", total.httpCalls, diagnosticDuration(total.httpMs), total.sent, total.received),
                    color = Muted, style = Type.small)
                Hairline(Modifier.padding(top = 6.dp))
            }
        }
        if (state.recent.isNotEmpty()) {
            item { Caps("Recent operations".ui()) }
            items(state.recent.takeLast(16).reversed(), key = { "recent-${it.id}" }) { event ->
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text("${event.category.ui()} · ${event.outcome.ui()}", color = Ink, style = Type.small)
                    Text("${diagnosticDate(event.at)} · ${event.reason.ui()}", color = Faint, style = Type.meta)
                    Text(ui("@1 work · @2 background", diagnosticDuration(event.workMs), diagnosticDuration(event.backgroundMs)),
                        color = Muted, style = Type.small)
                }
            }
        }
    }
}
