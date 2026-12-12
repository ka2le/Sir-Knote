package dev.kalle.aichat

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

private val Grip = 30.dp
private const val CARD_INSET = 12

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ListCreationTool(icon: Int, label: String, action: () -> Unit) {
    TooltipBox(positionProvider = TooltipDefaults.rememberTooltipPositionProvider(),
        tooltip = { PlainTooltip { Text(label) } }, state = rememberTooltipState()) {
        Tool(icon, label, tint = Mint, iconSize = 32.dp, action = action)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NoteEditorContents(note: Note, state: NotesUi, controller: NotesController, task: (Boolean) -> Unit, complete: Complete,
                        sorting: Boolean = false, busy: Boolean = false, keepLinked: Boolean = false, syncToKeep: (() -> Unit)? = null,
                         activity: NotesActivity? = null, resync: (() -> Unit)? = null,
                         keepEntry: KeepEntryActivity? = null, keepBusy: Boolean = false, openKeep: (() -> Unit)? = null,
                         repair: ((NoteRepair) -> Unit)? = null) {
    var menu by remember { mutableStateOf(false) }
    var versions by rememberSaveable { mutableStateOf(false) }
    var tags by rememberSaveable { mutableStateOf(false) }
    var itemQuery by rememberSaveable { mutableStateOf("") }
    var themeFilter by rememberSaveable { mutableStateOf<String?>(null) }
    var previewId by rememberSaveable { mutableStateOf<String?>(null) }
    var sectionSettings by rememberSaveable { mutableStateOf<String?>(null) }
    var pullHint by remember { mutableStateOf<String?>(null) }
    val list = rememberLazyListState()
    var sections by remember { mutableStateOf(false) }
    var sectionJump by remember { mutableStateOf<String?>(null) }
    val indexSections = note.items.filter { it.section }.takeIf {
        note.checklist && !isSourceNoteKind(note.effectiveKind()) && it.size >= 2 && note.items.count { row -> !row.section } >= 40
    }.orEmpty()
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val context = LocalContext.current
    val copy = { context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(note.displayHeading, note.playgroundText())) }
    val kind = note.effectiveKind()
    val storage = kind == "storage"
    val bookNotes = isSourceNoteKind(kind)
    val freeText = !note.checklist || bookNotes
    val bookBody = note.body.isNotBlank() || note.files.any { it.field == "body" }
    val bodyFocus = remember { FocusRequester() }
    val fileEditor = LocalNoteFileEditor.current
    var fileInsertion by rememberSaveable(stateSaver = listSaver<FileInsertion?, Any>(
        save = { target -> target?.let { listOf(it.field, it.start, it.end) } ?: emptyList() },
        restore = { if (it.isEmpty()) null else FileInsertion(it[0] as String, it[1] as Int, it[2] as Int) }
    )) { mutableStateOf<FileInsertion?>(null) }
    val leave = { focus.clearFocus(); controller.back() }
    LaunchedEffect(state.tagsRequest) {
        if (state.tagsRequest == note.id) { focus.clearFocus(); tags = true; controller.tagsShown() }
    }
    fun highlight(field: String) = state.match?.takeIf { it.field == field }?.let { TextRange(it.start, it.end) }

    // Header: back, then only what this kind of note needs. A list's natural sort lives here, not in the menu.
    Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Tool(R.drawable.ic_back, "Save and return to notes".ui(), tint = Ink, action = leave)
        when (kind) {
            "shopping" -> Tool(R.drawable.ic_sort, "Sort with AI".ui(), enabled = note.items.count { !it.section && !it.checked } > 1 && !busy) {
                focus.clearFocus(); task(true)
            }
            "storage" -> Tool(R.drawable.ic_sort, "Sort by box number".ui(), enabled = note.items.count { !it.section } > 1) {
                focus.clearFocus(); controller.sort(note.id, "number")
            }
            TimestampedList.KIND -> TooltipBox(positionProvider = TooltipDefaults.rememberTooltipPositionProvider(),
                tooltip = { PlainTooltip { Text(if (note.items.count { !it.section } > 1) "Sort oldest first".ui() else "Add two entries to sort".ui()) } },
                state = rememberTooltipState()) {
                Tool(R.drawable.ic_sort, "Sort oldest first".ui(), enabled = note.items.count { !it.section } > 1) {
                    focus.clearFocus(); controller.sort(note.id, "time")
                }
            }
        }

        NotesActivityIndicator(if (sorting) NotesActivity("Sorting list".ui(), busy = true) else pullHint?.let { NotesActivity(it) } ?: activity,
            Modifier.weight(1f), repair)
        Tool(R.drawable.ic_copy, "Copy note".ui(), action = copy)
        if (note.id in state.importing) Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(Modifier.size(18.dp), color = Mint, strokeWidth = 1.5.dp)
        } else FileUploadButton(beforePick = { fileInsertion = fileEditor?.insertion; focus.clearFocus() },
            upload = { controller.attachFiles(note.id, it, fileInsertion) })
        if (ModelFeatures.PAGE_ACTIONS) Tool(R.drawable.ic_task, "Ask AI about this note".ui()) { task(false) }
        Box {
            Tool(R.drawable.ic_more, "Note options".ui()) { menu = true }
            Menu(menu, { menu = false }) {
                if (note.canConvert && note.id !in state.importing) {
                    MenuAction(if (note.checklist) "Convert to note".ui() else "Convert to list".ui()) {
                        menu = false; focus.clearFocus(); controller.convertNoteType(note.id)
                    }
                    MenuDivider()
                }
                if (indexSections.isNotEmpty()) MenuAction("Sections".ui()) { menu = false; sections = true }
                if (note.checklist && !isSourceNoteKind(kind)) {
                    if (note.items.any { !it.section && it.checked }) MenuAction("Uncheck all".ui()) {
                        menu = false; focus.clearFocus(); controller.undoable(note.id, "All items unchecked") { n -> n.copy(items = n.items.map { it.copy(checked = false) }) }
                    }
                    MenuAction("Delete all checked".ui(), enabled = note.items.any { !it.section && it.checked }, color = Danger) {
                        menu = false; focus.clearFocus(); controller.undoable(note.id, "Checked items deleted") { n ->
                            n.copy(items = n.items.filter { it.section || !it.checked })
                        }
                    }
                    if (note.items.any { !it.section && !it.checked }) MenuAction("Check all".ui()) {
                        menu = false; focus.clearFocus(); controller.undoable(note.id, "All items checked") { n -> n.copy(items = n.items.map { if (it.section) it else it.copy(checked = true) }) }
                    }
                    MenuDivider()
                }
                MenuAction(if (note.pinned) "Unpin".ui() else "Pin".ui()) {
                    menu = false; controller.metadata(note.id) { it.copy(pinned = !it.pinned) }
                }
                MenuAction(if (note.alwaysContext) "Stop using as AI context".ui() else "Use as AI context".ui()) {
                    menu = false; controller.metadata(note.id) { it.copy(alwaysContext = !it.alwaysContext) }
                }
                if (syncToKeep != null) MenuAction(if (keepLinked) "Google Keep" else "Sync to Google Keep".ui(), enabled = note.hasContent) {
                    menu = false; focus.clearFocus(); syncToKeep()
                }
                MenuDivider()
                MenuAction("History".ui()) {
                    menu = false; focus.clearFocus(); keyboard?.hide(); controller.checkpointVersions(); versions = true
                }
                MenuAction("Delete".ui(), color = Danger) { menu = false; focus.clearFocus(); controller.delete(note.id) }
            }
            Menu(sections && indexSections.isNotEmpty(), { sections = false }) {
                indexSections.forEachIndexed { index, section ->
                    val name = section.text.ifBlank { "Untitled section".ui() }
                    val duplicate = indexSections.count { it.text == section.text } > 1
                    MenuAction(if (duplicate || section.text.isBlank()) "$name · ${index + 1}" else name,
                        color = section.sectionColor?.let { Color(it) } ?: Ink) {
                        focus.clearFocus(); keyboard?.hide()
                        sections = false; sectionJump = section.id
                    }
                }
            }
        }
    }

    if (versions) NoteVersionScreen(note.id, controller) { versions = false }

    val drag = remember { ChecklistDrag() }
    var editingRow by remember { mutableStateOf<String?>(null) }
    var focusItem by remember { mutableStateOf(note.items.firstOrNull()?.id?.takeIf { state.focusNew == note.id }) }
    var focusCursor by remember { mutableStateOf<Int?>(null) }
    val visibleItems = remember(note.items, itemQuery, themeFilter, kind, editingRow, focusItem) {
        if (!storage) note.items else note.items.filter {
            it.section || it.id == editingRow || it.id == focusItem ||
                (it.text.contains(itemQuery, ignoreCase = true) && (themeFilter == null || theme(it.text, kind) == themeFilter))
        }
    }
    val rowColors = remember(note.items) { note.items.sectionColors() }
    val bookComments = remember(note.items) { if (kind == PodcastNotesWire.KIND) note.items.sortedWith(compareBy<CheckItem> { it.podcastPosition?.published ?: 0 }.thenBy { it.podcastPosition?.seasonNumber ?: 0 }.thenBy { it.podcastPosition?.episodeNumber ?: 0 }.thenBy { it.podcastPosition?.episodeId }.thenBy { it.podcastPosition?.positionMs ?: 0 }) else note.orderedBookComments() }
    val unchecked = visibleItems.filter { it.section || !it.checked }
    val checked = visibleItems.filter { !it.section && it.checked }
    LaunchedEffect(sectionJump) {
        val target = sectionJump ?: return@LaunchedEffect
        val index = unchecked.indexOfFirst { it.id == target }
        if (index >= 0) {
            focusItem = null; focus.clearFocus(); keyboard?.hide()
            list.scrollToItem(index + 1)
        }
        sectionJump = null
    }
    LaunchedEffect(state.match) {
        val match = state.match ?: return@LaunchedEffect
        val keys = buildList {
            add("header")
            if (bookNotes) {
                if (bookBody) add("book-body")
                if (bookComments.isEmpty()) add("book-empty")
                addAll(bookComments.map { it.id })
                if (note.photos.isNotEmpty()) add("images")
            } else if (note.checklist) { addAll(unchecked.map { it.id }); add("add") }
            else { add("body"); if (note.photos.isNotEmpty()) add("images") }
            if (state.failed[note.id] != null) add("tag-error")
            if (!isSourceNoteKind(kind) && note.checklist && checked.isNotEmpty()) { add("checked-heading"); addAll(checked.map { it.id }) }
        }
        val key = when {
            match.field.startsWith("item:") -> match.field.removePrefix("item:")
            match.field.startsWith("photo:") -> "images"
            match.field == "body" -> if (bookNotes) "book-body" else "body"
            else -> "header"
        }
        keys.indexOf(key).takeIf { it >= 0 }?.let { list.scrollToItem(it) }
    }
    val pendingIndex = focusItem?.let { id ->
        val open = (if (bookNotes) bookComments else unchecked).indexOfFirst { it.id == id }
        if (open >= 0) open + 1 + (if (bookNotes && bookBody) 1 else 0) else checked.indexOfFirst { it.id == id }
            .takeIf { it >= 0 }?.let { unchecked.size + 3 + (if (state.failed[note.id] != null) 1 else 0) + it }
    }
    LaunchedEffect(focusItem, pendingIndex) {
        if (pendingIndex != null && list.layoutInfo.visibleItemsInfo.none { it.key == focusItem }) {
            list.scrollToItem(pendingIndex)
        }
    }
    fun addItem(after: String? = null, section: Boolean = false) {
        val added = controller.addItem(note.id, after, section) ?: return
        focusCursor = null
        focusItem = added
    }
    val inset = if (storage) CARD_INSET.dp else 6.dp
    Box(Modifier.fillMaxSize().notesPullSync(keepLinked && resync != null && !keepBusy && !sorting,
        refresh = { resync?.invoke() }, hint = { pullHint = it })) {
        val reorder = if (note.checklist && !isSourceNoteKind(kind)) Modifier.checklistDrag(note, list, drag, inset + Grip + 6.dp) { id, slot ->
            controller.move(note.id, id, slot.id, slot.after)
        } else Modifier
        val tapToType = if (note.checklist) Modifier else Modifier.pointerInput(note.id) {
            detectTapGestures(onTap = { bodyFocus.requestFocus(); keyboard?.show() })
        }
        LazyColumn(Modifier.fillMaxSize().then(reorder).then(tapToType), state = list, contentPadding = PaddingValues(bottom = 92.dp)) {
            item(key = "header") {
                Column(Modifier.padding(start = 20.dp, end = 16.dp, top = 2.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        NoteField(note.title, "Title".ui(), { title -> controller.edit(note.id, "title:${note.id}") { it.copy(title = title) } },
                            Type.title.copy(color = Ink), Modifier.weight(1f), highlight = highlight("title"), next = {
                                if (!note.checklist || bookNotes && bookBody) bodyFocus.requestFocus()
                                else if (bookNotes) bookComments.firstOrNull()?.let { focusItem = it.id }
                                else (unchecked.firstOrNull() ?: checked.firstOrNull())?.let { focusItem = it.id } ?: addItem()
                            })
                        EditMetadataTool(note) { focus.clearFocus(); tags = true }
                    }
                    MetaLine(note, state.catalog, keepLinked, keepEntry, openKeep) { focus.clearFocus(); tags = true }
                    if (storage) {
                        val boxes = note.items.filterNot { it.section }.mapNotNull { storageBox(it.text) }
                        PlainField(itemQuery, { itemQuery = it }, "Search boxes".ui(), Modifier.fillMaxWidth().padding(top = 10.dp)) {
                            if (itemQuery.isEmpty()) Text(ui("@1 boxes  ·  @2 with room", boxes.size, boxes.count { it.contents.contains("MER PLATS", true) }).uppercase(),
                                style = Type.meta, color = Faint, maxLines = 1)
                        }
                    }
                }
                if (storage) {
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp),
                        horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                        TagTab("All".ui(), null, themeFilter == null) { themeFilter = null }
                        note.items.filterNot { it.section }.map { theme(it.text, kind) }.distinct().forEach { label ->
                            TagTab(storageThemeLabel(label), null, themeFilter == label) { themeFilter = if (themeFilter == label) null else label }
                        }
                    }
                    if (visibleItems.none { !it.section } && (itemQuery.isNotBlank() || themeFilter != null)) {
                        Text("No matching boxes".ui(), Modifier.padding(horizontal = 20.dp, vertical = 8.dp), style = Type.small, color = Muted)
                    }
                    Hairline()
                    Spacer(Modifier.height(9.dp))
                } else Spacer(Modifier.height(if (note.checklist) 12.dp else 8.dp))
            }
            fun LazyListScope.section(rows: List<CheckItem>) {
                itemsIndexed(rows, key = { _, it -> it.id }) { index, item ->
                    val marker = drag.slot?.takeIf { it.id == item.id && drag.item?.id != item.id }
                    Box {
                        ChecklistRow(item, item.id == focusItem, { focusItem = null; focusCursor = null; controller.focused(note.id) }, drag.item?.id == item.id,
                            onEditing = { active -> if (active) editingRow = item.id else if (editingRow == item.id) editingRow = null },
                            edit = { text -> controller.item(note.id, item.id) { it.copy(text = text) } },
                            toggle = { focus.clearFocus(); controller.item(note.id, item.id) { it.copy(checked = !it.checked) } },
                            remove = {
                                focusItem = (rows.getOrNull(index + 1) ?: rows.getOrNull(index - 1))?.id
                                editingRow = null
                                controller.undoable(note.id, if (item.section) "Section deleted" else "Item deleted") { it.copy(items = it.items.filterNot { old -> old.id == item.id }) }
                            },
                            add = { addItem(item.id) }, kind = kind, notes = state.notes, complete = complete,
                            editTimestamp = { value -> controller.item(note.id, item.id) { TimestampedList.edit(it, value) } },
                            split = { range ->
                                controller.splitItem(note.id, item.id, range.start, range.end)?.let {
                                    focusCursor = it.cursor; focusItem = it.target
                                }
                            },
                            mergeUp = {
                                val merged = controller.mergeItemUp(note.id, item.id)
                                if (merged != null) { focusCursor = merged.cursor; focusItem = merged.target }
                                merged != null
                            }, focusCursor = focusCursor.takeIf { item.id == focusItem },
                            rowColor = rowColors[item.id]?.let { Color(it) },
                            configure = { focus.clearFocus(); keyboard?.hide(); sectionSettings = item.id },
                            moveUp = rows.getOrNull(index - 1)?.let { { controller.move(note.id, item.id, it.id, false) } },
                            moveDown = rows.getOrNull(index + 1)?.let { { controller.move(note.id, item.id, it.id, true) } },
                            highlight = highlight("item:${item.id}"))
                        if (marker != null) HorizontalDivider(Modifier.align(if (marker.after) Alignment.BottomCenter else Alignment.TopCenter)
                            .padding(horizontal = inset), thickness = 2.dp, color = Mint)
                    }
                }
            }
            if (isSourceNoteKind(kind)) {
                if(bookBody) item(key="book-body") {
                    NoteField(note.body,"Write…".ui(),{ body -> controller.edit(note.id,"body:${note.id}") { it.copy(body=body) } },
                        Type.body.copy(color=Ink),Modifier.fillMaxWidth().focusRequester(bodyFocus).padding(horizontal=20.dp),
                        notes=state.notes,complete=complete,ruled=true,highlight=highlight("body"),fileField="body")
                }
                if (bookComments.isEmpty()) item(key="book-empty") {
                    Text(if (kind == PodcastNotesWire.KIND) "Add a note at the current position in Buds.".ui() else "Select a passage in Readwing to add your first thought.".ui(), Modifier.padding(20.dp), style=Type.small, color=Muted)
                }
                itemsIndexed(bookComments, key = { _, item -> item.id }) { index, item ->
                    SourceCommentRow(note,item,controller,state,item.id==focusItem,
                        { focusItem=null; controller.focused(note.id) },complete,highlight("item:${item.id}"),
                        showEpisodeTitle = index == 0 || bookComments[index - 1].podcastPosition?.episodeId != item.podcastPosition?.episodeId)
                }
            } else if (note.checklist) {
                section(unchecked)
                item(key = "add") {
                    Row(Modifier.fillMaxWidth().padding(end = 16.dp), horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically) {
                        ListCreationTool(R.drawable.ic_plus, "Add checklist item".ui()) { addItem() }
                        if (kind != BooksWire.KIND) ListCreationTool(R.drawable.ic_divider, "Add section".ui()) { addItem(section = true) }
                    }
                }
            } else {
                item(key = "body") {
                    LaunchedEffect(Unit) {
                        if (state.focusNew == note.id) {
                            bodyFocus.requestFocus()
                            keyboard?.show()
                            controller.focused(note.id)
                        }
                    }
                    NoteField(note.body, "Write…".ui(), { body -> controller.edit(note.id, "body:${note.id}") { it.copy(body = body) } },
                        Type.body.copy(color = Ink),
                        Modifier.fillParentMaxHeight().focusRequester(bodyFocus).padding(horizontal = 20.dp),
                         notes = state.notes, complete = complete, ruled = true, highlight = highlight("body"), fileField = "body")
                }
            }
            if (freeText && note.photos.isNotEmpty()) item(key = "images") {
                    FlowRow(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        note.photos.forEach { photo ->
                            PhotoImage(controller.image(photo), photo.name, Modifier.size(88.dp).clip(RoundedCornerShape(2.dp))
                                .clickable(onClickLabel = ui("View @1", photo.name)) { previewId = photo.id }, 240)
                        }
                    }
                }
            state.failed[note.id]?.let { cause -> item(key = "tag-error") {
                Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(cause.messageText(), Modifier.weight(1f), color = Faint, style = Type.tiny)
                    Tool(R.drawable.ic_retry, "Retry tagging on leaving note".ui(), tint = Faint) { controller.retry(note.id) }
                }
            } }
            if (!isSourceNoteKind(kind) && note.checklist && checked.isNotEmpty()) {
                item(key = "checked-heading") {
                    Caps(ui("Checked  ·  @1", checked.size), Modifier.padding(start = 20.dp, top = 22.dp, bottom = 8.dp))
                }
                section(checked)
            }
        }
        if (!isSourceNoteKind(kind) && !note.hasContent && note.id !in state.importing) {
            // Anchor in the available editor viewport, including when the IME is visible.
            Box(Modifier.fillMaxWidth().align(Alignment.TopCenter).padding(top = 160.dp), contentAlignment = Alignment.Center) {
                Tool(if (note.checklist) R.drawable.ic_note else R.drawable.ic_list,
                    if (note.checklist) "Switch to note".ui() else "Switch to list".ui(), tint = Faint) {
                    focus.clearFocus(); controller.swapBlank(note.id)
                }
            }
        }
        drag.item?.let { moving ->
            Row(Modifier.offset { IntOffset(0, (drag.fingerY.roundToInt() - 25.dp.roundToPx()).coerceAtLeast(0)) }
                .fillMaxWidth().padding(horizontal = 10.dp).height(50.dp).background(Panel, Corner).border(.6.dp, Mint.copy(alpha = .6f), Corner)
                .padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Glyph(R.drawable.ic_grip, Modifier.size(16.dp), Mint)
                Text(moving.text.ifBlank { if (moving.section) "Section".ui() else "Item".ui() }, color = rowColors[moving.id]?.let { Color(it) } ?: Ink,
                    style = if (moving.section) Type.small else Type.item, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Row(Modifier.align(Alignment.BottomEnd).padding(end = 18.dp, bottom = 20.dp)
            .background(Panel, Corner).border(.6.dp, Line, Corner)) {
            Tool(R.drawable.ic_undoall, "Undo".ui(), enabled = state.undo != null, tint = Mint) {
                focus.clearFocus(); controller.undo()
            }
            if (state.redo != null) Tool(R.drawable.ic_redo, "Redo".ui(), tint = Mint) {
                focus.clearFocus(); controller.redo()
            }
        }
    }

    note.items.find { it.id == sectionSettings && it.section }?.let { section ->
        ModalBottomSheet(onDismissRequest = { sectionSettings = null }, containerColor = Panel, contentColor = Ink,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            dragHandle = { BottomSheetDefaults.DragHandle(color = Line) }) {
            SectionSettings(section) { transform -> controller.item(note.id, section.id, transform) }
        }
    }
    if (tags) ModalBottomSheet(onDismissRequest = { tags = false }, containerColor = Panel, contentColor = Ink,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        dragHandle = { BottomSheetDefaults.DragHandle(color = Line) }) {
        EditTags(note, state, controller, openRoute = { id -> tags = false; focus.clearFocus(); controller.openRoute(id) }) { value ->
            itemQuery = ""; themeFilter = null
            controller.metadata(note.id) { it.withListKind(value) }
        }
    }
    val photo = note.photos.find { it.id == previewId }
    if (photo != null) Dialog(onDismissRequest = { previewId = null }) {
        Column(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(6.dp)).padding(10.dp)) {
            PhotoImage(controller.image(photo), photo.name, Modifier.fillMaxWidth().heightIn(max = 480.dp).aspectRatio(.85f)
                .clip(RoundedCornerShape(3.dp)), 1600, fit = true)
            Row(Modifier.padding(start = 6.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(photo.name, Modifier.weight(1f), color = Muted, style = Type.tiny, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Tool(R.drawable.ic_trash, "Remove image from note".ui(), tint = Danger) {
                    previewId = null
                    controller.undoable(note.id, "Image removed") { it.copy(photos = it.photos - photo) }
                }
                Tool(R.drawable.ic_close, "Close image".ui()) { previewId = null }
            }
        }
    }
}

// Tags matter in the overview; inside a note they shrink to one quiet line. The whole line opens the tag sheet.
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EditMetadataTool(note: Note, action: () -> Unit) {
    val label = when (note.noteType) {
        NoteType.TEXT -> "Edit note".ui()
        NoteType.LIST -> "Edit list".ui()
        NoteType.BOOK -> "Edit book notes".ui()
        NoteType.PODCAST -> "Edit podcast notes".ui()
        NoteType.SYSTEM_PROMPT -> "Edit system prompt".ui()
    }
    TooltipBox(positionProvider = TooltipDefaults.rememberTooltipPositionProvider(),
        tooltip = { PlainTooltip { Text(label) } }, state = rememberTooltipState()) {
        Tool(R.drawable.ic_edit, label, action = action)
    }
}

@Composable
internal fun MetaLine(note: Note, catalog: List<NoteTag>, keepLinked: Boolean = false,
                      keepEntry: KeepEntryActivity? = null, openKeep: (() -> Unit)? = null, editTags: () -> Unit) {
    FlowRow(Modifier.padding(top = 6.dp).clip(RoundedCornerShape(3.dp))
        .clickable(onClickLabel = if (note.checklist && note.effectiveKind() !in setOf(BooksWire.KIND, BookNotesWire.KIND, PodcastNotesWire.KIND)) "Edit tags and list type".ui() else "Edit tags".ui(), onClick = editTags)
        .padding(end = 8.dp, top = 6.dp, bottom = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Glyph(R.drawable.ic_tag, Modifier.padding(top = 1.dp).size(13.dp), Faint)
        note.color?.let { Box(Modifier.padding(top = 2.dp).size(10.dp).background(Color(it), Corner)) }
        note.displayTags(catalog).forEach { TagInline(it.label, Color(it.color), Type.tiny.copy(fontSize = 11.5.sp)) }
        if (note.pinned) Glyph(R.drawable.ic_pin, Modifier.padding(top = 1.dp).size(12.dp), Mint)
        if (note.alwaysContext) Glyph(R.drawable.ic_context, Modifier.padding(top = 1.dp).size(12.dp), Mint)
        if (keepLinked) KeepIndicator(keepEntry, Modifier.padding(top = 1.dp).size(13.dp), openKeep)
    }
}

@Composable
private fun KindPicker(kind: String, choose: (String) -> Unit) {
    if (kind == BooksWire.KIND || isSourceNoteKind(kind)) {
        Text(when(kind) { PodcastNotesWire.KIND -> "Podcast notes".ui(); BookNotesWire.KIND -> "Book notes".ui(); else -> "Books to get".ui() }, color = Mint, style = Type.small)
        return
    }
    FlowRow(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("plain" to "General".ui(), "shopping" to "Shopping".ui(), "store_order" to "Store order".ui(), "storage" to "Storage".ui(),
            TimestampedList.KIND to "Time stamped".ui()).forEach { (value, label) ->
            val selected = kind == value
            Text(label, Modifier.clip(RoundedCornerShape(3.dp)).background(if (selected) Raised else Color.Transparent)
                .selectable(selected, role = Role.RadioButton) { choose(value) }.padding(horizontal = 10.dp, vertical = 11.dp),
                color = if (selected) Mint else Muted, style = Type.small.copy(fontSize = 14.sp))
        }
    }
}

@Composable
internal fun NoteTextField(value: String, hint: String, change: (String) -> Unit, style: TextStyle, modifier: Modifier,
                      singleLine: Boolean = false, next: (() -> Unit)? = null, notes: List<Note> = emptyList(),
                      complete: Complete? = null, ruled: Boolean = false, highlight: TextRange? = null,
                      mergeUp: (() -> Boolean)? = null, focusCursor: Int? = null,
                      split: ((TextRange) -> Unit)? = null, cursor: ((TextRange) -> Unit)? = null, showHint: Boolean = true,
                      fillHeight: Boolean = true) {
    var field by remember { mutableStateOf(TextFieldValue(value)) }
    if (field.text != value) field = TextFieldValue(value, TextRange(value.length))
    var appliedFocusCursor by remember { mutableStateOf<Int?>(null) }
    if (focusCursor != appliedFocusCursor) {
        appliedFocusCursor = focusCursor
        if (focusCursor != null) field = field.copy(selection = TextRange(focusCursor.coerceIn(0, field.text.length)), composition = null)
    }
    var focused by remember { mutableStateOf(false) }
    var caret by remember { mutableStateOf<Rect?>(null) }
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val bring = remember { BringIntoViewRequester() }
    var matchShown by remember(highlight) { mutableStateOf(false) }
    LaunchedEffect(highlight, layout) {
        val result = layout
        if (!matchShown && highlight != null && result != null && highlight.start < value.length) {
            matchShown = true
            field = field.copy(selection = highlight)
            delay(80)
            val rect = result.getBoundingBox(highlight.start)
            bring.bringIntoView(Rect(rect.left, rect.top, rect.right + 12f, rect.bottom + 24f))
        }
    }
    val density = LocalDensity.current
    val imeHeight = WindowInsets.ime.getBottom(density)
    val suggestionSpace = with(density) { if (ModelFeatures.AUTOCOMPLETE && complete != null && value.substringAfterLast('\n').length >= 2) 60.dp.toPx() else 0f }
    LaunchedEffect(field.selection, field.text, focused, imeHeight, caret) {
        if (focused) { delay(50); caret?.let { bring.bringIntoView(Rect(it.left, it.top - 12f, it.right + 12f, it.bottom + 12f + suggestionSpace)) } }
    }
    LaunchedEffect(field.selection, focused) { if (focused) cursor?.invoke(field.selection) }
    // Notebook rules under each line of a text note, continuing down the empty page.
    val rules = if (!ruled) Modifier else Modifier.drawBehind {
        val stroke = .6.dp.toPx()
        val step = style.lineHeight.toPx()
        val result = layout
        var y = result?.let { it.getLineBottom(it.lineCount - 1) - stroke } ?: (step - stroke)
        drawLine(Rule, Offset(0f, y), Offset(size.width, y), stroke)
        while (y < size.height) {
            y += step
            drawLine(Rule, Offset(0f, y), Offset(size.width, y), stroke)
        }
    }
    val backspace = {
        focused && field.selection.collapsed && field.selection.start == 0 && mergeUp?.invoke() == true
    }
    val advance: (() -> Unit)? = if (next == null && split == null) null else {
        { if (split != null) split(field.selection) else next?.invoke() }
    }
    Column(modifier.then(rules)) {
      ListItemBackspace(backspace) {
        BasicTextField(field, { field = it; change(it.text) }, Modifier.fillMaxWidth()
            .then(if (fillHeight) Modifier.fillMaxHeight() else Modifier).bringIntoViewRequester(bring)
            .onPreviewKeyEvent { event ->
                if (event.key == Key.Backspace && event.type == KeyEventType.KeyDown &&
                    !event.isCtrlPressed && !event.isAltPressed && !event.isShiftPressed && !event.isMetaPressed && backspace()) true
                else if (advance == null || event.key != Key.Enter && event.key != Key.NumPadEnter || event.isShiftPressed) false
                else {
                    if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) advance()
                    true
                }
            }.onFocusChanged { focused = it.isFocused }.semantics { contentDescription = hint }, singleLine = singleLine,
            textStyle = style, cursorBrush = SolidColor(Mint),
            visualTransformation = VisualTransformation { text ->
                val range = highlight?.takeIf { it.start >= 0 && it.end <= text.length && !it.collapsed }
                TransformedText(if (range == null) text else AnnotatedString.Builder(text).apply {
                    addStyle(SpanStyle(background = Mint.copy(alpha = .24f)), range.start, range.end)
                }.toAnnotatedString(), OffsetMapping.Identity)
            },
            onTextLayout = {
                layout = it
                caret = it.getCursorRect(field.selection.end.coerceIn(0, it.layoutInput.text.length))
            },
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences,
                imeAction = if (advance != null) ImeAction.Next else ImeAction.Default),
            keyboardActions = KeyboardActions(onNext = { advance?.invoke() }),
            decorationBox = { inner -> Box {
                if (showHint && value.isEmpty()) Text(hint, style = style.copy(color = Faint), maxLines = 1)
                inner()
            } })
      }
        if (ModelFeatures.AUTOCOMPLETE && focused && field.selection.collapsed && field.selection.end == value.length && complete != null) {
            val line = value.substringAfterLast('\n')
            CompletionStrip(line, completionCandidates(line, notes), complete) { suggestion ->
                val nextValue = value.dropLast(line.length) + suggestion
                field = TextFieldValue(nextValue, TextRange(nextValue.length)); change(nextValue)
            }
        }
    }
}

@Composable
private fun ChecklistRow(item: CheckItem, takeFocus: Boolean, focused: () -> Unit, dragging: Boolean,
                         onEditing: (Boolean) -> Unit, edit: (String) -> Unit, toggle: () -> Unit, remove: () -> Unit, add: () -> Unit,
                         kind: String, notes: List<Note>, complete: Complete,
                         editTimestamp: (String) -> Unit,
                         split: (TextRange) -> Unit,
                         mergeUp: () -> Boolean, focusCursor: Int?,
                         rowColor: Color?, configure: () -> Unit,
                          moveUp: (() -> Unit)?, moveDown: (() -> Unit)?, highlight: TextRange? = null) {
    val requester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    var active by remember { mutableStateOf(false) }
    LaunchedEffect(takeFocus) { if (takeFocus) { requester.requestFocus(); keyboard?.show(); withFrameNanos { }; focused() } }
    val handle = @Composable {
        Box(Modifier.width(Grip).height(if (item.section && !active) 32.dp else 48.dp).semantics {
            contentDescription = ui("Reorder @1", item.text.ifBlank { if (item.section) "section" else "item" })
            customActions = buildList {
                if (moveUp != null) add(CustomAccessibilityAction("Move up".ui()) { moveUp(); true })
                if (moveDown != null) add(CustomAccessibilityAction("Move down".ui()) { moveDown(); true })
            }
        }, contentAlignment = Alignment.Center) { Glyph(R.drawable.ic_grip, Modifier.size(15.dp), Faint) }
    }
    val tick = @Composable { Tick(item.checked, if (item.checked) "Uncheck item".ui() else "Check item".ui(), toggle) }
    val box = if (!item.section && kind == "storage") storageBox(item.text) else null
    if (item.section) {
        val accent = rowColor ?: Faint
        Row(Modifier.fillMaxWidth().heightIn(min = 32.dp).alpha(if (dragging) .35f else 1f)
            .background(accent.copy(alpha = .14f))
            .onFocusChanged { active = it.hasFocus; onEditing(it.hasFocus) }
            .clickable(onClickLabel = "Edit section".ui()) { requester.requestFocus(); keyboard?.show() }
            .drawBehind { drawLine(accent.copy(alpha = .65f), Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx()) }
            .padding(start = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            handle()
            NoteField(item.text, "Section name".ui(), edit, Type.small.copy(color = rowColor ?: Muted),
                Modifier.weight(1f).focusRequester(requester).padding(start = 8.dp, top = 4.dp, bottom = 4.dp), next = add, highlight = highlight, fileField = "item:${item.id}")
            if (active) {
                Tool(R.drawable.ic_settings, "Section settings".ui(), tint = accent, action = configure)
                Tool(R.drawable.ic_close, "Delete section".ui(), tint = Faint, action = remove)
            } else Spacer(Modifier.width(12.dp))
        }
    } else if (box != null) {
        // Storage boxes keep their card: the box number is a ledger index, the theme a quiet caption.
        Row(Modifier.fillMaxWidth().padding(horizontal = CARD_INSET.dp, vertical = 3.dp).alpha(if (dragging) .35f else 1f)
            .background(Panel, Corner).background(rowColor?.copy(alpha = .10f) ?: Color.Transparent, Corner)
            .onFocusChanged { active = it.hasFocus; onEditing(it.hasFocus) }.padding(bottom = 10.dp),
            verticalAlignment = Alignment.Top) {
            handle()
            tick()
            NoteField(box.label, "Box number".ui(), { edit("$it - ${box.contents}") },
                if (box.label.length <= 3) Type.number.copy(color = if (item.checked) Faint else Mint)
                else Type.number.copy(color = if (item.checked) Faint else Mint, fontSize = 13.sp, lineHeight = 17.sp),
                Modifier.width(52.dp).padding(top = 12.dp, end = 6.dp), next = { requester.requestFocus() },
                highlight = highlight?.takeIf { it.end <= box.label.length }, mergeUp = mergeUp)
            Column(Modifier.weight(1f).padding(top = 13.dp, end = if (active) 0.dp else 14.dp)) {
                NoteField(box.contents, "Contents".ui(), { text -> edit("${box.label} - $text") },
                    Type.small.copy(fontSize = 15.5.sp, lineHeight = 22.sp, color = if (item.checked) Faint else Ink,
                        textDecoration = if (item.checked) TextDecoration.LineThrough else TextDecoration.None),
                    Modifier.fillMaxWidth().focusRequester(requester), next = add, notes = notes, complete = complete,
                    split = { range ->
                        val offset = item.text.length - box.contents.length
                        split(TextRange(range.start + offset, range.end + offset))
                    },
                    focusCursor = focusCursor?.let { (it - (item.text.length - box.contents.length)).coerceAtLeast(0) },
                    fileField = "item:${item.id}", fileBase = item.text.length - box.contents.length,
                    highlight = highlight?.let { range -> val offset = item.text.indexOf(box.contents)
                        if (offset >= 0 && range.start >= offset) TextRange(range.start - offset, range.end - offset) else null })
                Caps(theme(item.text, kind), Modifier.padding(top = 7.dp))
            }
            if (active) Tool(R.drawable.ic_close, "Delete item".ui(), tint = Faint, action = remove)
        }
    } else if (kind == TimestampedList.KIND) {
        Row(Modifier.fillMaxWidth().alpha(if (dragging) .35f else 1f)
            .background(rowColor?.copy(alpha = .10f) ?: Color.Transparent)
            .onFocusChanged { active = it.hasFocus; onEditing(it.hasFocus) }
            .drawBehind { drawLine(Rule, Offset(0f, size.height), Offset(size.width, size.height), .6.dp.toPx()) }
            .padding(start = 6.dp, end = 12.dp), verticalAlignment = Alignment.Top) {
            handle()
            tick()
            Column(Modifier.width((92 * LocalDensity.current.fontScale).dp).padding(top = 5.dp, end = 10.dp)) {
                TimestampFields(item, editTimestamp, requester) { requester.requestFocus(); keyboard?.show() }
            }
            NoteField(item.text, "Item".ui(), edit, Type.item.copy(color = if (item.checked) Faint else Ink,
                textDecoration = if (item.checked) TextDecoration.LineThrough else TextDecoration.None),
                Modifier.weight(1f).focusRequester(requester).padding(vertical = 12.dp), next = add, notes = notes,
                complete = complete, highlight = highlight, mergeUp = mergeUp, focusCursor = focusCursor, split = split, fileField = "item:${item.id}")
            Box(Modifier.size(48.dp)) { if (active) Tool(R.drawable.ic_close, "Delete item".ui(), tint = Faint, action = remove) }
        }
    } else {
        // Every other list is one compact, ruled row. The delete key appears only on the row being edited.
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).alpha(if (dragging) .35f else 1f)
            .background(rowColor?.copy(alpha = .10f) ?: Color.Transparent).onFocusChanged { active = it.hasFocus; onEditing(it.hasFocus) }
            .drawBehind { drawLine(Rule, Offset(0f, size.height), Offset(size.width, size.height), .6.dp.toPx()) }
            .padding(start = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            handle()
            tick()
            NoteField(item.text, "Item".ui(), edit, Type.item.copy(color = if (item.checked) Faint else Ink,
                textDecoration = if (item.checked) TextDecoration.LineThrough else TextDecoration.None),
                Modifier.weight(1f).focusRequester(requester).padding(vertical = 12.dp), next = add, notes = notes, complete = complete, highlight = highlight,
                mergeUp = mergeUp, focusCursor = focusCursor, split = split, fileField = "item:${item.id}")
            Box(Modifier.size(48.dp)) { if (active) Tool(R.drawable.ic_close, "Delete item".ui(), tint = Faint, action = remove) }
        }
    }
}

@Composable
private fun SectionSettings(section: CheckItem, change: ((CheckItem) -> CheckItem) -> Unit) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 22.dp, end = 22.dp, bottom = 28.dp)) {
        SheetTitle("Section".ui())
        Spacer(Modifier.height(12.dp))
        ColorChoices(section.sectionColor, "Section".ui(), allowNone = true) { color ->
            change { it.copy(sectionColor = color) }
        }
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth().toggleable(section.colorBelow, role = Role.Switch) { value -> change { it.copy(colorBelow = value) } }
            .heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Color rows below".ui(), Modifier.weight(1f).padding(end = 12.dp), color = Ink, style = Type.small)
            Switch(section.colorBelow, onCheckedChange = null, colors = switchColors())
        }
    }
}

@Composable
private fun EditTags(note: Note, state: NotesUi, controller: NotesController, openRoute: (String) -> Unit, chooseKind: (String) -> Unit) {
    val catalog = state.catalog
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 22.dp, end = 22.dp, bottom = 28.dp)) {
        SheetTitle("Color".ui())
        Spacer(Modifier.height(8.dp))
        ColorChoices(note.color, "Note".ui(), allowNone = true) { color ->
            controller.metadata(note.id) { it.copy(color = color) }
        }
        Spacer(Modifier.height(24.dp))
        if (note.checklist) {
            SheetTitle("List type".ui())
            Spacer(Modifier.height(12.dp))
            KindPicker(note.effectiveKind(), chooseKind)
            Spacer(Modifier.height(24.dp))
            if (note.effectiveKind() == "shopping") {
                SheetTitle("Store order".ui())
                Spacer(Modifier.height(8.dp))
                val routes = state.notes.filter { it.id != note.id && it.effectiveKind() == "store_order" }
                val selected = note.storeOrderId ?: routes.singleOrNull()?.id
                if (routes.isEmpty()) Text("Mark a list as Store order to use it here.".ui(), color = Muted, style = Type.small)
                if (note.storeOrderId != null && routes.none { it.id == note.storeOrderId }) {
                    Text("Selected store-order list is unavailable. Choose another.".ui(), color = Danger, style = Type.small)
                }
                Column(Modifier.selectableGroup()) {
                    routes.forEach { route ->
                        Row(Modifier.fillMaxWidth().selectable(selected == route.id, role = Role.RadioButton) {
                            controller.metadata(note.id) { it.copy(storeOrderId = route.id) }
                        }.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected == route.id, onClick = null)
                            Text(route.displayHeading, Modifier.weight(1f), color = if (selected == route.id) Mint else Ink, style = Type.small)
                            Tool(R.drawable.ic_open_link, ui("Open @1", route.displayHeading)) { openRoute(route.id) }
                        }
                    }
                }
                Spacer(Modifier.height(24.dp))
            }
        }
        TagsPicker(catalog, note.tags, { controller.toggleTag(note.id, it) }) { text, color ->
            controller.addLooseTag(text, color)?.let { name -> controller.setTags(note.id, note.tags + name) }
        }
    }
}

@Composable
internal fun TagsPicker(catalog: List<NoteTag>, selected: Set<String>, toggle: (String) -> Unit, add: (String, Long) -> Unit) {
    var custom by rememberSaveable { mutableStateOf("") }
    val color = remember(catalog.size) {
        Color.hsl((catalog.size * 137.51f) % 360f, .52f, .72f).toArgb().toLong() and 0xffffffffL
    }
    val addCustom = { if (custom.isNotBlank()) { add(custom, color); custom = "" } }
    Column {
        SheetTitle("Tags".ui())
        Spacer(Modifier.height(18.dp))
        PlainField(custom, { custom = it.take(60) }, "Find or add tag".ui(), Modifier.fillMaxWidth(), icon = null, done = addCustom) {
            Tool(R.drawable.ic_plus, "Add loose tag".ui(), custom.isNotBlank(), tint = Mint, action = addCustom)
        }
        Spacer(Modifier.height(12.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            catalog.filter { it.name.contains(custom.trim(), true) || it.shorthand.contains(custom.trim(), true) }.forEach { tag -> TagToken(tag.label, Color(tag.color), tag.name in selected, label = tag.name) {
                toggle(tag.name)
            } }
        }
    }
}
