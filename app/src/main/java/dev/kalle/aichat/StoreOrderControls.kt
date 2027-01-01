package dev.kalle.aichat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ShoppingSortTool(note: Note, orders: StoreOrders, busy: Boolean, sort: (String?) -> Unit) {
    val enabled = !busy && note.items.count { !it.section && !it.checked } > 1
    val label = "Sort with AI".ui()
    if (!enabled) {
        TooltipBox(positionProvider = TooltipDefaults.rememberTooltipPositionProvider(),
            tooltip = { PlainTooltip { Text(if (busy) "Available when the current task finishes".ui() else "Add two unchecked items to sort".ui()) } },
            state = rememberTooltipState()) {
            Tool(R.drawable.ic_notes_sort, label, iconSize = NotesIcon, enabled = false) {}
        }
        return
    }

    if (orders.routes.isEmpty()) {
        Tool(R.drawable.ic_notes_sort, label, iconSize = NotesIcon) { sort(null) }
        return
    }
    var expanded by remember(note.id) { mutableStateOf(false) }
    Box {
        Tool(R.drawable.ic_notes_sort, label, iconSize = NotesIcon,
            onLongClickLabel = "Choose store order for this sort".ui(),
            onLongClick = { expanded = true }) { sort(null) }
        Menu(expanded, { expanded = false }) {
            Text("Sort this time".ui(), Modifier.padding(horizontal = 18.dp, vertical = 6.dp),
                style = Type.tiny, color = Muted)
            val usual = orders.selected(note)
            orders.routes.forEach { route ->
                val name = orders.label(route)
                val selected = route.id == usual?.id
                val title = when {
                    !selected -> name
                    note.storeOrderId != null -> ui("@1 · This list", name)
                    else -> ui("@1 · Default", name)
                }
                MenuAction(title, color = if (selected) Mint else Ink) {
                    expanded = false
                    sort(route.id)
                }
            }
        }
    }
}

@Composable
internal fun StoreOrderChoice(label: String, selected: Boolean, open: (() -> Unit)? = null, choose: () -> Unit) {
    Row(Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton, onClick = choose)
        .heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected, onClick = null, colors = RadioButtonDefaults.colors(selectedColor = Mint, unselectedColor = Muted))
        Text(label, Modifier.weight(1f).padding(start = 8.dp, top = 6.dp, bottom = 6.dp),
            color = if (selected) Mint else Ink, style = Type.small)
        if (open != null) Tool(R.drawable.ic_open_link, ui("Open @1", label), action = open)
    }
}
