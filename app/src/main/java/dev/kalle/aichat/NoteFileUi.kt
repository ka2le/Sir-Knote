@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)
package dev.kalle.aichat

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.media.MediaPlayer
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class NoteFileEditor(var controller: NotesController, initial: Note, context: Context) {
    var note by mutableStateOf(initial)
    var insertion by mutableStateOf<FileInsertion?>(null)
    var playing by mutableStateOf<String?>(null)
    private var player: MediaPlayer? = null
    private var playerFile: String? = null
    private var prepared = false
    private val audio = context.getSystemService(AudioManager::class.java)
    private var focus: AudioFocusRequest? = null
    private val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private fun takeAudioFocus() {
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT).setAudioAttributes(attributes)
            .setOnAudioFocusChangeListener { change -> if (change < 0) pause() }.build()
        check(audio.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) { "Audio is busy. Try Play again.".ui() }
        focus = request
    }
    fun pause() {
        if (prepared) runCatching { player?.pause() }
        playing = null
        focus?.let { audio.abandonAudioFocusRequest(it) }; focus = null
    }
    fun stop() { pause(); player?.release(); player = null; playerFile = null; prepared = false }
    fun play(file: NoteFile, failed: (String) -> Unit) {
        if (playerFile == file.id) {
            if (playing == file.id) pause()
            else try { takeAudioFocus(); playing = file.id; if (prepared) player?.start() }
            catch (e: Exception) { failed(e.localizedMessage ?: ui("Cannot play @1", file.name)) }
            return
        }
        stop()
        try {
            val source = controller.noteFile(file)
            check(source.isFile) { ui("@1 is missing", file.name) }
            val next = MediaPlayer()
            player = next
            takeAudioFocus()
            playerFile = file.id; playing = file.id
            next.setAudioAttributes(attributes)
            next.setOnPreparedListener { if (player === it) { prepared = true; if (playing == file.id) it.start() } }
            next.setOnCompletionListener { if (player === it) stop() }
            next.setOnErrorListener { _, what, extra -> stop(); failed(ui("Cannot play @1 (@2/@3). Try Open in another app.", file.name, what, extra)); true }
            next.setDataSource(source.absolutePath); next.prepareAsync()
        } catch (e: Exception) { stop(); failed(e.localizedMessage ?: ui("Cannot play @1", file.name)) }
    }
    fun replace(field: String, start: Int, end: Int, value: String, preceding: Set<String>) {
        controller.edit(note.id, if (field == "body") "body:${note.id}" else "item:${note.id}:${field.removePrefix("item:")}", placeFiles = true) { current ->
            val text = current.fieldText(field) ?: return@edit current
            val left = start.coerceIn(0, text.length); val right = end.coerceIn(left, text.length)
            val changed = text.replaceRange(left, right, value)
            val delta = value.length - (right - left)
            current.withFieldText(field, changed).copy(files = current.files.map { file ->
                if (file.field != field || file.id in preceding || file.offset < left) file
                else file.copy(offset = (if (file.offset >= right) file.offset + delta else left + value.length).coerceIn(0, changed.length))
            })
        }
    }
}
internal val LocalNoteFileEditor = staticCompositionLocalOf<NoteFileEditor?> { null }

@Composable
internal fun NoteEditor(note: Note, state: NotesUi, controller: NotesController, task: (ActionPage.NoteEditor) -> Unit, complete: Complete,
    sorting: Boolean = false, busy: Boolean = false, keepLinked: Boolean = false, syncToKeep: (() -> Unit)? = null,
    activity: NotesActivity? = null, resync: (() -> Unit)? = null, keepEntry: KeepEntryActivity? = null,
    keepBusy: Boolean = false, openKeep: (() -> Unit)? = null, repair: ((NoteRepair) -> Unit)? = null) {
    val context = LocalContext.current
    val editor = remember(note.id) { NoteFileEditor(controller, note, context) }
    editor.note = note
    val lifecycle = LocalLifecycleOwner.current
    DisposableEffect(lifecycle, editor) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) editor.pause() }
        lifecycle.lifecycle.addObserver(observer)
        onDispose { lifecycle.lifecycle.removeObserver(observer); editor.stop() }
    }
    CompositionLocalProvider(LocalNoteFileEditor provides editor) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            // Measure the space actually left by system bars, the keyboard and any notice.
            val editorHeight = maxHeight
            Column(Modifier.fillMaxSize()) {
                NoteEditorContents(note, state, controller, task, complete, sorting, busy, keepLinked, syncToKeep,
                    activity, resync, keepEntry, keepBusy, openKeep, repair, editorHeight)
            }
        }
    }
}

/** Same working text editor and list contracts, interleaved with private file occurrences. */
@Composable
internal fun NoteField(value: String, hint: String, change: (String) -> Unit, style: TextStyle, modifier: Modifier,
    singleLine: Boolean = false, next: (() -> Unit)? = null, notes: List<Note> = emptyList(), complete: Complete? = null,
    ruled: Boolean = false, highlight: TextRange? = null, mergeUp: (() -> Boolean)? = null, focusCursor: Int? = null,
    split: ((TextRange) -> Unit)? = null, fileField: String? = null, fileBase: Int = 0, liveText: (() -> String?)? = null) {
    val editor = LocalNoteFileEditor.current
    val attached = if (editor == null || fileField == null) emptyList() else editor.note.fieldFiles(fileField)
        .filter { it.offset >= fileBase && it.offset <= fileBase + value.length }
    val observe: (Int, TextRange) -> Unit = { start, range ->
        if (editor != null && fileField != null) editor.insertion = FileInsertion(fileField, fileBase + start + range.start, fileBase + start + range.end)
    }
    if (editor == null || fileField == null) {
        NoteTextField(value, hint, change, style, modifier, singleLine, next, notes, complete, ruled, highlight,
            mergeUp, focusCursor, split, cursor = { observe(0, it) }, liveText = liveText)
        return
    }
    // An attachment-only checklist occurrence is the file itself, without empty
    // text rows above/below it. Text notes and source comments keep their typing surface.
    if (editor.note.checklist && !isSourceNoteKind(editor.note.listKind) && value.isEmpty() && attached.isNotEmpty()) {
        Column(modifier) { attached.forEach { NoteFileView(it, editor) } }
        return
    }
    Column(modifier) {
        var start = 0
        for (index in 0..attached.size) {
            val end = attached.getOrNull(index)?.offset?.minus(fileBase)?.coerceIn(start, value.length) ?: value.length
            val left = start; val right = end
            key(if (index == 0) "start" else attached[index - 1].id) {
                val partHighlight = highlight?.let { range ->
                    if (range.start in left..right && range.end <= right) TextRange(range.start - left, range.end - left) else null
                }
                NoteTextField(value.substring(left, right), hint, { changed ->
                    if (attached.isEmpty()) change(changed)
                    else editor.replace(fileField, fileBase + left, fileBase + right, changed, attached.take(index).map { it.id }.toSet())
                }, style, Modifier.fillMaxWidth(), singleLine, next, notes, complete, ruled, partHighlight,
                    mergeUp.takeIf { index == 0 }, focusCursor?.takeIf { it in left..right }?.minus(left),
                    split?.let { action -> { range -> action(TextRange(range.start + left, range.end + left)) } },
                    cursor = { observe(left, it) }, showHint = attached.isEmpty() || index == 0 && value.isEmpty(),
                    fillHeight = index == attached.size, liveText = liveText.takeIf { attached.isEmpty() })
            }
            attached.getOrNull(index)?.let { file -> NoteFileView(file, editor!!) }
            start = end
        }
    }
}

@Composable
internal fun NoteFileView(file: NoteFile, editor: NoteFileEditor) {
    // Keep file positions visible and editable around the text. File actions need the full activity.
    if (LocalFloatingInput.current != null) {
        Text(file.name, Modifier.padding(vertical = 4.dp), style = Type.small, color = Mint)
        return
    }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var menu by remember(file.id) { mutableStateOf(false) }
    var preview by remember(file.id) { mutableStateOf(false) }
    var error by remember(file.id) { mutableStateOf<String?>(null) }
    val audioAction = if (editor.playing == file.id) ui("Pause @1", file.name) else ui("Play @1", file.name)
    fun uri() = FileProvider.getUriForFile(context, "${context.packageName}.files", editor.controller.noteFile(file))
    fun attempt(action: () -> Unit) { try { action(); error = null } catch (e: Exception) { error = e.localizedMessage ?: ui("Cannot open @1", file.name) } }
    fun open() = attempt {
        context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri(), file.mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    }
    val download = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(file.mime)) { destination ->
        if (destination != null) scope.launch {
            try {
                withContext(Dispatchers.IO) { editor.controller.noteFile(file).inputStream().use { input ->
                    requireNotNull(context.contentResolver.openOutputStream(destination)) { ui("Could not write @1", file.name) }.use { input.copyTo(it) }
                } }
                error = null
            } catch (e: Exception) { error = ui("Could not download @1: @2", file.name, e.localizedMessage) }
        }
    }
    Column(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Box {
            if (file.image) {
                PhotoImage(editor.controller.noteFile(file), file.name, Modifier.size(88.dp).clip(Corner)
                    .combinedClickable(onClickLabel = ui("View @1", file.name), onLongClickLabel = ui("File actions for @1", file.name),
                        onClick = { preview = true }, onLongClick = { menu = true })
                    .semantics { contentDescription = file.name }, 240)
            } else Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .combinedClickable(role = Role.Button, onClickLabel = if (file.audio) audioAction else ui("Open @1", file.name),
                    onLongClickLabel = ui("File actions for @1", file.name),
                    onClick = { if (file.audio) { error = null; editor.play(file) { error = it } } else open() }, onLongClick = { menu = true })
                .semantics { if (file.audio) contentDescription = audioAction }, verticalAlignment = Alignment.CenterVertically) {
                // One local playback target, including the filename; holding any part reveals file actions.
                if (file.audio) Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                    Glyph(if (editor.playing == file.id) R.drawable.ic_audio_pause else R.drawable.ic_audio_play, color = Mint)
                }
                Text(file.name, Modifier.weight(1f).padding(vertical = 8.dp), style = Type.body, color = Ink)
            }
            Menu(menu, { menu = false }) {
                MenuAction("Download".ui()) { menu = false; download.launch(file.name) }
                MenuAction("Copy".ui()) { menu = false; attempt {
                    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newUri(context.contentResolver, file.name, uri()))
                } }
                MenuAction("Share".ui()) { menu = false; attempt {
                    val content = uri()
                    context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType(file.mime)
                        .putExtra(Intent.EXTRA_STREAM, content).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        .apply { clipData = ClipData.newRawUri(file.name, content) }, file.name))
                } }
                MenuAction("Open in another app".ui()) { menu = false; open() }
                MenuDivider()
                MenuAction("Remove".ui(), color = Danger) {
                    menu = false
                    if (editor.playing == file.id) editor.stop()
                    editor.controller.undoable(editor.note.id, "File removed") { it.copy(files = it.files.filterNot { f -> f.id == file.id }) }
                }
            }
        }
        error?.let { Text(it.messageText(), color = Danger, style = Type.small) }
    }
    if (preview) Dialog(onDismissRequest = { preview = false }) {
        Column(Modifier.fillMaxWidth()) {
            PhotoImage(editor.controller.noteFile(file), file.name, Modifier.fillMaxWidth().heightIn(max = 480.dp).aspectRatio(.85f), 1200, fit = true)
            TextButton({ preview = false }, Modifier.align(Alignment.End)) { Text("Close".ui(), color = Mint) }
        }
    }
}
