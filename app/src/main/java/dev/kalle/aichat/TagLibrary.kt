package dev.kalle.aichat

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
internal fun TagLibrary(vm: ChatViewModel, dismiss: () -> Unit) {
    val state by vm.notes.ui.collectAsStateWithLifecycle()
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    val holder = rememberSaveableStateHolder()
    val tag = state.catalog.find { it.id == editing }
    val leave = { if (editing != null) editing = null else dismiss() }
    Dialog(onDismissRequest = leave,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Column(Modifier.fillMaxSize().background(Night).windowInsetsPadding(WindowInsets.safeDrawing).imePadding()) {
            state.error?.let { Notice(it, Danger, dismiss = vm.notes::clearError) }
            if (tag != null) key(tag.id) {
                TagEditor(tag, state.catalog, leave, vm::updateTag) { vm.deleteTag(tag.id); editing = null }
            }
            else holder.SaveableStateProvider("overview") {
                var query by rememberSaveable { mutableStateOf("") }
                Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Tool(R.drawable.ic_back, "Return from tags", tint = Ink, action = leave)
                    Text("Tags", Modifier.weight(1f), style = Type.display, color = Ink)
                    Tool(R.drawable.ic_plus, "New tag", enabled = state.ready, tint = Mint) {
                        val names = state.catalog.map { it.name }.toSet()
                        var name = "Untitled tag"
                        var index = 2
                        while (name in names) name = "Untitled tag ${index++}"
                        vm.notes.addTag(name, starterTags[state.catalog.size % starterTags.size].color)?.let { added ->
                            editing = vm.notes.ui.value.catalog.first { it.name == added }.id
                        }
                    }
                }
                PlainField(query, { query = it }, "Search", Modifier.fillMaxWidth().padding(horizontal = 20.dp))
                Hairline()
                val visible = state.catalog.filter { tag ->
                    listOf(tag.name, tag.shorthand, tag.meaning, tag.titleDraft.orEmpty()).any { it.contains(query.trim(), true) }
                }
                if (visible.isEmpty()) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("Nothing matches", color = Faint, style = Type.small)
                } else LazyVerticalGrid(columns = GridCells.Fixed(2), modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 40.dp)) {
                    items(visible, key = { it.id }) { entry ->
                        Column(Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Open tag") { editing = entry.id }) {
                            Column(Modifier.padding(start = 20.dp, end = 12.dp, top = 14.dp, bottom = 14.dp)) {
                                Text((entry.titleDraft ?: entry.name).ifBlank { entry.name }, color = Ink, style = Type.entry, maxLines = 3, overflow = TextOverflow.Ellipsis)
                                if (entry.loose) Text("Loose tag", Modifier.padding(top = 5.dp), color = Muted, style = Type.small)
                                if (entry.meaning.isNotEmpty()) Text(entry.meaning, Modifier.padding(top = 5.dp), color = Muted,
                                    style = Type.small, maxLines = 3, overflow = TextOverflow.Ellipsis)
                                Box(Modifier.padding(top = 9.dp)) { TagInline(entry.label, Color(entry.color)) }
                            }
                            Hairline()
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TagEditor(tag: NoteTag, catalog: List<NoteTag>, leave: () -> Unit, change: (NoteTag) -> Unit, delete: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val title = tag.titleDraft ?: tag.name
    val duplicate = catalog.any { it.id != tag.id && it.name.equals(title.trim(), true) }
    val invalid = title.isBlank() || duplicate
    val focus = LocalFocusManager.current
    val bodyFocus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Tool(R.drawable.ic_back, "Save and return to tags", tint = Ink) { focus.clearFocus(); leave() }
        Spacer(Modifier.weight(1f))
        Box {
            Tool(R.drawable.ic_more, "Tag options") { menu = true }
            Menu(menu, { menu = false }) {
                MenuAction("Delete", color = Danger) { menu = false; focus.clearFocus(); delete() }
            }
        }
    }
    LazyColumn(Modifier.fillMaxSize().pointerInput(tag.id) {
        detectTapGestures(onTap = { bodyFocus.requestFocus(); keyboard?.show() })
    }, contentPadding = PaddingValues(bottom = 40.dp)) {
        item(key = "header") {
            Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 2.dp)) {
                NoteField(title, "Title", { text ->
                    val valid = text.isNotBlank() && catalog.none { other -> other.id != tag.id && other.name.equals(text.trim(), true) }
                    change(tag.copy(name = if (valid) text.trim() else tag.name, titleDraft = text))
                }, Type.title.copy(color = Ink), Modifier.fillMaxWidth(), next = { bodyFocus.requestFocus() })
                if (invalid) Text(if (duplicate) "That tag name is already in use" else "A tag needs a name", color = Danger, style = Type.tiny)
                Row(Modifier.padding(top = 6.dp)) {
                    listOf(false to "Configured", true to "Loose").forEach { (loose, label) ->
                        Row(Modifier.weight(1f).selectable(tag.loose == loose, role = Role.RadioButton) { change(tag.copy(loose = loose)) },
                            verticalAlignment = Alignment.CenterVertically) {
                            Tick(tag.loose == loose, "", null)
                            Text(label, color = Ink, style = Type.small)
                        }
                    }
                }
                Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Short", Modifier.padding(end = 12.dp), color = Muted, style = Type.small)
                    NoteField(tag.shorthand, "Shorthand", { change(tag.copy(shorthand = it)) }, Type.small.copy(color = Ink), Modifier.weight(1f), singleLine = true)
                }
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 8.dp)) {
                    starterTags.map { it.color }.distinct().forEachIndexed { index, color ->
                        Box(Modifier.size(48.dp).semantics { contentDescription = "Tag color ${index + 1}" }
                            .selectable(tag.color == color, role = Role.RadioButton) { change(tag.copy(color = color)) }, contentAlignment = Alignment.Center) {
                            Box(Modifier.size(if (tag.color == color) 22.dp else 14.dp).background(Color(color), Corner))
                        }
                    }
                }
            }
        }
        item(key = "description") {
            NoteField(tag.meaning, "Description", { change(tag.copy(meaning = it)) }, Type.body.copy(color = Ink),
                Modifier.fillMaxWidth().focusRequester(bodyFocus).padding(horizontal = 20.dp).heightIn(min = 320.dp), ruled = true)
        }
    }
}
