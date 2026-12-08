package dev.kalle.aichat

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.NumberFormat

@Composable
internal fun SettingsSheet(ui: ChatUi, pick: () -> Unit, setReplyStats: (Boolean) -> Unit, tab: WorkspaceTab,
                           openTags: () -> Unit,
                           openPrompts: () -> Unit, openKeep: () -> Unit, codexEnabled: Boolean,
                           configureCodex: () -> Unit, toggleCodex: (Boolean) -> Unit, switch: (WorkspaceTab) -> Unit) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 22.dp, end = 22.dp, bottom = 28.dp)) {
        SheetTitle("Settings")
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth().selectableGroup()) {
            WorkspaceTab.entries.forEach { destination ->
                val selected = tab == destination
                Row(Modifier.weight(1f).selectable(selected, role = Role.Tab) { switch(destination) }.drawBehind {
                    if (selected) drawRect(Mint, Offset(0f, size.height - 1.5.dp.toPx()), Size(size.width, 1.5.dp.toPx()))
                }.heightIn(min = 52.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                    Glyph(destination.icon, Modifier.size(17.dp), if (selected) Mint else Faint)
                    Spacer(Modifier.width(8.dp))
                    Text(destination.label, color = if (selected) Ink else Muted, style = Type.small)
                }
            }
        }
        Hairline()
        Section("Model")
        SettingsRow(ui.model?.name ?: "Choose a model", pick, enabled = !ui.busy, icon = R.drawable.ic_folder,
            detail = "Saved models and downloads", actionLabel = "Open models")
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).clickable(enabled = !ui.busy, onClick = configureCodex).padding(vertical = 10.dp)) {
                Text("Codex", color = Ink, style = Type.small.copy(fontSize = 15.5.sp))
                Text(if (codexEnabled) "ChatGPT account active" else "Local model active", color = Muted, style = Type.tiny)
            }
            Tool(R.drawable.ic_settings, "Configure Codex", enabled = !ui.busy, action = configureCodex)
            Switch(codexEnabled, toggleCodex, enabled = !ui.busy, colors = switchColors())
        }
        Hairline(color = Rule)
        Row(Modifier.fillMaxWidth().toggleable(value = ui.showReplyStats, role = Role.Switch, onValueChange = setReplyStats)
            .heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Reply statistics", Modifier.weight(1f), color = Ink, style = Type.small.copy(fontSize = 15.5.sp))
            Switch(checked = ui.showReplyStats, onCheckedChange = null, colors = switchColors())
        }
        Hairline(color = Rule)
        SettingsRow("System prompts", openPrompts, icon = R.drawable.ic_note)
        SettingsRow("Tags", openTags, icon = R.drawable.ic_tag)
        SettingsRow("Google Keep", openKeep, icon = R.drawable.ic_keep_sync)
    }
}

@Composable
private fun Section(label: String) {
    Caps(label, Modifier.padding(top = 26.dp, bottom = 4.dp))
}

@Composable
private fun SettingsRow(label: String, action: () -> Unit, enabled: Boolean = true, detail: String? = null,
                        color: Color? = null, icon: Int? = null, actionLabel: String? = null) {
    Row(Modifier.fillMaxWidth().clickable(enabled = enabled, role = Role.Button, onClickLabel = actionLabel, onClick = action)
        .heightIn(min = 52.dp).padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (color != null) Box(Modifier.size(7.dp).background(color, RoundedCornerShape(1.dp)))
        Column(Modifier.weight(1f)) {
            Text(label, color = if (enabled) Ink else Muted, style = Type.small.copy(fontSize = 15.5.sp), maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (detail != null) Text(detail, color = Muted, style = Type.tiny.copy(fontSize = 12.5.sp),
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (icon != null) Glyph(icon, Modifier.size(18.dp), if (enabled) Muted else Faint)
    }
    Hairline(color = Rule)
}

@Composable
internal fun HistorySheet(ui: ChatUi, task: () -> Unit, onOpen: (Long?) -> Unit, onRename: (Chat) -> Unit, onDelete: (Chat) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(bottom = 20.dp)) {
        Row(Modifier.padding(start = 22.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            SheetTitle("History", Modifier.weight(1f))
            CreationKeys(!ui.busy, Modifier.padding(end = 8.dp, top = 4.dp, bottom = 4.dp)) {
                CreationKey(R.drawable.ic_bubble, "New chat", enabled = !ui.busy) { onOpen(null) }
            }
            Tool(R.drawable.ic_task, "Ask AI about chat history", enabled = !ui.busy, action = task)
        }
        Spacer(Modifier.height(10.dp))
        Hairline()
        if (ui.chats.isEmpty()) Text("No saved conversations", Modifier.padding(horizontal = 22.dp, vertical = 22.dp),
            color = Faint, style = Type.small)
        else LazyColumn(Modifier.fillMaxWidth().heightIn(max = 480.dp)) {
            items(ui.chats, key = { it.id }) { chat -> HistoryRow(chat, chat.id == ui.current, ui.busy, onOpen, onRename, onDelete) }
        }
    }
}

// Tap opens; long-press offers rename and delete.
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HistoryRow(chat: Chat, current: Boolean, busy: Boolean, onOpen: (Long?) -> Unit,
                       onRename: (Chat) -> Unit, onDelete: (Chat) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Box {
        Row(Modifier.fillMaxWidth().combinedClickable(enabled = !busy, onClickLabel = "Open chat", onLongClickLabel = "Rename or delete",
            onLongClick = { menu = true }) { onOpen(chat.id) }.padding(start = 22.dp, end = 22.dp, top = 14.dp, bottom = 13.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(chat.title, Modifier.weight(1f), color = if (current) Mint else Ink, style = Type.small.copy(fontSize = 15.5.sp),
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(shortDate(chat.updated).uppercase(), color = Faint, style = Type.meta, maxLines = 1)
        }
        Menu(menu, { menu = false }) {
            MenuAction("Rename") { menu = false; onRename(chat) }
            MenuAction("Delete", color = Danger) { menu = false; onDelete(chat) }
        }
    }
    Hairline(color = Rule)
}

internal sealed interface ChatDialog {
    data class Rename(val chat: Chat) : ChatDialog
    data class Remove(val chat: Chat) : ChatDialog
    data class Message(val turn: Turn, val question: Boolean) : ChatDialog
}

@Composable
internal fun ChatActionDialog(target: ChatDialog, onDismiss: () -> Unit, save: (String) -> Unit, copy: (String) -> Unit,
                             makeNote: (String) -> Unit) {
    val initial = when (target) {
        is ChatDialog.Rename -> target.chat.title
        is ChatDialog.Remove -> target.chat.title
        is ChatDialog.Message -> if (target.question) target.turn.question else chatReply(target.turn.answer).answer
    }
    var value by rememberSaveable(target) { mutableStateOf(initial) }
    val removing = target is ChatDialog.Remove
    AlertDialog(onDismissRequest = onDismiss, containerColor = Panel,
        title = { Text(when (target) {
            is ChatDialog.Rename -> "Rename chat"
            is ChatDialog.Remove -> "Delete this chat?"
            is ChatDialog.Message -> if (target.question) "Your message" else "Reply"
        }, color = Ink) },
        text = {
            if (removing) Text("“$initial” and its messages will be deleted.", color = Muted, style = Type.small)
            else OutlinedTextField(value = value, onValueChange = { value = it }, modifier = Modifier.fillMaxWidth(),
                textStyle = Type.small.copy(fontSize = 15.sp, color = Ink),
                singleLine = target is ChatDialog.Rename, maxLines = if (target is ChatDialog.Rename) 1 else 8)
        },
        dismissButton = {
            Row {
                if (target is ChatDialog.Message) {
                    Tool(R.drawable.ic_note, "Make a note", value.isNotBlank(), tint = Mint) { makeNote(value) }
                    Tool(R.drawable.ic_copy, "Copy message") { copy(value) }
                }
                Tool(R.drawable.ic_close, "Cancel", action = onDismiss)
            }
        },
        confirmButton = {
            if (removing) Tool(R.drawable.ic_trash, "Confirm deletion", tint = Danger) { save(value) }
            else Tool(R.drawable.ic_check, "Save changes", enabled = value.isNotBlank(), filled = true) { save(value) }
        })
}

internal fun Metrics.summary(): String {
    val number = NumberFormat.getNumberInstance().apply { maximumFractionDigits = 1; isGroupingUsed = false }
    fun rate(value: Double?) = value?.takeIf { it.isFinite() }?.let { "${number.format(it)} t/s" } ?: "—"
    fun duration(ms: Long) = if (ms in 1..999) "${ms}ms" else "${number.format(ms / 1000.0)}s"
    return "pp ${rate(prefillRate)} ${duration(prepMs)}  ·  gen ${rate(generationRate)} ${duration(generationMs)}  ·  tot ${duration(totalMs)}"
}

@Composable
internal fun StatsView(metrics: Metrics) {
    Text(metrics.summary(), Modifier.fillMaxWidth().padding(top = 8.dp).horizontalScroll(rememberScrollState()),
        color = Faint, style = Type.meta, maxLines = 1, softWrap = false)
}
