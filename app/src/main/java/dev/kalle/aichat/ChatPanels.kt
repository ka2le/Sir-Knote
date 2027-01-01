package dev.kalle.aichat

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.NumberFormat

@Composable
internal fun SettingsSheet(ui: ChatUi, localModel: String?, pick: () -> Unit, setReplyStats: (Boolean) -> Unit, tab: WorkspaceTab,
                           openTags: () -> Unit, notes: NotesUi, setDefaultStoreOrder: (String) -> Unit,
                           openPrompts: () -> Unit, openKeep: () -> Unit, codexEnabled: Boolean,
                           configureCodex: () -> Unit, toggleCodex: (Boolean) -> Unit, switch: (WorkspaceTab) -> Unit) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 22.dp, end = 22.dp, bottom = 28.dp)) {
        SheetTitle("Settings".ui())
        Spacer(Modifier.height(12.dp))
        WorkspaceTabs(tab, switch)
        Hairline()
        SettingsSection("AI")
        SettingsRow(localModel ?: "Local models".ui(), pick, enabled = !ui.busy, icon = R.drawable.ic_folder,
            detail = when {
                ui.busy -> "Available when the current task finishes".ui()
                localModel == null -> null
                codexEnabled -> "Local model".ui()
                else -> "Local model active".ui()
            }, actionLabel = "Open saved models and downloads".ui())
        // Setup must never request activation. Only the switch may start work.
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            SettingsAction("Codex", configureCodex, Modifier.weight(1f), enabled = !ui.busy,
                icon = R.drawable.ic_settings, actionLabel = "Configure Codex".ui(),
                detail = if (codexEnabled) "ChatGPT account active".ui() else null, showArrow = false)
            Switch(codexEnabled, toggleCodex, Modifier.semantics { contentDescription = "Use Codex".ui() },
                enabled = !ui.busy, colors = switchColors())
        }
        Hairline(color = Rule)
        SettingsSwitch("Reply statistics".ui(), ui.showReplyStats, setReplyStats, reserveIcon = true)
        Hairline(color = Rule)
        SettingsRow("System prompts".ui(), openPrompts, icon = R.drawable.ic_note)
        SettingsSection("Organization & sync".ui())
        SettingsRow("Tags".ui(), openTags, icon = R.drawable.ic_tag, detail = "Notes & prompts".ui())
        if (notes.ready) DefaultStoreOrder(notes.storeOrders, setDefaultStoreOrder)
        SettingsRow("Google Keep", openKeep, icon = R.drawable.ic_keep_sync)
        LanguageChoices()
    }
}

@Composable
private fun DefaultStoreOrder(orders: StoreOrders, choose: (String) -> Unit) {
    if (orders.routes.isEmpty()) return
    var expanded by rememberSaveable { mutableStateOf(false) }
    val reveal = remember { BringIntoViewRequester() }
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { expanded = !expanded }
        .semantics { stateDescription = if (expanded) "Expanded".ui() else "Collapsed".ui() }
        .heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
        Glyph(R.drawable.ic_notes_sort, Modifier.padding(end = 12.dp).size(18.dp), Muted)
        SettingsLabel("Default store order".ui(), if (expanded) "Lists with their own order keep it.".ui()
            else orders.default?.let(orders::label) ?: "Choose store order".ui(), true)
        Box(Modifier.width(52.dp), contentAlignment = Alignment.Center) {
            Glyph(R.drawable.ic_back, Modifier.size(20.dp).rotate(if (expanded) 90f else -90f), Muted)
        }
    }
    if (expanded) {
        LaunchedEffect(Unit) {
            withFrameNanos { }
            reveal.bringIntoView()
        }
        Column(Modifier.bringIntoViewRequester(reveal).selectableGroup()) {
            orders.routes.forEach { route ->
                StoreOrderChoice(orders.label(route), orders.default?.id == route.id) {
                    choose(route.id)
                    expanded = false
                }
            }
        }
    }
    Hairline(color = Rule)
}

@Composable
private fun LanguageChoices() {
    val context = LocalContext.current
    var expanded by rememberSaveable { mutableStateOf(false) }
    val reveal = remember { BringIntoViewRequester() }
    val options = listOf("en" to "English", "sv" to "Svenska")
    val current = options.first { it.first == AppLanguage.locale.language }.second
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { expanded = !expanded }
        .semantics { stateDescription = if (expanded) "Expanded".ui() else "Collapsed".ui() }
        .heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
        SettingsLabel("App language".ui(), null, true)
        if (!expanded) Text(current, color = Muted, style = Type.small)
        Box(Modifier.width(52.dp), contentAlignment = Alignment.Center) {
            Glyph(R.drawable.ic_back, Modifier.size(20.dp).rotate(if (expanded) 90f else -90f), Muted)
        }
    }
    if (expanded) {
        LaunchedEffect(Unit) {
            withFrameNanos { }
            reveal.bringIntoView()
        }
        Row(Modifier.fillMaxWidth().bringIntoViewRequester(reveal).selectableGroup()) {
            options.forEach { (code, name) ->
                val selected = AppLanguage.locale.language == code
                Row(Modifier.weight(1f).selectable(selected, role = Role.RadioButton) {
                    if (!selected) AppLanguage.select(context, code)
                }.heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected, onClick = null,
                        colors = RadioButtonDefaults.colors(selectedColor = Mint, unselectedColor = Muted))
                    Text(name, Modifier.padding(start = 8.dp), color = if (selected) Ink else Muted, style = Type.small)
                }
            }
        }
    }
}

@Composable
private fun WorkspaceTabs(tab: WorkspaceTab, switch: (WorkspaceTab) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // Reflow all three labels together before the icons crowd the text.
        val stackIcons = maxWidth < 290.dp * LocalDensity.current.fontScale
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).selectableGroup()) {
            WorkspaceTab.entries.forEach { destination ->
                val selected = tab == destination
                val weight = when {
                    AppLanguage.locale.language == "sv" -> when (destination) {
                        WorkspaceTab.NOTES -> if (stackIcons) 2.44f else 1.7f
                        WorkspaceTab.PLAYGROUND -> if (stackIcons) 1.56f else 1.5f
                        else -> if (stackIcons) 1.08f else 1f
                    }
                    destination == WorkspaceTab.PLAYGROUND -> 1.65f
                    else -> 1f
                }
                FlowRow(Modifier.weight(weight).fillMaxHeight().selectable(selected, role = Role.Tab) { switch(destination) }
                    .drawBehind {
                        if (selected) drawRect(Mint, Offset(0f, size.height - 1.5.dp.toPx()), Size(size.width, 1.5.dp.toPx()))
                    }.heightIn(min = 52.dp).padding(vertical = 6.dp),
                    maxItemsInEachRow = if (stackIcons) 1 else 2,
                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
                    itemVerticalAlignment = Alignment.CenterVertically) {
                    Glyph(destination.icon, Modifier.size(17.dp), if (selected) Mint else Faint)
                    Text(if (stackIcons && destination == WorkspaceTab.PLAYGROUND && AppLanguage.locale.language == "sv") "Testlabb" else destination.label.ui(), color = if (selected) Ink else Muted, style = Type.small)
                }
            }
        }
    }
}

@Composable
internal fun SettingsSection(label: String) {
    Text(label.uppercase(), Modifier.padding(top = 20.dp, bottom = 4.dp).semantics { heading() },
        style = Type.caps, color = Mint)
}

@Composable
private fun SettingsRow(label: String, action: () -> Unit, enabled: Boolean = true, detail: String? = null,
                        icon: Int, actionLabel: String? = null) {
    SettingsAction(label, action, Modifier.fillMaxWidth(), enabled, detail, icon, actionLabel)
    Hairline(color = Rule)
}

@Composable
internal fun SettingsAction(label: String, action: () -> Unit, modifier: Modifier = Modifier.fillMaxWidth(),
                            enabled: Boolean = true, detail: String? = null, icon: Int? = null,
                            actionLabel: String? = null, showArrow: Boolean = true) {
    Row(modifier.clickable(enabled = enabled, role = Role.Button, onClickLabel = actionLabel, onClick = action)
        .heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) Glyph(icon, Modifier.padding(end = 12.dp).size(18.dp), if (enabled) Muted else Faint)
        SettingsLabel(label, detail, enabled)
        if (showArrow) Box(Modifier.width(52.dp), contentAlignment = Alignment.Center) {
            Glyph(R.drawable.ic_back, Modifier.size(20.dp).rotate(180f), if (enabled) Muted else Faint)
        }
    }
}

@Composable
internal fun SettingsSwitch(label: String, checked: Boolean, change: (Boolean) -> Unit, enabled: Boolean = true,
                            detail: String? = null, reserveIcon: Boolean = false) {
    Row(Modifier.fillMaxWidth().toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = change)
        .heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
        if (reserveIcon) Spacer(Modifier.width(30.dp))
        SettingsLabel(label, detail, enabled)
        Switch(checked, onCheckedChange = null, enabled = enabled, colors = switchColors())
    }
}

@Composable
private fun RowScope.SettingsLabel(label: String, detail: String?, enabled: Boolean) {
    Column(Modifier.weight(1f).padding(top = 8.dp, bottom = 8.dp, end = 8.dp)) {
        Text(label, color = if (enabled) Ink else Muted, style = Type.small.copy(fontSize = 15.5.sp))
        if (detail != null) Text(detail, color = Muted, style = Type.tiny.copy(fontSize = 12.5.sp))
    }
}

@Composable
internal fun HistorySheet(ui: ChatUi, task: () -> Unit, onOpen: (Long?) -> Unit, onRename: (Chat) -> Unit, onDelete: (Chat) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(bottom = 20.dp)) {
        Row(Modifier.padding(start = 22.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            SheetTitle("History".ui(), Modifier.weight(1f))
            CreationKeys(!ui.busy, Modifier.padding(end = 8.dp, top = 4.dp, bottom = 4.dp)) {
                CreationKey(R.drawable.ic_bubble, "New chat".ui(), enabled = !ui.busy) { onOpen(null) }
            }
            if (ModelFeatures.PAGE_ACTIONS) Tool(R.drawable.ic_task, "Ask AI about chat history".ui(), enabled = !ui.busy, action = task)
        }
        Spacer(Modifier.height(10.dp))
        Hairline()
        if (ui.chats.isEmpty()) Text("No saved conversations".ui(), Modifier.padding(horizontal = 22.dp, vertical = 22.dp),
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
        Row(Modifier.fillMaxWidth().combinedClickable(enabled = !busy, onClickLabel = "Open chat".ui(), onLongClickLabel = "Rename or delete".ui(),
            onLongClick = { menu = true }) { onOpen(chat.id) }.padding(start = 22.dp, end = 22.dp, top = 14.dp, bottom = 13.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(chat.title, Modifier.weight(1f), color = if (current) Mint else Ink, style = Type.small.copy(fontSize = 15.5.sp),
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(shortDate(chat.updated).uppercase(), color = Faint, style = Type.meta, maxLines = 1)
        }
        Menu(menu, { menu = false }) {
            MenuAction("Rename".ui()) { menu = false; onRename(chat) }
            MenuAction("Delete".ui(), color = Danger) { menu = false; onDelete(chat) }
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
            is ChatDialog.Rename -> "Rename chat".ui()
            is ChatDialog.Remove -> "Delete this chat?".ui()
            is ChatDialog.Message -> if (target.question) "Your message".ui() else "Reply".ui()
        }, color = Ink) },
        text = {
            if (removing) Text(ui("“@1” and its messages will be deleted.", initial), color = Muted, style = Type.small)
            else OutlinedTextField(value = value, onValueChange = { value = it }, modifier = Modifier.fillMaxWidth(),
                textStyle = Type.small.copy(fontSize = 15.sp, color = Ink),
                singleLine = target is ChatDialog.Rename, maxLines = if (target is ChatDialog.Rename) 1 else 8)
        },
        dismissButton = {
            Row {
                if (target is ChatDialog.Message) {
                    Tool(R.drawable.ic_note, "Make a note".ui(), value.isNotBlank(), tint = Mint) { makeNote(value) }
                    Tool(R.drawable.ic_copy, "Copy message".ui()) { copy(value) }
                }
                Tool(R.drawable.ic_close, "Cancel".ui(), action = onDismiss)
            }
        },
        confirmButton = {
            if (removing) Tool(R.drawable.ic_trash, "Confirm deletion".ui(), tint = Danger) { save(value) }
            else Tool(R.drawable.ic_check, "Save changes".ui(), enabled = value.isNotBlank(), filled = true) { save(value) }
        })
}

internal fun Metrics.summary(): String {
    val number = NumberFormat.getNumberInstance(AppLanguage.locale).apply { maximumFractionDigits = 1; isGroupingUsed = false }
    fun rate(value: Double?) = value?.takeIf { it.isFinite() }?.let { "${number.format(it)} t/s" } ?: "—"
    fun duration(ms: Long) = if (ms in 1..999) ui("@1ms", ms) else ui("@1s", number.format(ms / 1000.0))
    return ui("pp @1 @2  ·  gen @3 @4  ·  tot @5", rate(prefillRate), duration(prepMs), rate(generationRate), duration(generationMs), duration(totalMs))
}

@Composable
internal fun StatsView(metrics: Metrics) {
    Text(metrics.summary(), Modifier.fillMaxWidth().padding(top = 8.dp).horizontalScroll(rememberScrollState()),
        color = Faint, style = Type.meta, maxLines = 1, softWrap = false)
}
