package dev.kalle.aichat

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.zIndex
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal fun versionDate(time: Long): String = SimpleDateFormat("d MMM yyyy · HH:mm:ss", Locale.getDefault()).format(Date(time))

// Keep exact stored values in the comparison, but display metadata as the note editor does.
@Composable
private fun VersionTextLine(line: VersionLine, notes: List<Note>, showMarker: Boolean) {
    val colour = when (line.change) { -1 -> Danger; 1 -> Mint; else -> Ink }
    val noteColour = line.text.takeIf { line.field == VersionField.COLOUR }?.substringAfter("Colour: ")?.toLongOrNull()
    val sectionColour = line.text.takeIf { line.field == VersionField.SECTION_COLOUR }
        ?.substringAfter("Section colour: ")?.substringBefore(" ·")?.toLongOrNull()
    val swatch = noteColour ?: sectionColour
    val label = when {
        noteColour != null -> "Note colour: ${versionColourName(noteColour)}"
        line.field == VersionField.SECTION_COLOUR -> "Section colour: ${sectionColour?.let(::versionColourName) ?: "Default"}" +
            if (line.text.endsWith("true")) " · Rows below" else " · Section only"
        line.field == VersionField.STORE_ORDER -> "Store order: ${notes.find { it.id == line.text.substringAfter("Store order: ") }?.heading ?: "Unavailable list"}"
        line.field == VersionField.KIND && line.text == "Note · plain" -> "Note"
        line.field == VersionField.KIND && line.text == "List · plain" -> "General list"
        line.field == VersionField.KIND && line.text == "List · shopping" -> "Shopping list"
        line.field == VersionField.KIND && line.text == "List · store_order" -> "Store-order list"
        line.field == VersionField.KIND && line.text == "List · storage" -> "Storage list"
        line.field == VersionField.KIND && line.text == "List · ${BooksWire.KIND}" -> "Books"
        line.field == VersionField.KIND && line.text == "List · ${BookNotesWire.KIND}" -> "Book notes"
        line.field == VersionField.KIND && line.text == "List · ${PodcastNotesWire.KIND}" -> "Podcast notes"
        line.field == VersionField.FLAGS -> line.text.replace("true", "Yes").replace("false", "No").replace("AI context", "Always in AI context")
        else -> line.text
    }
    Row(Modifier.fillMaxWidth().background(if (line.change == 0) Night else colour.copy(alpha = .08f))
        .padding(horizontal = 4.dp, vertical = 3.dp), verticalAlignment = Alignment.Top) {
        if (showMarker) Text(when (line.change) { -1 -> "−"; 1 -> "+"; else -> " " },
            Modifier.width(20.dp), style = Type.body, color = colour)
        if (swatch != null) Box(Modifier.padding(top = 6.dp, end = 8.dp).size(14.dp).background(Color(swatch)))
        Text(label, style = Type.body, color = colour)
    }
}

private fun versionColourName(colour: Long): String {
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV(colour.toInt(), hsv)
    if (hsv[2] < .15f) return "Black"
    if (hsv[1] < .12f) return if (hsv[2] > .9f) "White" else "Grey"
    val hue = when {
        hsv[0] < 15 || hsv[0] >= 345 -> "red"
        hsv[0] < 45 -> "orange"
        hsv[0] < 75 -> "yellow"
        hsv[0] < 165 -> "green"
        hsv[0] < 195 -> "teal"
        hsv[0] < 255 -> "blue"
        hsv[0] < 285 -> "purple"
        else -> "pink"
    }
    return when { hsv[2] < .5f -> "Dark $hue"; hsv[1] < .45f -> "Light $hue"; else -> hue.replaceFirstChar { it.uppercase() } }
}

@Composable
internal fun NoteVersionScreen(id: String, controller: NotesController, dismiss: () -> Unit) {
    val state by controller.ui.collectAsStateWithLifecycle()
    val note = state.notes.find { it.id == id }
    var versions by remember { mutableStateOf<List<NoteVersion>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    var selected by rememberSaveable { mutableStateOf<Long?>(null) }
    var initializedSelection by rememberSaveable { mutableStateOf(false) }
    var compare by rememberSaveable { mutableStateOf<Long?>(null) }
    var choosingComparison by rememberSaveable { mutableStateOf(false) }
    var showFullVersion by rememberSaveable { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val clearEditing = { focus.clearFocus(); keyboard?.hide() }
    val leave = { clearEditing(); controller.checkpointVersions(); dismiss() }
    LaunchedEffect(id, note?.summary, retry) {
        if (versions != null) delay(600)
        try {
            error = null
            versions = withTimeout(10_000) { controller.versions(id) }
            if (!initializedSelection || selected != null && versions.orEmpty().none { it.id == selected }) {
                selected = versions?.firstOrNull()?.id
                initializedSelection = true
            }
        } catch (e: TimeoutCancellationException) { error = "Could not load history: notes are still waiting to save." }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = "Could not load history: ${e.localizedMessage}" }
    }
    Dialog(onDismissRequest = leave, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect { window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE) }
        BackHandler { if (choosingComparison) choosingComparison = false else leave() }
        Column(Modifier.fillMaxSize().background(Night).windowInsetsPadding(WindowInsets.safeDrawing).imePadding()) {
            Row(Modifier.fillMaxWidth().zIndex(1f).background(Night).heightIn(min = 56.dp).padding(end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Tool(R.drawable.ic_back, "Return to note", tint = Ink, action = leave)
                Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                    Text("History", style = Type.heading, color = Ink)
                    note?.let { Text(it.heading, style = Type.small, color = Muted) }
                }
                if (state.undo?.label == "Summary edited" && state.undo?.afterIds == setOf(id))
                    Tool(R.drawable.ic_undoall, "Undo summary edit", tint = Mint) { clearEditing(); controller.undo() }
                if (state.redo?.label == "Summary edited" && state.redo?.afterIds == setOf(id))
                    Tool(R.drawable.ic_redo, "Redo summary edit", tint = Mint) { clearEditing(); controller.redo() }
            }
            Hairline()
            error?.let { Notice(it, Danger, action = "Retry", onAction = { retry++ }) }
            if (versions == null && error == null) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.size(22.dp), color = Mint, strokeWidth = 1.5.dp)
            } else LazyColumn(Modifier.fillMaxSize().clipToBounds().then(if (choosingComparison) Modifier.selectableGroup() else Modifier), state = list, contentPadding = PaddingValues(bottom = 32.dp)) {
                note?.let { current -> item(key = "summary") {
                    Column(Modifier.padding(horizontal = 20.dp, vertical = 16.dp)) {
                        Text("AI summary", style = Type.meta, color = Muted)
                        NoteField(current.summary, "Add a summary…", { controller.editSummary(id, it) }, Type.body.copy(color = Ink),
                            Modifier.fillMaxWidth().padding(top = 8.dp), ruled = true)
                    }
                    Hairline()
                } }
                if (versions.isNullOrEmpty()) item {
                    Text("History starts with the next saved change.", Modifier.padding(20.dp), style = Type.small, color = Muted)
                }
                itemsIndexed(versions.orEmpty(), key = { _, version -> version.id }) { index, version ->
                    val expanded = selected == version.id
                    val older = versions.orEmpty().drop(index + 1)
                    val baseline = older.find { it.id == compare } ?: older.firstOrNull()
                    val sourceIndex = versions.orEmpty().indexOfFirst { it.id == selected }
                    val eligible = choosingComparison && sourceIndex >= 0 && index > sourceIndex
                    val currentBaseline = versions.orEmpty().getOrNull(sourceIndex + 1)?.id
                    val chooseVersion: () -> Unit = {
                        clearEditing(); compare = version.id; choosingComparison = false; showFullVersion = false
                        scope.launch { list.animateScrollToItem(sourceIndex + if (note == null) 0 else 1) }
                    }
                    val rowAction = if (eligible) Modifier.selectable(version.id == (compare ?: currentBaseline), role = Role.RadioButton, onClick = chooseVersion)
                        else Modifier.clickable(role = Role.Button, onClickLabel = if (expanded) "Hide saved changes" else "Show saved changes") {
                            clearEditing(); selected = if (expanded) null else version.id; compare = null; choosingComparison = false; showFullVersion = false
                        }
                    Column {
                        Row(Modifier.fillMaxWidth().semantics {
                            stateDescription = when {
                                eligible && version.id == (compare ?: currentBaseline) -> "Comparison version"
                                expanded -> "Expanded"
                                else -> "Collapsed"
                            }
                        }.then(rowAction).heightIn(min = 56.dp).padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(versionDate(version.savedAt), style = Type.meta, color = if (expanded) Mint else Ink)
                                if (older.isEmpty() || version.note.heading != note?.heading)
                                    Text(if (older.isEmpty()) "First saved version" else version.note.heading,
                                        style = Type.small, color = Muted)
                            }
                            if (eligible) RadioButton(version.id == (compare ?: currentBaseline), onClick = null)
                            else Text(if (expanded) "−" else "+", style = Type.body, color = Muted)
                        }
                        if (expanded) {
                            if (choosingComparison) {
                                Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text("Choose an earlier version", Modifier.weight(1f), style = Type.small, color = Mint)
                                    QuietButton("Cancel", color = Muted) { choosingComparison = false }
                                }
                            } else if (baseline != null && !showFullVersion) {
                                if (older.size == 1) Text("Compared with ${versionDate(baseline.savedAt)}",
                                    Modifier.padding(start = 20.dp, end = 20.dp, bottom = 12.dp), style = Type.small, color = Muted)
                                else QuietButton("Compared with ${versionDate(baseline.savedAt)}",
                                    Modifier.padding(start = 8.dp, end = 8.dp, bottom = 12.dp).semantics { stateDescription = "Change comparison version" }, color = Muted) {
                                    clearEditing(); choosingComparison = true
                                }
                            }
                            val diff = remember(version.note, baseline?.note, showFullVersion) {
                                if (baseline == null || showFullVersion) version.note.versionLines()
                                else versionDiff(baseline.note.versionLines(), version.note.versionLines())
                            }
                            if (!choosingComparison && baseline != null) {
                                QuietButton(if (showFullVersion) "Show changes" else "Show full version",
                                    Modifier.padding(start = 8.dp, bottom = 8.dp), color = Muted) {
                                    clearEditing(); showFullVersion = !showFullVersion
                                }
                            }
                            if (!choosingComparison) SelectionContainer {
                                Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 20.dp)) {
                                    val changes = diff.indices.filter { diff[it].change != 0 }
                                    val visible = if (baseline == null || showFullVersion) diff.indices.toSet()
                                        else changes.flatMap { index -> (index - 1..index + 1).filter {
                                            it in diff.indices && (diff[it].change != 0 || diff[it].field == null)
                                        } }.toSet()
                                    if (visible.isEmpty() && version.note.photos == baseline?.note?.photos)
                                        Text("No visible changes in this comparison.", Modifier.padding(4.dp), style = Type.small, color = Muted)
                                    var previous = -1
                                    diff.forEachIndexed { index, line -> if (index in visible) {
                                        if (index > previous + 1) Text("…", Modifier.padding(start = 24.dp), style = Type.small, color = Muted)
                                        VersionTextLine(line, state.notes, showMarker = baseline != null && !showFullVersion)
                                        previous = index
                                    } }
                                    if (previous >= 0 && previous < diff.lastIndex) Text("…", Modifier.padding(start = 24.dp), style = Type.small, color = Muted)
                                }
                            }
                            if (!choosingComparison) {
                                val full = baseline == null || showFullVersion
                                val photos = if (full) version.note.photos.map { it to 0 } else
                                    baseline!!.note.photos.filter { it !in version.note.photos }.map { it to -1 } +
                                        version.note.photos.filter { it !in baseline.note.photos }.map { it to 1 }
                                if (photos.isNotEmpty()) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                                    .padding(start = 20.dp, end = 20.dp, bottom = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    photos.forEach { (photo, change) -> Column(Modifier.width(112.dp)) {
                                        PhotoImage(controller.image(photo), photo.name, Modifier.size(112.dp).clip(Corner), 280, fit = true)
                                        Text("${when (change) { -1 -> "− "; 1 -> "+ "; else -> "" }}${photo.name}",
                                            style = Type.small, color = when (change) { -1 -> Danger; 1 -> Mint; else -> Ink })
                                    } }
                                }
                            }
                        }
                        Hairline()
                    }
                }
            }
        }
    }
}
