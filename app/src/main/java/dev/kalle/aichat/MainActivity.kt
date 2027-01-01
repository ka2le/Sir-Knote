package dev.kalle.aichat

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.zIndex
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

class MainActivity : ComponentActivity() {
    private val model: ChatViewModel by viewModels()
    private var launcherRequest by mutableIntStateOf(0)
    private var bookNoteRequest by mutableStateOf<String?>(null)
    private var bookCommentRequest by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppLanguage.load(this)
        // Rotation and process restoration keep the current view; a fresh launch selects its entry point.
        if (savedInstanceState == null || intent.action in setOf("dev.kalle.aichat.OPEN_BOOK_NOTE", PodcastNotesWire.OPEN_NOTE)) openLauncher(intent)
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        setContent {
            LocalizedInterface {
                SirKnoteTheme { Workspace(model, launcherRequest, bookNoteRequest=bookNoteRequest,bookCommentRequest=bookCommentRequest) }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        openLauncher(intent)
    }
    override fun onStart() {
        super.onStart()
        FloatingNoteService.close(this, model.notes)
        model.foreground()
    }
    override fun onStop() { model.background(); super.onStop() }

    private fun openLauncher(intent: Intent) {
        if(intent.action in setOf("dev.kalle.aichat.OPEN_BOOK_NOTE", PodcastNotesWire.OPEN_NOTE)) {
            bookNoteRequest=intent.getStringExtra(if (intent.action == PodcastNotesWire.OPEN_NOTE) "podcast_note" else "book_note"); bookCommentRequest=intent.getStringExtra(if (intent.action == PodcastNotesWire.OPEN_NOTE) "podcast_comment" else "book_comment"); model.showTab(WorkspaceTab.NOTES); launcherRequest++; return
        }
        if (intent.action != Intent.ACTION_MAIN || !intent.hasCategory(Intent.CATEGORY_LAUNCHER)) return
        model.showTab(if (intent.component?.className == "$packageName.ChatLauncher") WorkspaceTab.CHAT else WorkspaceTab.NOTES)
        launcherRequest++
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun Workspace(vm: ChatViewModel, launcherRequest: Int, keep: KeepSync = vm.keep, bookNoteRequest: String? = null, bookCommentRequest: String? = null) {
    val notesState by vm.notes.ui.collectAsStateWithLifecycle()
    LaunchedEffect(launcherRequest,bookNoteRequest,bookCommentRequest,notesState.ready,notesState.notes.any { it.id==bookNoteRequest }) {
        if(bookNoteRequest != null && notesState.ready && notesState.notes.any { it.id==bookNoteRequest }) vm.notes.openBookNote(bookNoteRequest,bookCommentRequest)
    }
    val tab by vm.tab.collectAsStateWithLifecycle()
    val ui by vm.ui.collectAsStateWithLifecycle()
    val holder = rememberSaveableStateHolder()
    var settings by rememberSaveable { mutableStateOf(false) }
    var promptLibrary by rememberSaveable { mutableStateOf(false) }
    var tagLibrary by rememberSaveable { mutableStateOf(false) }
    var keepManager by rememberSaveable { mutableStateOf(false) }
    var keepTarget by rememberSaveable { mutableStateOf<String?>(null) }
    val keepState by keep.ui.collectAsStateWithLifecycle()
    val actionPage by vm.actionPage.collectAsStateWithLifecycle()
    val taskRunning by vm.taskRunning.collectAsStateWithLifecycle()
    val notesActivity by vm.notesActivity.collectAsStateWithLifecycle()
    val noteFailures by vm.noteFailures.collectAsStateWithLifecycle()
    val complete = remember(vm) { vm::complete }
    val codexEnabled by vm.codex.collectAsStateWithLifecycle()
    var codexEditor by rememberSaveable { mutableStateOf(false) }
    var models by rememberSaveable { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(vm::choose) }
    val focus = LocalFocusManager.current
    LaunchedEffect(launcherRequest) {
        if (launcherRequest > 0) {
            focus.clearFocus()
            settings = false
            promptLibrary = false
            tagLibrary = false
            codexEditor = false
            models = false
            keepManager = false
        }
    }
    val openSettings = { focus.clearFocus(); settings = true }
    val pickModel = { focus.clearFocus(); models = true }
    val repair: (NoteRepair, String?) -> Unit = { action, id ->
        when (action) {
            NoteRepair.MODEL -> pickModel()
            NoteRepair.MODEL_FILE -> picker.launch(arrayOf("*/*"))
            NoteRepair.CODEX -> { codexEditor = true }
            NoteRepair.STORE_ORDER -> id?.let(vm.notes::showTags)
            NoteRepair.ROUTE -> id?.let { noteId ->
                val state = vm.notes.ui.value
                val failedId = noteFailures[noteId]?.routeId
                val route = state.storeOrders.routes.find { it.id == failedId }
                if (route != null) vm.notes.openRoute(route.id) else vm.notes.showTags(noteId)
            }
            NoteRepair.DETAILS -> pickModel()
        }
    }
    val openTask: (ActionPage) -> Unit = { page ->
        focus.clearFocus()
        if (page is ActionPage.NoteEditor && page.sort) vm.sortShoppingList(page.id, page.onceStoreOrderId) else vm.openTask(page)
    }
    holder.SaveableStateProvider(tab.name) {
        when (tab) {
            WorkspaceTab.CHAT -> ChatScreen(vm, openSettings, pickModel, openTask, repair = { repair(it, null) })
            WorkspaceTab.PLAYGROUND -> PlaygroundScreen(vm, openSettings, pickModel, openTask)
            WorkspaceTab.NOTES -> NotesScreen(vm.notes, ui.model != null, openSettings, ui.error, vm::clearError, openTask, complete,
                chat = { focus.clearFocus(); vm.showTab(WorkspaceTab.CHAT) },
                sorting = taskRunning && (actionPage as? ActionPage.NoteEditor)?.sort == true, busy = ui.busy,
                modelActivity = notesActivity, keepActivity = keepState.activity, resync = keep::resync,
                noteFailures = noteFailures, repair = repair, modelRepair = ui.errorRepair,
                keepEntries = keepState.entryActivity, keepBusy = keepState.busy,
                openKeep = { id -> focus.clearFocus(); keepTarget = id; keepManager = true },
                keepLinked = keepState.links.filter { keepState.selection[it.remoteId] != false }.map { it.localId }.toSet(), syncToKeep = { id ->
                    focus.clearFocus()
                    if (keepState.links.none { it.localId == id }) keep.exportNote(id)
                    keepTarget = id
                    keepManager = true
                })
        }
    }
    actionPage?.takeUnless { it is ActionPage.NoteEditor && it.sort }?.let { page ->
        key(page) { TaskSheet(vm, page, dismiss = vm::closeTask, pickModel = pickModel, repair = { repair(it, (page as? ActionPage.NoteEditor)?.id) }) }
    }
    // Keep Settings mounted behind its destinations. Direct workspace routes have no sheet to return to.
    if (settings) ModalBottomSheet(onDismissRequest = { settings = false },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Panel, contentColor = Ink,
        dragHandle = { BottomSheetDefaults.DragHandle(color = Line) }) {
        val localModel by vm.selectedLocal.collectAsStateWithLifecycle()
        SettingsSheet(ui, localModel?.name, pickModel, vm::setReplyStats, tab, openTags = { tagLibrary = true },
            notes = notesState, setDefaultStoreOrder = vm.notes::setDefaultStoreOrder,
            openPrompts = { promptLibrary = true },
            openKeep = { keepTarget = null; keepManager = true },
            codexEnabled = codexEnabled, configureCodex = { codexEditor = true }, toggleCodex = { on ->
                vm.setCodexEnabled(on)
                if (on && !vm.cloud.state.value.modelReady) codexEditor = true
            }) {
            vm.showTab(it)
            settings = false
        }
    }
    if (codexEditor) CodexConnection(vm, dismiss = { codexEditor = false })
    if (models) ModelLibrarySheet(vm, dismiss = { models = false }, chooseFile = { picker.launch(arrayOf("*/*")) })
    if (promptLibrary) PromptLibrary(vm, dismiss = { promptLibrary = false })
    if (tagLibrary) TagLibrary(vm, dismiss = { tagLibrary = false })
    if (keepManager) KeepManager(vm, dismiss = { keepManager = false }, keep = keep, initialLocalId = keepTarget)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChatScreen(vm: ChatViewModel, settings: () -> Unit, pickModel: () -> Unit, task: (ActionPage) -> Unit,
                        repair: (NoteRepair) -> Unit = { pickModel() }) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val notes by vm.notes.ui.collectAsStateWithLifecycle()
    val complete = remember(vm) { vm::complete }
    var sheet by rememberSaveable { mutableStateOf<String?>(null) }
    var dialog by remember { mutableStateOf<ChatDialog?>(null) }
    val draft = ui.followUp ?: ui.draft
    var composer by remember(ui.current) { mutableStateOf(TextFieldValue(ui.draft)) }
    var composerFocused by remember(ui.current) { mutableStateOf(false) }
    var selectingOnFocus by remember(ui.current) { mutableStateOf(false) }
    LaunchedEffect(composerFocused) {
        if (composerFocused) {
            withFrameNanos { }
            selectingOnFocus = false
        }
    }
    val composerValue = when {
        ui.followUp != null -> TextFieldValue(draft, TextRange(0, draft.length))
        composer.text == draft -> composer
        else -> TextFieldValue(draft, TextRange(draft.length))
    }
    val focus = LocalFocusManager.current
    val openHistory = { focus.clearFocus(); sheet = "history" }
    val selected = ui.chats.find { it.id == ui.current }
    EntityPager(ui.current, Modifier.fillMaxSize().background(Night).windowInsetsPadding(WindowInsets.safeDrawing).imePadding(),
        enabled = !ui.busy && sheet == null && dialog == null,
        canNavigate = vm::canSwipeChat, navigate = { newer -> focus.clearFocus(); vm.swipeChat(newer) },
        preview = { newer ->
            val target = vm.swipeChatTarget(newer)
            val turns by produceState<List<Turn>>(emptyList(), target) { value = vm.previewChat(target) }
            Column(Modifier.fillMaxSize().background(Night)) {
                Text(ui.chats.find { it.id == target }?.title ?: "New chat".ui(),
                    Modifier.fillMaxWidth().padding(20.dp), style = Type.heading, color = Ink)
                Hairline()
                ChatTranscript(ui.copy(current = target, turns = turns, live = "", liveThinking = "", running = null), Modifier.weight(1f))
            }
        }) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Tool(R.drawable.ic_history, "Chat history".ui(), tint = Ink, action = openHistory)
                Column(Modifier.weight(1f).clickable(onClickLabel = "Switch to notes".ui()) {
                    focus.clearFocus(); vm.showTab(WorkspaceTab.NOTES)
                }.padding(horizontal = 6.dp, vertical = 8.dp)) {
                    Text(selected?.title ?: stringResource(R.string.app_name), style = Type.entry, color = Ink,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    ui.model?.let { model ->
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Box(Modifier.size(5.dp).background(Mint, RoundedCornerShape(1.dp)))
                            Text(model.name.uppercase(), color = Faint, style = Type.meta, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                if (ModelFeatures.PAGE_ACTIONS) Tool(R.drawable.ic_task, "Ask AI about this chat".ui(), enabled = !ui.busy) { task(ActionPage.Conversation(ui.current)) }
                Tool(R.drawable.ic_settings, "Settings".ui(), action = settings)
            }
            Hairline()
            if (ui.replyUndo != null && !ui.busy) Notice("New Codex reply".ui(), action = "Undo".ui(), onAction = vm::undoReply)
            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (ui.turns.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(Modifier.padding(horizontal = 30.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(painterResource(R.drawable.chat_mark), null, Modifier.size(64.dp).clip(RoundedCornerShape(6.dp)), tint = Color.Unspecified)
                            Spacer(Modifier.height(22.dp))
                            Text(if (ui.model == null) "Choose a model".ui() else "At your service".ui(), style = Type.title, color = Ink)
                            if (ui.model == null && draft.isBlank()) {
                                Spacer(Modifier.height(6.dp))
                                Text(".litertlm or .gguf".ui().uppercase(), color = Faint, style = Type.meta, textAlign = TextAlign.Center)
                                Spacer(Modifier.height(18.dp))
                                Tool(R.drawable.ic_folder, "Choose model file".ui(), !ui.busy, filled = true, action = pickModel)
                            }
                        }
                    }
                } else key(ui.current) {
                    ChatTranscript(ui, Modifier.fillMaxSize(), retry = { vm.send("", retry = true) },
                        message = { turn, question -> dialog = ChatDialog.Message(turn, question) }, bottomPadding = 14.dp)
                }
                // Float over the transcript without reserving a full-width strip below it.
                CreationKeys(!ui.busy, Modifier.align(Alignment.BottomEnd).zIndex(1f).padding(end = 18.dp, bottom = 12.dp)) {
                    CreationKey(R.drawable.ic_bubble, "New chat".ui(), enabled = !ui.busy, size = 40.dp) {
                        focus.clearFocus()
                        vm.open(null)
                    }
                }
            }
            ui.error?.let { message -> Notice(message, Danger, action = ui.errorRepair?.label,
                onAction = ui.errorRepair?.let { { repair(it) } }, dismiss = vm::clearError) }
            if (ModelFeatures.AUTOCOMPLETE && draft.isNotBlank() && ui.followUp == null && !ui.followUpRunning) {
                Box(Modifier.fillMaxWidth().padding(start = 16.dp, end = 6.dp)) {
                    CompletionStrip(draft, completionCandidates(draft, notes.notes, ui.turns.map { it.question }), complete, vm::writeDraft)
                }
            }
            Hairline()
            if (ui.attachments.isNotEmpty()) ChatAttachmentList(ui.attachments,
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                remove = if (!ui.busy && !ui.importingAttachments) vm::removeAttachment else null)
            if (ui.importingAttachments) Text("Attaching files…".ui(), Modifier.padding(horizontal = 20.dp, vertical = 6.dp), color = Muted, style = Type.small)
            ui.attachmentError?.let { Notice(it, Danger, action = if (ui.attachmentModelRequired) "Models".ui() else null,
                onAction = pickModel, dismiss = vm::clearAttachmentError) }
            // End inset lines the send key up with the floating new-chat key above it (both 18dp from the edge).
            Row(Modifier.fillMaxWidth().background(Panel).padding(start = 4.dp, end = 14.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                ChatUpload(vm, ui)
                BasicTextField(value = composerValue, onValueChange = { value ->
                    // Focusing an unfocused field can move its caret to the end. Keep
                    // the proposed message selected for the first keystroke instead.
                    if (ui.followUp != null && selectingOnFocus && value.text == draft) return@BasicTextField
                    composer = value
                    if (value.text != draft || (ui.followUp != null && value.selection != composerValue.selection)) vm.writeDraft(value.text)
                }, readOnly = ui.busy && ui.running == null,
                    modifier = Modifier.weight(1f).padding(vertical = 12.dp).onFocusChanged {
                        selectingOnFocus = it.isFocused && !composerFocused && ui.followUp != null
                        composerFocused = it.isFocused
                    }.semantics { contentDescription = "Message".ui() },
                    textStyle = Type.body.copy(color = if (ui.followUp != null) Muted else Ink, lineHeight = 24.sp),
                    cursorBrush = SolidColor(Mint), maxLines = 6,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    decorationBox = { inner -> Box {
                        if (draft.isEmpty()) Text("Message…".ui(), style = Type.body.copy(lineHeight = 24.sp), color = Faint)
                        inner()
                    } })
                if (ui.followUp != null) Tool(R.drawable.ic_close, "Clear follow-up suggestion".ui(), tint = Faint) { vm.writeDraft("") }
                if (ui.running != null) Tool(R.drawable.ic_stop, "Stop generating".ui(), filled = true, action = vm::stop)
                else if (ui.model == null && draft.isNotBlank()) Tool(R.drawable.ic_folder, "Choose model to send".ui(), !ui.busy, filled = true, action = pickModel)
                else Tool(R.drawable.ic_send, "Send message".ui(), (draft.isNotBlank() || ui.attachments.isNotEmpty()) && !ui.busy &&
                    !ui.importingAttachments && ui.model != null, filled = true) {
                    vm.send(draft)
                }
            }
        }
    }
    if (sheet != null) {
        ModalBottomSheet(onDismissRequest = { sheet = null }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = Panel, contentColor = Ink, dragHandle = { BottomSheetDefaults.DragHandle(color = Line) }) {
            HistorySheet(ui, task = { task(ActionPage.History) }, onOpen = { sheet = null; vm.open(it) },
                onRename = { dialog = ChatDialog.Rename(it) }, onDelete = { dialog = ChatDialog.Remove(it) })
        }
    }
    val context = LocalContext.current
    dialog?.let { target ->
        ChatActionDialog(target, onDismiss = { dialog = null }, save = { text ->
            when (target) {
                is ChatDialog.Rename -> vm.rename(target.chat.id, text)
                is ChatDialog.Remove -> vm.delete(target.chat.id)
                is ChatDialog.Message -> vm.edit(target.turn.id, target.question, text)
            }
            dialog = null
        }, copy = { text ->
            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Message".ui(), text))
            dialog = null
        }, makeNote = { text ->
            vm.saveMessageAsNote(text); dialog = null
        })
    }
}

@Composable
internal fun ChatTranscript(ui: ChatUi, modifier: Modifier = Modifier, retry: () -> Unit = {},
                           message: (Turn, Boolean) -> Unit = { _, _ -> },
                           list: androidx.compose.foundation.lazy.LazyListState = rememberLazyListState(),
                           bottomPadding: Dp = 14.dp) {
    var followReply by remember { mutableStateOf(true) }
    var automaticScroll by remember { mutableStateOf(false) }
    val scrolling = remember {
        object : androidx.compose.ui.input.nestedscroll.NestedScrollConnection {
            override fun onPreScroll(available: androidx.compose.ui.geometry.Offset,
                                     source: androidx.compose.ui.input.nestedscroll.NestedScrollSource): androidx.compose.ui.geometry.Offset {
                if (source == androidx.compose.ui.input.nestedscroll.NestedScrollSource.UserInput && available.y != 0f) followReply = false
                return androidx.compose.ui.geometry.Offset.Zero
            }
        }
    }
    LaunchedEffect(list) {
        snapshotFlow { list.isScrollInProgress to list.canScrollForward }.collect { (moving, moreBelow) ->
            if (moving && !automaticScroll) followReply = false
            if (!moving && !moreBelow) followReply = true
        }
    }
    LaunchedEffect(ui.turns.lastOrNull()?.id) { followReply = true }
    LaunchedEffect(ui.running) { if (ui.running != null) followReply = true }
    LaunchedEffect(list, followReply, ui.turns.lastOrNull()?.id, ui.running) {
        if (followReply) snapshotFlow {
            val layout = list.layoutInfo
            Triple(layout.totalItemsCount, layout.visibleItemsInfo.lastOrNull()?.let { it.index to it.size }, layout.viewportEndOffset)
        }.collect {
            if (followReply && !list.isScrollInProgress && list.canScrollForward && ui.turns.isNotEmpty()) {
                automaticScroll = true
                try { list.scrollToItem(ui.turns.lastIndex, Int.MAX_VALUE / 2) }
                finally { automaticScroll = false }
            }
        }
    }
    // Normal chronological layout anchors the text being read while new text
    // grows below it. Reversed oversized rows instead move with their bottom.
    LazyColumn(modifier.fillMaxWidth().then(Modifier.nestedScroll(scrolling)), state = list,
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 20.dp, bottom = bottomPadding),
        verticalArrangement = Arrangement.spacedBy(26.dp, Alignment.Top)) {
        items(ui.turns, key = { it.id }) { turn ->
            TurnView(turn, ui, turn.id == ui.turns.last().id, retry, { followReply = false }, { question -> message(turn, question) })
        }
    }
}

// Long-press either message for edit, copy and make-a-note; no per-message buttons.
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TurnView(turn: Turn, ui: ChatUi, last: Boolean, retry: () -> Unit, inspectThinking: () -> Unit, message: (Boolean) -> Unit) {
    val active = ui.running == turn.id
    val source = if (active) ui.live else turn.answer
    val reply = remember(source) { chatReply(source) }
    val answer = reply.answer
    val thinking = combinedThinking(if (active) ui.liveThinking else turn.thinking, reply.thinking)
    val quiet = remember { MutableInteractionSource() }
    Column(Modifier.fillMaxWidth()) {
        Box(Modifier.align(Alignment.End).fillMaxWidth(.88f), contentAlignment = Alignment.CenterEnd) {
            Column(Modifier.widthIn(max = 560.dp).clip(Corner).background(Raised)
                .combinedClickable(enabled = !ui.busy, onLongClickLabel = "Message actions".ui(), onLongClick = { message(true) }) {}
                .padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (turn.attachments.isNotEmpty()) ChatAttachmentList(turn.attachments, Modifier.fillMaxWidth())
                if (turn.question.isNotEmpty()) ChatMessage(turn.question)
            }
        }
        Spacer(Modifier.height(16.dp))
        Text(turn.model.substringBeforeLast('.', turn.model).uppercase(), color = Faint, style = Type.meta,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(6.dp))
        if (thinking.isNotBlank()) ThinkingBlock(thinking, active && answer.isBlank() && ui.status != "Stopping…", inspectThinking)
        if (answer.isNotEmpty()) ChatMessage(answer, Modifier.fillMaxWidth().combinedClickable(interactionSource = quiet, indication = null,
            enabled = !ui.busy && !active, onLongClickLabel = "Reply actions".ui(), onLongClick = { message(false) }) {})
        if (active && ((answer.isEmpty() && thinking.isBlank()) || ui.status == "Stopping…")) {
            Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 1.2.dp, color = Mint)
                Text(ui.status.messageText(), color = Muted, style = Type.small)
            }
        }
        if (!active && turn.state != "complete") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Caps(when (turn.state) { "limit" -> "Reply limit reached".ui(); "stopped" -> "Stopped".ui(); "failed" -> "Reply failed".ui(); else -> "Interrupted".ui() })
                if (last && answer.isEmpty()) Tool(R.drawable.ic_retry, "Retry reply".ui(), !ui.busy && ui.model != null, action = retry)
            }
        }
        if (!active && turn.metrics != null && ui.showReplyStats) StatsView(turn.metrics)
    }
}
