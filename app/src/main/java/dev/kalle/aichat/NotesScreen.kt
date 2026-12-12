package dev.kalle.aichat

import android.graphics.ImageDecoder
import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.semantics.role
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.window.PopupProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
                    editorState.SaveableStateProvider(note.id) {
                    NoteEditor(note, state, controller, { task(ActionPage.NoteEditor(note.id, it)) }, complete, sorting, busy,
                        keepLinked = note.id in keepLinked, syncToKeep = syncToKeep?.let { { it(note.id) } }, activity = activity, resync = resync,
                        keepEntry = keepEntries[note.id], keepBusy = keepBusy, openKeep = openKeep?.let { { it(note.id) } },
                        repair = repair?.let { callback -> { action -> callback(action, note.id) } })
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
    var selected by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var selectionNotice by remember { mutableStateOf(false) }
    BackHandler(enabled = selecting) { selecting = false; selected = arrayListOf() }
    fun clearSelection() {
        if (selected.isNotEmpty()) selectionNotice = true
        selected = arrayListOf()
    }
    val filterCatalog = remember(state.catalog) { state.catalog.withListTypeTags() }
    val visible = remember(state.notes, filterCatalog, query, filters, state.sort) {
        state.notes.filter { it.matchesTagFilters(filterCatalog, filters) && it.matches(query) }
            .sortedOverview(state.sort)
    }
    LaunchedEffect(visible.map { it.id }) {
        val remaining = selected.filter { id -> visible.any { it.id == id } }
        if (remaining.size != selected.size) { selected = ArrayList(remaining); selectionNotice = true }
    }
    val canDiscover = visible.any { it.hasContent && it.allowsAutoTag(it.id in keepLinked) }
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(start = 20.dp, end = 4.dp, top = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text("Notes".ui(), Modifier.weight(1f).clickable(role = Role.Button, onClickLabel = "Switch to chat".ui(), onClick = chat)
            .padding(vertical = 12.dp), style = Type.display, color = Ink)
        NotesActivityIndicator(pullHint?.let { NotesActivity(it) } ?: activity, Modifier.widthIn(max = 148.dp), repair)
        if (state.undo?.overview == true) Tool(R.drawable.ic_undoall, "Undo".ui(), action = controller::undo)
        if (state.redo?.overview == true) Tool(R.drawable.ic_redo, "Redo".ui(), action = controller::redo)
        if (ModelFeatures.PAGE_ACTIONS) Tool(R.drawable.ic_task, "Ask AI about shown notes".ui(), enabled = state.ready) { task(ActionPage.Notes(visible.map { it.id })) }
        Box {
            Tool(R.drawable.ic_more, "Notes options".ui()) { menu = true }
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
        Tool(R.drawable.ic_settings, "Settings".ui(), action = settings)
    }
    SearchTags(query, { query = it; clearSelection() }, filterCatalog, filters, sort = state.sort, sortBy = controller::sortOverview,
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
    Hairline()
    Box(Modifier.fillMaxSize().notesPullSync(state.ready && keepLinked.isNotEmpty() && resync != null && !keepBusy,
        refresh = { resync?.invoke() }, hint = { pullHint = it })) {
        if (!state.ready) CircularProgressIndicator(Modifier.align(Alignment.Center).size(22.dp), color = Mint, strokeWidth = 1.5.dp)
        else if (visible.isEmpty()) Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 72.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Glyph(R.drawable.ic_bowtie, Modifier.size(width = 34.dp, height = 19.dp), Mint.copy(alpha = .75f))
            Spacer(Modifier.height(16.dp))
            Text(if (state.notes.isEmpty()) "Nothing written yet".ui() else "Nothing matches".ui(),
                style = Type.small, color = Faint)
        } else OverviewGrid(visible, state, hasModel, controller, keepLinked, query, keepEntries, openKeep,
            selecting, selected.toSet()) { id ->
                overviewFocus.clearFocus(); overviewKeyboard?.hide()
                selected = ArrayList(if (id in selected) selected - id else selected + id); selectionNotice = false
            }
        if (!selecting) CreateKeys(state.ready, Modifier.align(Alignment.BottomEnd).padding(end = 18.dp, bottom = 20.dp), controller, filters.toSet())
    }
}

@Composable
private fun OverviewGrid(visible: List<Note>, state: NotesUi, hasModel: Boolean, controller: NotesController,
                         keepLinked: Set<String>, query: String, keepEntries: Map<String, KeepEntryActivity>, openKeep: ((String) -> Unit)?,
                         selecting: Boolean, selected: Set<String>, select: (String) -> Unit) {
    val grid = rememberLazyGridState()
    val drag = remember { OverviewDrag() }
    var menuId by remember { mutableStateOf<String?>(null) }
    val pinned = visible.filter { it.pinned }
    val others = visible.filterNot { it.pinned }
    Box(Modifier.fillMaxSize().then(if (selecting) Modifier else Modifier.overviewDrag(grid, visible, drag, { menuId = it }, controller::reorderOverview))) {
        LazyVerticalGrid(columns = GridCells.Fixed(2), state = grid, userScrollEnabled = drag.source == null,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 8.dp, end = 8.dp, top = 6.dp, bottom = 104.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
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
                        NoteEntry(entry, state, hasModel, controller, entry.id in keepLinked, ruled = index >= 2, query = query,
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
                Box(Modifier.fillMaxWidth().height(24.dp).semantics { contentDescription = "Pinned notes divider".ui() }) {
                    Hairline(Modifier.align(Alignment.Center).padding(horizontal = 4.dp), color = if (dropping) Mint else Line)
                }
            }
            entries(others)
        }
        drag.source?.let { note ->
            val density = LocalDensity.current
            Box(Modifier.offset { IntOffset((drag.finger.x - drag.grab.x).roundToInt(), (drag.finger.y - drag.grab.y).roundToInt()) }
                .width(with(density) { drag.width.toDp() }).clip(Corner).background(Panel).border(1.dp, Mint, Corner)) {
                NoteOverviewEntry(note, tile = true, summaryOnly = state.summariesOnly, indicators = {
                    if (!state.summariesOnly && drag.slot?.pinned == true) Glyph(R.drawable.ic_pin, Modifier.padding(start = 8.dp).size(13.dp), Mint)
                }, footer = {})
            }
        }
    }
}

// One mint block, two keys: write a note or start a list.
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
        CreationKey(R.drawable.ic_note, "New note".ui(), enabled) { controller.create(false, tagIds) }
        Box(Modifier.width(.8.dp).height(30.dp).background(Line))
        CreationKey(R.drawable.ic_list, "New list".ui(), enabled) { controller.create(true, tagIds) }
    }
}

// Tap to open; the grid arbitrates holding for the menu versus holding and dragging.
@Composable
private fun NoteEntry(note: Note, state: NotesUi, hasModel: Boolean, controller: NotesController, keepLinked: Boolean, ruled: Boolean,
                      query: String, keepEntry: KeepEntryActivity?, openKeep: (() -> Unit)?,
                      menu: Boolean, holding: Boolean, showMenu: () -> Unit, dismissMenu: () -> Unit,
                      selecting: Boolean, selected: Boolean, select: () -> Unit) {
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val context = LocalContext.current
    Box {
    key(note.pinned) {
    NoteOverviewEntry(note, tile = true, ruled = ruled, summaryOnly = state.summariesOnly, modifier = Modifier.semantics {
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
        indicators = {
            if (!state.summariesOnly) {
                if (selecting) Tick(selected, ui("Select @1", note.displayHeading), null, Modifier.size(24.dp))
                if (note.alwaysContext) Glyph(R.drawable.ic_context, Modifier.padding(start = 10.dp, top = 4.dp).size(13.dp), Mint)
                if (note.pinned) Glyph(R.drawable.ic_pin, Modifier.padding(start = 10.dp, top = 4.dp).size(13.dp), Mint)
                if (keepLinked) KeepIndicator(keepEntry, Modifier.padding(start = 10.dp, top = 4.dp).size(13.dp), openKeep?.takeUnless { selecting })
            }
        }, photos = {
            if (!state.summariesOnly && note.photos.isNotEmpty()) Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                note.photos.take(2).forEach { PhotoImage(controller.image(it), it.name, Modifier.size(46.dp).clip(RoundedCornerShape(2.dp)), 112) }
            }
        }) {
        if (selecting && state.summariesOnly) Tick(selected, ui("Select @1", note.displayHeading), null, Modifier.size(24.dp))
        FlowRow(Modifier.padding(top = 9.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val filled = note.items.filter { !it.section && (it.text.isNotBlank() || note.files.any { f -> f.field == "item:${it.id}" }) }
            val stamp = shortDate(note.updated) + if (note.checklist && !isSourceNoteKind(note.listKind) && filled.isNotEmpty()) "  ·  ${filled.count { it.checked }}/${filled.size}" else ""
            if (!state.summariesOnly) Text(stamp.uppercase(), style = Type.meta, color = Faint, maxLines = 1)
            note.displayTags(state.catalog).forEach { TagInline(it.label, Color(it.color)) }
            val failure = state.failed[note.id]
            when {
                failure != null -> Text("TAGGING FAILED  ↻".ui(), Modifier.clip(RoundedCornerShape(2.dp))
                    .clickable(enabled = hasModel, role = Role.Button, onClickLabel = "Retry tagging".ui()) { controller.retry(note.id) },
                    style = Type.meta, color = Danger)
                state.tagging == note.id -> Text("TAGGING…".ui(), style = Type.meta, color = Mint)
            }
        }
    }
    }
    DropdownMenu(menu && !selecting, dismissMenu, shape = Corner, containerColor = Panel, tonalElevation = 0.dp,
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

// Shared by the notes overview and the Keep sync picker. In the overview grid each note is a tile:
// coloured notes get rounded corners and a gutter, plain notes keep a hairline rule above them.
@Composable
internal fun NoteOverviewEntry(note: Note, modifier: Modifier = Modifier, tile: Boolean = false, ruled: Boolean = false,
                               summaryOnly: Boolean = false,
                               indicators: @Composable RowScope.() -> Unit = {},
                               photos: @Composable () -> Unit = {}, footer: @Composable () -> Unit) {
    val accent = note.color?.let { Color(it) }
    val inset = if (tile) 12.dp else 20.dp
    Column(Modifier.fillMaxWidth()
        .drawBehind { if (ruled && accent == null) drawLine(Line, Offset.Zero, Offset(size.width, 0f), .6.dp.toPx()) }
        .then(if (tile) Modifier.clip(Corner) else Modifier)
        .background(accent?.copy(alpha = .09f) ?: Color.Transparent)
        .drawBehind { accent?.let { drawLine(it, Offset(2.dp.toPx(), 8.dp.toPx()),
            Offset(2.dp.toPx(), size.height - 8.dp.toPx()), 3.dp.toPx()) } }
        .then(modifier).padding(start = inset, end = inset, top = 14.dp, bottom = 13.dp)) {
        val filled = note.items.filter { !it.section && (it.text.isNotBlank() || note.files.any { f -> f.field == "item:${it.id}" }) }
        val preview = if(note.listKind == PodcastNotesWire.KIND) note.podcastEntries().sortedWith(PodcastNotesWire.order).take(3).joinToString("  ·  ") { "${it.position.displayLabel} · ${it.text}" }
        else if(note.listKind==BookNotesWire.KIND) note.orderedBookComments().take(3).joinToString("  ·  ") { row ->
            (row.passage?.let { ui("p.@1 · @2", it.pageNumber?.toString() ?: "…", row.text.ifBlank { "“${it.quote}”" }) } ?: row.text)
        } else if (note.checklist) filled.filter { !it.checked }.joinToString("  ·  ") { note.fieldWithFileNames("item:${it.id}").trim() }
            else note.fieldWithFileNames("body").trim()
        val heading = note.title
        val previewLines = (if (note.checklist && !isSourceNoteKind(note.listKind)) 3 else 4) + if (heading.isBlank()) 1 else 0
        if (summaryOnly) {
            Text(note.overviewSummary.ifBlank { "No summary yet".ui() }, style = Type.entry,
                color = if (note.summary.isBlank()) Muted else Ink)
        } else {
            Row(verticalAlignment = Alignment.Top) {
                if (heading.isNotBlank()) Text(heading, Modifier.weight(1f), style = Type.entry, color = Ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
                else if (preview.isNotEmpty()) Text(preview, Modifier.weight(1f), color = Ink, style = Type.small,
                    maxLines = previewLines, overflow = TextOverflow.Ellipsis)
                else Spacer(Modifier.weight(1f))
                indicators()
            }
            if (heading.isNotBlank() && preview.isNotEmpty()) Text(preview, Modifier.padding(top = 5.dp),
                color = Muted, style = Type.small, maxLines = previewLines, overflow = TextOverflow.Ellipsis)
            photos()
        }
        footer()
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
