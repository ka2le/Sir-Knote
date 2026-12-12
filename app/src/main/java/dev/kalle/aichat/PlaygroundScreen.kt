package dev.kalle.aichat

import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

private val Experiment.accent: Color get() = when (this) {
    Experiment.CALCULATOR -> Mint
    Experiment.ACTIONS -> Color(0xFFECCA87)
    Experiment.RECALL -> Color(0xFF99C5E8)
    Experiment.RULES -> Color(0xFFC5ACEE)
}

@Composable
internal fun PlaygroundScreen(vm: ChatViewModel, settings: () -> Unit, pickModel: () -> Unit, task: (ActionPage) -> Unit) {
    val selected by vm.selectedTool.collectAsStateWithLifecycle()
    val diagnosticsOpen by vm.diagnosticsOpen.collectAsStateWithLifecycle()
    val oneSendOpen by vm.oneSendOpen.collectAsStateWithLifecycle()
    if (oneSendOpen) {
        OneSendScreen(vm.oneSend, back = { vm.oneSendOpen.value = false })
        return
    }
    val running by vm.runningExperiment.collectAsStateWithLifecycle()
    val holder = rememberSaveableStateHolder()
    val tool = selected
    val detail = tool != null || diagnosticsOpen
    val context = LocalContext.current
    val chat by vm.ui.collectAsStateWithLifecycle()
    val back = { vm.selectedTool.value = null; vm.diagnosticsOpen.value = false }
    BackHandler(enabled = detail, onBack = back)
    Column(Modifier.fillMaxSize().background(Night).windowInsetsPadding(WindowInsets.safeDrawing).imePadding()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(start = if (!detail) 20.dp else 4.dp, end = 4.dp, top = 4.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (detail) Tool(R.drawable.ic_back, "Back to Playground".ui(), tint = Ink, action = back)
            Text(if (diagnosticsOpen) "Battery diagnostics".ui() else tool?.title?.ui() ?: "Playground".ui(), Modifier.weight(1f).padding(start = if (detail) 4.dp else 0.dp),
                style = if (!detail) Type.display else Type.heading, color = Ink, maxLines = if (diagnosticsOpen) 2 else 1)
            if (diagnosticsOpen) Tool(R.drawable.ic_copy, "Copy battery report".ui()) {
                context.getSystemService(ClipboardManager::class.java).setPrimaryClip(
                    ClipData.newPlainText("Battery diagnostics".ui(), vm.diagnostics.report(chat.model)))
            } else if (ModelFeatures.PAGE_ACTIONS) Tool(R.drawable.ic_task, ui("Ask AI about @1", tool?.title?.ui() ?: "Playground".ui())) { task(ActionPage.Playground(tool)) }
            Tool(R.drawable.ic_settings, "Settings".ui(), action = settings)
        }
        if (diagnosticsOpen) BatteryDiagnosticsScreen(vm.diagnostics)
        else if (tool == null) {
            Hairline(Modifier.padding(top = 8.dp))
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                Experiment.entries.forEachIndexed { index, entry ->
                    Row(Modifier.fillMaxWidth().clickable { vm.selectedTool.value = entry }.padding(horizontal = 20.dp, vertical = 16.dp),
                        verticalAlignment = Alignment.Top) {
                        Text("%02d".format(index + 1), Modifier.width(40.dp).padding(top = 5.dp), color = entry.accent,
                            style = Type.number.copy(fontSize = 14.sp))
                        Column {
                            Text(entry.title.ui(), color = Ink, style = Type.entry)
                            Text(if (running == entry) "Running…".ui() else entry.description.ui(), Modifier.padding(top = 4.dp),
                                color = if (running == entry) Mint else Muted, style = Type.small)
                        }
                    }
                    Hairline()
                }
                Row(Modifier.fillMaxWidth().clickable { vm.diagnosticsOpen.value = true }
                    .padding(horizontal = 20.dp, vertical = 16.dp), verticalAlignment = Alignment.Top) {
                    Text("%02d".format(Experiment.entries.size + 1), Modifier.width(40.dp).padding(top = 5.dp),
                        color = Mint, style = Type.number.copy(fontSize = 14.sp))
                    Column {
                        Text("Battery diagnostics".ui(), color = Ink, style = Type.entry)
                        Text("AI work, Keep requests and background activity. Copy a report.".ui(), Modifier.padding(top = 4.dp),
                            color = Muted, style = Type.small)
                    }
                }
                Hairline()
                Row(Modifier.fillMaxWidth().clickable { vm.oneSendOpen.value = true }
                    .padding(horizontal = 20.dp, vertical = 16.dp), verticalAlignment = Alignment.Top) {
                    Text("%02d".format(Experiment.entries.size + 2), Modifier.width(40.dp).padding(top = 5.dp),
                        color = Mint, style = Type.number.copy(fontSize = 14.sp))
                    Column {
                        Text("OneSend", color = Ink, style = Type.entry)
                        Text("Split expenses. Link people. Send once.".ui(), Modifier.padding(top = 4.dp), color = Muted, style = Type.small)
                    }
                }
                Hairline()
            }
        } else holder.SaveableStateProvider(tool.name) { ExperimentScreen(vm, tool, running == tool, pickModel) }
    }
}

@Composable
private fun ExperimentScreen(vm: ChatViewModel, tool: Experiment, running: Boolean, pickModel: () -> Unit) {
    if (tool == Experiment.CALCULATOR) { CalculatorScreen(vm, running, pickModel); return }
    val trials by vm.trials.collectAsStateWithLifecycle()
    val trial = trials.getValue(tool)
    val ui by vm.ui.collectAsStateWithLifecycle()
    val notes by vm.notes.ui.collectAsStateWithLifecycle()
    var picking by rememberSaveable { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val direct = remember(tool, trial.input) { if (tool == Experiment.CALCULATOR) directCalculation(trial.input) else null }
    val tooLong = trial.input.length > PLAYGROUND_INPUT_LIMIT
    val showPicker = notes.notes.any { it.title.isNotBlank() || it.body.isNotBlank() || it.items.any { item -> item.text.isNotBlank() } }

    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedTextField(trial.input, { vm.experimentInput(tool, it) }, Modifier.fillMaxWidth(), readOnly = running,
            label = { Text(tool.inputLabel.ui()) }, minLines = 3, maxLines = 7,
            placeholder = if (tool == Experiment.CALCULATOR) { { Text("Type a request or paste one amount per line.".ui()) } } else null,
            isError = tooLong, supportingText = if (tooLong) { { Text(ui("Shorten the text to @1 characters (@2 entered).", PLAYGROUND_INPUT_LIMIT, trial.input.length)) } } else null)
        if (trial.input.isBlank() || showPicker) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (trial.input.isBlank()) QuietButton("Try example".ui(), enabled = !running) { focus.clearFocus(); vm.workedExample(tool) }
            if (showPicker) QuietButton("Use a note".ui(), enabled = !running) { picking = true }
        }
        if (running) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 1.5.dp, color = Mint)
                Text(ui.status.messageText(), Modifier.weight(1f), color = Muted, style = Type.small)
                QuietButton("Stop".ui(), action = vm::stop)
            }
        } else if (direct != null && !tooLong) {
            key(trial.input) { CalculationPreview(direct.copy(back = direct.back.messageText()), trial.input) }
        } else if (ui.model == null) {
            PrimaryButton("Choose local model".ui(), enabled = !ui.busy, action = pickModel)
        } else PrimaryButton(tool.runLabel.ui(), enabled = !ui.busy && !tooLong && trial.input.isNotBlank()) {
            focus.clearFocus(); vm.runExperiment(tool)
        }
        if (!running && ui.busy) Caps("Waiting for the current operation".ui())
        ui.error?.let { Row(verticalAlignment = Alignment.CenterVertically) {
            Text(it.messageText(), Modifier.weight(1f), color = Danger)
            Tool(R.drawable.ic_close, "Dismiss error".ui(), action = vm::clearError)
        } }
        trial.error?.let { Text(it.messageText(), color = Danger) }
        trial.findings?.let { rows ->
            Hairline(Modifier.padding(vertical = 6.dp))
            if (trial.exampleResult) Caps("Worked example".ui(), color = tool.accent)
            key(trial.resultId) {
                if (rows.isEmpty()) Text(when (tool) {
                    Experiment.ACTIONS -> "No unfinished tasks found.".ui()
                    Experiment.RECALL -> "No facts to quiz you on.".ui()
                    else -> "No rule to test.".ui()
                }, color = Muted)
                else when (tool) {
                    Experiment.CALCULATOR -> CalculationPreview(rows.single(), trial.input)
                    Experiment.ACTIONS -> ActionSelection(rows, notes.ready && !running,
                        notes.notes.any { it.id == trial.savedChecklist }, vm::keepActions)
                    Experiment.RECALL -> RecallDeck(rows)
                    Experiment.RULES -> rows.forEach { RuleCase(it) }
                }
            }
        }
    }
    if (picking) NoteSourcePicker(notes.notes, dismiss = { picking = false }) {
        vm.experimentInput(tool, it.playgroundText())
        picking = false
        focus.clearFocus()
    }
}

@Composable
private fun CalculationPreview(row: Finding, source: String) {
    var expression by rememberSaveable { mutableStateOf(row.front) }
    var answer by rememberSaveable { mutableStateOf<String?>(null) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxWidth().background(Panel, Corner).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(row.back, color = Ink)
        if (row.front.isBlank()) Text("Add the missing detail above and suggest again.".ui(), color = Muted)
        else {
            OutlinedTextField(expression, { expression = it; answer = null; error = null }, Modifier.fillMaxWidth(),
                label = { Text("Expression".ui()) }, maxLines = 3)
            val unused = remember(source, expression) { unusedNumbers(source, expression) }
            if (unused.isNotEmpty()) Text("Check unused numbers from your text · ".ui() + unused.joinToString(", "), color = Experiment.ACTIONS.accent)
            PrimaryButton("Calculate".ui(), enabled = expression.isNotBlank()) {
                try { answer = Arithmetic(expression).evaluate(); error = null }
                catch (e: IllegalArgumentException) { error = e.message }
            }
            error?.let { Text(it.messageText(), color = Danger) }
            answer?.let { SelectionContainer { Text(it.decimalDisplay(), color = Mint, style = Type.title) } }
        }
    }
}

@Composable
private fun ActionSelection(rows: List<Finding>, enabled: Boolean, saved: Boolean, save: (List<String>) -> Unit) {
    var selected by rememberSaveable { mutableStateOf(ArrayList(rows.map { it.front })) }
    rows.forEach { row ->
        val included = row.front in selected
        Row(Modifier.fillMaxWidth().clip(Corner).background(Panel)
            .toggleable(included, enabled = !saved, role = Role.Checkbox) {
                selected = ArrayList(if (included) selected - row.front else selected + row.front)
            }.padding(end = 12.dp, top = 4.dp, bottom = 10.dp), verticalAlignment = Alignment.Top) {
            Tick(included, row.front, null)
            Column(Modifier.padding(top = 12.dp)) {
                Text(row.front, color = Ink, style = Type.item)
                Text("“${row.back}”", Modifier.padding(top = 2.dp), color = Muted, style = Type.small)
            }
        }
    }
    PrimaryButton(if (saved) "Open saved checklist".ui() else ui("Save checklist (@1)", selected.size), enabled = enabled && (saved || selected.isNotEmpty())) {
        save(selected)
    }
}

@Composable
private fun RecallDeck(rows: List<Finding>) {
    var index by rememberSaveable { mutableIntStateOf(0) }
    var revealed by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().background(Panel, Corner).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Caps(ui("Card @1 of @2", index + 1, rows.size), color = Experiment.RECALL.accent)
        Text(rows[index].front, color = Ink, style = Type.entry)
        if (revealed) Text(rows[index].back, color = Ink, style = Type.item)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            QuietButton("Previous".ui(), enabled = index > 0) { index--; revealed = false }
            PrimaryButton(if (!revealed) "Reveal answer".ui() else if (index == rows.lastIndex) "Start again".ui() else "Next card".ui()) {
                if (!revealed) revealed = true else { index = (index + 1) % rows.size; revealed = false }
            }
        }
    }
}

@Composable
private fun RuleCase(row: Finding) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clip(Corner).background(Panel)
        .clickable { expanded = !expanded }.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(row.front, color = Ink, style = Type.item)
        if (expanded) Text(row.back, color = Muted, style = Type.small)
        Caps(if (expanded) "Hide ruling".ui() else "Show ruling".ui(), color = Experiment.RULES.accent)
    }
}

@Composable
internal fun NoteSourcePicker(notes: List<Note>, dismiss: () -> Unit, use: (Note) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val visible = remember(notes, query) { notes.filter { it.matches(query) && it.playgroundText().isNotBlank() } }
    AlertDialog(onDismissRequest = dismiss, containerColor = Panel, title = { Text("Use a note".ui()) }, text = {
        Column {
            PlainField(query, { query = it }, "Search notes".ui(), Modifier.fillMaxWidth())
            if (visible.isEmpty()) Text("No matching notes".ui(), Modifier.padding(vertical = 14.dp), color = Muted, style = Type.small)
            LazyColumn(Modifier.heightIn(max = 340.dp)) {
                items(visible, key = { it.id }) { note ->
                    Text(note.displayHeading, Modifier.fillMaxWidth().clickable { use(note) }.padding(vertical = 14.dp), color = Ink,
                        style = Type.small.copy(fontSize = 15.5.sp), maxLines = 2)
                    Hairline(color = Rule)
                }
            }
        }
    }, confirmButton = { QuietButton("Cancel".ui(), color = Muted, action = dismiss) })
}
