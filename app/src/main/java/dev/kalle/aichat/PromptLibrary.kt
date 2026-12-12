package dev.kalle.aichat

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
internal fun PromptLibrary(vm: ChatViewModel, dismiss: () -> Unit) {
    val notes by vm.promptNotes.collectAsStateWithLifecycle()
    val state by vm.notes.ui.collectAsStateWithLifecycle()
    val undo by vm.promptResetUndo.collectAsStateWithLifecycle()
    val requests by vm.modelRequests.collectAsStateWithLifecycle()
    var editing by rememberSaveable { mutableStateOf<PromptTemplate?>(null) }
    val holder = rememberSaveableStateHolder()
    val leave = { if (editing != null) editing = null else dismiss() }
    Dialog(onDismissRequest = leave,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Column(Modifier.fillMaxSize().background(Night).windowInsetsPadding(WindowInsets.safeDrawing).imePadding()) {
            if (undo != null) Notice("Prompts reset".ui(), action = "Undo".ui(), onAction = vm::undoPromptReset,
                dismiss = { vm.promptResetUndo.value = null })
            val mode = editing
            if (mode != null) key(mode) {
                PromptEditor(notes.getValue(mode), state.catalog, preview = { vm.previewPrompt(mode, it) }, requests = requests,
                    leave = leave, change = vm::savePromptNote, reset = { vm.resetPrompt(mode) }, addTag = vm.notes::addLooseTag)
            } else holder.SaveableStateProvider("overview") {
                PromptOverview(notes.values.toList(), state.catalog, leave, { editing = it }, vm::resetPrompt, vm::resetPrompts)
            }
        }
    }
}

@Composable
private fun PromptOverview(notes: List<Note>, catalog: List<NoteTag>, leave: () -> Unit, open: (PromptTemplate) -> Unit,
                           reset: (PromptTemplate) -> Unit, resetAll: () -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var filters by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var menu by remember { mutableStateOf(false) }
    val visible = notes.filter { (it.matches(query) || it.displayHeading.contains(query, true)) && catalog.filter { tag -> tag.id in filters }.all { tag -> tag.name in it.tags } }
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Tool(R.drawable.ic_back, "Return from system prompts".ui(), tint = Ink, action = leave)
        Text("System prompts".ui(), Modifier.weight(1f), style = Type.display, color = Ink)
        Box {
            Tool(R.drawable.ic_more, "System prompt options".ui()) { menu = true }
            Menu(menu, { menu = false }) {
                if (notes.any { it.promptChanged() }) MenuAction("Reset all prompts to defaults".ui()) { menu = false; resetAll() }
            }
        }
    }
    SearchTags(query, { query = it }, catalog, filters) { filters = ArrayList(it) }
    Hairline()
    if (visible.isEmpty()) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text("Nothing matches".ui(), color = Faint, style = Type.small)
    } else LazyVerticalGrid(columns = GridCells.Fixed(2), modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 40.dp)) {
        items(visible, key = { it.id }) { note ->
            Column(Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Open system prompt".ui()) { open(note.promptTemplate!!) }) {
                Column(Modifier.padding(start = 20.dp, end = 8.dp, top = 14.dp, bottom = 13.dp)) {
                    Row(verticalAlignment = Alignment.Top) {
                        Text(note.displayHeading, Modifier.weight(1f), style = Type.entry, color = Ink, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        if (note.promptChanged()) Tool(R.drawable.ic_retry, ui("Reset @1", note.displayHeading), tint = Mint) { reset(note.promptTemplate!!) }
                    }
                    Text(note.body, Modifier.padding(top = 5.dp, end = 12.dp), color = Muted, style = Type.small,
                        maxLines = 3, overflow = TextOverflow.Ellipsis)
                    FlowRow(Modifier.padding(top = 9.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        catalog.filter { it.name in note.tags }.forEach { TagInline(it.label, Color(it.color)) }
                    }
                }
                Hairline()
            }
        }
    }
}
