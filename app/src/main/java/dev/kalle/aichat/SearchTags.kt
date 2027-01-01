package dev.kalle.aichat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.*
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SearchTags(query: String, search: (String) -> Unit, catalog: List<NoteTag>,
                        filters: List<String>, sort: NoteSort? = null, sortBy: (NoteSort) -> Unit = {},
                        notes: List<Note> = emptyList(), discover: (() -> Unit)? = null,
                        discoveryLabel: String = "Find new tags".ui(), select: (List<String>) -> Unit) {
    val active = filters.filter { id -> catalog.any { it.id == id } }
    var filtering by remember { mutableStateOf(false) }
    var sorting by remember { mutableStateOf(false) }
    var tagQuery by rememberSaveable { mutableStateOf("") }
    // Only the notes overview sorts. Its search is a slip laid on the page margin, 40 dp to look at and 48 to
    // touch, and its keys line up with the header above; system prompts keep their labelled row.
    val overview = sort != null
    Row(Modifier.fillMaxWidth().padding(start = NotesMargin, end = if (overview) NotesEdge else 8.dp, bottom = if (overview) 8.dp else 0.dp),
        verticalAlignment = Alignment.CenterVertically) {
        val slip = if (!overview) Modifier else Modifier.drawBehind {
            val trim = 4.dp.toPx()
            drawRoundRect(Panel, Offset(0f, trim), Size(size.width, size.height - 2 * trim), CornerRadius(4.dp.toPx()))
        }.padding(start = 12.dp)
        PlainField(query, search, "Search".ui(), Modifier.weight(1f).then(slip), icon = null, underline = !overview)
        Box {
            if (overview) FilterKey(catalog.filter { it.id in active }) { filtering = true }
            else TextButton(onClick = { filtering = true }, contentPadding = PaddingValues(horizontal = 8.dp)) {
                Text(if (active.isEmpty()) "Filter".ui() else ui("Filter · @1", active.size), style = Type.small,
                    color = if (active.isEmpty()) Muted else Mint)
            }
            Menu(filtering, { filtering = false }) {
                Column(Modifier.width(280.dp)) {
                    PlainField(tagQuery, { tagQuery = it }, "Find tag".ui(), Modifier.fillMaxWidth().padding(horizontal = 18.dp), icon = null)
                    if (active.isNotEmpty()) MenuAction("Clear filters".ui()) { select(emptyList()) }
                    if (discover != null) {
                        MenuAction(discoveryLabel) { filtering = false; discover() }
                        MenuDivider()
                    }
                    val matching = catalog.filter { it.displayName.contains(tagQuery.trim(), true) || it.shorthand.contains(tagQuery.trim(), true) }
                    for (group in listOf("List types", "Configured tags", "Loose tags")) {
                        val tags = matching.filter { tag -> when (group) {
                            "List types" -> tag.isListTypeTag
                            "Loose tags" -> !tag.isListTypeTag && tag.loose
                            else -> !tag.isListTypeTag && !tag.loose
                        } }
                        if (tags.isNotEmpty()) {
                            Caps(group.ui(), Modifier.padding(start = 18.dp, top = 12.dp, bottom = 4.dp))
                            tags.forEach { tag ->
                                val checked = tag.id in active
                                DropdownMenuItem(text = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(tag.displayName, Modifier.weight(1f), style = Type.small, color = Color(tag.color))
                                        if (notes.isNotEmpty()) Text(notes.count { it.hasTag(tag) }.toString(),
                                            Modifier.padding(start = 8.dp), style = Type.small, color = Muted)
                                    }
                                }, onClick = { select(if (checked) active - tag.id else active + tag.id) },
                                    modifier = Modifier.semantics { role = Role.Checkbox; toggleableState = ToggleableState(checked) },
                                    trailingIcon = { Tick(checked, "", null, Modifier.size(24.dp)) })
                            }
                        }
                    }
                    if (matching.isEmpty()) Text("No matching tags".ui(), Modifier.padding(18.dp), style = Type.small, color = Muted)
                }
            }
        }
        if (sort != null) Box {
            val label = ui("Sort notes: @1", sort.label.ui())
            TooltipBox(positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Below),
                tooltip = { PlainTooltip { Text(label) } }, state = rememberTooltipState()) {
                // Sage while the shelf is not in the order arranged by hand.
                Tool(R.drawable.ic_notes_sort, label, tint = if (sort == NoteSort.MANUAL) Muted else Mint, iconSize = NotesIcon) { sorting = true }
            }
            Menu(sorting, { sorting = false }) {
                NoteSort.entries.forEach { choice ->
                    DropdownMenuItem(text = { Text(choice.label.ui(), style = Type.small, color = Ink) },
                        onClick = { sortBy(choice); sorting = false },
                        modifier = Modifier.semantics { role = Role.RadioButton; selected = sort == choice },
                        trailingIcon = { Tick(sort == choice, "", null, Modifier.size(24.dp)) })
                }
            }
        }
    }
}

// An active filter wears its own tags, in the same coloured squares the notes carry,
// instead of a count that has to be opened to be understood.
@Composable
private fun FilterKey(active: List<NoteTag>, open: () -> Unit) {
    val status = if (active.isEmpty()) Modifier else Modifier.semantics {
        contentDescription = ui("Filter · @1", active.size)
        stateDescription = active.joinToString { it.displayName }
    }
    Box(Modifier.heightIn(min = 48.dp).clip(Corner).clickable(role = Role.Button, onClick = open).then(status)
        .padding(horizontal = 10.dp), contentAlignment = Alignment.Center) {
        if (active.isEmpty()) Text("Filter".ui(), style = Type.small, color = Muted, maxLines = 1)
        else Row(Modifier.clearAndSetSemantics { }, verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            val only = active.singleOrNull()
            if (only == null) Text("Filter".ui(), style = Type.small, color = Ink, maxLines = 1)
            Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                active.take(5).forEach { Box(Modifier.size(8.dp).background(Color(it.color), RoundedCornerShape(1.dp))) }
            }
            if (only != null) Text(only.label, Modifier.widthIn(max = 104.dp), style = Type.small, color = Ink,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
