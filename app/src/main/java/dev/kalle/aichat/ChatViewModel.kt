package dev.kalle.aichat

import android.app.Application
import android.content.Context
import android.net.Uri
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.combine

private data class WarmTarget(val model: ModelFile, val mode: PromptMode, val system: String)
internal data class PromptSnapshot(val applied: Map<PromptTemplate, String>, val notes: Map<PromptTemplate, Note>)

private data class ShoppingSortTarget(
    val model: ModelFile, val note: Note, val route: Note, val system: String, val template: String,
) {
    val question = ShoppingSort(note, route).prompt(template)
    val key = sortCacheKey(model.toString(), system, question, note.items.map { it.section })
}
private class ShoppingPreparation(
    val target: ShoppingSortTarget, val request: StopRequest, val result: Deferred<String>,
    val startNow: CompletableDeferred<Unit>,
) {
    var started = false
    @Volatile var status = "Sorting list…"
}

internal data class ChatUi(
    val model: ModelFile?, val showReplyStats: Boolean, val chats: List<Chat> = emptyList(),
    val current: Long? = null, val turns: List<Turn> = emptyList(), val busy: Boolean = false,
    val running: Long? = null, val live: String = "", val status: String = "", val error: String? = null,
    val replyUndo: Turn? = null, val draft: String = "",
    val followUp: String? = null, val followUpRunning: Boolean = false,
    val errorRepair: NoteRepair? = null,
    val attachments: List<ChatAttachment> = emptyList(),
    val attachmentError: String? = null, val importingAttachments: Boolean = false,
    val attachmentModelRequired: Boolean = false,
    val liveThinking: String = "",
)

internal class ChatViewModel @JvmOverloads constructor(application: Application,
    cloudFactory: ((Context, CoroutineScope) -> CloudWorkbench)? = null) : AndroidViewModel(application) {
    private val prefs = application.getSharedPreferences("chat", 0)
    internal val actionDrafts = ActionDrafts(prefs.getString("action-drafts", "{}").orEmpty()) {
        prefs.edit().putString("action-drafts", it).apply()
    }
    val modelLibrary = ModelLibrary(application, viewModelScope)
    private val store = ChatStore(application)
    private val attachmentStore = ChatAttachmentStore(application)
    private var browsing: List<Long>? = null
    val diagnostics = BatteryDiagnostics(application, viewModelScope)
    val diagnosticsOpen = MutableStateFlow(false)
    val oneSendOpen = MutableStateFlow(false)
    val oneSend by lazy { OneSendController(application, viewModelScope) }
    val cloud = cloudFactory?.invoke(application, viewModelScope) ?: CloudWorkbench(application, viewModelScope)
    private val inference = Inference(application, cloud, diagnostics)
    private val promptSettings = PromptSettings(application)
    val codex = MutableStateFlow(prefs.getBoolean("codex", false))
    private var codexRequested = false
    private val foreground = MutableStateFlow(false)
    private val mutablePrompts = MutableStateFlow(promptSettings.all())
    val prompts = mutablePrompts.asStateFlow()
    val promptNotes = MutableStateFlow(promptSettings.notes())
    val promptResetUndo = MutableStateFlow<PromptSnapshot?>(null)

    val modelRequests get() = inference.requests

    fun savePrompt(mode: PromptTemplate, text: String) {
        if (text.isBlank()) return
        if (mode == PromptTemplate.FOLLOW_UP) cancelFollowUp()
        promptSettings.save(mode, text)
        promptResetUndo.value = null
        mutablePrompts.value = promptSettings.all()
        promptNotes.value = promptSettings.notes()
        if (mode in setOf(PromptTemplate.TAGS, PromptTemplate.SHARED)) notes.refreshPrompt()
    }

    fun savePromptNote(note: Note) {
        val mode = requireNotNull(note.promptTemplate)
        val changed = promptSettings.get(mode) != note.body && mode.accepts(note.body)
        promptSettings.saveNote(note)
        promptResetUndo.value = null
        promptNotes.value = promptSettings.notes()
        if (changed) {
            if (mode == PromptTemplate.FOLLOW_UP) cancelFollowUp()
            mutablePrompts.value = promptSettings.all()
            if (mode in setOf(PromptTemplate.TAGS, PromptTemplate.SHARED)) notes.refreshPrompt()
        }
    }

    fun deleteTag(id: String) {
        val tag = notes.ui.value.catalog.find { it.id == id } ?: return
        notes.deleteTag(id)
        fun remove(note: Note) = if (tag.name in note.tags) note.copy(tags = note.tags - tag.name) else note
        promptNotes.value.values.filter { tag.name in it.tags }.map(::remove).forEach(promptSettings::saveNote)
        promptNotes.value = promptSettings.notes()
        promptResetUndo.value = promptResetUndo.value?.let { snapshot ->
            snapshot.copy(notes = snapshot.notes.mapValues { remove(it.value) })
        }
    }

    fun updateTag(tag: NoteTag) {
        val old = notes.ui.value.catalog.find { it.id == tag.id } ?: return
        if (!notes.updateTag(tag) || old.name == tag.name) return
        fun rename(note: Note) = if (old.name in note.tags) note.copy(tags = note.tags - old.name + tag.name) else note
        promptNotes.value.values.filter { old.name in it.tags }.map(::rename).forEach(promptSettings::saveNote)
        promptNotes.value = promptSettings.notes()
        promptResetUndo.value = promptResetUndo.value?.let { snapshot ->
            snapshot.copy(notes = snapshot.notes.mapValues { rename(it.value) })
        }
    }

    fun resetPrompt(mode: PromptTemplate) {
        val previous = PromptSnapshot(promptSettings.all(), promptSettings.notes())
        savePromptNote(previous.notes.getValue(mode).copy(title = mode.title, body = mode.system))
        promptResetUndo.value = previous
    }

    fun resetPrompts() {
        val previous = PromptSnapshot(promptSettings.all(), promptSettings.notes())
        cancelFollowUp()
        previous.notes.forEach { (mode, note) -> promptSettings.saveNote(note.copy(title = mode.title, body = mode.system)) }
        mutablePrompts.value = promptSettings.all()
        promptNotes.value = promptSettings.notes()
        promptResetUndo.value = previous
        notes.refreshPrompt()
    }

    fun undoPromptReset() {
        val previous = promptResetUndo.value ?: return
        cancelFollowUp()
        previous.applied.forEach { (mode, text) -> promptSettings.save(mode, text) }
        previous.notes.values.forEach(promptSettings::saveNote)
        mutablePrompts.value = promptSettings.all()
        promptNotes.value = promptSettings.notes()
        promptResetUndo.value = null
        notes.refreshPrompt()
    }

    fun previewPrompt(template: PromptTemplate, draft: String): ModelRequest {
        val state = notes.ui.value
        val tool = Experiment.entries.find { it.name == template.name }
        var mode = PromptMode.entries.find { it.template == template } ?: if (tool != null) PromptMode.PLAYGROUND else PromptMode.TASK
        if (template == PromptTemplate.SHARED) mode = PromptMode.CHAT
        if (template == PromptTemplate.TAG_RETRY) mode = PromptMode.TAGS
        if (template == PromptTemplate.SORT_REQUEST) mode = PromptMode.SORT
        val previewNote = state.openNote ?: Note(checklist = template == PromptTemplate.LIST_PAGE || mode == PromptMode.SORT,
            title = "Example note", body = "Example note text", items = listOf(CheckItem(text = "Milk"), CheckItem(text = "Apples")))
        val doc = when (template) {
            PromptTemplate.NOTES_PAGE -> notesDocument(state.notes)
            PromptTemplate.CHAT_PAGE -> mutable.value.chatDocument()
            PromptTemplate.HISTORY_PAGE -> historyDocument(mutable.value.chats)
            PromptTemplate.PLAYGROUND_PAGE -> experimentDocument(null, null)
            PromptTemplate.TOOL_PAGE -> experimentDocument(Experiment.CALCULATOR, trials.value.getValue(Experiment.CALCULATOR))
            else -> previewNote.actionDocument(mode == PromptMode.SORT)
        }
        val rules = if (template in setOf(PromptTemplate.NOTE_PAGE, PromptTemplate.LIST_PAGE)) template else doc.rules
        val route = if (mode == PromptMode.SORT) runCatching { shoppingRoute(previewNote, state.notes) }.getOrNull() else null
        val baseSystem = promptSettings.system(mode, state.notes, state.catalog,
            exclude = previewNote.id.takeIf { mode in setOf(PromptMode.TASK, PromptMode.ASK, PromptMode.SORT) },
            pageRules = rules, storeOrder = route, overrides = mapOf(template to draft))
        val system = if (mode == PromptMode.FOLLOW_UP) followUpSystem(baseSystem, mutable.value.turns) else baseSystem
        val input = when {
            mode == PromptMode.SORT && route != null -> ShoppingSort(previewNote, route).prompt(
                if (template == PromptTemplate.SORT_REQUEST) draft else promptSettings.get(PromptTemplate.SORT_REQUEST))
            tool != null -> tool.prompt(trials.value.getValue(tool).input.ifBlank { tool.example }, draft)
            template == PromptTemplate.TAG_RETRY -> renderPrompt(draft, mapOf("request" to tagPrompt(previewNote, notes=state.notes)))
            mode == PromptMode.TAGS -> tagPrompt(previewNote, notes=state.notes)
            mode == PromptMode.COMPLETE -> "The unfinished text being typed"
            mode == PromptMode.FOLLOW_UP -> followUpInput(mutable.value.turns)
            mode == PromptMode.CHAT -> mutable.value.draft.ifBlank { "Your next message" }
            mode == PromptMode.PLAYGROUND -> Experiment.CALCULATOR.prompt(Experiment.CALCULATOR.example, promptSettings.get(PromptTemplate.CALCULATOR))
            else -> doc.prompt(if (mode == PromptMode.SORT) "" else "Your instruction")
        }
        return ModelRequest(mode, system, input)
    }
    private val savedModel = prefs.getString("uri", null)?.let {
        modelLibrary.state.value.files.find { file -> file.uri.toString() == it }
            ?: ModelFile(Uri.parse(it), prefs.getString("name", "Local model") ?: "Local model", prefs.getBoolean("gguf", false))
    }
    private var localModel = savedModel
    val selectedLocal = MutableStateFlow(savedModel)
    private val mutable = MutableStateFlow(ChatUi(if (codex.value) codexModel else savedModel, prefs.getBoolean("replyStats",
        listOf("DECODE", "PREFILL", "TIME").any { prefs.getBoolean(it, false) })))
    val ui = mutable.asStateFlow()
    private var stopRequest: StopRequest? = null
    private var work: Job? = null
    private var warmStop: StopRequest? = null
    private var warmWork: Job? = null
    private var followUpStop: StopRequest? = null
    private var followUpWork: Job? = null
    private var followUpWarmStop: StopRequest? = null
    private var draftPrefillStop: StopRequest? = null
    private var draftPrefillWork: Job? = null
    internal val preparedDraft = MutableStateFlow<PreparedDraft?>(null)
    private val sortPrefs = application.getSharedPreferences("saved_sorts", 0)
    private val savedSorts = SavedSortCache({ sortPrefs.getString("results", null) },
        { sortPrefs.edit().putString("results", it).apply() })
    private var pagePrefillStop: StopRequest? = null
    private var pagePrefillWork: Job? = null
    private val shoppingPreparations = linkedMapOf<String, ShoppingPreparation>()
    private var completedShoppingTarget: ShoppingSortTarget? = null
    private val dismissedFollowUps = mutableMapOf<Long, List<Turn>>()

    val notes = NotesController(application, viewModelScope, inference)
    val keep = KeepSync(application, viewModelScope, notes, PhoneKeepRemote(application, diagnostics), diagnostics = diagnostics)
    val actionPage = MutableStateFlow<ActionPage?>(null)
    val taskResult = MutableStateFlow<TaskOutcome?>(null)
    val selectedTool = MutableStateFlow<Experiment?>(null)
    val taskRunning = MutableStateFlow(false)
    val notesActivity = MutableStateFlow<NotesActivity?>(null)
    val noteFailures = MutableStateFlow<Map<String, NotesActivity>>(emptyMap())
    private fun noteFailure(e: Throwable, id: String?) {
        val repair = e.noteRepair()
        val message = errorMessage(e)
        val activity = NotesActivity(when (repair) {
            NoteRepair.STORE_ORDER -> "Choose store order"
            NoteRepair.ROUTE -> "Store order is empty"
            NoteRepair.MODEL -> "Choose a model"
            NoteRepair.CODEX -> "ChatGPT sign-in required"
            else -> shortActivityError(message)
        }, failed = true, noteId = id, repair = repair, detail = message)
        notesActivity.value = activity
        noteFailures.update { it + ((id ?: "overview") to activity) }
    }
    private var pageRequest: StopRequest? = null
    private var lastActionPage: ActionPage? = null
    val tab = MutableStateFlow(WorkspaceTab.entries.find { it.name == prefs.getString("workspaceTab", null) }
        ?: if (prefs.getBoolean("notesView", false)) WorkspaceTab.NOTES else WorkspaceTab.CHAT)
    private val mutableTrials = MutableStateFlow(Experiment.entries.associateWith { Trial() })
    val trials = mutableTrials.asStateFlow()
    private val activeExperiment = MutableStateFlow<Experiment?>(null)
    val runningExperiment = activeExperiment.asStateFlow()

    init {
        viewModelScope.launch {
            while (isActive) { delay(60_000); inference.pruneCaches() }
        }
        viewModelScope.launch {
            val activity = combine(actionPage, taskRunning, ui.map { it.busy }.distinctUntilChanged()) { _, _, _ -> Unit }
            combine(notes.ui, prompts, ui.map { it.model }.distinctUntilChanged(), foreground, tab) { _, _, _, _, _ -> Unit }
                .combine(cloud.state.map { it.modelReady }.distinctUntilChanged()) { _, _ -> Unit }
                .combine(activity) { _, _ -> Unit }.collect {
                // Re-read on the main dispatcher: queued flow emissions may describe the
                // list before the latest edit or the sheet before its confirmation.
                val state = notes.ui.value
                val note = state.openNote
                val model = mutable.value.model
                val page = actionPage.value
                val automatic = !mutable.value.busy && !taskRunning.value && page == null
                val allowed = automatic || (page is ActionPage.NoteEditor && page.sort)
                val target = if (!allowed || !state.ready || !foreground.value || tab.value != WorkspaceTab.NOTES ||
                    model == null || (model.uri.scheme == "codex" && !cloud.state.value.modelReady) ||
                    note?.effectiveKind() != "shopping") null
                else runCatching { shoppingSortTarget(note.id) }.getOrNull()
                // Started sorts belong to their inputs, not the screen. Keep them across
                // navigation/backgrounding, but stop obsolete inputs even when closed.
                shoppingPreparations.values.toList().forEach { pending ->
                    val current = state.notes.find { it.id == pending.target.note.id }
                        ?.takeIf { model == pending.target.model }
                        ?.let { runCatching { shoppingSortTarget(it.id) }.getOrNull() }
                    if (current?.key != pending.target.key)
                        cancelShoppingPreparation(pending.target.note.id, "list, route, context or model changed")
                    else if (!pending.started && !pending.result.isCompleted && target?.key != pending.target.key)
                        cancelShoppingPreparation(pending.target.note.id, "left before settling")
                }
                if (target != null && automatic && target.key != completedShoppingTarget?.key) prepareShoppingSort(target)
                if (note?.effectiveKind() != "shopping" || !foreground.value || tab.value != WorkspaceTab.NOTES)
                    completedShoppingTarget = null
            }
        }
        viewModelScope.launch {
            combine(notes.ui, ui, foreground, tab, prompts) { state, chat, visible, destination, _ ->
                val note = state.openNote
                val model = chat.model
                if (!state.ready || note == null || !note.hasContent || note.effectiveKind() == "shopping" || model == null || model.gguf ||
                    model.uri.scheme == "codex" || !visible || destination != WorkspaceTab.NOTES || chat.busy) null
                else {
                    val doc = note.actionDocument(false)
                    PagePrefillTarget(model, doc.promptPrefix(), listOf(PromptMode.TASK, PromptMode.ASK).associateWith { mode ->
                        promptSettings.system(mode, state.notes, state.catalog, note.id, doc.rules)
                    })
                }
            }.combine(actionPage) { target, page -> target.takeIf { page == null } }
                .distinctUntilChanged().collect { target ->
                    pagePrefillStop?.stop(); pagePrefillWork?.cancel()
                    if (target != null) {
                        val request = StopRequest().also { pagePrefillStop = it }
                        pagePrefillWork = viewModelScope.launch {
                            delay(PREPARATION_SETTLE_MS)
                            try { inference.prefillPage(target, request) }
                            catch (e: CancellationException) { request.stop(); throw e }
                            catch (_: Exception) { /* Preparation is optional; actions report their own errors. */ }
                            catch (_: LinkageError) { }
                        }
                    }
                }
        }
        viewModelScope.launch {
            combine(ui.map { it.model to (it.busy || it.followUpRunning) }.distinctUntilChanged(), foreground, cloud.state) { runtime, visible, account ->
                Triple(runtime.first, runtime.second || (runtime.first?.uri?.scheme == "codex" && (!visible || !account.modelReady || account.signingIn)), visible)
            }.distinctUntilChanged().collect { (model, busy, visible) -> notes.useRuntime(model, busy, allowPreparation = visible) }
        }
        viewModelScope.launch {
            cloud.state.collect { state ->
                if (codexRequested && state.modelReady && !state.busy && !state.signingIn && !mutable.value.busy) setCodexEnabled(true)
            }
        }
        viewModelScope.launch {
            combine(ui.map { Triple(it.model, it.busy, it.draft.isNotBlank() || it.followUp != null) }.distinctUntilChanged(), tab, prompts,
                notes.ui.map { it.systemPrompt to it.ready }.distinctUntilChanged()) { runtime, destination, _, _ ->
                val (model, busy, hasDraft) = runtime
                when {
                    model == null || busy -> null
                    // Notes warm through settled page preparation or actual tagging.
                    // Merely visiting the overview should not load a model.
                    destination == WorkspaceTab.NOTES -> null
                    destination == WorkspaceTab.CHAT && !model.gguf && hasDraft -> null
                    destination == WorkspaceTab.PLAYGROUND -> WarmTarget(model, PromptMode.PLAYGROUND, promptSettings.system(PromptMode.PLAYGROUND, notes.ui.value.notes))
                    else -> WarmTarget(model, PromptMode.CHAT, promptSettings.system(PromptMode.CHAT, notes.ui.value.notes))
                }
            }.combine(foreground) { target, visible -> target.takeIf { visible } }
                .distinctUntilChanged().collect { target ->
                warmStop?.stop()
                warmWork?.cancel()
                if (target != null) {
                    val request = StopRequest().also { warmStop = it }
                    warmWork = viewModelScope.launch {
                        try {
                            delay(PREPARATION_SETTLE_MS)
                            inference.warm(target.model, target.mode, target.system, request)
                        }
                        catch (e: CancellationException) { request.stop(); throw e }
                        catch (e: Exception) { if (!request.stopped) error(e) }
                        catch (e: LinkageError) { if (!request.stopped) error(e) }
                    }
                }
            }
        }
        viewModelScope.launch {
            combine(ui, foreground, tab, actionPage, prompts) { state, visible, destination, page, templates ->
                followUpTarget(state, visible, destination, page, templates.getValue(PromptTemplate.FOLLOW_UP),
                    dismissedFollowUps[state.current])
            }.combine(cloud.state.map { it.modelReady }.distinctUntilChanged()) { target, cloudReady ->
                target?.takeIf { it.model.uri.scheme != "codex" || cloudReady }
            }.distinctUntilChanged().collect { target ->
                cancelFollowUp(stopWarmup = target == null)
                if (target != null) {
                    val request = StopRequest().also { followUpStop = it }
                    followUpWork = viewModelScope.launch {
                        delay(PREPARATION_SETTLE_MS)
                        if (request.stopped) return@launch
                        mutable.update { it.copy(followUpRunning = true) }
                        fun publish(raw: String) {
                            viewModelScope.launch {
                                val state = mutable.value
                                if (followUpStop === request && !request.stopped && state.current == target.chat &&
                                    state.turns == target.turns && state.draft.isEmpty() && !state.busy) {
                                    mutable.update { it.copy(followUp = followUpText(raw).takeIf(String::isNotEmpty)) }
                                }
                            }
                        }
                        try {
                            val result = generateFollowUp(target, request, ::publish)
                            if (!result.limited) publish(result.answer)
                            else if (followUpStop === request) {
                                request.stop()
                                mutable.update { it.copy(followUp = null) }
                            }
                        } catch (e: CancellationException) { request.stop(); throw e }
                        catch (_: Exception) {
                            request.stop()
                            if (followUpStop === request) mutable.update { it.copy(followUp = null) }
                        }
                        catch (_: LinkageError) {
                            request.stop()
                            if (followUpStop === request) mutable.update { it.copy(followUp = null) }
                        }
                        finally {
                            if (followUpStop === request) mutable.update { it.copy(followUpRunning = false) }
                        }
                    }
                }
            }
        }
        viewModelScope.launch {
            combine(ui, foreground, tab, prompts, notes.ui) { state, visible, destination, _, noteState ->
                val model = state.model
                val input = state.followUp ?: state.draft
                if (model == null || model.gguf || model.uri.scheme == "codex" || !visible || destination != WorkspaceTab.CHAT ||
                    state.busy || state.followUpRunning || input.isBlank() || state.attachments.isNotEmpty() ||
                    state.turns.any { it.attachments.isNotEmpty() }) null
                else DraftPrefillTarget(state.current, state.turns, model, promptSettings.system(PromptMode.CHAT, noteState.notes),
                    input, state.followUp != null)
            }.combine(actionPage) { target, page -> target.takeIf { page == null } }
                .distinctUntilChanged().collect { target ->
                    cancelDraftPrefill()
                    if (target != null) {
                        val request = StopRequest().also { draftPrefillStop = it }
                        draftPrefillWork = viewModelScope.launch {
                            delay(PREPARATION_SETTLE_MS)
                            try {
                                val result = inference.prefillDraft(target, request)
                                if (result != null && draftPrefillStop === request && !request.stopped) preparedDraft.value = PreparedDraft(target, result)
                            }
                            catch (e: CancellationException) { request.stop(); throw e }
                            catch (_: Exception) { /* Speculative work never interrupts chat. */ }
                            catch (_: LinkageError) { }
                        }
                    }
                }
        }
        action {
            refresh(prefs.getLong("chat", 0).takeIf { it != 0L })
            // Inspect older library records that predate modality metadata.
            if (savedModel != null && !savedModel.gguf) {
                val inspected = modelLibrary.import(savedModel.uri)
                localModel = inspected
                selectedLocal.value = inspected
                if (!codex.value) mutable.update { it.copy(model = inspected) }
            }
        }
    }
    fun showTab(value: WorkspaceTab) {
        if (tab.value != value) cancelFollowUp()
        if (tab.value != value) closeTask()
        if (value != WorkspaceTab.NOTES) notes.leave()
        if (value == WorkspaceTab.NOTES && tab.value != value) notes.refreshPrompt()
        tab.value = value
        prefs.edit().putString("workspaceTab", value.name).apply()
    }

    private fun updateTrial(tool: Experiment, change: (Trial) -> Trial) =
        mutableTrials.update { it + (tool to change(it.getValue(tool))) }

    fun experimentInput(tool: Experiment, input: String) {
        if (tool != activeExperiment.value) updateTrial(tool) { Trial(input = input) }
    }

    fun workedExample(tool: Experiment) {
        if (tool != activeExperiment.value) updateTrial(tool) {
            Trial(input = tool.example, findings = tool.worked, exampleResult = true, resultId = newId())
        }
    }

    fun runExperiment(tool: Experiment) = action {
        val source = mutableTrials.value.getValue(tool).input.trim()
        if (source.isEmpty() || source.length > PLAYGROUND_INPUT_LIMIT) return@action
        val model = mutable.value.model ?: return@action
        val stop = StopRequest()
        stopRequest = stop
        activeExperiment.value = tool
        updateTrial(tool) { it.copy(error = null) }
        mutable.update { it.copy(status = "Reading input…") }
        try {
            val result = inference.generate(model, emptyList(), tool.prompt(source, promptSettings.get(PromptTemplate.valueOf(tool.name))), stop,
                status = { status -> mutable.update { it.copy(status = if (stop.stopped) "Stopping…" else status) } },
                text = {}, mode = PromptMode.PLAYGROUND, grammar = tool.grammar(),
                system = promptSettings.system(PromptMode.PLAYGROUND, notes.ui.value.notes))
            check(!result.limited) { "The response was cut short. Try a shorter passage." }
            val findings = tool.parse(result.answer, source)
            updateTrial(tool) { it.copy(findings = findings, exampleResult = false, resultId = newId(), savedChecklist = null) }
        } catch (e: CancellationException) { stop.stop(); throw e }
        catch (e: Exception) { updateTrial(tool) { it.copy(error = if (stop.stopped) "Stopped." else errorMessage(e)) } }
        catch (e: LinkageError) { updateTrial(tool) { it.copy(error = errorMessage(e)) } }
        finally { activeExperiment.value = null }
    }

    fun keepActions(selection: List<String>) {
        val trial = mutableTrials.value.getValue(Experiment.ACTIONS)
        val existing = trial.savedChecklist?.takeIf { id -> notes.ui.value.notes.any { it.id == id } }
        if (existing != null) notes.open(existing)
        else {
            val tasks = trial.findings.orEmpty().map { it.front }.filter { it in selection }
            val id = notes.createChecklist(tasks) ?: return
            updateTrial(Experiment.ACTIONS) { it.copy(savedChecklist = id) }
        }
        showTab(WorkspaceTab.NOTES)
    }

    private fun action(keepShoppingPreparation: Boolean = false, block: suspend () -> Unit) {
        if (mutable.value.busy) return
        if (!keepShoppingPreparation) shoppingPreparations.values.toList().filter { !it.started && !it.result.isCompleted }
            .forEach { cancelShoppingPreparation(it.target.note.id, "another action before settling") }
        cancelFollowUp()
        pagePrefillStop?.stop()
        warmStop?.stop()
        mutable.update { it.copy(busy = true, error = null) }
        work = viewModelScope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { error(e) }
            catch (e: LinkageError) { error(e) }
            finally { stopRequest = null; mutable.update { it.copy(busy = false, running = null, live = "", liveThinking = "", status = "") } }
        }
    }
    private fun errorMessage(e: Throwable) = when (e) {
            is CloudFailure -> "ChatGPT: ${e.localizedMessage}"
            is SecurityException, is java.io.FileNotFoundException -> "Model file unavailable. Select its file again."
            is java.io.EOFException -> "This file is incomplete. Select a GGUF or LiteRT-LM model."
            else -> e.localizedMessage?.takeIf { it.isNotBlank() }?.take(500) ?: "Could not complete this action."
    }
    private fun error(e: Throwable) { mutable.update { it.copy(error = errorMessage(e), errorRepair = e.noteRepair()) } }
    private suspend fun refresh(requested: Long?) {
        val chats = withContext(Dispatchers.IO) { store.chats() }
        browsing = navigationOrder(browsing, chats.map { it.id })
        val id = requested?.takeIf { key -> chats.any { it.id == key } }
        val turns = withContext(Dispatchers.IO) { store.turns(id) }
        prefs.edit().putLong("chat", id ?: 0L).apply()
        mutable.update { it.copy(chats = chats, current = id, turns = turns, draft = prefs.getString(draftKey(id), "").orEmpty(),
            attachments = readAttachments(prefs.getString(attachmentKey(id), "[]")), attachmentError = if (it.current == id) it.attachmentError else null) }
    }

    private fun draftKey(id: Long?) = "draft.${id ?: "new"}"
    private fun attachmentKey(id: Long?) = "attachments.${id ?: "new"}"
    fun attach(uris: List<Uri>) {
        if (uris.isEmpty() || mutable.value.importingAttachments || mutable.value.busy) return
        val before = mutable.value
        cancelFollowUp()
        mutable.update { it.copy(importingAttachments = true, attachmentError = null, attachmentModelRequired = false) }
        viewModelScope.launch {
            val imported = mutableListOf<ChatAttachment>()
            try {
                require(before.attachments.size + uris.size <= MAX_CHAT_ATTACHMENTS) { "Attach up to 8 files per message." }
                withContext(Dispatchers.IO) { uris.forEach { imported += attachmentStore.import(it, before.model?.vision == true) } }
                val combined = before.attachments + imported
                require(combined.sumOf { it.pages } <= MAX_CHAT_ATTACHMENTS) { "Attach up to 8 images or PDF pages per message." }
                prefs.edit().putString(attachmentKey(before.current), encodeAttachments(combined)).apply()
                if (mutable.value.current == before.current) mutable.update { it.copy(attachments = combined) }
            } catch (e: Exception) {
                withContext(NonCancellable + Dispatchers.IO) { attachmentStore.remove(imported) }
                if (e is CancellationException) throw e
                mutable.update { it.copy(attachmentError = e.localizedMessage ?: "Could not attach the selected files.",
                    attachmentModelRequired = e is AttachmentNeedsVision) }
            } finally { mutable.update { it.copy(importingAttachments = false) } }
        }
    }
    fun removeAttachment(id: String) {
        val state = mutable.value
        if (state.importingAttachments || state.busy) return
        val removed = state.attachments.filter { it.id == id }
        val remaining = state.attachments.filterNot { it.id == id }
        prefs.edit().putString(attachmentKey(state.current), encodeAttachments(remaining)).apply()
        mutable.update { it.copy(attachments = remaining, attachmentError = null) }
        viewModelScope.launch(Dispatchers.IO) { attachmentStore.remove(removed) }
    }
    fun clearAttachmentError() { mutable.update { it.copy(attachmentError = null, attachmentModelRequired = false) } }
    fun writeDraft(text: String) {
        val state = mutable.value
        state.current?.let { dismissedFollowUps[it] = state.turns }
        cancelFollowUp()
        val key = draftKey(mutable.value.current)
        prefs.edit().apply { if (text.isEmpty()) remove(key) else putString(key, text) }.apply()
        mutable.update { it.copy(draft = text) }
    }
    private fun cancelFollowUp(stopWarmup: Boolean = true) {
        if (stopWarmup) cancelDraftPrefill()
        if (stopWarmup) { followUpWarmStop?.stop(); followUpWarmStop = null }
        followUpStop?.stop()
        followUpStop = null
        followUpWork?.cancel()
        followUpWork = null
        mutable.update { it.copy(followUp = null, followUpRunning = false) }
    }
    private fun cancelDraftPrefill() {
        preparedDraft.value = null
        draftPrefillStop?.stop()
        draftPrefillStop = null
        draftPrefillWork?.cancel()
        draftPrefillWork = null
    }
    private suspend fun generateFollowUp(target: FollowUpTarget, request: StopRequest, publish: (String) -> Unit): Result {
        var recent = target.turns.takeLast(64)
        while (true) {
            request.check()
            try {
                return inference.generate(target.model, emptyList(), followUpInput(recent), request,
                    {}, publish, PromptMode.FOLLOW_UP, followUpSystem(target.system, recent))
            } catch (e: Exception) {
                if (e is CancellationException || request.stopped || !isContextLimit(e) || recent.size <= 1) throw e
                // Fit the auxiliary context without changing any main-chat history or KV state.
                recent = recent.drop(maxOf(1, recent.size / 3))
            }
        }
    }
    fun choose(uri: Uri) = action {
        mutable.update { it.copy(status = "Opening model file…") }
        val model = modelLibrary.import(uri)
        activateLocal(model)
    }

    fun chooseSaved(model: ModelFile) = action {
        val checked = modelLibrary.import(model.uri)
        activateLocal(checked)
    }

    fun setMtp(enabled: Boolean) = action {
        val model = localModel ?: return@action
        val updated = (modelLibrary.state.value.files.find { it.uri == model.uri } ?: model).copy(mtp = enabled)
        modelLibrary.save(updated)
        activateLocal(updated)
    }

    fun setMtpDraftTokens(value: Int) = action {
        require(value in MIN_MTP_DRAFT_TOKENS..MAX_MTP_DRAFT_TOKENS) { "Choose 1–16 draft tokens." }
        val model = localModel ?: return@action
        if (!model.gguf) return@action
        val updated = (modelLibrary.state.value.files.find { it.uri == model.uri } ?: model).copy(draftTokens = value)
        if (updated == model) return@action
        modelLibrary.save(updated)
        activateLocal(updated)
    }

    private suspend fun activateLocal(model: ModelFile) {
        cancelShoppingPreparations()
        inference.release()
        prefs.edit().putString("uri", model.uri.toString()).putString("name", model.name).putBoolean("gguf", model.gguf).putBoolean("codex", false).apply()
        localModel = model
        selectedLocal.value = model
        codex.value = false
        codexRequested = false
        mutable.update { it.copy(model = model) }
    }

    fun open(id: Long?) {
        browsing = mutable.value.chats.map { it.id }
        openChat(id)
    }
    private fun openChat(id: Long?) = action { mutable.update { it.copy(replyUndo = null) }; refresh(id) }
    fun swipeChatTarget(newer: Boolean): Long? {
        val state = mutable.value
        val order = navigationOrder(browsing, state.chats.map { it.id })
        val index = state.current?.let { order.indexOf(it) } ?: -1
        return order.getOrNull(index + if (newer) -1 else 1)
    }
    fun canSwipeChat(newer: Boolean) = !mutable.value.busy &&
        (if (newer) mutable.value.current != null else swipeChatTarget(false) != null)
    suspend fun previewChat(id: Long?) = withContext(Dispatchers.IO) { store.turns(id) }
    fun swipeChat(newer: Boolean) {
        val state = mutable.value
        if (state.busy) return
        val order = navigationOrder(browsing, state.chats.map { it.id })
        val index = state.current?.let { order.indexOf(it) } ?: -1
        if (state.current != null && index < 0) return
        val target = if (newer) {
            if (state.current == null) return
            order.getOrNull(index - 1)
        } else order.getOrNull(index + 1) ?: return
        browsing = order
        openChat(target)
    }
    fun rename(id: Long, title: String) = action {
        if (title.isNotBlank()) withContext(Dispatchers.IO) { store.rename(id, title.trim()) }
        refresh(mutable.value.current)
    }
    fun delete(id: Long) = action {
        mutable.update { it.copy(replyUndo = null) }
        val drafts = readAttachments(prefs.getString(attachmentKey(id), "[]"))
        withContext(Dispatchers.IO) {
            val saved = store.turns(id).flatMap { it.attachments }
            store.deleteChat(id)
            attachmentStore.remove(saved + drafts)
        }
        prefs.edit().remove(draftKey(id)).remove(attachmentKey(id)).apply()
        refresh(mutable.value.current)
    }
    fun edit(turn: Long, question: Boolean, text: String) = action {
        mutable.update { it.copy(replyUndo = null) }
        if (text.isNotBlank()) withContext(Dispatchers.IO) { store.edit(turn, question, text.trim()) }
        refresh(mutable.value.current)
    }
    fun setReplyStats(enabled: Boolean) {
        prefs.edit().putBoolean("replyStats", enabled).apply()
        mutable.update { it.copy(showReplyStats = enabled) }
    }
    fun clearError() { mutable.update { it.copy(error = null, errorRepair = null) } }
    fun setCodexEnabled(enabled: Boolean) {
        check(!mutable.value.busy) { "Wait for the current operation to finish." }
        if (enabled && !cloud.state.value.modelReady) { codexRequested = true; return }
        codexRequested = false
        val wasEnabled = codex.value
        cancelShoppingPreparations()
        codex.value = enabled
        prefs.edit().putBoolean("codex", enabled).apply()
        warmStop?.stop()
        val nextModel = if (enabled) codexModel else localModel
        mutable.update { it.copy(model = nextModel, error = null) }
        notes.useRuntime(nextModel, enabled && !foreground.value)
        if (enabled && !wasEnabled) {
            if (tab.value == WorkspaceTab.CHAT && mutable.value.turns.isNotEmpty()) send("", retry = true, replaceExisting = true)
            else notes.retagLast()
        }
    }
    fun foreground() { diagnostics.foreground(true); foreground.value = true; cloud.foreground(); keep.setForeground(true) }
    fun background() { notes.checkpointVersions(); diagnostics.foreground(false); cancelFollowUp(); foreground.value = false; cloud.background(); keep.setForeground(false); if (modelLibrary.state.value.downloading != null) modelLibrary.cancel() }
    fun undoReply() = action {
        val old = mutable.value.replyUndo ?: return@action
        withContext(Dispatchers.IO) { store.finish(old.id, old.answer, old.state, old.model, old.metrics, old.thinking) }
        mutable.update { it.copy(replyUndo = null) }
        refresh(mutable.value.current)
    }
    fun saveMessageAsNote(text: String) {
        if (notes.createText(text) != null) showTab(WorkspaceTab.NOTES)
    }
    suspend fun complete(input: String, stop: StopRequest): String? {
        // Automatic completions stay on-device even when Codex is enabled.
        val model = localModel ?: return null
        // The inference gate queues a settled completion behind draft prefill. Both
        // start after the typing pause; skipping here would lose the completion.
        if (mutable.value.busy || mutable.value.followUpRunning ||
            shoppingPreparations.values.any { it.result.isActive } || !foreground.value || stop.stopped) return null
        return try {
            val result = inference.generate(model, emptyList(), input, stop, {}, {}, PromptMode.COMPLETE,
                promptSettings.system(PromptMode.COMPLETE, notes.ui.value.notes))
            completionText(input, result.answer)
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { null }
    }
    fun openTask(page: ActionPage) {
        closeTask()
        if (lastActionPage != page) taskResult.value = null
        lastActionPage = page
        clearError()
        actionPage.value = page
    }
    fun closeTask() {
        val sorting = shoppingPreparations.values.any { it.request === pageRequest }
        if (sorting) work?.cancel() // Detach the UI waiter; the cached sort owns its work.
        else pageRequest?.stop()
        actionPage.value = null
    }

    fun sortShoppingList(id: String) {
        if (mutable.value.busy) return
        taskResult.value = null
        openTask(ActionPage.NoteEditor(id, sort = true))
        runTask("", edit = true)
    }

    private fun shoppingSortTarget(id: String): ShoppingSortTarget {
        val state = notes.ui.value
        val note = requireNotNull(state.notes.find { it.id == id }) { "The note no longer exists." }
        require(note.effectiveKind() == "shopping") { "AI store sorting is available on shopping lists." }
        val route = shoppingRoute(note, state.notes)
        val system = promptSettings.system(PromptMode.SORT, state.notes, state.catalog, id,
            note.actionDocument(true).rules, route)
        return ShoppingSortTarget(requireNotNull(mutable.value.model), note, route, system,
            promptSettings.get(PromptTemplate.SORT_REQUEST))
    }

    private fun cancelShoppingPreparation(id: String, reason: String) {
        val pending = shoppingPreparations.remove(id) ?: return
        diagnostics.ledger.note("Shopping preparation discarded", reason, "discarded", pending.target.model.diagnosticRuntime())
        pending.request.stop()
        pending.result.cancel()
    }

    private fun cancelShoppingPreparations() {
        shoppingPreparations.keys.toList().forEach { cancelShoppingPreparation(it, "runtime closed or changed") }
    }

    private fun prepareShoppingSort(target: ShoppingSortTarget, immediate: Boolean = false): ShoppingPreparation {
        shoppingPreparations[target.note.id]?.takeIf { it.target.key == target.key && !it.request.stopped && !it.result.isCancelled }?.let {
            if (immediate) { it.started = true; it.startNow.complete(Unit) }
            return it
        }
        cancelShoppingPreparation(target.note.id, "list inputs changed")
        // Completed answers also live in the bounded persistent cache.
        shoppingPreparations.values.filter { it.result.isCompleted }.dropLast(31).forEach {
            shoppingPreparations.remove(it.target.note.id)
        }
        val request = StopRequest()
        val startNow = CompletableDeferred<Unit>().also { if (immediate) it.complete(Unit) }
        val result = viewModelScope.async(start = CoroutineStart.LAZY) {
            val shopping = ShoppingSort(target.note, target.route)
            if (shopping.products.isEmpty()) return@async ""
            val question = target.question
            require(question.length <= 90_000) { "This page is too long for one action. Open a smaller selection." }
            val key = target.key
            savedSorts.get(key)?.let { answer ->
                runCatching { shopping.parse(answer) }.getOrNull()?.let {
                    diagnostics.ledger.note("Shopping cache hit", "preparing shopping list", "hit", target.model.diagnosticRuntime())
                    return@async answer
                }
            }
            withTimeoutOrNull(PREPARATION_SETTLE_MS) { startNow.await() }
            request.check()
            val pending = shoppingPreparations[target.note.id]?.takeIf { it.request === request }
            pending?.started = true
            warmStop?.stop()
            diagnostics.ledger.note("Shopping cache miss", "preparing shopping list", "miss", target.model.diagnosticRuntime())
            val reply = inference.generate(target.model, emptyList(), question, request,
                { status ->
                    pending?.status = status
                    if (pageRequest === request) mutable.update { it.copy(status = status) }
                }, {}, PromptMode.SORT, target.system, grammar = if (target.model.gguf) shopping.grammar() else null,
                diagnosticReason = "preparing shopping list")
            request.check()
            check(!reply.limited) { "The response was cut off. Try a smaller edit." }
            shopping.parse(reply.answer)
            savedSorts.put(key, reply.answer)
            reply.answer
        }
        return ShoppingPreparation(target, request, result, startNow).also {
            it.started = immediate
            shoppingPreparations[target.note.id] = it
            result.start()
        }
    }

    private fun runShoppingSort(page: ActionPage.NoteEditor) {
        if (mutable.value.busy) return
        taskRunning.value = true
        taskResult.value = null
        notesActivity.value = NotesActivity("Sorting list", busy = true, noteId = page.id)
        action(keepShoppingPreparation = true) {
            var prepared: ShoppingPreparation? = null
            try {
                if (mutable.value.model == null) throw ActionProblem("No model selected for sorting ${notes.ui.value.openNote?.heading.orEmpty()}.", NoteRepair.MODEL)
                val target = shoppingSortTarget(page.id)
                val pending = prepareShoppingSort(target, immediate = true).also { prepared = it }
                val request = pending.request.also { pageRequest = it; stopRequest = it }
                mutable.update { it.copy(status = pending.status) }
                val answer = try { pending.result.await() }
                catch (e: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    if (actionPage.value == page && foreground.value)
                        notesActivity.value = NotesActivity("Changed; try again", failed = true, noteId = page.id)
                    return@action
                } catch (e: Exception) {
                    if (!request.stopped) throw e
                    return@action
                }
                if (request.stopped || actionPage.value != page || notes.ui.value.editor != page.id) return@action
                check(target.key == shoppingSortTarget(page.id).key) { "The list, context or store route changed while working. Run the sort again." }
                val matches = ShoppingSort(target.note, target.route).parse(answer)
                taskResult.value = when {
                    ShoppingSort(target.note, target.route).products.isEmpty() -> TaskOutcome("No products to sort.")
                    matches.fields.isEmpty() -> TaskOutcome("No rows moved.", details = matches.details)
                    else -> applyTask(page, matches.fields).copy(text = "Sorted by ${target.route.heading}.", details = matches.details)
                }
                completedShoppingTarget = shoppingSortTarget(page.id)
                // Reindex classifications after applying the order so reopening the
                // now-sorted list (including after a restart) reuses the same answer.
                savedSorts.put(completedShoppingTarget!!.key,
                    ShoppingSort(target.note, target.route).rebase(answer, completedShoppingTarget!!.note))
                diagnostics.ledger.note("Shopping result used", "sort button", "used", target.model.diagnosticRuntime())
                notesActivity.value = NotesActivity(if (matches.fields.isEmpty()) "No change" else "Sorted", noteId = page.id)
                noteFailures.update { it - page.id }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                noteFailure(e, page.id)
            } finally {
                if (notesActivity.value?.busy == true) notesActivity.value = null
                if (shoppingPreparations[page.id] === prepared && prepared?.result?.isCompleted == true)
                    shoppingPreparations.remove(page.id)
                pageRequest = null
                taskRunning.value = false
                if (actionPage.value == page) actionPage.value = null
            }
        }
    }
    private fun document(page: ActionPage): PageDocument {
        val state = notes.ui.value
        val chat = mutable.value
        return when (page) {
            is ActionPage.NoteEditor -> requireNotNull(state.openNote?.takeIf { it.id == page.id }) { "The note is no longer open." }.actionDocument(page.sort)
            is ActionPage.Notes -> {
                val byId = state.notes.associateBy { it.id }
                notesDocument(page.ids.map { requireNotNull(byId[it]) { "The shown notes changed. Reopen the action." } })
            }
            is ActionPage.Conversation -> {
                check(chat.current == page.id) { "The conversation changed. Reopen the action." }
                chat.chatDocument()
            }
            ActionPage.History -> historyDocument(chat.chats)
            is ActionPage.Playground -> experimentDocument(page.tool, page.tool?.let { trials.value.getValue(it) })
        }
    }

    fun runTask(instruction: String, edit: Boolean) {
        val page = actionPage.value
        if (edit && page is ActionPage.NoteEditor && page.sort) runShoppingSort(page)
        else runPageTask(instruction, edit)
    }

    private fun runPageTask(instruction: String, edit: Boolean) = action {
        val page = actionPage.value ?: return@action
        val model = mutable.value.model ?: return@action
        val before = document(page)
        val mode = if (edit) PromptMode.TASK else PromptMode.ASK
        fun buildSystem(): String {
            val state = notes.ui.value
            return promptSettings.system(mode, state.notes, state.catalog,
                (page as? ActionPage.NoteEditor)?.id, before.rules)
        }
        val system = buildSystem()
        val question = before.prompt(instruction)
        require(question.length <= 90_000) { "This page is too long for one action. Open a smaller selection." }
        val request = StopRequest().also { pageRequest = it; stopRequest = it }
        taskRunning.value = true
        taskResult.value = null
        val notePage = page is ActionPage.NoteEditor || page is ActionPage.Notes
        val noteId = (page as? ActionPage.NoteEditor)?.id
        if (notePage) notesActivity.value = NotesActivity("Working", busy = true, noteId = noteId)
        try {
            val result = inference.generate(model, emptyList(), question, request,
                { status -> mutable.update { it.copy(status = status) } }, {}, mode, system,
                grammar = if (edit && model.gguf) before.grammar() else null)
            if (request.stopped || actionPage.value != page) return@action
            check(!result.limited) { "The response was cut off. Try a smaller edit." }
            check(before == document(page)) { "The page changed while working. Run the action again." }
            check(system == buildSystem()) { "The context or store route changed while working. Run the action again." }
            taskResult.value = if (edit) {
                val fields = before.parseEdit(result.answer)
                if (fields.isEmpty()) TaskOutcome("No change") else applyTask(page, fields)
            } else TaskOutcome(result.answer, answer = true)
            if (notePage) notesActivity.value = NotesActivity(
                if (taskResult.value?.text == "No change") "No change" else "Done", noteId = noteId)
            if (notePage) noteFailures.update { it - (noteId ?: "overview") }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            if (!request.stopped) {
                if (notePage) noteFailure(e, noteId)
                else throw e
            }
        } finally {
            if (notePage && notesActivity.value?.busy == true) notesActivity.value = null
            pageRequest = null; taskRunning.value = false
        }
    }

    private suspend fun applyTask(page: ActionPage, fields: Map<String, String>): TaskOutcome {
        val chat = mutable.value
        val undo: suspend () -> Unit = when (page) {
            is ActionPage.NoteEditor, is ActionPage.Notes -> {
                if (page is ActionPage.NoteEditor) {
                    require(!page.sort || fields.keys == setOf("order")) { "The sort included changes to the list contents." }
                    notes.undoable(page.id, "AI edit applied") { it.applyFields(fields) }
                } else {
                    page as ActionPage.Notes
                    notes.renameShown(page.ids.mapIndexedNotNull { i, id -> fields["title_${i+1}"]?.let { id to it } }.toMap())
                }
                val saved = notes.ui.value.undo
                suspend {
                    check(saved != null && notes.ui.value.undo === saved) { "The notes have changed since this edit." }
                    notes.undo()
                }
            }
            ActionPage.History, is ActionPage.Conversation -> {
                val titles = chat.chats.mapNotNull { c ->
                    fields[if (page is ActionPage.History) "title_${c.id}" else if (c.id == chat.current) "title" else ""]?.let {
                        require(it.isNotBlank()) { "A conversation needs a title." }; c.id to it
                    }
                }.toMap()
                val changed = chat.turns.mapNotNull { t ->
                    val question = fields["question_${t.id}"]
                    val answer = fields["reply_${t.id}"]
                    if (question == null && answer == null) null else {
                        require(question == null || question.isNotBlank()) { "A message cannot be empty." }
                        t.copy(question = question ?: t.question, answer = answer ?: t.answer, metrics = null)
                    }
                }
                val oldTitles = chat.chats.filter { it.id in titles }.associate { it.id to it.title }
                val oldTurns = chat.turns.filter { t -> changed.any { it.id == t.id } }
                withContext(Dispatchers.IO) { store.revise(titles, changed) }
                fields["draft"]?.let(::writeDraft)
                mutable.update { it.copy(replyUndo = null) }
                refresh(chat.current)
                val after = document(page)
                suspend {
                    check(document(page) == after) { "The chat changed since this edit." }
                    withContext(Dispatchers.IO) { store.revise(oldTitles, oldTurns) }
                    if ("draft" in fields) writeDraft(chat.draft)
                    refresh(mutable.value.current)
                }
            }
            is ActionPage.Playground -> {
                val tool = page.tool ?: Experiment.entries.firstOrNull { it.title.equals(fields["tool"], true) }
                    ?: throw IllegalArgumentException("Choose an available Playground tool.")
                val old = trials.value.getValue(tool)
                require("input" !in fields || fields.keys.none { it.startsWith("front_") || it.startsWith("back_") }) {
                    "Change the input or the results in one action."
                }
                fields["input"]?.let {
                    require(it.length <= PLAYGROUND_INPUT_LIMIT) { "The proposed input is too long for this tool." }
                    experimentInput(tool, it)
                }
                if (fields.keys.any { it.startsWith("front_") || it.startsWith("back_") }) {
                    val rows = old.findings.orEmpty().mapIndexed { i, row ->
                        Finding(fields["front_${i+1}"] ?: row.front, fields["back_${i+1}"] ?: row.back)
                    }
                    updateTrial(tool) { old.copy(findings = rows, savedChecklist = null, resultId = newId(), exampleResult = false) }
                }
                selectedTool.value = tool
                val after = trials.value.getValue(tool)
                suspend {
                    check(trials.value.getValue(tool) == after) { "The input or results changed since this edit." }
                    updateTrial(tool) { old }
                    selectedTool.value = page.tool
                }
            }
        }
        val label = when (page) {
            is ActionPage.NoteEditor -> when (fields.keys) {
                setOf("body") -> "Note text updated."
                setOf("title") -> "Title updated."
                setOf("order") -> "List reordered."
                else -> if (notes.ui.value.openNote?.checklist == true) "Checklist updated." else "Note updated."
            }
            is ActionPage.Notes, ActionPage.History -> if (fields.size == 1) "One title updated." else "${fields.size} titles updated."
            is ActionPage.Conversation -> if (fields.keys == setOf("draft")) "Draft updated." else "Conversation updated."
            is ActionPage.Playground -> "${selectedTool.value?.title ?: "Playground"} updated."
        }
        return TaskOutcome(label, undo = undo)
    }
    fun undoTask() = action {
        val undo = taskResult.value?.undo ?: return@action
        undo()
        taskResult.value = TaskOutcome("Changes undone.")
    }
    fun stop() {
        followUpWarmStop?.stop()
        stopRequest?.stop()
        if (stopRequest != null) mutable.update { it.copy(status = "Stopping…") }
    }

    fun send(input: String, retry: Boolean = false, replaceExisting: Boolean = false) = action {
        val before = mutable.value
        val model = before.model ?: return@action
        val last = before.turns.lastOrNull()
        if (retry && (last == null || (last.answer.isNotBlank() && !replaceExisting))) return@action
        val question = (if (retry) last!!.question else input).trim()
        if (before.importingAttachments) return@action
        val attachments = if (retry) last!!.attachments else before.attachments
        if (question.isEmpty() && attachments.isEmpty()) return@action
        if (!model.vision && (attachments.any { it.needsVision } || before.turns.any { t -> t.answer.isNotBlank() && t.attachments.any { it.needsVision } })) {
            mutable.update { it.copy(attachmentError = "This conversation contains images. Choose a LiteRT model with vision to send.", attachmentModelRequired = true) }
            return@action
        }
        withContext(Dispatchers.IO) { attachments.forEach { file ->
            file.content(getApplication())
            check(file.images(getApplication()).all { it.isFile }) { "${file.name} is missing. Remove it and attach the file again." }
        } }
        val (chat, turn) = if (retry) checkNotNull(before.current) to last!!.id
            else withContext(Dispatchers.IO) { store.begin(before.current, question, model.name, attachments) }
        if (!retry) {
            prefs.edit().remove(attachmentKey(before.current)).apply()
            mutable.update { it.copy(attachments = emptyList(), attachmentError = null) }
        }
        if (!retry && mutable.value.draft == input) writeDraft("")
        val stop = StopRequest()
        stopRequest = stop
        mutable.update { it.copy(running = turn, live = "", liveThinking = "", status = "Preparing reply…", replyUndo = if (replaceExisting) last else null) }
        refresh(chat)
        var answer = ""
        var thinking = ""
        var lastPublish = 0L
        var metrics: Metrics? = null
        var outcome = "interrupted"
        val warmup = if (!model.gguf && model.uri.scheme != "codex" && mutable.value.draft.isEmpty() && tab.value == WorkspaceTab.CHAT && foreground.value) {
            FollowUpWarmup(followUpSystem(promptSettings.get(PromptTemplate.FOLLOW_UP), mutable.value.turns),
                StopRequest().also { followUpWarmStop = it })
        } else null
        try {
            val result = inference.generate(model, before.turns.filter { it.id < turn }, question, stop,
                status = { status -> mutable.update { it.copy(status = if (stop.stopped) "Stopping…" else status) } },
                text = { snapshot ->
                    answer = snapshot
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastPublish >= 45) {
                        lastPublish = now
                        mutable.update { it.copy(live = snapshot) }
                    }
                }, system = promptSettings.system(PromptMode.CHAT, notes.ui.value.notes), followUpWarmup = warmup,
                attachments = attachments, thinking = { snapshot ->
                    thinking = snapshot
                    mutable.update { it.copy(liveThinking = snapshot) }
                })
            answer = result.answer
            metrics = result.metrics
            check(result.limited || chatReply(answer).answer.isNotBlank()) { "The model did not finish its answer." }
            outcome = if (result.limited) "limit" else "complete"
        } catch (e: CancellationException) {
            stop.stop()
            throw e
        } catch (e: Exception) {
            outcome = if (stop.stopped) "stopped" else "failed"
            if (!stop.stopped) error(e)
        } catch (e: LinkageError) {
            outcome = "failed"
            error(e)
        } finally {
            val reply = chatReply(answer)
            withContext(NonCancellable + Dispatchers.IO) {
                store.finish(turn, reply.answer, outcome, model.name, metrics, combinedThinking(thinking, reply.thinking))
            }
            refresh(chat)
        }
    }
    override fun onCleared() {
        val pendingPagePrefill = pagePrefillWork
        pagePrefillStop?.stop()
        val pendingDraftPrefill = draftPrefillWork
        val pendingFollowUp = followUpWork
        val pendingShoppingSorts = shoppingPreparations.values.map { it.result }
        cancelShoppingPreparations()
        cancelFollowUp()
        notes.close()
        warmStop?.stop()
        stopRequest?.stop()
        cloud.close()
        val pending = work
        CoroutineScope(Dispatchers.IO).launch {
            pending?.join()
            pendingFollowUp?.join()
            pendingDraftPrefill?.join()
            pendingPagePrefill?.join()
            pendingShoppingSorts.forEach { it.join() }
            try { inference.release() } finally { store.close(); diagnostics.refresh("view model closed"); diagnostics.flush() }
        }
        super.onCleared()
    }
}
