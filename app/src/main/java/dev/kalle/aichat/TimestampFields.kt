package dev.kalle.aichat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The same editable ledger column as box numbers, with date and time kept beside the entry. */
@Composable
@OptIn(ExperimentalMaterial3Api::class)
internal fun TimestampFields(item: CheckItem, edit: (String) -> Unit, nextFocus: FocusRequester,
                             inline: Boolean = false, next: () -> Unit) {
    val value = TimestampedList.display(item)
    val date = value.substringBefore(' ')
    val time = value.substringAfter(' ', "")
    val timeFocus = remember { FocusRequester() }
    var active by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf<String?>(null) }
    val keyboard = LocalSoftwareKeyboardController.current
    val floating = LocalFloatingInput.current != null
    val invalid = item.timestampDraft != null
    val style = Type.number.copy(fontSize = 12.sp, lineHeight = 18.sp, color = if (invalid) Danger else if (item.checked) Faint else Mint)
    val stamp = remember { BringIntoViewRequester() }
    var stampSize by remember { mutableStateOf(IntSize.Zero) }
    if (active && !floating && stampSize.height > 0) {
        val density = LocalDensity.current
        val imeHeight = WindowInsets.ime.getBottom(density)
        // The text field reveals only its caret. Include the picker and, when the
        // event wraps below its stamp, the first line identifying the event.
        val firstLine = if (inline) with(density) { Type.item.lineHeight.toPx() } else 0f
        LaunchedEffect(stampSize, imeHeight, firstLine) {
            withFrameNanos { }
            stamp.bringIntoView(Rect(0f, 0f, stampSize.width.toFloat(), stampSize.height + firstLine))
        }
    }
    Column(Modifier.onFocusChanged { active = it.hasFocus }
        .bringIntoViewRequester(stamp).onSizeChanged { stampSize = it }
        .semantics { if (invalid) error("Use yyyy-MM-dd and HH:mm".ui()) }) {
        val em = with(LocalDensity.current) { style.fontSize.toDp() }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NoteField(date, "Date".ui(), { edit("$it $time") }, style,
                (if (inline) Modifier.width(em * 6.25f) else Modifier.fillMaxWidth())
                    .focusProperties { this.next = timeFocus }.padding(vertical = 5.dp), singleLine = true, next = { timeFocus.requestFocus() })
            NoteField(time, "Time".ui(), { edit("$date $it") }, style,
                (if (inline) Modifier.width(em * 3.25f) else Modifier.fillMaxWidth())
                    .focusRequester(timeFocus).focusProperties { this.next = nextFocus }.padding(vertical = 5.dp), singleLine = true, next = next)
        }
        if (invalid) Text("yyyy-MM-dd\nHH:mm".ui(), style = Type.tiny, color = Danger, modifier = Modifier.padding(vertical = 4.dp))
        if (!floating && (active || menu || picking != null)) Box {
            TextButton(onClick = { menu = true }, contentPadding = PaddingValues(horizontal = 0.dp)) {
                Text("Pick…".ui(), style = Type.tiny, color = Mint)
            }
            Menu(menu, { menu = false }) {
                MenuAction("Pick date".ui()) { menu = false; keyboard?.hide(); picking = "date" }
                MenuAction("Pick time".ui()) { menu = false; keyboard?.hide(); picking = "time" }
            }
        }
    }
    if (picking == "date") {
        val initial = runCatching { LocalDate.parse(date) }.getOrNull()?.takeIf { it.year in 1..9999 } ?: LocalDate.now()
        val picker = rememberDatePickerState(initialSelectedDateMillis = initial.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
            yearRange = 1..9999)
        DatePickerDialog(onDismissRequest = { picking = null },
            confirmButton = { TextButton(enabled = picker.selectedDateMillis != null, onClick = {
                picker.selectedDateMillis?.let { edit("${Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()} $time") }
                picking = null
            }) { Text("Use date".ui()) } },
            dismissButton = { TextButton(onClick = { picking = null }) { Text("Cancel".ui()) } }) {
            DatePicker(picker, showModeToggle = false)
        }
    }
    if (picking == "time") {
        val initial = runCatching { LocalTime.parse(time, DateTimeFormatter.ofPattern("HH:mm")) }.getOrNull() ?: LocalTime.now()
        val picker = rememberTimePickerState(initialHour = initial.hour, initialMinute = initial.minute, is24Hour = true)
        AlertDialog(onDismissRequest = { picking = null },
            confirmButton = { TextButton(onClick = {
                edit("$date ${String.format(Locale.ROOT, "%02d:%02d", picker.hour, picker.minute)}"); picking = null
            }) { Text("Use time".ui()) } },
            dismissButton = { TextButton(onClick = { picking = null }) { Text("Cancel".ui()) } },
            text = { TimePicker(picker) })
    }
}
