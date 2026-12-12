package dev.kalle.aichat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
internal fun CalculatorScreen(vm: ChatViewModel, running: Boolean, pickModel: () -> Unit) {
    val trials by vm.trials.collectAsStateWithLifecycle()
    val ui by vm.ui.collectAsStateWithLifecycle()
    val notes by vm.notes.ui.collectAsStateWithLifecycle()
    var picking by rememberSaveable { mutableStateOf(false) }
    val trial = trials.getValue(Experiment.CALCULATOR)
    var field by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue(trial.input)) }
    if (field.text != trial.input) field = TextFieldValue(trial.input, TextRange(trial.input.length))
    var committed by rememberSaveable { mutableStateOf(false) }
    var attempted by rememberSaveable { mutableStateOf(false) }
    val direct = remember(trial.input) { directCalculation(trial.input) }
    val calculation = remember(direct) { direct?.let { runCatching { Arithmetic(it.front).evaluate() } } }
    val result = calculation?.getOrNull()
    fun update(value: TextFieldValue) { field = value; vm.experimentInput(Experiment.CALCULATOR, value.text); committed = false; attempted = false }
    fun key(label: String) {
        if (label == "C") { update(TextFieldValue("")); return }
        if (label == "=") { attempted = true; committed = result != null; return }
        var current = field
        if (committed && result != null) current = if (label in listOf("+", "−", "×", "÷", "²", "%")) TextFieldValue(result, TextRange(result.length)) else TextFieldValue("")
        val start = current.selection.min; val end = current.selection.max
        val insertion = when (label) { "√" -> "sqrt("; "²" -> "^2"; else -> label }
        if (label == "⌫") {
            val from = if (start == end) (start - 1).coerceAtLeast(0) else start
            update(TextFieldValue(current.text.removeRange(from, end), TextRange(from)))
        } else {
            val text = current.text.replaceRange(start, end, insertion)
            update(TextFieldValue(text, TextRange(start + insertion.length)))
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(field, { update(it) }, Modifier.fillMaxWidth(), label = { Text("Expression or words".ui()) },
            textStyle = Type.number.copy(fontWeight = FontWeight.Normal, fontSize = 17.sp, color = Ink),
            placeholder = { Text("9²*(4+6  or  roten ur 12".ui()) }, minLines = 2, maxLines = 4, readOnly = running)
        if (direct != null && direct.front != trial.input.trim()) Text("= ${direct.front.decimalDisplay()}", color = Faint, style = Type.meta.copy(fontSize = 12.sp))
        Box(Modifier.fillMaxWidth().heightIn(min = 72.dp), contentAlignment = Alignment.CenterEnd) {
            SelectionContainer { Text(result?.decimalDisplay() ?: "", color = Mint, style = Type.display.copy(fontSize = 44.sp, lineHeight = 52.sp, fontWeight = FontWeight.Normal), maxLines = 1) }
        }
        if (attempted && calculation?.isFailure == true) Text(calculation.exceptionOrNull()?.message?.messageText() ?: "Check the expression.".ui(), color = Danger)
        listOf(listOf("√", "²", "%", "⌫"), listOf("C", "(", ")", "÷"), listOf("7", "8", "9", "×"),
            listOf("4", "5", "6", "−"), listOf("1", "2", "3", "+"), listOf("0", ".".decimalDisplay(), "π", "=")).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                row.forEach { label ->
                    val equals = label == "="
                    val operator = label in listOf("÷", "×", "−", "+", "√", "²", "%", "(", ")")
                    Box(Modifier.weight(1f).height(56.dp).clip(Corner).background(when { equals -> Ink; operator -> Raised; else -> Panel })
                        .clickable(enabled = !running, role = Role.Button) { key(label) }, contentAlignment = Alignment.Center) {
                        Text(label, color = when { equals -> Night; label == "C" || label == "⌫" -> Muted; operator -> Mint; else -> Ink },
                            style = Type.number.copy(fontWeight = FontWeight.Normal, fontSize = 21.sp))
                    }
                }
            }
        }
        Row(Modifier.padding(top = 4.dp)) {
            if (trial.input.isBlank()) QuietButton("Try example".ui(), enabled = !running) { vm.workedExample(Experiment.CALCULATOR) }
            if (notes.notes.any { it.hasContent }) QuietButton("Use a note".ui(), enabled = !running) { picking = true }
        }
        if (running) Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 1.5.dp, color = Mint)
            Text(ui.status.messageText(), Modifier.weight(1f).padding(start = 12.dp), color = Muted, style = Type.small)
            QuietButton("Stop".ui(), action = vm::stop)
        } else if (direct == null && trial.input.isNotBlank()) {
            if (ui.model == null) PrimaryButton("Choose a model for free-form text".ui(), action = pickModel)
            else PrimaryButton("Interpret with AI".ui(), enabled = !ui.busy && trial.input.length <= PLAYGROUND_INPUT_LIMIT) { vm.runExperiment(Experiment.CALCULATOR) }
        }
        trial.findings?.singleOrNull()?.let { finding ->
            Text(finding.back, color = Ink, style = Type.small)
            if (finding.front.isNotBlank()) QuietButton(ui("Use @1", finding.front)) { update(TextFieldValue(finding.front, TextRange(finding.front.length))) }
        }
        (trial.error ?: ui.error)?.let { Text(it.messageText(), color = Danger) }
    }
    if (picking) NoteSourcePicker(notes.notes, dismiss = { picking = false }) {
        update(TextFieldValue(it.playgroundText(), TextRange(it.playgroundText().length))); picking = false
    }
}
