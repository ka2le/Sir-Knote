package dev.kalle.aichat

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PromptEditor(note: Note, catalog: List<NoteTag>, preview: (String) -> ModelRequest,
                          requests: Map<PromptMode, ModelRequest>, leave: () -> Unit, change: (Note) -> Unit,
                          reset: () -> Unit, addTag: (String, Long) -> String?) {
    val mode = requireNotNull(note.promptTemplate)
    var view by rememberSaveable { mutableStateOf("Edit") }
    var menu by remember { mutableStateOf(false) }
    var tags by rememberSaveable { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val bodyFocus = remember { FocusRequester() }
    val context = LocalContext.current
    Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Tool(R.drawable.ic_back, "Save and return to system prompts".ui(), tint = Ink) { focus.clearFocus(); leave() }
        Spacer(Modifier.weight(1f))
        Tool(R.drawable.ic_copy, "Copy system prompt".ui()) {
            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(note.displayHeading, note.body))
        }
        Box {
            Tool(R.drawable.ic_more, "System prompt views".ui()) { menu = true }
            Menu(menu, { menu = false }) {
                listOf("Edit", "Assembled", "Last request").forEach { tab ->
                    MenuAction(tab.ui()) { focus.clearFocus(); menu = false; view = tab }
                }
            }
        }
    }
    key(view) {
        val tapToType = if (view != "Edit") Modifier else Modifier.pointerInput(mode) {
            detectTapGestures(onTap = { bodyFocus.requestFocus(); keyboard?.show() })
        }
        LazyColumn(Modifier.fillMaxSize().then(tapToType), contentPadding = PaddingValues(bottom = 40.dp)) {
            item(key = "header") {
                Column(Modifier.padding(start = 20.dp, end = 16.dp, top = 2.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        NoteField(if (note.title == mode.title) mode.title.ui() else note.title, "Title".ui(), { change(note.copy(title = it)) }, Type.title.copy(color = Ink),
                            Modifier.weight(1f), next = { if (view == "Edit") bodyFocus.requestFocus() })
                        if (note.promptChanged()) Tool(R.drawable.ic_retry, ui("Reset @1", note.displayHeading), tint = Mint) { focus.clearFocus(); reset() }
                        EditMetadataTool(note) { focus.clearFocus(); tags = true }
                    }
                    MetaLine(note, catalog) { focus.clearFocus(); tags = true }
                    if (view != "Edit") QuietButton(ui("@1 · back to edit", view.ui()), color = Mint) { view = "Edit" }
                    Spacer(Modifier.height(8.dp))
                }
            }
            if (view == "Edit") {
                val missing = mode.slots.filter { "{{$it}}" !in note.body }
                if (!mode.accepts(note.body)) item(key = "validation") {
                    Text(if (missing.isNotEmpty()) ui("Keep data slots: @1 · draft saved", missing.joinToString { "{{$it}}" })
                        else "Prompt cannot be empty · draft saved".ui(), Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                        color = Danger, style = Type.tiny)
                }
                item(key = "body") {
                    NoteField(note.body, "Write…".ui(), { change(note.copy(body = it)) }, Type.body.copy(color = Ink),
                        Modifier.fillMaxWidth().focusRequester(bodyFocus).padding(horizontal = 20.dp).heightIn(min = 320.dp), ruled = true)
                }
            } else if (view == "Assembled") item(key = "assembled") {
                Column(Modifier.padding(horizontal = 20.dp)) { RequestText(preview(note.body)) }
            } else {
                val owners = when (mode) {
                    PromptTemplate.SORT_REQUEST -> setOf(PromptMode.SORT)
                    PromptTemplate.TAG_RETRY -> setOf(PromptMode.TAGS)
                    PromptTemplate.CALCULATOR, PromptTemplate.ACTIONS, PromptTemplate.RECALL, PromptTemplate.RULES -> setOf(PromptMode.PLAYGROUND)
                    else -> PromptMode.entries.filter { it.template == mode }.toSet()
                }
                val shown = requests.values.filter { owners.isEmpty() || it.mode in owners }
                item(key = "requests") {
                    Column(Modifier.padding(horizontal = 20.dp)) {
                        if (shown.isEmpty()) Text("No request sent for this operation in this session.".ui(), color = Muted, style = Type.small)
                        shown.forEach { request ->
                            Text(request.mode.template.title.ui(), color = Mint, style = Type.small)
                            RequestText(request)
                        }
                    }
                }
            }
        }
    }
    if (tags) ModalBottomSheet(onDismissRequest = { tags = false }, containerColor = Panel, contentColor = Ink,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        dragHandle = { BottomSheetDefaults.DragHandle(color = Line) }) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 22.dp, end = 22.dp, bottom = 28.dp)) {
            SheetTitle("Note type".ui())
            Text(note.noteType.label.ui(), Modifier.padding(vertical = 12.dp), color = Mint, style = Type.small)
            Text(mode.title.ui(), color = Muted, style = Type.tiny)
            Spacer(Modifier.height(24.dp))
            TagsPicker(catalog, note.tags, { tag ->
                change(note.copy(tags = if (tag in note.tags) note.tags - tag else note.tags + tag))
            }) { text, color -> addTag(text, color)?.let { change(note.copy(tags = note.tags + it)) } }
        }
    }
}

@Composable
private fun RequestText(request: ModelRequest) {
    Spacer(Modifier.height(12.dp))
    if (request.model.isNotBlank()) Text(request.model, color = Muted, style = Type.small)
    Caps(ui("System · @1 characters", request.system.length))
    SelectionContainer { Text(request.system, Modifier.padding(vertical = 8.dp), color = Ink, style = Type.small) }
    Caps(ui("Input · @1 characters", request.input.length))
    SelectionContainer { Text(request.input, Modifier.padding(vertical = 8.dp), color = Ink, style = Type.small) }
    request.answer?.let { answer ->
        Caps(if (request.limited) "Model reply · cut short".ui() else "Model reply".ui())
        SelectionContainer { Text(answer, Modifier.padding(vertical = 8.dp), color = Ink, style = Type.small) }
    }
}

