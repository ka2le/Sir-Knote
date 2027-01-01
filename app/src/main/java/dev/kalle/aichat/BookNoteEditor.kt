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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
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
internal fun SourceCommentRow(note: Note, item: CheckItem, controller: NotesController, state: NotesUi,
    takeFocus: Boolean, focused: () -> Unit, complete: Complete?, highlight: TextRange? = null,
    showEpisodeTitle: Boolean = true) {
    val context = LocalContext.current
    val floating = LocalFloatingInput.current != null
    val keyboard = LocalSoftwareKeyboardController.current
    val requester = remember(item.id) { FocusRequester() }
    var active by remember(item.id) { mutableStateOf(false) }
    var error by remember(item.id) { mutableStateOf<String?>(null) }
    val podcast = note.listKind == PodcastNotesWire.KIND
    val openLabel = if (podcast) ui("Open @1 in Buds", item.podcastPosition?.displayLabel.orEmpty()) else "Open passage in Readwing".ui()
    val open: () -> Unit = {
        try {
            if (podcast) {
                context.startActivity(Intent().setClassName("dev.kalle.podcasts", "dev.kalle.podcasts.MainActivity")
                    .setAction(PodcastNotesWire.OPEN_POSITION).putExtra("podcast_id", requireNotNull(note.podcastId))
                    .putExtra("podcast_position", requireNotNull(item.podcastPosition).json().toString())
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        if (floating) Intent.FLAG_ACTIVITY_NEW_TASK else 0))
            } else {
            val book = requireNotNull(note.readingBookId) { "Link this note to a book from Readwing’s book menu.".ui() }
            context.startActivity(Intent().setClassName("dev.kalle.leaf", "dev.kalle.leaf.MainActivity")
                .setAction("dev.kalle.leaf.OPEN_PASSAGE").putExtra("reading_book", book)
                .putExtra("reading_passage", item.passage?.json()?.toString())
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    if (floating) Intent.FLAG_ACTIVITY_NEW_TASK else 0))
            }
            error = null
        } catch (e: Exception) {
            error = if (podcast) ui("Buds could not open this episode: @1", e.localizedMessage ?: "app unavailable".ui())
                else if (note.readingBookId == null) "Link this note to a book from Readwing’s book menu.".ui()
                else ui("Readwing could not open this passage: @1", e.localizedMessage ?: "app unavailable".ui())
        }
    }
    LaunchedEffect(takeFocus) {
        if (takeFocus) { requester.requestFocus(); keyboard?.show(); focused() }
    }
    Column {
        if (podcast && showEpisodeTitle) item.podcastPosition?.let {
            Text(it.episodeTitle, style = Type.small, color = Muted,
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 20.dp, top = 14.dp, bottom = 2.dp))
        }
        Row(Modifier.fillMaxWidth().onFocusChanged { active = it.hasFocus }
            .padding(start = 8.dp, end = if (floating) 12.dp else NotesEdge, top = 4.dp, bottom = 8.dp), verticalAlignment = Alignment.Top) {
            Column(Modifier.widthIn(min = 62.dp, max = if (podcast) 104.dp else 120.dp).heightIn(min = 48.dp)
                .clickable(onClickLabel = openLabel, role = Role.Button, onClick = open)
                .padding(horizontal = 8.dp, vertical = 8.dp).semantics {
                    contentDescription = if (podcast) openLabel else item.passage?.let {
                        ui("Page @1, @2 percent. Open passage in Readwing", it.pageNumber?.toString() ?: "being counted".ui(), "%.1f".format(AppLanguage.locale, it.percent))
                    } ?: "Open book in Readwing".ui()
                }, horizontalAlignment = Alignment.CenterHorizontally) {
                if (podcast) item.podcastPosition?.let {
                    it.episodeNumber?.let { number -> Text(it.seasonNumber?.let { season -> ui("S@1 · Ep. @2", season, number) } ?: ui("Ep. @1", number), style = Type.small, color = Muted) }
                    Text(PodcastNotesWire.clock(it.positionMs), style = Type.title.copy(fontWeight = FontWeight.Medium), color = Mint)
                } else {
                    Text(item.passage?.let { ui("p.@1", it.pageNumber?.toString() ?: "…") } ?: "↗", style = Type.title.copy(fontWeight = FontWeight.Medium), color = Mint)
                    item.passage?.let { Text("%.1f%%".format(AppLanguage.locale, it.percent), style = Type.tiny, color = Muted) }
                }
            }
            Column(Modifier.weight(1f).padding(top = 8.dp)) {
                item.passage?.let {
                    Text("“${it.quote}”", style = Type.small.copy(fontStyle = FontStyle.Italic, fontSize = 13.sp), color = Muted,
                        modifier = Modifier.padding(bottom = 6.dp))
                }
                NoteField(item.text, "Your thought…".ui(), { text -> controller.item(note.id, item.id) { it.copy(text = text) } },
                    Type.body.copy(color = Ink), Modifier.fillMaxWidth().focusRequester(requester),
                    notes = state.notes, complete = complete, ruled = true, highlight = highlight, fileField = "item:${item.id}")
                error?.let {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(it, Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }, style = Type.tiny, color = Danger)
                        if (podcast || note.readingBookId != null) TextButton(onClick = open) { Text("Retry".ui(), color = Mint) }
                    }
                }
            }
            // Match ordinary checklist rows: a stable local action slot keeps the next comment still while editing.
            if (!floating) Box(Modifier.size(48.dp)) {
                if (active) {
                    Tool(R.drawable.ic_trash, "Delete comment".ui(), tint = Faint) {
                        controller.undoable(note.id, "Comment deleted") { n -> n.copy(items = n.items.filterNot { it.id == item.id }) }
                    }
                }
            }
        }
    }
}
