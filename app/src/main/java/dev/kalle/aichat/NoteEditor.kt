package dev.kalle.aichat

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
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
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

// A checklist hangs from three lines: grips on the page margin, boxes with their section names, then the text.
private val RowStart = 8.dp
private val Grip = 30.dp
private val BoxInset = 15.dp // An 18 dp box centred in its 48 dp target.
private val SectionHeight = 36.dp
private val HeaderHeight = 56.dp
private val LocalPageHeight = compositionLocalOf<Dp?> { null }
// Store only the selection, and only for the current editing session. Keeping this
// outside the per-note state holder avoids opening the keyboard on a later visit.
internal class PageFocus(val restored: TextRange? = null) {
    val requester = FocusRequester()
    var active = restored
    var textHeight by mutableIntStateOf(0)
    companion object {
        val saver = Saver<PageFocus, IntArray>(
            save = { page -> page.active?.let { intArrayOf(it.start, it.end) } },
            restore = { PageFocus(TextRange(it[0], it[1])) }
        )
    }
}
internal val LocalPageFocus = staticCompositionLocalOf<PageFocus?> { null }
private val UndoBottom = 20.dp
private val HistorySpace = UndoBottom + 48.dp + 4.dp
private val LocalCaretClearance = compositionLocalOf { 0.dp }
private class RowAppend(val id: String, val append: (String) -> Boolean)
private val LocalRowAppend = compositionLocalOf<RowAppend?> { null }
private const val CARD_INSET = 12

// Material's DropdownMenu switches anchors when one more action is present.
// For checklists the same thumb position can then delete instead of resetting.
@Composable
private fun NoteOptionsMenu(checklist: Boolean, expanded: Boolean, dismiss: () -> Unit,
                            open: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    var buttonBottom by remember { mutableIntStateOf(0) }
    var buttonHeight by remember { mutableIntStateOf(0) }
    Box(Modifier.onGloballyPositioned {
        buttonBottom = it.boundsInWindow().bottom.roundToInt()
        buttonHeight = it.size.height
    }) {
        Tool(R.drawable.ic_more, "Note options".ui(), iconSize = NotesIcon, action = open)
        if (!checklist) {
            Menu(expanded, dismiss, content)
        } else if (expanded) {
            val density = LocalDensity.current
            val bottom = LocalWindowInfo.current.containerSize.height - WindowInsets.safeDrawing.getBottom(density)
            // Choose the origin from the available window, never from the action count.
            val below = bottom - buttonBottom
            val offset = if (below >= with(density) { 3 * 48.dp.roundToPx() }) buttonHeight else 0
            val maxHeight = with(density) { (below + buttonHeight - offset).coerceAtLeast(1).toDp() }
            Popup(alignment = Alignment.TopEnd, offset = IntOffset(0, offset), onDismissRequest = dismiss,
                properties = PopupProperties(focusable = true)) {
                Surface(shape = Corner, color = Panel, shadowElevation = 14.dp, border = BorderStroke(.6.dp, Line)) {
                    Column(Modifier.heightIn(max = maxHeight).width(IntrinsicSize.Max)
                        .verticalScroll(rememberScrollState()).padding(vertical = 8.dp), content = content)
                }
            }
        }
    }
}

@Composable
private fun ConvertChecklistAction(hasChecks: Boolean, convert: () -> Unit) {
    val label = "Convert to note".ui()
    val warning = "Clears checkmarks".ui()
    // Reserve the same row height at larger text scales, without adding a blank menu item.
    val minHeight = with(LocalDensity.current) { Type.small.lineHeight.toDp() + Type.tiny.lineHeight.toDp() }
    DropdownMenuItem(text = {
        Column {
            Text(label, style = Type.small.copy(fontSize = 15.sp), color = Ink)
            if (hasChecks) Text(warning, style = Type.tiny, color = Muted)
        }
    }, modifier = Modifier.heightIn(min = minHeight).semantics {
        contentDescription = if (hasChecks) "$label. $warning" else label
    }, contentPadding = PaddingValues(horizontal = 18.dp), onClick = convert)
}

// With fill, the icon stays at the start and the rest of the line takes the tap too.
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ListCreationTool(icon: Int, label: String, fill: Boolean = false, action: () -> Unit) {
    TooltipBox(positionProvider = TooltipDefaults.rememberTooltipPositionProvider(),
        tooltip = { PlainTooltip { Text(label) } }, state = rememberTooltipState()) {
        if (!fill) Tool(icon, label, tint = Mint, iconSize = 24.dp, action = action)
        else Box(Modifier.fillMaxWidth().height(48.dp).clip(Corner).clickable(role = Role.Button, onClick = action)
            .semantics { contentDescription = label }, contentAlignment = Alignment.CenterStart) {
            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) { Glyph(icon, Modifier.size(24.dp), Mint) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NoteEditorContents(note: Note, state: NotesUi, controller: NotesController, task: (ActionPage.NoteEditor) -> Unit, complete: Complete?,
                        sorting: Boolean = false, busy: Boolean = false, keepLinked: Boolean = false, syncToKeep: (() -> Unit)? = null,
                         activity: NotesActivity? = null, resync: (() -> Unit)? = null,
                         keepEntry: KeepEntryActivity? = null, keepBusy: Boolean = false, openKeep: (() -> Unit)? = null,
                         repair: ((NoteRepair) -> Unit)? = null, editorHeight: Dp = Dp.Infinity) {
    var menu by remember { mutableStateOf(false) }
    var versions by rememberSaveable { mutableStateOf(false) }
    var deepCopy by remember(note.id) { mutableStateOf<Boolean?>(null) }
    var tags by rememberSaveable { mutableStateOf(false) }
    var itemQuery by rememberSaveable { mutableStateOf("") }
    var themeFilter by rememberSaveable { mutableStateOf<String?>(null) }
    var previewId by rememberSaveable { mutableStateOf<String?>(null) }
    var sectionSettings by rememberSaveable { mutableStateOf<String?>(null) }
    var pullHint by remember { mutableStateOf<String?>(null) }
    val list = rememberLazyListState()
    var sections by remember { mutableStateOf(false) }
    var sectionJump by remember { mutableStateOf<String?>(null) }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val context = LocalContext.current
    val copy = { context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(note.displayHeading, note.playgroundText())) }
    val kind = note.effectiveKind()
    val storage = kind == "storage"
    var showSections by remember(note.id, storage) { mutableStateOf(storage && controller.showsBoxSections(note)) }
    val boxes = remember(storage, note.id, note.title, note.items, showSections) {
        if (storage) StorageSections(note, showSections) else null
    }
    val displayRows = remember(boxes, note.items) {
        if (showSections) boxes!!.visible(note.items, emptySet()).visible else note.items
    }
    val indexSections = displayRows.filter { it.section }.takeIf {
        note.checklist && !isSourceNoteKind(kind) && it.size >= 2 && displayRows.count { row -> !row.section } >= 40
    }.orEmpty()
    val foodSections = kind in foodListLabels
    val bookNotes = isSourceNoteKind(kind)
    val freeText = !note.checklist || bookNotes
    val bookBody = note.body.isNotBlank() || note.files.any { it.field == "body" }
    val bodyFocus = LocalPageFocus.current?.requester ?: remember { FocusRequester() }
    val fileEditor = LocalNoteFileEditor.current
    val floating = LocalFloatingInput.current != null
    val popOut = if (floating) null else rememberPopOut(note.id, controller)
    var fileInsertion by rememberSaveable(stateSaver = listSaver<FileInsertion?, Any>(
        save = { target -> target?.let { listOf(it.field, it.start, it.end) } ?: emptyList() },
        restore = { if (it.isEmpty()) null else FileInsertion(it[0] as String, it[1] as Int, it[2] as Int) }
    )) { mutableStateOf<FileInsertion?>(null) }
    val leave = { focus.clearFocus(); controller.back() }
    LaunchedEffect(state.tagsRequest) {
        if (state.tagsRequest == note.id) { focus.clearFocus(); tags = true; controller.tagsShown() }
    }
    fun highlight(field: String) = state.match?.takeIf { it.field == field }?.let { TextRange(it.start, it.end) }
    val compactHeight = editorHeight < 224.dp
    val historyInHeader = foodSections || compactHeight
    @Composable fun HistoryTools() {
        // The group is end-aligned. Grow toward the start so Undo never becomes Redo.
        if (state.redo != null) Tool(R.drawable.ic_notes_redo, "Redo".ui(), tint = Mint, iconSize = NotesIcon) {
            focus.clearFocus(); controller.redo()
        }
        Tool(R.drawable.ic_notes_undo, "Undo".ui(), enabled = state.undo != null, tint = Mint, iconSize = NotesIcon) {
            focus.clearFocus(); controller.undo()
        }
    }

    // Header: back, then only what this kind of note needs. A list's natural sort lives here, not in the menu.
    if (!floating) Row(Modifier.fillMaxWidth().height(HeaderHeight).padding(horizontal = NotesEdge), verticalAlignment = Alignment.CenterVertically) {
        Tool(R.drawable.ic_notes_back, "Save and return to notes".ui(), tint = Ink, iconSize = NotesIcon, action = leave)
        when (kind) {
            "shopping" -> ShoppingSortTool(note, state.storeOrders, busy || sorting) { onceId ->
                focus.clearFocus()
                task(ActionPage.NoteEditor(note.id, sort = true, onceStoreOrderId = onceId))
            }
            "storage" -> Tool(R.drawable.ic_notes_sort, "Sort by box number".ui(), iconSize = NotesIcon, enabled = note.items.count { !it.section } > 1) {
                focus.clearFocus(); controller.sort(note.id, "number")
            }
            TimestampedList.KIND -> TooltipBox(positionProvider = TooltipDefaults.rememberTooltipPositionProvider(),
                tooltip = { PlainTooltip { Text(if (note.items.count { !it.section } > 1) "Sort oldest first".ui() else "Add two entries to sort".ui()) } },
                state = rememberTooltipState()) {
                Tool(R.drawable.ic_notes_sort, "Sort oldest first".ui(), iconSize = NotesIcon, enabled = note.items.count { !it.section } > 1) {
                    focus.clearFocus(); controller.sort(note.id, "time")
                }
            }
        }

        NotesActivityIndicator(if (sorting) NotesActivity("Sorting list".ui(), busy = true) else pullHint?.let { NotesActivity(it) } ?: activity,
            Modifier.weight(1f), repair)
        if (historyInHeader && (state.undo != null || state.redo != null)) HistoryTools()
        Tool(R.drawable.ic_notes_copy, "Copy note".ui(), iconSize = NotesIcon, action = copy)
        if (note.id in state.importing) Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(Modifier.size(18.dp), color = Mint, strokeWidth = 1.5.dp)
        } else FileUploadButton(icon = R.drawable.ic_notes_attach, iconSize = NotesIcon, beforePick = { fileInsertion = fileEditor?.insertion; focus.clearFocus() },
            upload = { controller.attachFiles(note.id, it, fileInsertion) })
        if (ModelFeatures.PAGE_ACTIONS) Tool(R.drawable.ic_task, "Ask AI about this note".ui()) { task(ActionPage.NoteEditor(note.id)) }
        Box {
            NoteOptionsMenu(!freeText, menu, { menu = false }, { menu = true }) {
                val hasChecks = displayRows.any { !it.section && it.checked }
                if (storage) MenuAction(if (showSections) "Show boxes as cards".ui() else "Show boxes as sections".ui()) {
                    menu = false; focus.clearFocus()
                    val top = list.layoutInfo.visibleItemsInfo.firstOrNull()?.key as? String
                    if (showSections && top != null) sectionJump = boxes?.parents?.get(top)
                    showSections = !showSections
                    controller.showBoxSections(note.id, showSections)
                }
                MenuAction(if (freeText) "Floating note".ui() else "Floating checklist".ui()) {
                    menu = false
                    focus.clearFocus()
                    keyboard?.hide()
                    popOut?.invoke()
                }
                if (note.canConvert && note.id !in state.importing) {
                    val convert = {
                        menu = false; focus.clearFocus(); controller.convertNoteType(note.id)
                    }
                    if (note.checklist) ConvertChecklistAction(hasChecks, convert)
                    else MenuAction("Convert to list".ui(), action = convert)
                    MenuDivider()
                }
                if (indexSections.isNotEmpty()) MenuAction("Sections".ui()) { menu = false; sections = true }
                if (note.checklist && !isSourceNoteKind(kind)) {
                    if (hasChecks) MenuAction("Uncheck all".ui()) {
                        menu = false; focus.clearFocus(); controller.undoable(note.id, "All items unchecked") { n -> n.copy(items = n.items.map { it.setListCheck(false, kind) }) }
                    }
                    MenuAction("Delete all checked".ui(), enabled = hasChecks, color = Danger) {
                        menu = false; focus.clearFocus(); controller.undoable(note.id, "Checked items deleted") { n ->
                            if (showSections) n.deleteCheckedContents() else n.copy(items = n.items.filter { it.section || !it.checked })
                        }
                    }
                    if (displayRows.any { !it.section && !it.checked }) MenuAction("Check all".ui()) {
                        menu = false; focus.clearFocus(); controller.undoable(note.id, "All items checked") { n -> n.copy(items = n.items.map { it.setListCheck(true, kind) }) }
                    }
                    if (note.supportsDeepList) {
                        MenuAction("Deep Copy") {
                            menu = false; focus.clearFocus(); keyboard?.hide(); deepCopy = true
                        }
                        MenuAction("Deep Paste") {
                            menu = false; focus.clearFocus(); keyboard?.hide(); deepCopy = false
                        }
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
    deepCopy?.let { copying -> DeepListSheet(note, controller, copying) { deepCopy = null } }

    val editors = remember(note.id) { ChecklistEditors() }
    val drag = remember(editors) { ChecklistDrag(editors) }
    // Freeze the keys for this version of the list. Input can already be
    // targeting the next row before the new note reaches LazyColumn.
    val slots = remember(editors, note.items) { editors.snapshot() }
    var editingRow by remember { mutableStateOf<String?>(null) }
    var focusItem by remember { mutableStateOf(note.items.firstOrNull()?.id?.takeIf { state.focusNew == note.id }) }
    var focusCursor by remember { mutableStateOf<Int?>(null) }
    val filtering = storage && (itemQuery.isNotBlank() || themeFilter != null)
    var collapsed by remember(note.id, itemQuery, themeFilter) {
        val saved = if (freeText || filtering) emptySet() else controller.collapsedSections(note.id)
        val match = state.match?.field?.takeIf { it.startsWith("item:") }?.removePrefix("item:")
        val reveal = match?.let { note.items.sectionAt(it) }
        mutableStateOf(if (match == null) saved else saved - match - listOfNotNull(reveal).toSet())
    }
    fun setCollapsed(id: String, hide: Boolean) {
        if ((id in collapsed) == hide) return
        collapsed = if (hide) collapsed + id else collapsed - id
        if (!filtering) controller.saveCollapsedSections(note.id, collapsed)
    }
    val matchingItems = remember(note.items, itemQuery, themeFilter, boxes, editingRow, focusItem) {
        if (!storage) note.items else note.items.filter {
            it.section || it.id == editingRow || it.id == focusItem ||
                it.id == boxes?.parents?.get(editingRow) || it.id == boxes?.parents?.get(focusItem) ||
                (it.text.contains(itemQuery, ignoreCase = true) && (themeFilter == null || boxes?.themes?.get(it.id) == themeFilter))
        }
    }
    val (visibleItems, hiddenCounts) = remember(matchingItems, boxes, collapsed) {
        boxes?.visible(matchingItems, collapsed) ?: matchingItems.visibleSectionRows(collapsed)
    }
    val rowColors = remember(note.items, boxes) { boxes?.colors ?: note.items.sectionColors() }
    val duplicateLabels = remember(displayRows, AppLanguage.locale) { displayRows.duplicateItemLabels() }
    val bookComments = remember(note.items) { if (kind == PodcastNotesWire.KIND) note.items.sortedWith(compareBy<CheckItem> { it.podcastPosition?.published ?: 0 }.thenBy { it.podcastPosition?.seasonNumber ?: 0 }.thenBy { it.podcastPosition?.episodeNumber ?: 0 }.thenBy { it.podcastPosition?.episodeId }.thenBy { it.podcastPosition?.positionMs ?: 0 }) else note.orderedBookComments() }
    // Checked contents stay with their box, even when two boxes have the same number.
    val (unchecked, checked) = visibleItems.partition { it.section || !it.checked || boxes?.parents?.containsKey(it.id) == true }
    LaunchedEffect(sectionJump) {
        val target = sectionJump ?: return@LaunchedEffect
        val index = unchecked.indexOfFirst { it.id == target }
        if (index >= 0) {
            focusItem = null; focus.clearFocus(); keyboard?.hide()
            list.scrollToItem(index + 1)
        } else if (checked.any { it.id == target }) {
            list.scrollToItem(unchecked.size + 3 + checked.indexOfFirst { it.id == target })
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
            match.field.startsWith("item:") -> {
                val id = match.field.removePrefix("item:")
                if (!showSections) id else boxes?.boxes?.get(id)?.parts?.find { match.start in it.start..it.end }?.row?.id ?: id
            }
            match.field.startsWith("photo:") -> "images"
            match.field == "body" -> if (bookNotes) "book-body" else "body"
            else -> "header"
        }
        keys.indexOf(key).takeIf { it >= 0 }?.let { list.scrollToItem(it) }
    }
    val pendingIndex = focusItem?.let { id ->
        if (floating) {
            val index = unchecked.indexOfFirst { it.id == id }
            if (index >= 0) return@let index
            return@let checked.indexOfFirst { it.id == id }.takeIf { it >= 0 }?.let { unchecked.size.coerceAtLeast(1) + 1 + it }
        }
        val open = (if (bookNotes) bookComments else unchecked).indexOfFirst { it.id == id }
        if (open >= 0) open + 1 + (if (bookNotes && bookBody) 1 else 0) else checked.indexOfFirst { it.id == id }
            .takeIf { it >= 0 }?.let { unchecked.size + 3 + (if (state.failed[note.id] != null) 1 else 0) + it }
    }
    LaunchedEffect(focusItem, pendingIndex) {
        if (pendingIndex != null && list.layoutInfo.visibleItemsInfo.none { it.key == (slots[focusItem] ?: focusItem) }) {
            list.scrollToItem(pendingIndex)
        }
    }
    fun addItem(after: String? = null, section: Boolean = false) {
        val added = controller.addItem(note.id, after, section) ?: return
        if (!section) note.items.sectionAt(after)?.let { setCollapsed(it, false) }
        focusCursor = null
        focusItem = added
    }
    fun addInSection(heading: CheckItem) {
        setCollapsed(heading.id, false)
        val last = note.items.dropWhile { it.id != heading.id }.drop(1)
            .takeWhile { !it.section }.lastOrNull { !it.checked }
        if (last != null && last.text.isBlank() && last.recipe.isEmpty() && last.meta.isEmpty()) focusItem = last.id
        else addItem(last?.id ?: heading.id)
    }
    fun addFoodSection() {
        val last = note.items.lastOrNull()
        if (last != null && last.section && last.text.isBlank() && last.pantryRole.isEmpty()) focusItem = last.id
        else addItem(section = true)
    }
    fun focusPart(id: String, cursor: Int = 0) {
        focusCursor = cursor
        focusItem = id
    }
    fun changeBox(boxId: String, key: String? = null, change: (List<CheckItem>) -> List<CheckItem>) {
        controller.edit(note.id, key) { it.editBox(boxId, change) }
    }
    fun addToBox(boxId: String) {
        setCollapsed(boxId, false)
        val last = boxes?.boxes?.get(boxId)?.items?.lastOrNull()
        if (last != null && last.text.isEmpty()) focusPart(last.id)
        else {
            val new = CheckItem()
            changeBox(boxId) { it + new }
            focusPart(new.id)
        }
    }
    fun moveRow(id: String, target: String, after: Boolean) {
        val parent = boxes?.parents?.get(id)
        val destination = boxes?.owner(target) ?: target
        if (parent != null) {
            controller.edit(note.id) { it.moveBoxItem(parent, id, destination, target, after) }
        } else controller.move(note.id, id, destination, after)
    }
    val inset = if (storage && !showSections) CARD_INSET.dp else RowStart
    Box(Modifier.fillMaxSize().notesPullSync(keepLinked && resync != null && !keepBusy && !sorting,
        refresh = { resync?.invoke() }, hint = { pullHint = it })) {
        val reorder = if (!floating && note.checklist && !isSourceNoteKind(kind)) Modifier.checklistDrag(note, visibleItems, list, drag, inset + Grip + 6.dp) { id, slot ->
            moveRow(id, slot.id, slot.after)
        } else Modifier
        val tapToType = if (note.checklist) Modifier else Modifier.pointerInput(note.id) {
            detectTapGestures(onTap = { bodyFocus.requestFocus(); keyboard?.show() })
        }
        // A trailing spacer alone still lets rows and Add scroll beneath the
        // buttons. Keep their hit targets outside the actual list viewport.
        val historySpace = if (!floating && !historyInHeader && !freeText) HistorySpace else 0.dp
        val bottomSpace = when {
            floating -> 0.dp
            compactHeight -> 8.dp
            else -> 92.dp - historySpace
        }
        val readingPosition = notePageScroll(note, state, controller, list)
        LazyColumn(Modifier.fillMaxSize().padding(bottom = historySpace).then(reorder).then(tapToType).then(readingPosition), state = list,
            contentPadding = PaddingValues(bottom = bottomSpace)) {
            if (!floating) item(key = "header") {
                // The note opens on the same spine its overview cell wears. A text note keeps it down the whole page;
                // in a list the edge below belongs to the sections.
                Column(Modifier.fillMaxWidth().bound(note.color?.let { Color(it) }).padding(start = NotesMargin, end = NotesEdge, top = 2.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        CompositionLocalProvider(LocalCaretClearance provides if (foodSections) 24.dp else 0.dp) {
                            NoteField(note.title, "Title".ui(), { title -> controller.edit(note.id, "title:${note.id}") { it.copy(title = title) } },
                                Type.display.copy(color = Ink), Modifier.weight(1f), highlight = highlight("title"),
                                liveText = if (foodSections) ({ controller.ui.value.openNote?.takeIf { it.id == note.id }?.title }) else null, next = {
                                    if (!note.checklist || bookNotes && bookBody) bodyFocus.requestFocus()
                                    else if (bookNotes) bookComments.firstOrNull()?.let { focusItem = it.id }
                                    else (unchecked.firstOrNull() ?: checked.firstOrNull())?.let { focusItem = it.id } ?: addItem()
                                })
                        }
                        EditMetadataTool(note) { focus.clearFocus(); tags = true }
                    }
                    Box(Modifier.padding(end = 8.dp)) {
                        MetaLine(note, state.catalog, keepLinked, keepEntry, openKeep, state.creating, spined = true) { focus.clearFocus(); tags = true }
                    }
                    if (storage) {
                        val cards = boxes!!.boxes.values
                        PlainField(itemQuery, { itemQuery = it }, "Search boxes".ui(), Modifier.fillMaxWidth().padding(top = 10.dp, end = NotesMargin - NotesEdge)) {
                            if (itemQuery.isEmpty()) Text(ui("@1 boxes  ·  @2 with room", cards.size, cards.count { it.box.contents.contains("MER PLATS", true) }).uppercase(),
                                style = Type.meta, color = Faint, maxLines = 1)
                        }
                    }
                }
                if (storage) {
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp),
                        horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                        TagTab("All".ui(), null, themeFilter == null) { themeFilter = null }
                        boxes!!.themes.values.distinct().forEach { label ->
                            TagTab(storageThemeLabel(label), note.storageThemeColor(label)?.let { Color(it) }, themeFilter == label) { themeFilter = if (themeFilter == label) null else label }
                        }
                    }
                    if (filtering && matchingItems.none { !it.section }) {
                        Text("No matching boxes".ui(), Modifier.padding(horizontal = 20.dp, vertical = 8.dp), style = Type.small, color = Muted)
                    }
                    Hairline()
                    Spacer(Modifier.height(9.dp))
                } else Spacer(Modifier.fillMaxWidth().height(if (note.checklist) 8.dp else 4.dp)
                    .bound(note.color?.takeIf { !note.checklist }?.let { Color(it) }))
            }
            fun LazyListScope.section(rows: List<CheckItem>) {
                itemsIndexed(rows, key = { _, it -> slots[it.id] ?: it.id }) { index, item ->
                    val slot = slots[item.id] ?: item.id
                    val parent = boxes?.parents?.get(item.id)
                    val boxHeader = showSections && boxes?.headings?.containsKey(item.id) == true
                    val part = boxes?.part(item.id)
                    val field = "item:${parent ?: item.id}"
                    val append = if (floating || item.section || kind != "plain" ||
                        note.files.any { it.field == "item:${item.id}" }) null else RowAppend(item.id) append@{ text ->
                        val id = editors.row(slot)
                        val live = controller.ui.value.openNote?.takeIf { it.id == note.id } ?: return@append false
                        if (live.items.firstOrNull { it.id == id }?.text != text) return@append false
                        val added = controller.splitItem(note.id, id, text.length, text.length) ?: return@append false
                        editors.advance(slot, added.target)
                        editingRow = added.target
                        true
                    }
                    val marker = drag.slot?.takeIf { it.id == item.id && drag.item?.id != item.id }
                    val above = if (item.section) rows.subList(0, index).lastOrNull { it.section } else rows.getOrNull(index - 1)
                    val below = if (item.section) rows.subList(index + 1, rows.size).firstOrNull { it.section } else rows.getOrNull(index + 1)
                    // Reveal the full row when editing near the viewport edge.
                    // The last pending row also needs the Add controls below it.
                    val clearance = when {
                        foodSections -> 24.dp
                        historySpace == 0.dp -> 0.dp
                        !item.checked && index == rows.lastIndex -> 16.dp + 48.dp
                        else -> 16.dp
                    }
                    CompositionLocalProvider(LocalCaretClearance provides clearance, LocalRowAppend provides append) { Box {
                        ChecklistRow(item, item.id == focusItem, { focusItem = null; focusCursor = null; controller.focused(note.id) }, drag.item?.id == item.id,
                            duplicate = duplicateLabels[item.id],
                            onEditing = { active -> if (active) editingRow = item.id else if (editingRow == item.id) editingRow = null },
                            edit = { text ->
                                if (parent != null) changeBox(parent, "item:${note.id}:${item.id}") { items ->
                                    items.map { if (it.id == item.id) it.copy(text = text) else it }
                                } else controller.item(note.id, editors.row(slot)) { row ->
                                    when {
                                        boxHeader -> row.copy(text = "$text - ${storageBox(row.text)?.contents.orEmpty()}")
                                        storage -> row.withCardText(text)
                                        else -> row.copy(text = text)
                                    }
                                }
                            },
                            liveText = {
                                val live = controller.ui.value.openNote?.takeIf { it.id == note.id }
                                    ?.items?.firstOrNull { it.id == (parent ?: editors.row(slot)) }
                                when {
                                    parent != null -> live?.boxContents()?.items?.find { it.id == item.id }?.text
                                    boxHeader -> live?.let { storageBox(it.text)?.label }
                                    else -> live?.text
                                }
                            },
                            toggle = {
                                focus.clearFocus()
                                if (item.checked) note.items.sectionAt(item.id)?.let { setCollapsed(it, false) }
                                // Keep the viewport at this position instead of following the moved row's key.
                                if (list.layoutInfo.visibleItemsInfo.firstOrNull()?.key == slot) {
                                    list.requestScrollToItem(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset)
                                }
                                if (parent != null) changeBox(parent) { items ->
                                    items.map { if (it.id == item.id) it.copy(checked = !it.checked) else it }
                                } else controller.item(note.id, item.id) { it.setListCheck(!it.checked, kind) }
                            },
                            remove = {
                                focusItem = (rows.drop(index + 1).firstOrNull { boxes?.parents?.get(it.id) != item.id }
                                    ?: rows.getOrNull(index - 1))?.id
                                editingRow = null
                                controller.undoable(note.id, if (item.section && !boxHeader) "Section deleted" else "Item deleted") {
                                    if (parent != null) it.editBox(parent) { items -> items.filterNot { old -> old.id == item.id } }
                                    else it.copy(items = it.items.filterNot { old -> old.id == item.id })
                                }
                            },
                            add = { when {
                                boxHeader -> addToBox(item.id)
                                foodSections && item.section -> addInSection(item)
                                else -> addItem(item.id)
                            } }, kind = kind, notes = state.notes, complete = complete,
                            boxTheme = if (boxHeader) boxes.themes[item.id] else null,
                            tintContents = boxes?.headings?.get(item.id)?.colorBelow != false,
                            contentField = field, contentBase = part?.start ?: 0,
                            editTimestamp = { value -> controller.item(note.id, item.id) { TimestampedList.edit(it, value) } },
                            split = { range ->
                                if (parent != null) {
                                    val added = newId()
                                    controller.edit(note.id) { it.splitBoxItem(parent, item.id, added, range.min, range.max) }
                                    focusPart(added)
                                } else controller.splitItem(note.id, editors.row(slot), range.start, range.end)?.let {
                                    focusCursor = it.cursor; focusItem = it.target
                                }
                            },
                            mergeUp = {
                                if (parent != null) {
                                    val previous = rows.getOrNull(index - 1)?.takeIf {
                                        boxes.parents[it.id] == parent && it.checked == item.checked
                                    }
                                    if (previous != null) {
                                        controller.edit(note.id) { it.mergeBoxItem(parent, item.id) }
                                        focusPart(previous.id, previous.text.length)
                                    }
                                    previous != null
                                } else {
                                    val merged = controller.mergeItemUp(note.id, editors.row(slot))
                                    if (merged != null) focusPart(merged.target, merged.cursor)
                                    merged != null
                                }
                            }, focusCursor = focusCursor.takeIf { item.id == focusItem },
                            rowColor = rowColors[item.id]?.let { Color(it) },
                            configure = { focus.clearFocus(); keyboard?.hide(); sectionSettings = item.id },
                            hiddenCount = hiddenCounts[item.id],
                            toggleSection = {
                                val hide = item.id !in collapsed
                                if (hide && editingRow?.let { id -> id != item.id && rows.any { it.id == id } &&
                                        (boxes?.parents?.get(id) == item.id || note.items.sectionAt(id) == item.id) } == true) {
                                    focus.clearFocus()
                                    keyboard?.hide()
                                }
                                setCollapsed(item.id, hide)
                            },
                            moveUp = above?.let { { moveRow(item.id, it.id, false) } },
                            moveDown = below?.let { { moveRow(item.id, it.id, true) } },
                            highlight = highlight(field)?.let { match ->
                                val base = part?.start ?: 0
                                if (match.start >= base && match.end <= base + item.text.length)
                                    TextRange(match.start - base, match.end - base) else null
                            })
                        if (marker != null) HorizontalDivider(Modifier.align(if (marker.after) Alignment.BottomCenter else Alignment.TopCenter)
                            .padding(horizontal = inset), thickness = 2.dp, color = Mint)
                    } }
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
                if (floating && unchecked.isEmpty()) item(key = "first") {
                    Text("Item".ui(), Modifier.fillMaxWidth().clickable { addItem() }
                        .padding(start = 42.dp, top = 5.dp, bottom = 5.dp), style = Type.item, color = Faint)
                }
                if (!floating) item(key = "add") {
                    // The next box waits in the column of boxes it will join, and a new section starts from the trailing line.
                    Row(Modifier.fillMaxWidth().padding(start = inset + Grip, end = NotesEdge), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) {
                            if (!foodSections || unchecked.none { it.section })
                                ListCreationTool(R.drawable.ic_notes_add_item, if (storage) "Add box".ui() else "Add checklist item".ui(), fill = true) { addItem() }
                        }
                        if (foodSections) {
                            val label = if (kind == "meals") "Person" else "Section"
                            Row(Modifier.clickable(role = Role.Button, onClickLabel = "Add ${label.lowercase()}", onClick = ::addFoodSection)
                                .heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                Glyph(R.drawable.ic_plus, color = Mint)
                                Text(label, color = Mint, style = Type.small)
                            }
                        } else if (kind != BooksWire.KIND) {
                            ListCreationTool(R.drawable.ic_notes_section, "Add section".ui()) { addItem(section = true) }
                        }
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
                    // A fixed-height body scrolls inside the list and can lose its own offset on resume.
                    // Keep the blank page tappable, but let the list scroll the full text and its caret.
                    val pageHeight = if (floating || note.files.any { it.field == "body" }) null
                        else (editorHeight - HeaderHeight - bottomSpace).coerceAtLeast(0.dp)
                    val body = if (floating) Modifier.fillParentMaxHeight() else Modifier.bound(note.color?.let { Color(it) })
                    CompositionLocalProvider(LocalPageHeight provides pageHeight,
                        LocalCaretClearance provides if (historyInHeader || floating) 0.dp else HistorySpace) {
                        NoteField(note.body, "Write…".ui(), { text -> controller.edit(note.id, "body:${note.id}") { it.copy(body = text) } },
                            Type.body.copy(color = Ink), body.focusRequester(bodyFocus).padding(
                                start = if (floating) 10.dp else 20.dp, end = if (floating) 26.dp else 20.dp),
                            notes = state.notes, complete = complete, ruled = true, highlight = highlight("body"), fileField = "body")
                    }
                }
            }
            if (freeText && note.photos.isNotEmpty()) item(key = "images") {
                    FlowRow(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        note.photos.forEach { photo ->
                            val open = if (floating) Modifier else Modifier.clickable(onClickLabel = ui("View @1", photo.name)) { previewId = photo.id }
                            PhotoImage(controller.image(photo), photo.name, Modifier.size(88.dp).clip(RoundedCornerShape(2.dp)).then(open), 240)
                        }
                    }
                }
            if (!floating) state.failed[note.id]?.let { cause -> item(key = "tag-error") {
                Row(Modifier.fillMaxWidth().padding(start = NotesMargin, end = NotesEdge, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(cause.messageText(), Modifier.weight(1f), color = Faint, style = Type.tiny)
                    Tool(R.drawable.ic_retry, "Retry tagging on leaving note".ui(), tint = Faint) { controller.retry(note.id) }
                }
            } }
            if (!isSourceNoteKind(kind) && note.checklist && checked.isNotEmpty()) {
                item(key = "checked-heading") {
                    Caps(note.checkedHeading(checked), Modifier.padding(start = 20.dp,
                        top = if (floating) 6.dp else 22.dp, bottom = if (floating) 4.dp else 8.dp), maxLines = Int.MAX_VALUE)
                }
                section(checked)
            }
        }
        if (!floating && !isSourceNoteKind(kind) && !note.hasContent && note.id !in state.importing) {
            // Anchor in the available editor viewport, including when the IME is visible. It clears a new list's Add row
            // where there is height for that, and rises in a short window to stay above the keyboard.
            val swapTop = (editorHeight - HeaderHeight - 56.dp).coerceIn(160.dp, 200.dp)
            Box(Modifier.fillMaxWidth().align(Alignment.TopCenter).padding(top = swapTop), contentAlignment = Alignment.Center) {
                Tool(if (note.checklist) R.drawable.ic_notes_note else R.drawable.ic_notes_list,
                    if (note.checklist) "Switch to note".ui() else "Switch to list".ui(), tint = Muted, iconSize = 24.dp) {
                    focus.clearFocus(); controller.swapBlank(note.id)
                }
            }
        }
        drag.item?.let { moving ->
            Row(Modifier.offset { IntOffset(0, (drag.fingerY.roundToInt() - 25.dp.roundToPx()).coerceAtLeast(0)) }
                .fillMaxWidth().padding(horizontal = 10.dp).height(50.dp).background(Panel, Corner).border(.6.dp, Mint.copy(alpha = .6f), Corner)
                .padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Glyph(R.drawable.ic_notes_grip, Modifier.size(16.dp), Mint)
                Text(moving.text.ifBlank { if (moving.section) "Section".ui() else "Item".ui() }, color = rowColors[moving.id]?.let { Color(it) } ?: Ink,
                    style = if (moving.section) Type.small else Type.item, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        // A list reserves this space, so its history needs no frame and keeps to the trailing line. Text runs
        // underneath: there it sits on the margin over a patch of page, framed once there is something to undo.
        val plate = when {
            !freeText -> Modifier
            state.undo != null || state.redo != null -> Modifier.background(Panel, Corner).border(.6.dp, Line, Corner)
            else -> Modifier.background(Night, Corner)
        }
        if (!floating && !historyInHeader) Row(Modifier.align(Alignment.BottomEnd)
            .padding(end = if (freeText) NotesMargin else NotesEdge, bottom = UndoBottom).then(plate)) {
            HistoryTools()
        }
    }

    (boxes?.headings?.get(sectionSettings) ?: note.items.find { it.id == sectionSettings && it.section })?.let { section ->
        ModalBottomSheet(onDismissRequest = { sectionSettings = null }, containerColor = Panel, contentColor = Ink,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            dragHandle = { BottomSheetDefaults.DragHandle(color = Line) }) {
            SectionSettings(section, kind in foodListLabels) { transform ->
                controller.item(note.id, section.id) { row ->
                    if (row.section) transform(row) else row.withBoxStyle(transform(section))
                }
            }
        }
    }
    if (tags) ModalBottomSheet(onDismissRequest = { tags = false }, containerColor = Panel, contentColor = Ink,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        dragHandle = { BottomSheetDefaults.DragHandle(color = Line) }) {
        EditTags(note, state, controller, openRoute = { id -> tags = false; focus.clearFocus(); controller.openRoute(id) }) { value ->
            itemQuery = ""; themeFilter = null
            if (value in foodListLabels) {
                controller.edit(note.id) { it.chooseListKind(value) }
                tags = false
            } else controller.metadata(note.id) { it.withListKind(value) }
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
        // System prompts share this control but belong to Chat, and keep its icon.
        if (note.noteType == NoteType.SYSTEM_PROMPT) Tool(R.drawable.ic_edit, label, action = action)
        else Tool(R.drawable.ic_notes_edit, label, iconSize = NotesIcon, action = action)
    }
}

// Tags matter in the overview; inside a note they shrink to one quiet line. The whole line opens the tag sheet.
// Beside a spine the colour is already shown, and the tag glyph is only an invitation until there are tags.
@Composable
internal fun MetaLine(note: Note, catalog: List<NoteTag>, keepLinked: Boolean = false,
                      keepEntry: KeepEntryActivity? = null, openKeep: (() -> Unit)? = null, creating: Boolean = false,
                      spined: Boolean = false, editTags: () -> Unit) {
    val tags = note.displayTags(catalog)
    FlowRow(Modifier.padding(top = if (spined) 0.dp else 6.dp).clip(RoundedCornerShape(3.dp))
        .clickable(onClickLabel = if (note.checklist && note.effectiveKind() !in setOf(BooksWire.KIND, BookNotesWire.KIND, PodcastNotesWire.KIND)) "Edit tags and list type".ui() else "Edit tags".ui(), onClick = editTags)
        .padding(end = 8.dp, top = 6.dp, bottom = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (!spined) Glyph(R.drawable.ic_tag, Modifier.padding(top = 1.dp).size(13.dp), Faint)
        else if (tags.isEmpty()) Glyph(R.drawable.ic_notes_tag, Modifier.size(16.dp), Muted)
        if (note.checklist && note.effectiveKind() == "plain" && (creating || !note.hasContent)) {
            Text("List type".ui(), style = Type.tiny, color = Muted)
        }
        if (!spined) note.color?.let { Box(Modifier.padding(top = 2.dp).size(10.dp).background(Color(it), Corner)) }
        tags.forEach { TagInline(it.label, Color(it.color), Type.tiny.copy(fontSize = 11.5.sp)) }
        if (note.pinned) Glyph(if (spined) R.drawable.ic_notes_pin else R.drawable.ic_pin, Modifier.padding(top = 1.dp).size(if (spined) 14.dp else 12.dp), Mint)
        if (note.alwaysContext) Glyph(if (spined) R.drawable.ic_notes_context else R.drawable.ic_context,
            Modifier.padding(top = 1.dp).size(if (spined) 14.dp else 12.dp), Mint)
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
        (listOf("plain" to "General".ui(), "shopping" to "Shopping".ui(), "store_order" to "Store order".ui(), "storage" to "Storage".ui(),
            TimestampedList.KIND to "Time stamped".ui()) + foodListLabels.toList()).forEach { (value, label) ->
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
                      fillHeight: Boolean = true, liveText: (() -> String?)? = null,
                      keyboardType: KeyboardType = KeyboardType.Text, placeholder: String = hint) {
    val floatingInput = LocalFloatingInput.current
    var field by remember { mutableStateOf(TextFieldValue(value)) }
    // Lazy rows can recompose during a scroll before the collected note catches up.
    // Check the synchronously edited row before replacing the IME's composition or
    // selection. Undo and external edits still replace genuinely stale local text.
    if (field.text != value) {
        val latest = liveText?.invoke() ?: value
        if (field.text != latest) field = TextFieldValue(latest, TextRange(latest.length))
    }
    var appliedFocusCursor by remember { mutableStateOf<Int?>(null) }
    if (focusCursor != appliedFocusCursor) {
        appliedFocusCursor = focusCursor
        if (focusCursor != null) field = field.copy(selection = TextRange(focusCursor.coerceIn(0, field.text.length)), composition = null)
    }
    var focused by remember { mutableStateOf(false) }
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val bring = remember { BringIntoViewRequester() }
    val density = LocalDensity.current
    val imeHeight = WindowInsets.ime.getBottom(density)
    val pageHeight = LocalPageHeight.current
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val page = if (pageHeight != null) LocalPageFocus.current else null
    if (page != null) {
        if (windowFocused) SideEffect { page.active = field.selection.takeIf { focused && imeHeight > 0 } }
        if (page.restored != null) LaunchedEffect(page) {
            field = field.copy(selection = page.restored)
            page.requester.requestFocus()
        }
    }
    var matchShown by remember(highlight) { mutableStateOf(page?.restored != null) }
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
    val revealSpace = with(density) {
        val suggestions = if (ModelFeatures.AUTOCOMPLETE && complete != null && value.substringAfterLast('\n').length >= 2) 60.dp else 0.dp
        maxOf(suggestions, LocalCaretClearance.current).toPx()
    }
    val row = LocalRowAppend.current
    val caret = if (focused) layout?.let { it.getCursorRect(field.selection.end.coerceIn(0, it.layoutInput.text.length)) } else null
    LaunchedEffect(field.selection, field.text, windowFocused, imeHeight, caret, revealSpace, row?.id) {
        if (caret == null || !windowFocused) return@LaunchedEffect
        // On task resume the selection may be unchanged while the IME has resized the list.
        delay(50)
        withFrameNanos { }
        bring.bringIntoView(Rect(caret.left, caret.top - 12f, caret.right + 12f, caret.bottom + 12f + revealSpace))
    }
    LaunchedEffect(field.selection, focused, row?.id) { if (focused) cursor?.invoke(field.selection) }
    // Notebook rules under each line of a text note, continuing down the empty page.
    // System prompts are ruled only from their last line down.
    val notebook = LocalNoteFileEditor.current != null
    val rules = if (!ruled) Modifier else Modifier.drawBehind {
        val stroke = .6.dp.toPx()
        val step = style.lineHeight.toPx()
        val result = layout
        // The font can make a laid-out line taller than the requested lineHeight.
        // Only the empty part of the page has a uniform, synthetic line spacing.
        if (notebook && result != null) {
            for (line in 0 until result.lineCount - 1) {
                val bottom = result.getLineBottom(line) - stroke
                drawLine(Rule, Offset(0f, bottom), Offset(size.width, bottom), stroke)
            }
        }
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
    val input = remember { ListItemInput() }
    val advance: (() -> Unit)? = if (next == null && split == null) null else {
        {
            val current = field
            if (focused && current.selection == TextRange(current.text.length) && row?.append(current.text) == true) {
                input.startEmptyRow(current.text.length)
                // A hardware keyboard can advance without an active IME.
                field = TextFieldValue()
            } else if (split != null) split(current.selection) else next?.invoke()
        }
    }
    // A hardware row merge can leave the overlay focused after Back, so
    // onFocusChanged alone is insufficient. Observe taps without consuming
    // selection, cursor placement, scrolling or the checkbox gesture.
    val floatingTap = if (floatingInput == null) Modifier else {
        val inputFocus = remember { FocusRequester() }
        val keyboard = LocalSoftwareKeyboardController.current
        Modifier.focusRequester(inputFocus).pointerInput(floatingInput, keyboard) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val up = waitForUpOrCancellation(PointerEventPass.Initial)
                if (up != null && (up.position - down.position).getDistance() <= viewConfiguration.touchSlop &&
                    up.uptimeMillis - down.uptimeMillis < viewConfiguration.longPressTimeoutMillis) {
                    floatingInput()
                    inputFocus.requestFocus()
                    keyboard?.show()
                }
            }
        }
    }
    Column(modifier.then(rules)) {
      input.Intercept(backspace) {
        BasicTextField(field, { field = it; change(it.text) }, Modifier.fillMaxWidth()
            .then(if (fillHeight) Modifier.fillMaxHeight() else Modifier)
            .then(if (pageHeight != null) Modifier.heightIn(min = pageHeight) else Modifier)
            .bringIntoViewRequester(bring).then(floatingTap)
            .onPreviewKeyEvent { event ->
                if (event.key == Key.Backspace && event.type == KeyEventType.KeyDown &&
                    !event.isCtrlPressed && !event.isAltPressed && !event.isShiftPressed && !event.isMetaPressed && backspace()) true
                else if (advance == null || event.key != Key.Enter && event.key != Key.NumPadEnter || event.isShiftPressed) false
                else {
                    if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) advance()
                    true
                }
            }.onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) floatingInput?.invoke()
            }.semantics { contentDescription = hint }, singleLine = singleLine,
            textStyle = style, cursorBrush = SolidColor(Mint),
            visualTransformation = VisualTransformation { text ->
                val range = highlight?.takeIf { it.start >= 0 && it.end <= text.length && !it.collapsed }
                TransformedText(if (range == null) text else AnnotatedString.Builder(text).apply {
                    val matchStyle = if (style.textDecoration == TextDecoration.LineThrough)
                        SpanStyle(color = Night, background = Mint, textDecoration = TextDecoration.LineThrough)
                    else SpanStyle(background = Mint.copy(alpha = .24f))
                    addStyle(matchStyle, range.start, range.end)
                }.toAnnotatedString(), OffsetMapping.Identity)
            },
            onTextLayout = {
                layout = it
                // Exclude the empty ruled area that keeps the page tappable.
                page?.textHeight = kotlin.math.ceil(it.getLineBottom(it.lineCount - 1)).toInt()
            },
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, keyboardType = keyboardType,
                imeAction = if (advance != null) ImeAction.Next else ImeAction.Default),
            keyboardActions = KeyboardActions(onNext = { advance?.invoke() }),
            decorationBox = { inner -> Box {
                if (showHint && value.isEmpty()) Text(placeholder, style = style.copy(color = Faint), maxLines = 1)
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
private fun BoxNumberField(label: String, edit: (String) -> Unit, style: TextStyle, modifier: Modifier,
                           next: () -> Unit, highlight: TextRange?, liveText: () -> String?, mergeUp: (() -> Boolean)? = null) {
    NoteTextField(label, "Box number".ui(), edit, style, modifier, next = next, highlight = highlight,
        mergeUp = mergeUp.takeIf { label.isNotEmpty() }, liveText = liveText, placeholder = "#",
        keyboardType = if (label.all(Char::isDigit)) KeyboardType.Number else KeyboardType.Text)
}

@Composable
private fun ChecklistRow(item: CheckItem, takeFocus: Boolean, focused: () -> Unit, dragging: Boolean,
                         duplicate: DuplicateItemLabel?,
                         onEditing: (Boolean) -> Unit, edit: (String) -> Unit, toggle: () -> Unit, remove: () -> Unit, add: () -> Unit,
                         liveText: () -> String?,
                         kind: String, notes: List<Note>, complete: Complete?,
                         boxTheme: String?, tintContents: Boolean, contentField: String, contentBase: Int,
                         editTimestamp: (String) -> Unit,
                         split: (TextRange) -> Unit,
                         mergeUp: () -> Boolean, focusCursor: Int?,
                         rowColor: Color?, configure: () -> Unit, hiddenCount: Int?, toggleSection: () -> Unit,
                          moveUp: (() -> Unit)?, moveDown: (() -> Unit)?, highlight: TextRange? = null) {
    val requester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    var active by remember { mutableStateOf(false) }
    LaunchedEffect(takeFocus) { if (takeFocus) { requester.requestFocus(); keyboard?.show(); withFrameNanos { }; focused() } }
    val floating = LocalFloatingInput.current != null
    // The notebook line being written on is inked; every other row keeps its faint rule.
    val writing = active && !floating
    val rule = if (writing) Mint.copy(alpha = .75f) else Rule
    val ruleWidth = if (writing) 1.dp else .6.dp
    val lead = if (floating) 6.dp else RowStart
    val trail = if (floating) 0.dp else NotesEdge
    // On the full page the rule runs from the boxes to the margin and leaves the grips and the spine clear.
    val underline = Modifier.drawBehind {
        val from = if (floating) 0f else (RowStart + Grip + BoxInset).toPx()
        val to = if (floating) size.width else size.width - NotesMargin.toPx()
        drawLine(rule, Offset(from, size.height), Offset(to, size.height), ruleWidth.toPx())
    }
    val handle = @Composable {
        if (!floating) Box(Modifier.width(Grip).height(if (item.section && !active) SectionHeight else 48.dp).semantics {
            contentDescription = ui("Reorder @1", item.text.ifBlank { if (item.section) "section" else "item" })
            customActions = buildList {
                if (moveUp != null) add(CustomAccessibilityAction("Move up".ui()) { moveUp(); true })
                if (moveDown != null) add(CustomAccessibilityAction("Move down".ui()) { moveDown(); true })
            }
        }, contentAlignment = Alignment.Center) {
            Glyph(R.drawable.ic_notes_grip, Modifier.size(16.dp), if (active || item.section) Faint else Faint.copy(alpha = .65f))
        }
    }
    val tick = @Composable {
        val name = item.text.trim().ifBlank {
            LocalNoteFileEditor.current?.note?.fieldFiles("item:${item.id}")?.firstOrNull()?.name ?: "Item".ui()
        }
        val label = if (duplicate == null) name else "$name · ${duplicate.context}"
        Tick(item.checked, ui(if (item.checked) "Uncheck @1" else "Check @1", label), toggle,
            if (floating) Modifier.size(36.dp, 34.dp) else Modifier, settled = !floating && item.checked)
    }
    val sectionCue = @Composable {
        duplicate?.checkedSection?.let {
            Text(it, style = Type.tiny, color = Muted, modifier = Modifier.padding(bottom = 4.dp))
        }
    }
    val box = if (!item.section && kind == "storage" && contentBase == 0) storageBox(item.text) else null
    if (item.section) {
        // A section binds its rows along one spine: the heading inks it, and the rows it colours carry it on.
        val accent = rowColor ?: Faint
        val minHeight = if (floating) 32.dp else SectionHeight
        Row(Modifier.fillMaxWidth().heightIn(min = minHeight).alpha(if (dragging) .35f else 1f)
            .background(Brush.horizontalGradient(listOf(accent.copy(alpha = .20f), accent.copy(alpha = .06f))))
            .bound(rowColor)
            .onFocusChanged { active = it.hasFocus; onEditing(it.hasFocus) }
            .clickable(onClickLabel = "Edit section".ui()) { requester.requestFocus(); keyboard?.show() }
            .drawBehind { drawLine(accent.copy(alpha = .5f), Offset(0f, size.height), Offset(size.width, size.height), .8.dp.toPx()) }
            .padding(start = lead, end = trail), verticalAlignment = Alignment.CenterVertically) {
            handle()
            val name = Modifier.weight(1f).padding(start = if (floating) 8.dp else BoxInset, top = 4.dp, bottom = 4.dp)
            if (boxTheme == null) {
                NoteField(item.text, "Section name".ui(), edit, Type.small.copy(color = rowColor ?: Muted,
                    fontWeight = if (floating) FontWeight.Normal else FontWeight.SemiBold),
                    name.focusRequester(requester), next = add,
                    highlight = highlight, fileField = contentField, liveText = liveText)
            } else {
                Column(name) {
                    BoxNumberField(item.text, edit, Type.number.copy(color = rowColor ?: Ink),
                        Modifier.fillMaxWidth().focusRequester(requester), next = add,
                        highlight = highlight, liveText = liveText)
                    Caps(storageThemeLabel(boxTheme), color = rowColor ?: Muted)
                }
            }
            val foodSection = kind in foodListLabels
            if (active && !floating) {
                if (foodSection) Tool(R.drawable.ic_close, "Delete section".ui(), tint = Faint, action = remove)
                Tool(R.drawable.ic_notes_settings, "Section settings".ui(), tint = accent, iconSize = NotesIcon, action = configure)
                if (!foodSection) Tool(R.drawable.ic_close, if (boxTheme != null) "Delete box".ui() else "Delete section".ui(), tint = Faint, action = remove)
            }
            if (boxTheme != null && !floating) {
                Tool(R.drawable.ic_plus, ui("Add item to box @1", item.text), tint = rowColor ?: Mint, action = add)
            } else if (foodSection && !floating) {
                val entry = if (kind == "meals") "meal" else "ingredient"
                Tool(R.drawable.ic_plus, "Add $entry to ${item.text.ifBlank { "section" }}", tint = Mint, action = add)
            }
            val collapsed = hiddenCount != null
            val label = ui(if (collapsed) "Expand section @1" else "Collapse section @1",
                item.text.ifBlank { "Untitled section".ui() })
            val turn by animateFloatAsState(if (collapsed) 180f else 0f, label = "Section chevron")
            Row(Modifier.heightIn(min = if (!floating && (foodSection || active)) 48.dp else minHeight)
                .clip(Corner).clickable(role = Role.Button, onClick = toggleSection)
                .semantics {
                    contentDescription = label
                    stateDescription = when (hiddenCount) {
                        null -> "Expanded".ui()
                        1 -> "Collapsed, 1 item".ui()
                        else -> ui("Collapsed, @1 items", hiddenCount)
                    }
                },
                verticalAlignment = Alignment.CenterVertically) {
                if (hiddenCount != null) {
                    Text(hiddenCount.toString(), Modifier.padding(start = 8.dp).clearAndSetSemantics { }, style = Type.small, color = Muted)
                }
                Box(Modifier.width(48.dp), contentAlignment = Alignment.Center) {
                    Glyph(R.drawable.ic_notes_chevron, Modifier.size(NotesIcon).rotate(turn), rowColor ?: Muted)
                }
            }
        }
    } else if (box != null) {
        // Storage boxes keep their card: the box number is a ledger index, the theme a quiet caption.
        Row(Modifier.fillMaxWidth().padding(horizontal = if (floating) 4.dp else CARD_INSET.dp, vertical = if (floating) 1.dp else 3.dp).alpha(if (dragging) .35f else 1f)
            .clip(Corner).background(Panel).bound(rowColor, wash = if (tintContents) .08f else 0f)
            .onFocusChanged { active = it.hasFocus; onEditing(it.hasFocus) }.padding(bottom = if (floating) 4.dp else 10.dp),
            verticalAlignment = Alignment.Top) {
            handle()
            tick()
            val accent = if (item.checked) Faint else rowColor ?: Mint
            BoxNumberField(box.label, { edit("$it - ${box.contents}") },
                if (box.label.length <= 3) Type.number.copy(color = accent)
                else Type.number.copy(color = accent, fontSize = 13.sp, lineHeight = 17.sp),
                Modifier.width(52.dp).padding(top = if (floating) 6.dp else 12.dp, end = 6.dp), next = { requester.requestFocus() },
                highlight = highlight?.takeIf { it.end <= box.label.length }, mergeUp = mergeUp,
                liveText = { liveText()?.let { storageBox(it)?.label } })
            Column(Modifier.weight(1f).padding(top = if (floating) 6.dp else 13.dp, end = if (floating) 22.dp else if (active) 0.dp else 14.dp)) {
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
                    liveText = { liveText()?.let { storageBox(it)?.contents } },
                    highlight = highlight?.let { range -> val offset = item.text.length - box.contents.length
                        if (offset >= 0 && range.start >= offset) TextRange(range.start - offset, range.end - offset) else null })
                sectionCue()
                Caps(storageThemeLabel(theme(item.text, kind)), Modifier.padding(top = if (floating) 2.dp else 7.dp), rowColor ?: Faint)
            }
            if (active && !floating) Tool(R.drawable.ic_close, "Delete item".ui(), tint = Faint, action = remove)
        }
    } else if (kind == TimestampedList.KIND) {
        Row(Modifier.fillMaxWidth().alpha(if (dragging) .35f else 1f)
            .bound(rowColor, wash = .05f)
            .onFocusChanged { active = it.hasFocus; onEditing(it.hasFocus) }
            .then(underline)
            .padding(start = lead, end = if (floating) 12.dp else trail), verticalAlignment = Alignment.Top) {
            handle()
            tick()
            BoxWithConstraints(Modifier.weight(1f)) {
                val density = LocalDensity.current
                val scale = density.fontScale
                val dateWidth = with(density) { (92 * scale).dp.roundToPx().toDp() }
                val stacked = maxWidth < dateWidth + (80 * scale).dp
                val readingWidth = if (stacked) maxWidth else maxWidth - dateWidth
                FlowRow(Modifier.fillMaxWidth(), maxItemsInEachRow = if (stacked) 1 else 2) {
                    Box((if (stacked) Modifier.fillMaxWidth() else Modifier.width(dateWidth).padding(end = 10.dp))
                        .padding(top = if (floating) 1.dp else 5.dp)) {
                        TimestampFields(item, editTimestamp, requester, inline = stacked) { requester.requestFocus(); keyboard?.show() }
                    }
                    Column(Modifier.width(readingWidth)) {
                        NoteField(item.text, "Item".ui(), edit, Type.item.copy(color = if (item.checked) Faint else Ink,
                            textDecoration = if (item.checked) TextDecoration.LineThrough else TextDecoration.None),
                            Modifier.fillMaxWidth().focusRequester(requester).padding(top = if (stacked) 0.dp else if (floating) 6.dp else 12.dp,
                                bottom = if (floating) 6.dp else 12.dp), next = add, notes = notes,
                            complete = complete, highlight = highlight, mergeUp = mergeUp, focusCursor = focusCursor, split = split,
                            liveText = liveText, fileField = "item:${item.id}")
                        sectionCue()
                    }
                }
            }
            if (!floating) Box(Modifier.size(48.dp)) { if (active) Tool(R.drawable.ic_close, "Delete item".ui(), tint = Faint, action = remove) }
            else Spacer(Modifier.width(14.dp))
        }
    } else {
        // Every other list is one compact, ruled row. The delete key appears only on the row being edited.
        Row(Modifier.fillMaxWidth().heightIn(min = if (floating) 34.dp else 48.dp).alpha(if (dragging) .35f else 1f)
            .bound(rowColor, wash = .05f).onFocusChanged { active = it.hasFocus; onEditing(it.hasFocus) }
            .then(underline)
            .padding(start = lead, end = trail), verticalAlignment = Alignment.CenterVertically) {
            handle()
            tick()
            val hint = when (kind) { "meals" -> "Meal name"; "pantry" -> "Ingredient"; else -> "Item".ui() }
            Column(Modifier.weight(1f)) {
                NoteField(item.text, hint, edit, Type.item.copy(color = if (item.checked) Faint else Ink,
                    textDecoration = if (item.checked) TextDecoration.LineThrough else TextDecoration.None),
                    Modifier.fillMaxWidth().focusRequester(requester).padding(top = if (floating) 4.dp else 12.dp,
                        bottom = if (duplicate?.checkedSection != null) 0.dp else if (floating) 4.dp else 12.dp),
                    next = add, notes = notes, complete = complete, highlight = highlight,
                    mergeUp = mergeUp, focusCursor = focusCursor, split = split, liveText = liveText, fileField = contentField, fileBase = contentBase)
                sectionCue()
            }
            if (!floating) Box(Modifier.size(48.dp)) { if (active) Tool(R.drawable.ic_close, "Delete item".ui(), tint = Faint, action = remove) }
            else Spacer(Modifier.width(26.dp))
        }
    }
}

@Composable
private fun SectionSettings(section: CheckItem, food: Boolean, change: ((CheckItem) -> CheckItem) -> Unit) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 22.dp, end = 22.dp, bottom = 28.dp)) {
        SheetTitle("Section".ui())
        Spacer(Modifier.height(12.dp))
        ColorChoices(section.sectionColor, "Section".ui(), allowNone = true, food = food) { color ->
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
                val orders = state.storeOrders
                val selected = orders.selected(note)
                if (orders.routes.isEmpty()) {
                    Text("Mark a list as Store order to use it here.".ui(), color = Muted, style = Type.small)
                } else if (selected == null && (note.storeOrderId != null || state.defaultStoreOrderId != null)) {
                    Text("Selected store-order list is unavailable. Choose another.".ui(), color = Danger, style = Type.small)
                }
                if (selected != null && orders.routes.size == 1 && note.storeOrderId == null) {
                    val name = orders.label(selected)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(name, Modifier.weight(1f), color = Ink, style = Type.small)
                        Tool(R.drawable.ic_open_link, ui("Open @1", name)) { openRoute(selected.id) }
                    }
                } else Column(Modifier.selectableGroup()) {
                    orders.default?.let { route ->
                        StoreOrderChoice(ui("Use default · @1", orders.label(route)), note.storeOrderId == null) {
                            controller.metadata(note.id) { it.copy(storeOrderId = null) }
                        }
                    }
                    orders.routes.forEach { route ->
                        StoreOrderChoice(orders.label(route), note.storeOrderId == route.id, open = { openRoute(route.id) }) {
                            controller.metadata(note.id) { it.copy(storeOrderId = route.id) }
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
