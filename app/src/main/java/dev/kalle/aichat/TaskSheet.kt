package dev.kalle.aichat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TaskSheet(vm: ChatViewModel, page: ActionPage, dismiss: () -> Unit, pickModel: () -> Unit,
                      repair: (NoteRepair) -> Unit = { pickModel() }) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val notes by vm.notes.ui.collectAsStateWithLifecycle()
    val running by vm.taskRunning.collectAsStateWithLifecycle()
    val result by vm.taskResult.collectAsStateWithLifecycle()
    val noteActivity by vm.notesActivity.collectAsStateWithLifecycle()
    val noteStatus = visibleNotesActivity(noteActivity?.takeIf {
        page is ActionPage.Notes && it.noteId == null || page is ActionPage.NoteEditor && it.noteId == page.id
    })
    val sort = page is ActionPage.NoteEditor && page.sort
    val label = when (page) {
        is ActionPage.NoteEditor -> notes.notes.find { it.id == page.id }?.displayHeading ?: "Note".ui()
        is ActionPage.Notes -> ui("Notes · @1 shown", page.ids.size)
        is ActionPage.Conversation -> ui.chats.find { it.id == page.id }?.title ?: "New chat".ui()
        ActionPage.History -> "Chat history".ui()
        is ActionPage.Playground -> page.tool?.title?.ui() ?: "Playground".ui()
    }
    val hint = when (page) {
        is ActionPage.NoteEditor -> if (notes.openNote?.checklist == true) "Group these items or add a row…".ui() else "Rewrite this note more clearly…".ui()
        is ActionPage.Notes -> "Summarize these notes or rename their titles…".ui()
        is ActionPage.Conversation -> "Shorten the last reply or draft a follow-up…".ui()
        ActionPage.History -> "Give these conversations clearer titles…".ui()
        is ActionPage.Playground -> if (page.tool == null) "Choose a tool for what I want to do…".ui() else "Revise the input or explain the result…".ui()
    }
    var input by rememberSaveable(page) { mutableStateOf(vm.actionDrafts.get(page)) }
    val focus = LocalFocusManager.current
    ModalBottomSheet(onDismissRequest = dismiss, containerColor = Panel, contentColor = Ink,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        dragHandle = { BottomSheetDefaults.DragHandle(color = Line) }) {
        Column(Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(start = 22.dp, end = 22.dp, bottom = 26.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                SheetTitle(if (sort) "Sort with AI".ui() else "Ask AI".ui())
                Caps(label, color = Mint)
            }
            if (!sort) OutlinedTextField(input, { input = it; vm.actionDrafts.put(page, it) }, Modifier.fillMaxWidth(),
                placeholder = { Text(hint, color = Faint) },
                textStyle = Type.small.copy(fontSize = 15.5.sp, lineHeight = 22.sp, color = Ink),
                minLines = 2, maxLines = 5, readOnly = ui.busy)
            if (running) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 1.5.dp, color = Mint)
                Text(ui.status.messageText(), Modifier.weight(1f), color = Muted, style = Type.small)
                QuietButton("Stop".ui(), action = vm::stop)
            } else if (ui.model == null) PrimaryButton("Choose a local model".ui(), enabled = !ui.busy, action = pickModel)
            else if (sort) {
                if (result == null) QuietButton("Retry sort".ui(), enabled = !ui.busy) { vm.runTask("", edit = true) }
            } else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val ready = input.isNotBlank() && !ui.busy
                val editable = when (page) {
                    ActionPage.History -> ui.chats.isNotEmpty()
                    is ActionPage.Notes -> page.ids.isNotEmpty()
                    else -> true
                }
                if (editable) PrimaryButton(if (sort) "Sort".ui() else "Apply edit".ui(), enabled = ready) {
                    focus.clearFocus(); vm.runTask(input.trim(), edit = true)
                }
                if (!sort) QuietButton("Ask".ui(), enabled = ready) { focus.clearFocus(); vm.runTask(input.trim(), edit = false) }
            }
            if (!running && noteStatus != null) NotesActivityIndicator(noteStatus, Modifier.fillMaxWidth(), repair)
            ui.error?.let { Notice(it, Danger, action = ui.errorRepair?.label,
                onAction = ui.errorRepair?.let { action -> { repair(action) } }, dismiss = vm::clearError) }
            result?.takeUnless { it.text == "No change" }?.let { outcome ->
                Hairline(Modifier.padding(vertical = 4.dp))
                SelectionContainer { Text(if (outcome.answer) outcome.text else outcome.text.messageText(), color = Ink, style = Type.item) }
                outcome.details?.let { details -> SelectionContainer { Text(details, color = Muted, style = Type.small) } }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (outcome.answer && notes.ready) QuietButton("Save as note".ui(), enabled = !ui.busy) { vm.saveMessageAsNote(outcome.text); dismiss() }
                    if (outcome.undo != null && page !is ActionPage.NoteEditor && page !is ActionPage.Notes)
                        QuietButton("Undo".ui(), enabled = !ui.busy, action = vm::undoTask)
                    QuietButton("Done".ui(), action = dismiss)
                }
            }
        }
    }
}
