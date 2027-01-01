package dev.kalle.aichat

import android.graphics.ImageDecoder
import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.semantics.role
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.window.PopupProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import kotlin.math.roundToInt

@Composable
internal fun NotesScreen(controller: NotesController, hasModel: Boolean, settings: () -> Unit, modelError: String?, dismissModelError: () -> Unit,
                         task: (ActionPage) -> Unit, complete: Complete, chat: () -> Unit, sorting: Boolean = false, busy: Boolean = false,
                         keepLinked: Set<String> = emptySet(), syncToKeep: ((String) -> Unit)? = null,
                         modelActivity: NotesActivity? = null, keepActivity: NotesActivity? = null, resync: (() -> Unit)? = null,
                         keepEntries: Map<String, KeepEntryActivity> = emptyMap(), keepBusy: Boolean = false,
                         openKeep: ((String) -> Unit)? = null, noteFailures: Map<String, NotesActivity> = emptyMap(),
                         repair: ((NoteRepair, String?) -> Unit)? = null, modelRepair: NoteRepair? = null) {
    val state by controller.ui.collectAsStateWithLifecycle()
    val overviewState = rememberSaveableStateHolder()
    val editorState = rememberSaveableStateHolder()
    val note = state.openNote
    val modelStatus = visibleNotesActivity(modelActivity)
    val activity = modelStatus?.takeIf { it.noteId == note?.id && it.busy }
        ?: noteFailures[note?.id ?: "overview"]
        ?: modelStatus?.takeIf { it.noteId == note?.id }
    LaunchedEffect(note?.id, note?.id in keepLinked) {
        if (note != null && note.id in keepLinked) resync?.invoke()
    }
    BackHandler(enabled = note != null) { controller.back() }
    Column(Modifier.fillMaxSize().background(Night).windowInsetsPadding(WindowInsets.safeDrawing).imePadding()) {
        val error = state.error ?: modelError
        if (error != null) Notice(error, Danger, action = modelRepair?.label,
            onAction = modelRepair?.let { action -> { repair?.invoke(action, note?.id) } },
            dismiss = { controller.clearError(); dismissModelError() })
        if (note != null) key(note.id, note.checklist) {
            EntityPager(note.id, Modifier.fillMaxSize(), canNavigate = controller::canSwipe, navigate = controller::swipe,
                preview = { newer ->
                    val target = controller.swipeTarget(newer)
                    Column(Modifier.fillMaxSize().background(Night).padding(20.dp)) {
                        Text(target?.displayHeading ?: if (note.checklist) "New list".ui() else "New note".ui(), style = Type.heading, color = Ink)
                        Spacer(Modifier.height(20.dp))
                        target?.let {
                            Text(if (it.checklist) it.items.joinToString("\n") { row -> "${if (row.checked) "☑" else "☐"}  ${row.text}" } else it.body,
                                style = Type.body, color = Ink)
                        }
                    }
                }) {
                Column(Modifier.fillMaxSize()) {
                    val page = if (note.checklist) null else rememberSaveable(saver = PageFocus.saver) { PageFocus() }
                    CompositionLocalProvider(LocalPageFocus provides page) {
                        editorState.SaveableStateProvider(note.id) {
                            NoteEditor(note, state, controller, task, complete, sorting, busy,
                                keepLinked = note.id in keepLinked, syncToKeep = syncToKeep?.let { { it(note.id) } }, activity = activity, resync = resync,
                                keepEntry = keepEntries[note.id], keepBusy = keepBusy, openKeep = openKeep?.let { { it(note.id) } },
                                repair = repair?.let { callback -> { action -> callback(action, note.id) } })
                        }
                    }
                }
            }
        }
        else overviewState.SaveableStateProvider("overview") { Overview(state, controller, hasModel, settings, task, chat, keepLinked, activity, resync,
            keepEntries, keepBusy, openKeep, repair?.let { callback -> { action -> callback(action, null) } }) }
    }
}

@Composable
private fun Overview(state: NotesUi, controller: NotesController, hasModel: Boolean, settings: () -> Unit, task: (ActionPage) -> Unit, chat: () -> Unit,
                     keepLinked: Set<String>, activity: NotesActivity?, resync: (() -> Unit)?, keepEntries: Map<String, KeepEntryActivity>,
                     keepBusy: Boolean, openKeep: ((String) -> Unit)?, repair: ((NoteRepair) -> Unit)?) {
    var query by rememberSaveable { mutableStateOf("") }
    var filters by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var menu by remember { mutableStateOf(false) }
    var pullHint by remember { mutableStateOf<String?>(null) }
    var selecting by rememberSaveable { mutableStateOf(false) }
    val overviewFocus = LocalFocusManager.current
    val overviewKeyboard = LocalSoftwareKeyboardController.current
    val grid = rememberLazyGridState()
    val filterCatalog = remember(state.catalog) { state.catalog.withListTypeTags() }
    // An explicit drag (including Undo/Redo) or a sort choice starts a new order.
    // The overview leaves composition while its editor is open.
    val manualRanks = remember(state.notes) {
        state.notes.mapNotNull { note -> note.overviewOrder?.let { note.id to it } }.toMap()
    }
    val searchOrder = rememberSaveable(query.isBlank(), state.sort, state.ready, manualRanks) {
        if (query.isBlank()) arrayListOf() else state.notes.sortedOverview(state.sort).mapTo(arrayListOf()) { it.id }
    }
    val visible by remember(state.notes, filterCatalog, filters, state.sort, searchOrder) {
        derivedStateOf {
            val matches = state.notes.filter { it.matchesTagFilters(filterCatalog, filters) && it.matches(query) }
            if (query.isBlank() || searchOrder.isEmpty()) matches.sortedOverview(state.sort)
            else matches.inSearchOrder(searchOrder)
        }
    }
    val currentResults by rememberUpdatedState(visible)
    var pendingRecovery by remember { mutableStateOf<OverviewRecovery?>(null) }
    var recoveryResult by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(pendingRecovery) {
        recoveryResult = null
        val recovery = pendingRecovery ?: return@LaunchedEffect
        // Let the grid remeasure first, including cards restored into this query.
        withFrameNanos { }
        if (currentResults.isEmpty() || grid.layoutInfo.visibleItemsInfo.none { it.key in recovery.targets }) {
            recoveryResult = recovery.result
            delay(3000)
        }
        pendingRecovery = null
    }
    var selected by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var selectionNotice by remember { mutableStateOf(false) }
    BackHandler(enabled = selecting) { selecting = false; selected = arrayListOf() }
    fun clearSelection() {
        if (selected.isNotEmpty()) selectionNotice = true
        selected = arrayListOf()
    }
    LaunchedEffect(visible.map { it.id }) {
        val remaining = selected.filter { id -> visible.any { it.id == id } }
        if (remaining.size != selected.size) { selected = ArrayList(remaining); selectionNotice = true }
    }
    val canDiscover = visible.any { it.hasContent && it.allowsAutoTag(it.id in keepLinked) }
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = NotesMargin, end = NotesEdge),
        verticalAlignment = Alignment.CenterVertically) {
        Text("Notes".ui(), Modifier.weight(1f).clickable(role = Role.Button, onClickLabel = "Switch to chat".ui(), onClick = chat)
            .padding(vertical = 11.dp), style = Type.display.copy(fontSize = 28.sp, lineHeight = 34.sp, letterSpacing = (-.5).sp), color = Ink)
        NotesActivityIndicator(pullHint?.let { NotesActivity(it) } ?: activity, Modifier.widthIn(max = 148.dp), repair)
        state.redo?.takeIf { it.overview }?.let { step ->
            val recovery = step.overviewRecovery(state, redo = true)
            OverviewHistoryTool(R.drawable.ic_notes_redo, recovery.label) {
                if (controller.ui.value.redo === step) { controller.redo(); pendingRecovery = recovery }
            }
            if (state.undo?.overview != true) Spacer(Modifier.width(48.dp))
        }
        state.undo?.takeIf { it.overview }?.let { step ->
            val recovery = step.overviewRecovery(state, redo = false)
            OverviewHistoryTool(R.drawable.ic_notes_undo, recovery.label) {
                if (controller.ui.value.undo === step) { controller.undo(); pendingRecovery = recovery }
            }
        }
        if (ModelFeatures.PAGE_ACTIONS) Tool(R.drawable.ic_task, "Ask AI about shown notes".ui(), enabled = state.ready) { task(ActionPage.Notes(visible.map { it.id })) }
        Box {
            Tool(R.drawable.ic_more, "Notes options".ui(), iconSize = NotesIcon) { menu = true }
            Menu(menu, { menu = false }) {
                if (!selecting) MenuAction("Select notes".ui(), enabled = state.ready && visible.isNotEmpty()) {
                    overviewFocus.clearFocus(); overviewKeyboard?.hide()
                    menu = false; selecting = true; selectionNotice = false
                }
                DropdownMenuItem(text = { Text("Summaries only".ui(), style = Type.small, color = Ink) },
                    onClick = { controller.showSummaries(!state.summariesOnly); menu = false },
                    modifier = Modifier.semantics { role = Role.Checkbox; toggleableState = ToggleableState(state.summariesOnly) },
                    trailingIcon = { Tick(state.summariesOnly, "", null, Modifier.size(24.dp)) })
                MenuDivider()
                MenuAction("Retag all notes".ui()) { menu = false; controller.retagAll() }
                MenuAction("Import supplied shopping & storage lists".ui()) { menu = false; controller.importSamples() }
            }
        }
        Tool(R.drawable.ic_notes_settings, "Settings".ui(), iconSize = NotesIcon, action = settings)
    }
    SearchTags(query, { next ->
        val before = visible
        query = next
        if (selected.isNotEmpty() && !before.sameOverviewOrder(visible)) clearSelection()
    }, filterCatalog, filters, sort = state.sort, sortBy = { sort ->
        if (selected.isNotEmpty() && !visible.sameOverviewOrder(visible.sortedOverview(sort))) clearSelection()
        controller.sortOverview(sort)
    },
        notes = state.notes, discover = if (!canDiscover) null else if (hasModel) ({ controller.discoverTags(visible.map { it.id }) }) else settings,
        discoveryLabel = if (!hasModel) "Choose a model to find new tags".ui() else if (state.discovering.isNotEmpty()) ui("Find new tags · @1 pending", state.discovering.size) else "Find new tags in shown notes".ui()) {
        filters = ArrayList(it); clearSelection()
    }
    if (selecting) {
        val scope = selected.toSet().intersect(visible.map { it.id }.toSet())
        SelectionTags(state.catalog, state.notes.filter { it.id in scope }, selectionNotice,
            apply = { id, add -> controller.tagSelected(scope, id, add); selectionNotice = false },
            done = { selecting = false; selected = arrayListOf() })
    }
    recoveryResult?.let {
        Text(it, Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }
            .padding(horizontal = 20.dp, vertical = 6.dp), style = Type.small, color = Mint,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
    // One rule under the header. It is inked sage whenever search or tags are holding notes back.
    Hairline(color = if (state.ready && visible.size < state.notes.size) Mint.copy(alpha = .8f) else Line)
    Box(Modifier.fillMaxSize().notesPullSync(state.ready && keepLinked.isNotEmpty() && resync != null && !keepBusy,
        refresh = { resync?.invoke() }, hint = { pullHint = it })) {
        if (!state.ready) CircularProgressIndicator(Modifier.align(Alignment.Center).size(22.dp), color = Mint, strokeWidth = 1.5.dp)
        else if (visible.isEmpty()) Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 72.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Glyph(R.drawable.ic_notes_bowtie, Modifier.size(width = 64.dp, height = 36.dp), Mint)
            Spacer(Modifier.height(18.dp))
            Text(if (state.notes.isEmpty()) "Nothing written yet".ui() else "Nothing matches".ui(),
                style = Type.small, color = Faint)
        } else OverviewGrid(grid, visible, state, hasModel, controller, keepLinked, query, keepEntries, openKeep,
            selecting, selected.toSet()) { id ->
                overviewFocus.clearFocus(); overviewKeyboard?.hide()
                selected = ArrayList(if (id in selected) selected - id else selected + id); selectionNotice = false
            }
        if (!selecting) CreateKeys(state.ready, Modifier.align(Alignment.BottomEnd).padding(end = NotesMargin, bottom = 20.dp), controller, filters.toSet())
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OverviewHistoryTool(icon: Int, label: String, action: () -> Unit) {
    TooltipBox(positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Below),
        tooltip = { PlainTooltip { Text(label) } }, state = rememberTooltipState()) {
        Tool(icon, label, iconSize = NotesIcon, action = action)
    }
}

// One cell of the overview's ledger. The two notes on a row tell each other their natural height, so both cells
// close on the same rule: tint, spine, tap area and the stamps along the foot stay level across the row.
internal class LedgerCell(val height: MutableIntState, val beside: MutableIntState?, val leading: Boolean, val ruled: Boolean,
                          val shortTitle: String? = null)

private val GridTitleStyle = Type.entry.copy(fontWeight = FontWeight.SemiBold)
private val GridGutter = 14.dp

// Share only the compact height. Otherwise two neighbors can keep each other tall after a move.
internal class LedgerSpace(text: Int, reserved: Int, minimum: Int, beside: Int?) {
    val natural = text + reserved
    val height = maxOf(natural, beside ?: 0, minimum)
    val textLimit = height - reserved
}

@Composable
private fun OverviewGrid(grid: LazyGridState, visible: List<Note>, state: NotesUi, hasModel: Boolean, controller: NotesController,
                         keepLinked: Set<String>, query: String, keepEntries: Map<String, KeepEntryActivity>, openKeep: ((String) -> Unit)?,
                         selecting: Boolean, selected: Set<String>, select: (String) -> Unit) {
    val drag = remember { OverviewDrag() }
    var menuId by remember { mutableStateOf<String?>(null) }
    val pinned = visible.filter { it.pinned }
    val others = visible.filterNot { it.pinned }
    val heights = remember(state.summariesOnly, query) { HashMap<String, MutableIntState>() }
    fun height(id: String) = heights.getOrPut(id) { mutableIntStateOf(0) }
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(Modifier.fillMaxSize().then(if (selecting) Modifier else Modifier.overviewDrag(grid, visible, drag, { menuId = it }, controller::reorderOverview))) {
        val titleWidth = with(LocalDensity.current) {
            constraints.maxWidth / 2 - NotesMargin.roundToPx() - GridGutter.roundToPx() - if (selecting) 24.dp.roundToPx() else 0
        }
        val titles = remember(visible, query, titleWidth, measurer, state.summariesOnly) {
            if (state.summariesOnly || titleWidth <= 0) null else GridTitles(visible, query) { heading ->
                val layout = measurer.measure(heading, GridTitleStyle, overflow = TextOverflow.Ellipsis,
                    maxLines = 2, constraints = Constraints(maxWidth = titleWidth))
                val last = layout.lineCount - 1
                if (!layout.isLineEllipsized(last)) heading
                else heading.take(layout.getLineEnd(last, visibleEnd = true)).trimEnd() + "…"
            }
        }
        LazyVerticalGrid(columns = GridCells.Fixed(2), state = grid, userScrollEnabled = drag.source == null,
            modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 104.dp)) {
            fun androidx.compose.foundation.lazy.grid.LazyGridScope.entries(notes: List<Note>) {
                itemsIndexed(notes, key = { _, entry -> entry.id }) { index, entry ->
                    val slot = drag.slot?.takeIf { drag.source != null && it.target == entry.id && drag.source?.id != entry.id }
                    Box(Modifier.alpha(if (drag.source?.id == entry.id) .3f else 1f).drawWithContent {
                        drawContent()
                        if (slot != null) {
                            val x = if (slot.after) size.width - 1.dp.toPx() else 1.dp.toPx()
                            drawLine(Mint, Offset(x, 2.dp.toPx()), Offset(x, size.height - 2.dp.toPx()), 2.dp.toPx())
                        }
                    }) {
                        val cell = LedgerCell(height(entry.id), notes.getOrNull(index xor 1)?.let { height(it.id) },
                            leading = index % 2 == 0, ruled = index >= 2, shortTitle = titles?.get(entry.title))
                        NoteEntry(entry, state, hasModel, controller, entry.id in keepLinked, cell, query = query,
                            keepEntry = keepEntries[entry.id], openKeep = openKeep?.let { { it(entry.id) } },
                            menu = menuId == entry.id, holding = drag.holding,
                            showMenu = { menuId = entry.id }, dismissMenu = { menuId = null },
                            selecting = selecting, selected = entry.id in selected, select = { select(entry.id) })
                    }
                }
            }
            entries(pinned)
            if (pinned.isNotEmpty()) item(key = PinnedDividerKey, span = { GridItemSpan(maxLineSpan) }) {
                val dropping = drag.source != null && drag.slot?.target == null
                // Ruled off the way a ledger closes an account: with a double line.
                Box(Modifier.fillMaxWidth().height(24.dp).semantics { contentDescription = "Pinned notes divider".ui() },
                    contentAlignment = Alignment.Center) {
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        repeat(2) { Hairline(color = if (dropping) Mint else Line) }
                    }
                }
            }
            entries(others)
        }
        drag.source?.let { note ->
            val density = LocalDensity.current
            Box(Modifier.offset { IntOffset((drag.finger.x - drag.grab.x).roundToInt(), (drag.finger.y - drag.grab.y).roundToInt()) }
                .width(with(density) { drag.width.toDp() }).clip(Corner).background(Panel).border(1.dp, Mint, Corner)) {
                NoteOverviewEntry(note, tile = true, summaryOnly = state.summariesOnly, query = query, indicators = {
                    if (!state.summariesOnly && drag.slot?.pinned == true) Glyph(R.drawable.ic_notes_pin, Modifier.padding(start = 8.dp, top = 4.dp).size(14.dp), Mint)
                }, footer = {})
            }
        }
    }
}

@Composable
private fun SelectionTags(catalog: List<NoteTag>, notes: List<Note>, cleared: Boolean,
                          apply: (String, Boolean) -> Unit, done: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    Column {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(ui("@1 selected", notes.size), Modifier.weight(1f), style = Type.small, color = Ink)
            Box {
                TextButton(onClick = { menu = true }, enabled = notes.isNotEmpty()) { Text("Tags".ui(), color = if (notes.isEmpty()) Faint else Mint) }
                Menu(menu, { menu = false; query = "" }) {
                    PlainField(query, { query = it }, "Find tag".ui(), Modifier.widthIn(max = 260.dp).padding(horizontal = 12.dp))
                    catalog.filter { it.name.contains(query, true) }.forEach { tag ->
                        val count = notes.count { tag.name in it.tags }
                        Row(Modifier.widthIn(max = 300.dp).padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(tag.name, Modifier.weight(1f), style = Type.small, color = Color(tag.color))
                            if (count < notes.size) TextButton(onClick = { apply(tag.id, true); menu = false },
                                modifier = Modifier.semantics { contentDescription = ui("Add @1 to @2 selected notes", tag.name, notes.size) }) { Text("Add".ui(), color = Mint) }
                            if (count > 0) TextButton(onClick = { apply(tag.id, false); menu = false },
                                modifier = Modifier.semantics { contentDescription = ui("Remove @1 from @2 selected notes", tag.name, notes.size) }) { Text("Remove".ui(), color = Ink) }
                        }
                    }
                    if (catalog.none { it.name.contains(query, true) }) Text("No matching tags".ui(), Modifier.padding(12.dp), style = Type.small, color = Muted)
                }
            }
            TextButton(onClick = done) { Text("Done".ui(), color = Mint) }
        }
        if (cleared) Text("Selection updated for the changed view".ui(), Modifier.padding(horizontal = 20.dp, vertical = 4.dp), style = Type.small, color = Muted)
    }
}

@Composable
private fun CreateKeys(enabled: Boolean, modifier: Modifier, controller: NotesController, tagIds: Set<String>) {
    CreationKeys(enabled, modifier) {
        CreationKey(R.drawable.ic_notes_note, "New note".ui(), enabled) { controller.create(false, tagIds) }
        Box(Modifier.width(.8.dp).height(30.dp).background(Line))
        CreationKey(R.drawable.ic_notes_list, "New list".ui(), enabled) { controller.create(true, tagIds) }
    }
}

// Tap to open; the grid arbitrates holding for the menu versus holding and dragging.
@Composable
private fun NoteEntry(note: Note, state: NotesUi, hasModel: Boolean, controller: NotesController, keepLinked: Boolean, cell: LedgerCell,
                      query: String, keepEntry: KeepEntryActivity?, openKeep: (() -> Unit)?,
                      menu: Boolean, holding: Boolean, showMenu: () -> Unit, dismissMenu: () -> Unit,
                      selecting: Boolean, selected: Boolean, select: () -> Unit) {
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val context = LocalContext.current
    Box {
    key(note.pinned) {
    NoteOverviewEntry(note, tile = true, cell = cell, summaryOnly = state.summariesOnly, query = query, modifier = Modifier.semantics {
        if (!selecting) onLongClick("Note options".ui()) { showMenu(); true }
        val group = state.notes.sortedOverview(state.sort).filter { it.pinned == note.pinned }
        val index = group.indexOfFirst { it.id == note.id }
        customActions = if (selecting) emptyList() else listOfNotNull(
            group.getOrNull(index - 1)?.let { before -> CustomAccessibilityAction("Move earlier".ui()) {
                controller.reorderOverview(note.id, OverviewDrop(before.id, false, note.pinned)); true } },
            group.getOrNull(index + 1)?.let { after -> CustomAccessibilityAction("Move later".ui()) {
                controller.reorderOverview(note.id, OverviewDrop(after.id, true, note.pinned)); true } })
    }.then(if (selecting) Modifier.border(if (selected) 1.dp else 0.dp,
        if (selected) Mint else Color.Transparent, Corner).toggleable(selected, role = Role.Checkbox) { select() }
        else Modifier.clickable(onClickLabel = "Open note".ui()) {
            focus.clearFocus(); keyboard?.hide(); controller.open(note.id, query)
        }),
        // The title keeps its full line; state marks sit with the date below.
        indicators = {
            if (selecting && !state.summariesOnly) Tick(selected, ui("Select @1", note.displayHeading), null, Modifier.size(24.dp))
        }, photos = {
            if (!state.summariesOnly && note.photos.isNotEmpty()) Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                note.photos.take(2).forEach { PhotoImage(controller.image(it), it.name, Modifier.size(46.dp).clip(RoundedCornerShape(2.dp)), 112) }
            }
        }) {
        if (selecting && state.summariesOnly) Tick(selected, ui("Select @1", note.displayHeading), null, Modifier.size(24.dp))
        val tags = note.displayTags(state.catalog)
        val failure = state.failed[note.id]
        if (tags.isNotEmpty() || failure != null || state.tagging == note.id) FlowRow(Modifier.padding(top = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            tags.forEach { TagInline(it.label, Color(it.color)) }
            when {
                failure != null -> Text("TAGGING FAILED  ↻".ui(), Modifier.clip(RoundedCornerShape(2.dp))
                    .clickable(enabled = hasModel, role = Role.Button, onClickLabel = "Retry tagging".ui()) { controller.retry(note.id) },
                    style = Type.meta, color = Danger)
                state.tagging == note.id -> Text("TAGGING…".ui(), style = Type.meta, color = Mint)
            }
        }
        // The stamp closes every cell: when on the leading side, state on the trailing side. It only wraps when text is large.
        if (!state.summariesOnly) FlowRow(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(shortDate(note.updated).uppercase(), Modifier.padding(end = 8.dp), style = Type.meta, color = Faint, maxLines = 1)
            val filled = if (!note.checklist || isSourceNoteKind(note.listKind)) emptyList()
                else note.items.filter(note::countsTowardProgress)
            if (note.pinned || note.alwaysContext || keepLinked || filled.isNotEmpty()) Row(
                Modifier.height(with(LocalDensity.current) { Type.meta.lineHeight.toDp() }),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (note.pinned) Glyph(R.drawable.ic_notes_pin, Modifier.size(14.dp), Mint)
                if (note.alwaysContext) Glyph(R.drawable.ic_notes_context, Modifier.size(14.dp), Mint)
                if (keepLinked) KeepIndicator(keepEntry, Modifier.size(14.dp), openKeep?.takeUnless { selecting })
                if (filled.isNotEmpty()) {
                    val done = filled.count { it.checked }
                    Text("$done/${filled.size}", style = Type.meta, color = if (done == filled.size) Mint else Faint, maxLines = 1)
                }
            }
        }
    }
    }
    // Let the popup measure against the final window, without clearing the
    // search field's focus. Dragging cancels the pending menu as usual.
    var ready by remember(menu) { mutableStateOf(false) }
    if (menu && !selecting) {
        val ime = WindowInsets.ime
        val density = LocalDensity.current
        BackHandler(enabled = !ready, onBack = dismissMenu)
        LaunchedEffect(Unit) {
            if (ime.getBottom(density) > 0) {
                keyboard?.hide()
                withTimeoutOrNull(1000) { snapshotFlow { ime.getBottom(density) }.first { it == 0 } }
                withFrameNanos { }
            }
            ready = true
        }
    }
    DropdownMenu(menu && !selecting && ready, dismissMenu, shape = Corner, containerColor = Panel, tonalElevation = 0.dp,
        shadowElevation = 14.dp, border = BorderStroke(.6.dp, Line), properties = PopupProperties(focusable = !holding)) {
        MenuAction(if (note.pinned) "Unpin".ui() else "Pin".ui()) {
            dismissMenu(); controller.metadata(note.id) { it.copy(pinned = !it.pinned) }
        }
        MenuAction("Copy".ui()) {
            dismissMenu()
            context.getSystemService(ClipboardManager::class.java)
                .setPrimaryClip(ClipData.newPlainText(note.displayHeading, note.playgroundText()))
        }
        MenuDivider()
        MenuAction("Delete".ui(), color = Danger) { dismissMenu(); controller.delete(note.id) }
    }
    }
}

private fun Note.normalPreview(): String = when {
    listKind == PodcastNotesWire.KIND -> podcastEntries().sortedWith(PodcastNotesWire.order).take(3)
        .joinToString("  ·  ") { "${it.position.displayLabel} · ${it.text}" }
    listKind == BookNotesWire.KIND -> orderedBookComments().take(3).joinToString("  ·  ") { row ->
        row.passage?.let { ui("p.@1 · @2", it.pageNumber?.toString() ?: "…", row.text.ifBlank { "“${it.quote}”" }) } ?: row.text
    }
    checklist -> openRows().joinToString("  ·  ")
    else -> fieldWithFileNames("body").trim()
}

internal fun Note.openRows(): List<String> = items.asSequence().filterNot { it.section || it.checked }
    .map { fieldWithFileNames("item:${it.id}").trim() }.filter { it.isNotEmpty() }.toList()

// What is left on a list, one row to a line, each behind the same open ledger box it has inside the note.
// The stamp counts the rest, so a list longer than its cell needs no trailing mark.
@Composable
private fun LedgerPreview(rows: List<String>, modifier: Modifier, color: Color, maxLines: Int, wrap: Boolean) {
    val indent = with(LocalDensity.current) { 17.sp.toDp() }
    Column(modifier.clearAndSetSemantics { text = AnnotatedString(rows.joinToString(", ")) }) {
        rows.take(maxLines).forEach { row ->
            val firstLine = if (wrap) remember { mutableFloatStateOf(0f) } else null
            Text(row, Modifier.fillMaxWidth().drawBehind {
                val side = 10.sp.toPx()
                val stroke = 1.1.dp.toPx()
                val lineHeight = firstLine?.floatValue?.takeIf { it > 0 } ?: size.height
                drawRoundRect(color.copy(alpha = .7f), Offset(stroke / 2, (lineHeight - side) / 2),
                    Size(side, side), CornerRadius(2.dp.toPx()), style = Stroke(stroke))
            }.padding(start = indent), color = color, style = Type.small, maxLines = if (wrap) maxLines else 1,
                onTextLayout = if (firstLine == null) null else { result -> firstLine.floatValue = result.getLineBottom(0) },
                overflow = TextOverflow.Ellipsis)
        }
    }
}

// Keep the card's open/select action and expose the item's state as part of the excerpt.
// Only the first line shares space with the mark. Allow one extra line to recover that space.
@Composable
private fun PreviewText(preview: AnnotatedString, checked: Boolean?, modifier: Modifier, color: Color,
                        style: TextStyle, maxLines: Int = Int.MAX_VALUE) {
    if (checked == null) {
        Text(preview, modifier, style = style, color = color, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
        return
    }
    val label = ui(if (checked) "Checked item, @1" else "Unchecked item, @1", preview.text)
    Box(modifier.clearAndSetSemantics { text = AnnotatedString(label) }) {
        val size = with(LocalDensity.current) { 13.sp.toDp() }
        val top = with(LocalDensity.current) { (style.lineHeight.toDp() - size) / 2 }
        Tick(checked, "", null, Modifier.padding(top = top).size(size), settled = checked)
        Text(preview, color = color, style = style.copy(textIndent = TextIndent(firstLine = 18.sp)),
            maxLines = if (maxLines == Int.MAX_VALUE) maxLines else maxLines + 1, overflow = TextOverflow.Ellipsis)
    }
}

// Shared by the notes overview and the Keep sync picker. In the overview each note is one ruled cell,
// with a coloured note bound along its leading edge.
@Composable
internal fun NoteOverviewEntry(note: Note, modifier: Modifier = Modifier, tile: Boolean = false, cell: LedgerCell? = null,
                               summaryOnly: Boolean = false, query: String = "",
                               indicators: @Composable RowScope.() -> Unit = {},
                               photos: @Composable () -> Unit = {}, footer: @Composable () -> Unit) {
    val accent = note.color?.let { Color(it) }
    // Outer edges keep the page margin and inner ones share the gutter, so both columns set text to the same width.
    // A lifted tile belongs to neither column and splits the difference.
    val inset = when {
        !tile -> PaddingValues(start = NotesMargin, end = NotesMargin, top = 14.dp, bottom = 13.dp)
        cell == null -> PaddingValues(horizontal = 17.dp, vertical = 14.dp)
        cell.leading -> PaddingValues(start = NotesMargin, end = GridGutter, top = 14.dp, bottom = 14.dp)
        else -> PaddingValues(start = GridGutter, end = NotesMargin, top = 14.dp, bottom = 14.dp)
    }
    val rules = if (cell == null) Modifier else Modifier.drawBehind {
        val hair = .6.dp.toPx()
        // A note without a neighbour still rules its whole row.
        val reach = if (cell.leading && cell.beside == null) size.width * 2 else size.width
        if (cell.ruled) drawLine(Line, Offset.Zero, Offset(reach, 0f), hair)
        if (cell.leading) drawLine(Line, Offset(size.width, 0f), Offset(size.width, size.height), hair)
    }
    val hit = remember(note, query, cell?.shortTitle) {
        val found = note.searchExcerpt(query)
        val title = cell?.shortTitle
        if (found?.title == true && title != null) {
            val start = title.indexOf(query.trim(), ignoreCase = true)
            if (start < 0) found else SearchExcerpt(title, start, start + query.trim().length, title = true)
        } else found
    }
    val listed = note.checklist && !isSourceNoteKind(note.listKind)
    val rows = remember(note, tile, summaryOnly, hit) {
        if (tile && listed && !summaryOnly && (hit == null || hit.title)) note.openRows().take(40) else emptyList()
    }
    val canWrap = rows.size == 1 && cell?.beside != null
    Layout(content = {
        Column { EntryText(note, hit, cell?.shortTitle, rows, listed && !tile, summaryOnly, indicators, wrap = false) }
        Column { if (!summaryOnly) photos() }
        Column { footer() }
        if (canWrap) Column { EntryText(note, hit, cell.shortTitle, rows, false, false, indicators, wrap = true) }
    }, modifier = Modifier.fillMaxWidth()
        .then(if (tile) Modifier.bound(accent, wash = .08f) else Modifier.background(accent?.copy(alpha = .09f) ?: Color.Transparent)
            .drawBehind { accent?.let {
                drawLine(it, Offset(2.dp.toPx(), 8.dp.toPx()), Offset(2.dp.toPx(), size.height - 8.dp.toPx()), 3.dp.toPx())
            } })
        .then(rules).then(modifier).padding(inset)) { children, constraints ->
        val free = constraints.copy(minHeight = 0)
        val compact = children[0].measure(free)
        val pictures = children[1].measure(free)
        val bottom = children[2].measure(free)
        val space = LedgerSpace(compact.height, pictures.height + bottom.height, constraints.minHeight, cell?.beside?.intValue)
        cell?.height?.intValue = space.natural
        // Text ellipsizes to whole lines above the photos and the stamp.
        val top = if (canWrap && space.textLimit > compact.height)
            children[3].measure(free.copy(maxHeight = space.textLimit)) else compact
        layout(maxOf(top.width, bottom.width), space.height) {
            top.placeRelative(0, 0)
            pictures.placeRelative(0, top.height)
            bottom.placeRelative(0, space.height - bottom.height)
        }
    }
}

@Composable
private fun ColumnScope.EntryText(note: Note, hit: SearchExcerpt?, shortTitle: String?, rows: List<String>, compactList: Boolean,
                                  summaryOnly: Boolean, indicators: @Composable RowScope.() -> Unit, wrap: Boolean) {
    val excerpt = hit?.let {
        buildAnnotatedString {
            append(it.text)
            addStyle(SpanStyle(background = Mint.copy(alpha = .24f), color = Ink), it.start, it.end)
        }
    }
    if (summaryOnly) {
        PreviewText(excerpt ?: AnnotatedString(note.overviewSummary.ifBlank { "No summary yet".ui() }),
            hit?.itemChecked, Modifier, style = Type.entry,
            color = if (excerpt == null && note.summary.isBlank()) Muted else Ink)
    } else {
        val heading = excerpt?.takeIf { hit.title } ?: AnnotatedString(shortTitle ?: note.title)
        val preview = excerpt?.takeUnless { hit.title } ?: AnnotatedString(if (rows.isEmpty()) note.normalPreview() else "")
        val previewLines = (if (compactList) 3 else 4) + if (heading.isBlank()) 1 else 0
        // A passage found by search replaces the rows. A screen reader hears more of them than the cell shows.
        val ledger = rows.isNotEmpty()
        Row(verticalAlignment = Alignment.Top) {
            if (heading.isNotBlank()) Text(heading, Modifier.weight(1f).then(
                if (heading.text == note.title) Modifier else Modifier.clearAndSetSemantics { text = AnnotatedString(note.title) }),
                style = GridTitleStyle,
                color = Ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
            else if (ledger) LedgerPreview(rows, Modifier.weight(1f), Ink, previewLines, wrap)
            else if (preview.isNotEmpty()) PreviewText(preview, hit?.itemChecked, Modifier.weight(1f), Ink, Type.small, previewLines)
            else Spacer(Modifier.weight(1f))
            indicators()
        }
        if (heading.isNotBlank() && ledger) LedgerPreview(rows, Modifier.padding(top = 5.dp), Muted, previewLines, wrap)
        else if (heading.isNotBlank() && preview.isNotEmpty()) PreviewText(preview, hit?.itemChecked,
            Modifier.padding(top = 5.dp), Muted, Type.small, previewLines)
    }
}

@Composable
internal fun PhotoImage(file: File, label: String, modifier: Modifier, maxPixels: Int, fit: Boolean = false) {
    val bitmap by produceState<ImageBitmap?>(null, file, maxPixels) {
        value = withContext(Dispatchers.IO) {
            try {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
                    val ratio = minOf(1.0, maxPixels.toDouble() / maxOf(info.size.width, info.size.height))
                    decoder.setTargetSize((info.size.width * ratio).roundToInt().coerceAtLeast(1),
                        (info.size.height * ratio).roundToInt().coerceAtLeast(1))
                }.asImageBitmap()
            } catch (_: java.io.IOException) { null }
        }
    }
    Box(modifier.background(Raised), contentAlignment = Alignment.Center) {
        bitmap?.let { Image(it, label, Modifier.fillMaxSize(), contentScale = if (fit) ContentScale.Fit else ContentScale.Crop) }
            ?: Glyph(R.drawable.ic_image)
    }
}
