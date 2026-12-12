package dev.kalle.aichat

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.*
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp

@Composable
internal fun SearchTags(query: String, search: (String) -> Unit, catalog: List<NoteTag>,
                        filters: List<String>, sort: NoteSort? = null, sortBy: (NoteSort) -> Unit = {},
                        notes: List<Note> = emptyList(), discover: (() -> Unit)? = null,
                        discoveryLabel: String = "Find new tags".ui(), select: (List<String>) -> Unit) {
    val active = filters.filter { id -> catalog.any { it.id == id } }
    var filtering by remember { mutableStateOf(false) }
    var sorting by remember { mutableStateOf(false) }
    var tagQuery by rememberSaveable { mutableStateOf("") }
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        PlainField(query, search, "Search".ui(), Modifier.weight(1f), icon = null)
        Box {
            TextButton(onClick = { filtering = true }, contentPadding = PaddingValues(horizontal = 8.dp)) {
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
            TextButton(onClick = { sorting = true }, contentPadding = PaddingValues(horizontal = 8.dp),
                modifier = Modifier.semantics { contentDescription = ui("Sort notes: @1", sort.label.ui()) }) {
                Glyph(R.drawable.ic_sort, Modifier.size(18.dp), Muted)
                Text("Sort".ui(), Modifier.padding(start = 4.dp), style = Type.small, color = Muted)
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
