package dev.kalle.aichat

import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import java.math.BigDecimal
import kotlin.math.roundToInt

private val Amber = Color(0xFFECCA87)
private val SendIndent = 36.dp

// Original people order stays fixed when linked people move together in the displayed list.
private class SendColors(split: SendSplit) {
    val people = split.people.mapIndexed { index, person ->
        person.id to Color.hsl((205f + index * 137.508f) % 360f, .65f, .76f)
    }.toMap()
    val groups = split.people.mapNotNull { it.group }.distinct().mapIndexed { index, id ->
        id to Color.hsl((35f + index * 137.508f) % 360f, .65f, .73f)
    }.toMap()
    fun person(id: String?) = people[id] ?: Muted
    fun group(id: String?) = groups[id]
}

private fun AnnotatedString.Builder.sendNames(split: SendSplit, ids: List<String>, colors: SendColors, dim: Boolean = false) {
    ids.forEachIndexed { index, id ->
        if (index > 0) withStyle(SpanStyle(color = Muted)) { append(" + ") }
        withStyle(SpanStyle(color = colors.person(id).copy(alpha = if (dim) .55f else 1f), fontWeight = FontWeight.Medium)) {
            append(split.personName(id))
        }
    }
}

/**
 * One list per split: each person is a section, their expenses are its rows, and Settle adds a
 * "sends X to Y" row under each person. No tabs, editors or dialogs.
 */
@Composable
internal fun OneSendScreen(controller: OneSendController, back: () -> Unit) {
    val book by controller.state.collectAsStateWithLifecycle()
    val split = book.split
    var library by rememberSaveable { mutableStateOf(split == null) }
    val focus = LocalFocusManager.current
    val leave: () -> Unit = {
        focus.clearFocus()
        if (library && split != null) library = false else back()
    }
    BackHandler(onBack = leave)
    Column(Modifier.fillMaxSize().background(Night).windowInsetsPadding(WindowInsets.safeDrawing).imePadding()) {
        book.error?.let { Notice(it, Danger, dismiss = { controller.error(null) }) }
        book.notice?.let { Notice(it, action = "Undo".ui(), onAction = controller::undo, dismiss = controller::dismissNotice) }
        if (library || split == null) SendOverview(book, controller, if (split != null) "Back to split".ui() else "Back to Playground".ui(), leave,
            open = { focus.clearFocus(); controller.open(it); library = false },
            create = { controller.create(); library = false },
            copyGroup = { controller.copyGroup(it); library = false })
        else key(split.id) { SendSheet(split, book, controller, back = leave, library = { focus.clearFocus(); library = true }) }
    }
}

// ---------------------------------------------------------------- Overview

@Composable
private fun SendOverview(book: SendBook, controller: OneSendController, backLabel: String, back: () -> Unit,
                         open: (String) -> Unit, create: () -> Unit, copyGroup: (String) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableIntStateOf(0) } // 0 all, 1 left to settle, 2 complete
    val statuses = remember(book.splits) { book.splits.associate { it.id to it.status() } }
    val visible = remember(book.splits, statuses, query, filter) {
        book.splits.asReversed().filter { split ->
            val complete = statuses[split.id]?.complete == true
            (filter == 0 || (filter == 1) != complete) &&
                (query.isBlank() || split.title.contains(query, true) || split.people.any { it.name.contains(query, true) })
        }.sortedByDescending { it.updated }
    }
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(end = 4.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Tool(R.drawable.ic_back, backLabel, tint = Ink, action = back)
        Text("OneSend", Modifier.weight(1f).padding(start = 4.dp), style = Type.display, color = Ink)
    }
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        PlainField(query, { query = it }, "Search".ui(), Modifier.weight(.34f), icon = null)
        Row(Modifier.weight(.66f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            TagTab("All".ui(), null, filter == 0) { filter = 0 }
            TagTab("Left to settle".ui(), Amber, filter == 1) { filter = if (filter == 1) 0 else 1 }
            TagTab("Complete".ui(), Mint, filter == 2) { filter = if (filter == 2) 0 else 2 }
        }
    }
    Hairline()
    Box(Modifier.fillMaxSize()) {
        if (visible.isEmpty()) Column(Modifier.fillMaxSize().padding(horizontal = 36.dp).padding(bottom = 72.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Glyph(R.drawable.ic_bowtie, Modifier.size(width = 34.dp, height = 19.dp), Mint.copy(alpha = .75f))
            Spacer(Modifier.height(16.dp))
            if (book.splits.isEmpty()) {
                Text("Everyone sends once.".ui(), style = Type.entry, color = Ink)
                Text("Add people, log what each paid with the cash key, then Settle.".ui(), Modifier.padding(top = 6.dp),
                    style = Type.small, color = Faint, textAlign = TextAlign.Center)
            } else Text("Nothing matches".ui(), style = Type.small, color = Faint)
        } else LazyVerticalGrid(GridCells.Fixed(2), Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 8.dp, end = 8.dp, top = 6.dp, bottom = 104.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            itemsIndexed(visible, key = { _, it -> it.id }) { index, split ->
                SendEntry(split, statuses[split.id] ?: SendStatus(null, false), ruled = index >= 2, open = { open(split.id) },
                    copyGroup = { copyGroup(split.id) }, delete = { controller.delete(split.id) })
            }
        }
        CreationKeys(true, Modifier.align(Alignment.BottomEnd).padding(end = 18.dp, bottom = 20.dp)) {
            CreationKey(R.drawable.ic_plus, "New split".ui(), true, action = create)
        }
    }
}

// Tap to open, long-press for Copy group and Delete. Mirrors a note tile.
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SendEntry(split: SendSplit, status: SendStatus, ruled: Boolean, open: () -> Unit, copyGroup: () -> Unit, delete: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Box {
        Column(Modifier.fillMaxWidth()
            .drawBehind { if (ruled) drawLine(Line, Offset.Zero, Offset(size.width, 0f), .6.dp.toPx()) }
            .clip(Corner)
            .combinedClickable(onClickLabel = "Open split".ui(), onLongClickLabel = "Split options".ui(), onLongClick = { menu = true }, onClick = open)
            .padding(start = 12.dp, end = 12.dp, top = 14.dp, bottom = 13.dp)) {
            Text(split.title.ifBlank { "Untitled split".ui() }, style = Type.entry, color = Ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(sendMoney(split.total, split.currency), Modifier.padding(top = 5.dp), style = Type.number,
                color = if (status.complete) Muted else Ink)
            val names = split.partyNames()
            if (names.isNotEmpty()) Text(names.joinToString("  ·  "), Modifier.padding(top = 4.dp), color = Muted, style = Type.small,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            FlowRow(Modifier.padding(top = 9.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val count = split.people.size
                val stamp = listOfNotNull(split.updated.takeIf { it > 0 }?.let(::shortDate), "$count ${if (count == 1) "person" else "people"}")
                Text(stamp.joinToString("  ·  ").uppercase(), style = Type.meta, color = Faint, maxLines = 1)
                when {
                    status.complete -> TagInline("Complete".ui(), Mint)
                    status.left != null -> TagInline(ui("@1 left to settle", status.left), Amber)
                    else -> TagInline("Left to settle".ui(), Amber)
                }
            }
        }
        Menu(menu, { menu = false }) {
            MenuAction("Copy Group".ui(), enabled = split.people.isNotEmpty()) { menu = false; copyGroup() }
            MenuDivider()
            MenuAction("Delete".ui(), color = Danger) { menu = false; delete() }
        }
    }
}

// ---------------------------------------------------------------- One split

internal sealed class SendRow(val key: String, val owner: String? = null, val group: String? = null) {
    object Header : SendRow("header")
    class Gap(id: String) : SendRow("gap:$id")
    class Person(val person: SendPerson, val paid: Long) : SendRow("person:${person.id}", person.id, person.group)
    class Expense(val expense: SendExpense, group: String?) : SendRow("expense:${expense.id}", expense.payer, group)
    class Share(val expense: SendExpense, group: String?) : SendRow("share:${expense.id}", expense.payer, group)
    class Settle(val unit: SendUnit, owner: String, group: String?) : SendRow("settle:${unit.id}", owner, group)
    object Orphans : SendRow("orphans")
    object Add : SendRow("add")
    object Hint : SendRow("hint")
}

internal fun sendRows(split: SendSplit): List<SendRow> = buildList {
    add(SendRow.Header)
    fun expenses(list: List<SendExpense>, group: String?) = list.forEach { e ->
        add(SendRow.Expense(e, group))
        if (split.editing == e.id) add(SendRow.Share(e, group))
    }
    val ordered = split.ordered()
    ordered.forEachIndexed { index, person ->
        if (index > 0 && (person.group == null || ordered[index - 1].group != person.group)) add(SendRow.Gap(person.id))
        val paid = split.paidBy(person.id)
        add(SendRow.Person(person, paid.sumOf { sendMinor(it.amount) ?: 0L }))
        // Keep the party's names together, then show its expenses once. Payers stay unchanged.
        val partyEnds = person.group == null || ordered.getOrNull(index + 1)?.group != person.group
        if (partyEnds) {
            val members = (listOf(person) + split.partners(person)).map { it.id }.toSet()
            expenses(split.expenses.filter { it.payer in members }, person.group)
        }
        // A linked party settles once, under its last member.
        if (split.settle && partyEnds) split.plan?.units?.find { person.id in it.members }?.let { add(SendRow.Settle(it, person.id, person.group)) }
    }
    val orphans = split.orphans()
    if (orphans.isNotEmpty()) { add(SendRow.Orphans); expenses(orphans, null) }
    add(SendRow.Add)
    if (split.people.size >= 2 && split.people.none { it.group != null } && !split.locked) add(SendRow.Hint)
}

@Composable
private fun SendSheet(split: SendSplit, book: SendBook, controller: OneSendController, back: () -> Unit, library: () -> Unit) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    var menu by remember { mutableStateOf(false) }
    val rows = remember(split) { sendRows(split) }
    val owners = remember(rows) { rows.mapNotNull { row -> row.owner?.let { row.key to it } }.toMap() }
    val list = rememberLazyListState()
    val drag = remember { SendDrag() }
    val colors = remember(split.people) { SendColors(split) }
    var linking by rememberSaveable { mutableStateOf<String?>(null) }
    val source = split.people.find { it.id == linking }
    val choosing = source != null && !split.locked
    BackHandler(choosing) { linking = null }
    LaunchedEffect(split.locked, source) { if (split.locked || source == null) linking = null }
    val startLink: (String) -> Unit = { id -> focus.clearFocus(); linking = id.takeUnless { linking == id } }
    val chooseLink: (String) -> Unit = { target ->
        linking?.let { controller.link(it, target) }
        linking = null
    }
    // Live settlement: recalculated shortly after any change while Settle is shown.
    LaunchedEffect(split.settle, split.plan == null, split.people, split.expenses, book.busy, book.problem) {
        if (split.settle && split.plan == null && !book.busy && book.problem == null) { delay(160); controller.settle() }
    }
    LaunchedEffect(book.focus) {
        val target = book.focus ?: return@LaunchedEffect
        val key = when {
            target == "title" -> "header"
            target.startsWith("amount:") -> "expense:" + target.substringAfter(':')
            else -> target
        }
        val index = rows.indexOfFirst { it.key == key }
        if (index >= 0 && list.layoutInfo.visibleItemsInfo.none { it.key == key }) list.scrollToItem(index)
    }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Tool(R.drawable.ic_back, "Back to Playground".ui(), tint = Ink, action = back)
            Tool(R.drawable.ic_plus, "New split".ui(), tint = Mint) { focus.clearFocus(); controller.create() }
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                SettleButton(split) { focus.clearFocus(); controller.toggleSettle() }
            }
            Tool(R.drawable.ic_folder, "Saved splits".ui(), action = library)
            Box {
                Tool(R.drawable.ic_more, "Split options".ui()) { menu = true }
                Menu(menu, { menu = false }) {
                    MenuAction("Copy Group".ui(), enabled = split.people.isNotEmpty()) { menu = false; focus.clearFocus(); controller.copyGroup(split.id) }
                    MenuAction("Copy Split".ui(), enabled = split.plan != null) {
                        menu = false
                        split.plan?.let { plan ->
                            context.getSystemService(ClipboardManager::class.java)
                                .setPrimaryClip(ClipData.newPlainText("OneSend", plan.report(split)))
                        }
                    }
                    MenuDivider()
                    MenuAction("Delete split".ui(), color = Danger) { menu = false; focus.clearFocus(); controller.delete(split.id) }
                }
            }
        }
        Box(Modifier.fillMaxWidth().weight(1f)) {
            LazyColumn(Modifier.fillMaxSize().onGloballyPositioned { drag.listOrigin = it.positionInRoot() }
                .linkDrag(!split.locked && !choosing, split.people, owners, list, drag, { focus.clearFocus() }, controller::link),
                state = list, contentPadding = PaddingValues(bottom = 32.dp)) {
                items(rows, key = { it.key }) { row ->
                    when (row) {
                        SendRow.Header -> SheetHeader(split, book.focus == "title", controller)
                        is SendRow.Gap -> Spacer(Modifier.height(18.dp))
                        is SendRow.Person -> PersonRow(split, row, book.focus == row.key, drag, colors, source.takeIf { choosing }, startLink, chooseLink, controller)
                        is SendRow.Expense -> ExpenseRow(split, row, book.focus == "amount:${row.expense.id}", colors, controller)
                        is SendRow.Share -> SharePanel(split, row, colors, controller)
                        is SendRow.Settle -> SettleRow(split, row, colors, controller)
                        SendRow.Orphans -> Caps("No payer yet  ·  choose one with the pen".ui(), Modifier.padding(start = 20.dp, top = 18.dp, bottom = 6.dp), Danger)
                        SendRow.Add -> AddRow(split, controller)
                        SendRow.Hint -> Text("Tap a name, then its link button and choose someone. Or hold a name and drag it onto another person. Linked people send once, together.".ui(),
                            Modifier.padding(start = SendIndent, end = 20.dp, top = 12.dp), style = Type.tiny, color = Faint)
                    }
                }
            }
            drag.person?.let { moving ->
                val target = drag.target?.let(split::personName)
                Row(Modifier.offset { IntOffset(0, (drag.fingerY.roundToInt() - 26.dp.roundToPx()).coerceAtLeast(0)) }
                    .fillMaxWidth().padding(horizontal = 10.dp).height(52.dp).shadow(14.dp, Corner).background(Panel, Corner)
                    .border(.6.dp, Mint.copy(alpha = .6f), Corner).padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Glyph(R.drawable.ic_link, Modifier.size(16.dp), Mint)
                    Text(split.personName(moving.id), Modifier.weight(1f, fill = false), color = colors.person(moving.id), style = Type.entry,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(target?.let { ui("link with @1", it) } ?: "drop on someone".ui(), color = if (target != null) Mint else Faint,
                        style = Type.small, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        if (split.settle) SettlementStatus(split, book)
    }
}

@Composable
private fun SheetHeader(split: SendSplit, takeFocus: Boolean, controller: OneSendController) {
    val requester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    LaunchedEffect(takeFocus) { if (takeFocus) { requester.requestFocus(); keyboard?.show(); controller.focused() } }
    Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 16.dp, top = 2.dp, bottom = 14.dp)) {
        SendField(split.title, "Title".ui(), { title -> controller.update { it.copy(title = title) } }, Type.title.copy(color = Ink),
            Modifier.fillMaxWidth().focusRequester(requester),
            next = { if (split.people.isEmpty() && !split.locked) controller.addPerson() else focus.clearFocus() })
        Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(sendAmount(split.total) + " ", style = Type.number, color = Ink, maxLines = 1)
            CurrencyField(sendCurrency(split.currency)) { currency -> controller.update { it.copy(currency = currency) } }
            val people = split.people.size
            val expenses = split.expenses.size
            Text("   ·  $people ${if (people == 1) "person" else "people"}  ·  $expenses ${if (expenses == 1) "expense" else "expenses"}".uppercase(),
                style = Type.meta, color = Faint, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (split.people.isEmpty()) Text("Add the people sharing costs, then tap the cash key beside a name to log what they paid.".ui(),
            Modifier.padding(top = 12.dp), style = Type.small, color = Muted)
    }
}

// Names are editable on tap and draggable after a hold. Linking also has a visible selection mode.
@Composable
private fun PersonRow(split: SendSplit, row: SendRow.Person, takeFocus: Boolean, drag: SendDrag, colors: SendColors,
                      source: SendPerson?, startLink: (String) -> Unit, chooseLink: (String) -> Unit, controller: OneSendController) {
    val person = row.person
    val name = split.personName(person.id)
    val requester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    var active by remember { mutableStateOf(false) }
    var had by remember { mutableStateOf(false) }
    LaunchedEffect(takeFocus) { if (takeFocus) { requester.requestFocus(); keyboard?.show(); controller.focused() } }
    val partners = split.partners(person)
    val others = split.people.filter { it.id != person.id && (person.group == null || it.group != person.group) }
    val eligible = source != null && source.id != person.id && (source.group == null || person.group != source.group)
    val personColor = colors.person(person.id)
    val groupColor = colors.group(person.group)
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).alpha(if (drag.person?.id == person.id) .35f else 1f)
        .background(when {
            drag.target == person.id -> personColor.copy(alpha = .13f)
            else -> (groupColor ?: personColor).copy(alpha = .055f)
        })
        .partyBar(groupColor ?: personColor)
        .drawBehind { drawLine(Line, Offset(0f, size.height), Offset(size.width, size.height), .6.dp.toPx()) }
        .onFocusChanged { state ->
            if (state.hasFocus) had = true else if (had) { had = false; controller.prunePerson(person.id) }
            active = state.hasFocus
        }
        .then(if (source == null) Modifier.clickable(onClickLabel = ui("Edit @1", name)) { requester.requestFocus(); keyboard?.show() } else Modifier)
        .padding(start = 20.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Box(Modifier.fillMaxWidth()) {
                val nameModifier = Modifier.fillMaxWidth().onGloballyPositioned { drag.nameBounds[person.id] = it.boundsInRoot() }.semantics {
                    if (!split.locked) customActions = others.take(12).map { other ->
                        CustomAccessibilityAction(ui("Link with @1", split.personName(other.id))) { controller.link(person.id, other.id); true }
                    }
                }
                SendField(person.name, "Name".ui(), { controller.rename(person.id, it) }, Type.entry.copy(color = personColor),
                    nameModifier.focusRequester(requester).padding(vertical = if (source?.id == person.id) 6.dp else 15.dp),
                    capitalization = KeyboardCapitalization.Words, readOnly = source != null,
                    label = if (person.name.isBlank()) "New person name".ui() else "Person name".ui(),
                    next = { if (person.name.isNotBlank() && !split.locked) controller.addPerson(after = person.id) else focus.clearFocus() })
                if (eligible) Box(Modifier.matchParentSize()
                    .clickable(role = Role.Button, onClickLabel = ui("Choose @1", name)) { chooseLink(person.id) }
                    .semantics { contentDescription = name })
            }
            if (source?.id == person.id) Text("Select link".ui(), Modifier.padding(bottom = 6.dp), style = Type.tiny, color = Mint)
        }
        if (row.paid > 0 && !active) Text(sendMoney(row.paid, split.currency), Modifier.padding(start = 8.dp),
            style = Type.number.copy(fontSize = 14.sp), color = Muted, maxLines = 1)
        when {
            source?.id == person.id -> Tool(R.drawable.ic_link, ui("Cancel linking @1", name), tint = Mint) { startLink(person.id) }
            eligible -> Tick(false, ui("Link @1 with @2", split.personName(source.id), name), { chooseLink(person.id) })
            active && source == null && partners.isNotEmpty() -> Tool(R.drawable.ic_unlink, ui("Unlink @1 from @2", name, partners.joinToString { split.personName(it.id) }),
                enabled = !split.locked, tint = Danger) { controller.unlink(person.id) }
            active && source == null -> Tool(R.drawable.ic_link, ui("Link @1 with someone", name),
                enabled = !split.locked && others.isNotEmpty(), tint = Mint) { startLink(person.id) }
        }
        Tool(R.drawable.ic_cash, ui("Add expense paid by @1", name), enabled = !split.locked, tint = Mint) { controller.addExpense(person.id) }
        if (active && source == null) Tool(R.drawable.ic_close, ui("Remove @1", name), enabled = !split.locked, tint = Faint) { controller.removePerson(person.id) }
    }
}

// An expense is a list item: amount, optional description, and the pen for payer/share.
@Composable
private fun ExpenseRow(split: SendSplit, row: SendRow.Expense, takeFocus: Boolean, colors: SendColors, controller: OneSendController) {
    val expense = row.expense
    val amountFocus = remember { FocusRequester() }
    val titleFocus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    var active by remember { mutableStateOf(false) }
    var had by remember { mutableStateOf(false) }
    LaunchedEffect(takeFocus) { if (takeFocus) { amountFocus.requestFocus(); keyboard?.show(); controller.focused() } }
    val valid = sendMinor(expense.amount) != null
    val editing = split.editing == expense.id
    val label = expense.title.trim().ifBlank { expense.amount.ifBlank { "this expense".ui() } }
    Column(Modifier.fillMaxWidth()
        .background(if (editing) Raised.copy(alpha = .45f) else Color.Transparent)
        .partyBar(colors.group(row.group) ?: colors.people[row.owner])
        .drawBehind { if (!editing) drawLine(Rule, Offset(SendIndent.toPx(), size.height), Offset(size.width, size.height), .6.dp.toPx()) }
        .onFocusChanged { state ->
            if (state.hasFocus) had = true else if (had) { had = false; controller.pruneExpense(expense.id) }
            active = state.hasFocus
        }) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = SendIndent), verticalAlignment = Alignment.CenterVertically) {
            SendField(expense.amount, "0.00", { text -> controller.expense(expense.copy(amount = text.filter { it.isDigit() || it == '.' || it == ',' }.take(16))) },
                Type.number.copy(fontSize = 15.sp, color = if (expense.amount.isEmpty() || valid) Ink else Danger),
                Modifier.width(110.dp).focusRequester(amountFocus).padding(vertical = 13.dp), label = "Amount".ui(),
                readOnly = split.locked, decimal = true, suffix = sendCurrency(split.currency), next = { titleFocus.requestFocus() })
            SendField(expense.title, "What for?".ui(), { controller.expense(expense.copy(title = it)) }, Type.small.copy(color = Muted),
                Modifier.weight(1f).focusRequester(titleFocus).padding(start = 6.dp, top = 13.dp, bottom = 13.dp), label = "Description".ui(),
                readOnly = split.locked, next = { focus.clearFocus() })
            Tool(R.drawable.ic_edit, ui("Choose who shares @1", label), tint = if (editing || !expense.everyone || expense.payer == null) Mint else Faint) {
                controller.toggleEditing(expense.id)
            }
            if (active) Tool(R.drawable.ic_close, "Remove expense".ui(), enabled = !split.locked, tint = Faint) { controller.removeExpense(expense.id) }
        }
        if (!expense.everyone && !editing) Text(
            if (expense.members.isEmpty()) "Nobody shares this yet".ui() else "Only ".ui() + split.ordered().filter { it.id in expense.members }.joinToString { split.personName(it.id) },
            Modifier.padding(start = SendIndent, end = 16.dp, bottom = 10.dp), style = Type.tiny,
            color = if (expense.members.isEmpty()) Danger else Muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

// Everyone shares by default; the pen opens this inline, right under the expense.
@Composable
private fun SharePanel(split: SendSplit, row: SendRow.Share, colors: SendColors, controller: OneSendController) {
    val expense = row.expense
    val people = split.ordered()
    val change: (SendExpense) -> Unit = { if (!split.locked) controller.expense(it) }
    Column(Modifier.fillMaxWidth().background(Raised.copy(alpha = .45f)).partyBar(colors.group(row.group) ?: colors.people[row.owner])
        .drawBehind { drawLine(Rule, Offset(0f, size.height), Offset(size.width, size.height), .6.dp.toPx()) }
        .padding(start = SendIndent, end = 12.dp, top = 2.dp, bottom = 6.dp)) {
        Caps("Split between".ui())
        FlowRow(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            TagToken("Everyone".ui(), Mint, expense.everyone, label = "Share with everyone".ui()) {
                change(expense.copy(everyone = !expense.everyone, members = split.people.map { it.id }.toSet()))
            }
            people.forEach { person ->
                val name = split.personName(person.id)
                val included = expense.everyone || person.id in expense.members
                TagToken(name, colors.person(person.id), included, label = ui("Share with @1", name)) {
                    val members = if (expense.everyone) split.people.map { it.id }.toSet() else expense.members
                    change(expense.copy(everyone = false, members = if (included) members - person.id else members + person.id))
                }
            }
        }
        if (!expense.everyone && expense.members.isEmpty()) Text("Choose at least one person.".ui(), Modifier.padding(top = 8.dp), color = Danger, style = Type.small)
        Caps("Paid by".ui(), Modifier.padding(top = 16.dp))
        FlowRow(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            people.forEach { person ->
                val name = split.personName(person.id)
                TagToken(name, colors.person(person.id), expense.payer == person.id, label = ui("Paid by @1", name)) { change(expense.copy(payer = person.id)) }
            }
        }
        QuietButton("Done".ui(), Modifier.align(Alignment.End).padding(top = 4.dp)) { controller.toggleEditing(expense.id) }
    }
}

// Settle adds one row per person or linked party: who they send to, or what comes back.
@Composable
private fun SettleRow(split: SendSplit, row: SendRow.Settle, colors: SendColors, controller: OneSendController) {
    val plan = split.plan ?: return
    val unit = row.unit
    val payment = plan.payments.find { it.from == unit.id }
    val incoming = plan.payments.filter { it.to == unit.id }
    fun who(id: String) = split.unitName(plan.unit(id))
    val direction = when { payment != null -> Danger; incoming.isNotEmpty() -> Mint; else -> Muted }
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).background(direction.copy(alpha = .055f))
        .partyBar(colors.group(row.group) ?: colors.people[row.owner])
        .padding(start = 12.dp, end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        if (payment != null) {
            val paid = payment.key in split.paid
            val waiting = plan.waitingFor(payment, split.paid)
            val ready = paid || waiting.isEmpty()
            Tick(paid, ui("Paid: @1", who(unit.id)), if (ready) ({ controller.paid(payment.key) }) else null,
                Modifier.alpha(if (ready) 1f else .4f))
            Column(Modifier.weight(1f).padding(vertical = 10.dp)) {
                Text(buildAnnotatedString {
                    sendNames(split, unit.members, colors, paid)
                    withStyle(SpanStyle(color = if (paid) Muted else Danger)) {
                        append(if (unit.members.size > 1) " send ".ui() else " sends ".ui())
                        withStyle(SpanStyle(fontFamily = MonoFace, fontWeight = FontWeight.Medium)) {
                            append(sendMoney(payment.amount, split.currency))
                        }
                    }
                    withStyle(SpanStyle(color = Muted)) { append(" to ".ui()) }
                    sendNames(split, plan.unit(payment.to).members, colors, paid)
                }, style = Type.small)
                if (paid) Text("Paid".ui(), Modifier.padding(top = 3.dp), style = Type.tiny, color = Mint)
                else if (waiting.isNotEmpty()) Text(buildAnnotatedString {
                    withStyle(SpanStyle(color = Amber)) { append("After ".ui()) }
                    waiting.forEachIndexed { index, p ->
                        if (index > 0) append(", ")
                        sendNames(split, plan.unit(p.from).members, colors)
                    }
                    append(if (waiting.size == 1 && plan.unit(waiting[0].from).members.size == 1) " sends".ui() else " send".ui())
                }, Modifier.padding(top = 3.dp), style = Type.tiny, color = Muted)
                if (incoming.isNotEmpty()) Text(buildAnnotatedString {
                    withStyle(SpanStyle(color = Mint)) {
                        append(ui("Receives @1 first", sendMoney(incoming.sumOf { it.amount }, split.currency)))
                    }
                    append(" from ".ui())
                    incoming.forEachIndexed { index, p ->
                        if (index > 0) append(", ")
                        sendNames(split, plan.unit(p.from).members, colors, p.key in split.paid)
                    }
                }, Modifier.padding(top = 3.dp), style = Type.tiny, color = Muted)
            }
        } else {
            Column(Modifier.padding(start = 24.dp, top = 12.dp, bottom = 12.dp)) {
                val received = incoming.isNotEmpty() && incoming.all { it.key in split.paid }
                Text(when {
                    unit.balance > 0 -> "${if (received) "Received".ui() else "Receives".ui()} ${sendMoney(unit.balance, split.currency)}"
                    else -> "Even · nothing to send".ui()
                }, style = Type.small.copy(fontSize = 13.sp), color = if (unit.balance > 0) Mint else Muted)
                if (incoming.isNotEmpty()) Text(buildAnnotatedString {
                    append("From ".ui())
                    incoming.forEachIndexed { index, p ->
                        if (index > 0) append(", ")
                        sendNames(split, plan.unit(p.from).members, colors, p.key in split.paid)
                    }
                }, Modifier.padding(start = 8.dp, top = 3.dp), style = Type.tiny, color = Muted)
            }
        }
    }
}

// Always the last row: tap and type the next name.
@Composable
private fun AddRow(split: SendSplit, controller: OneSendController) {
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp)
        .clickable(enabled = !split.locked, role = Role.Button, onClickLabel = "Add person".ui()) { controller.addPerson() }
        .drawBehind { drawLine(Rule, Offset(0f, size.height), Offset(size.width, size.height), .6.dp.toPx()) }
        .padding(start = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(30.dp).height(52.dp), contentAlignment = Alignment.Center) {
            Glyph(R.drawable.ic_plus, Modifier.size(18.dp), if (split.locked) Faint else Mint)
        }
        Text("Add person".ui(), style = Type.entry, color = Faint)
    }
}

@Composable
private fun SettlementStatus(split: SendSplit, book: SendBook) {
    Column(Modifier.fillMaxWidth().background(Night).padding(bottom = 12.dp)) {
        Hairline()
        val plan = split.plan
        if (split.settle) Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            when {
                plan != null -> {
                    val left = plan.remaining(split.paid)
                    Text(when {
                        plan.payments.isEmpty() -> "Everyone is even".ui()
                        left.isEmpty() -> "All settled".ui()
                        else -> ui("@1 of @2 sends left", left.size, plan.payments.size)
                    }, Modifier.weight(1f), style = Type.small, color = if (left.isEmpty()) Mint else Ink)
                    if (left.isNotEmpty()) Text(ui("@1 to send", sendMoney(left.sumOf { it.amount }, split.currency)), style = Type.number.copy(fontSize = 14.sp), color = Danger)
                }
                book.problem != null -> Text(book.problem.messageText(), Modifier.weight(1f), style = Type.small, color = Danger)
                else -> Text("Calculating…".ui(), Modifier.weight(1f), style = Type.small, color = Muted)
            }
        }
        if (split.settle && plan != null && !plan.minimum) Text("Best found  ·  at most one send each".ui(),
            Modifier.padding(start = 20.dp, top = 2.dp), style = Type.tiny, color = Faint)
        if (split.locked) Text("Unmark paid sends to change people or amounts.".ui(), Modifier.padding(start = 20.dp, end = 20.dp, top = 4.dp),
            style = Type.tiny, color = Faint)
    }
}

@Composable
private fun SettleButton(split: SendSplit, toggle: () -> Unit) {
    Box(Modifier.heightIn(min = 48.dp).clip(Corner)
        .background(if (split.settle) Panel else Mint).border(.6.dp, if (split.settle) Mint.copy(alpha = .6f) else Mint, Corner)
        .toggleable(split.settle, role = Role.Switch) { toggle() }.semantics { contentDescription = "Settle".ui() }
        .padding(horizontal = 12.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
        Text(if (split.settle) "Hide settle".ui() else "Settle".ui(), color = if (split.settle) Mint else Night,
            style = Type.small.copy(fontWeight = FontWeight.SemiBold), maxLines = 1)
    }
}

// ---------------------------------------------------------------- Pieces

private fun sendAmount(minor: Long) = BigDecimal.valueOf(minor, 2).toPlainString().decimalDisplay()

// A party's colored edge continues through its names, expenses and settlement.
private fun Modifier.partyBar(color: Color?) = if (color == null) this else drawBehind {
    drawRect(color.copy(alpha = .7f), Offset.Zero, Size(3.dp.toPx(), size.height))
}

@Composable
private fun SendField(value: String, hint: String, change: (String) -> Unit, style: TextStyle, modifier: Modifier,
                      label: String = hint, readOnly: Boolean = false, decimal: Boolean = false,
                      capitalization: KeyboardCapitalization = KeyboardCapitalization.Sentences, suffix: String? = null,
                      next: (() -> Unit)? = null) {
    var field by remember { mutableStateOf(TextFieldValue(value, TextRange(value.length))) }
    if (field.text != value) field = TextFieldValue(value, TextRange(value.length))
    BasicTextField(field, { if (!readOnly) { field = it; if (it.text != value) change(it.text) } },
        modifier.semantics { contentDescription = label }, readOnly = readOnly, singleLine = true,
        textStyle = style, cursorBrush = SolidColor(Mint),
        visualTransformation = if (suffix == null) VisualTransformation.None else VisualTransformation { text ->
            TransformedText(AnnotatedString(text.text + if (text.isEmpty()) "" else " $suffix"), object : OffsetMapping {
                override fun originalToTransformed(offset: Int) = offset
                override fun transformedToOriginal(offset: Int) = offset.coerceAtMost(text.length)
            })
        },
        keyboardOptions = KeyboardOptions(capitalization = if (decimal) KeyboardCapitalization.None else capitalization,
            keyboardType = if (decimal) KeyboardType.Decimal else KeyboardType.Text,
            imeAction = if (next != null) ImeAction.Next else ImeAction.Done),
        keyboardActions = if (next != null) KeyboardActions(onNext = { next() }, onDone = { next() }) else KeyboardActions.Default,
        decorationBox = { inner -> Box(contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) Text(hint + suffix?.let { " $it" }.orEmpty(), style = style.copy(color = Faint), maxLines = 1)
            inner()
        } })
}

@Composable
private fun CurrencyField(value: String, change: (String) -> Unit) {
    val style = Type.number.copy(color = Mint)
    BasicTextField(value, { text -> change(text.filterNot { it.isWhitespace() }.take(8)) },
        Modifier.width(IntrinsicSize.Min).widthIn(min = 28.dp).semantics { contentDescription = "Currency".ui() },
        singleLine = true, textStyle = style, cursorBrush = SolidColor(Mint),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, imeAction = ImeAction.Done),
        decorationBox = { inner -> Box {
            if (value.isEmpty()) Text("kr", style = style.copy(color = Faint), maxLines = 1)
            inner()
        } })
}

// ---------------------------------------------------------------- Drag a person onto another to link them

private class SendDrag {
    var person by mutableStateOf<SendPerson?>(null)
    var fingerY by mutableFloatStateOf(0f)
    var target by mutableStateOf<String?>(null)

    val nameBounds = mutableMapOf<String, Rect>()
    var listOrigin = Offset.Zero

    // Any row of a person (header, expense, share or settle row) is a drop target for that person.
    fun aim(list: LazyListState, owners: Map<String, String>, people: List<SendPerson>) {
        val source = person ?: return
        val row = list.layoutInfo.visibleItemsInfo.find { fingerY >= it.offset && fingerY < it.offset + it.size }
        val owner = (row?.key as? String)?.let(owners::get)
        val other = people.find { it.id == owner }
        target = other?.takeIf { it.id != source.id && (source.group == null || it.group != source.group) }?.id
    }
    fun clear() { person = null; target = null }
}

// Observe names at list level so a held drag survives scrolling and lazy row disposal.
@Composable
private fun Modifier.linkDrag(enabled: Boolean, people: List<SendPerson>, owners: Map<String, String>, list: LazyListState,
                              drag: SendDrag, begin: () -> Unit, link: (String, String) -> Unit): Modifier {
    val currentPeople by rememberUpdatedState(people)
    val currentOwners by rememberUpdatedState(owners)
    val onLink by rememberUpdatedState(link)
    val onBegin by rememberUpdatedState(begin)
    LaunchedEffect(drag.person?.id, list) {
        if (drag.person == null) return@LaunchedEffect
        var previous = withFrameMillis { it }
        while (true) {
            val frame = withFrameMillis { it }
            val info = list.layoutInfo
            val height = info.viewportEndOffset - info.viewportStartOffset
            val edge = (height * .14f).coerceAtLeast(1f)
            val strength = when {
                drag.fingerY < edge -> -((edge - drag.fingerY) / edge).coerceIn(0f, 1f)
                drag.fingerY > height - edge -> ((drag.fingerY - height + edge) / edge).coerceIn(0f, 1f)
                else -> 0f
            }
            if (strength != 0f && list.scrollBy(strength * height * (frame - previous).coerceIn(0, 32) / 1000f) != 0f) {
                drag.aim(list, currentOwners, currentPeople)
            }
            previous = frame
        }
    }
    return pointerInput(enabled, list) {
        if (!enabled) return@pointerInput
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val key = list.layoutInfo.visibleItemsInfo.find { down.position.y >= it.offset && down.position.y < it.offset + it.size }?.key as? String
            if (key == null || !key.startsWith("person:")) return@awaitEachGesture
            val source = currentPeople.find { it.id == key.removePrefix("person:") } ?: return@awaitEachGesture
            if (drag.nameBounds[source.id]?.contains(down.position + drag.listOrigin) != true) return@awaitEachGesture
            // A quick tap still edits; moving before the hold still scrolls the list.
            val cancelled = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                var cancelled = false
                while (!cancelled) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val pointer = event.changes.find { it.id == down.id }
                    cancelled = pointer == null || !pointer.pressed || event.changes.count { it.pressed } > 1 ||
                        (pointer.position - down.position).getDistance() > viewConfiguration.touchSlop
                }
                true
            } ?: false
            if (cancelled) return@awaitEachGesture
            // A held name is now a drag; dismiss its keyboard and text-selection toolbar.
            onBegin()
            drag.person = source
            drag.fingerY = down.position.y
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val pointer = event.changes.find { it.id == down.id } ?: break
                    if (event.changes.count { it.pressed } > 1) break
                    drag.fingerY = pointer.position.y
                    drag.aim(list, currentOwners, currentPeople)
                    pointer.consume()
                    if (!pointer.pressed) {
                        drag.target?.let { onLink(source.id, it) }
                        break
                    }
                }
            } finally { onBegin(); drag.clear() }
        }
    }
}
