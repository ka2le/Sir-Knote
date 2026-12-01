package dev.kalle.aichat

import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal fun Note.orderedBookComments() = items.sortedWith(
    compareBy<CheckItem> { it.passage?.sectionOrder ?: -1 }.thenBy { it.passage?.textOrder ?: -1L })

/** Reuses the notebook's working text editor, with a passage in the storage list's number column. */
@Composable
internal fun BookCommentRow(note: Note, item: CheckItem, controller: NotesController, state: NotesUi,
    takeFocus: Boolean, focused: () -> Unit, complete: Complete, highlight: TextRange? = null) {
    val context = LocalContext.current
    val keyboard = LocalSoftwareKeyboardController.current
    val requester = remember(item.id) { FocusRequester() }
    var active by remember(item.id) { mutableStateOf(false) }
    var error by remember(item.id) { mutableStateOf<String?>(null) }
    val open: () -> Unit = {
        try {
            val book = requireNotNull(note.readingBookId) { "Link this note to a book from Readwing’s book menu." }
            context.startActivity(Intent().setClassName("dev.kalle.leaf", "dev.kalle.leaf.MainActivity")
                .setAction("dev.kalle.leaf.OPEN_PASSAGE").putExtra("reading_book", book)
                .putExtra("reading_passage", item.passage?.json()?.toString())
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            error = null
        } catch (e: Exception) {
            error = if (note.readingBookId == null) "Link this note to a book from Readwing’s book menu."
                else "Readwing could not open this passage: ${e.localizedMessage ?: "app unavailable"}"
        }
    }
    LaunchedEffect(takeFocus) {
        if (takeFocus) { requester.requestFocus(); keyboard?.show(); focused() }
    }
    Column {
        Row(Modifier.fillMaxWidth().onFocusChanged { active = it.hasFocus }
            .padding(start = 8.dp, end = 12.dp, top = 4.dp, bottom = 8.dp), verticalAlignment = Alignment.Top) {
            Column(Modifier.widthIn(min = 62.dp).clickable(onClickLabel = "Open passage in Readwing", onClick = open)
                .padding(horizontal = 8.dp, vertical = 8.dp).semantics {
                    contentDescription = item.passage?.let {
                        "Page ${it.pageNumber?.toString() ?: "being counted"}, ${"%.1f".format(java.util.Locale.US, it.percent)} percent. Open passage in Readwing"
                    } ?: "Open book in Readwing"
                }, horizontalAlignment = Alignment.CenterHorizontally) {
                Text(item.passage?.let { "p.${it.pageNumber?.toString() ?: "…"}" } ?: "↗", style = Type.title.copy(fontWeight = FontWeight.Medium), color = Mint)
                item.passage?.let { Text("%.1f%%".format(java.util.Locale.US, it.percent), style = Type.tiny, color = Muted) }
            }
            Column(Modifier.weight(1f).padding(top = 8.dp)) {
                item.passage?.let {
                    Text("“${it.quote}”", style = Type.small.copy(fontStyle = FontStyle.Italic, fontSize = 13.sp), color = Muted,
                        modifier = Modifier.padding(bottom = 6.dp))
                }
                NoteField(item.text, "Your thought…", { text -> controller.item(note.id, item.id) { it.copy(text = text) } },
                    Type.body.copy(color = Ink), Modifier.fillMaxWidth().focusRequester(requester),
                    notes = state.notes, complete = complete, ruled = true, highlight = highlight)
                error?.let {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(it, Modifier.weight(1f), style = Type.tiny, color = Danger)
                        if (note.readingBookId != null) TextButton(onClick = open) { Text("Retry", color = Mint) }
                    }
                }
            }
            // Match ordinary checklist rows: a stable local action slot keeps the next comment still while editing.
            Box(Modifier.size(48.dp)) {
                if (active) {
                    Tool(R.drawable.ic_trash, "Delete comment", tint = Faint) {
                        controller.undoable(note.id, "Comment deleted") { n -> n.copy(items = n.items.filterNot { it.id == item.id }) }
                    }
                }
            }
        }
    }
}
