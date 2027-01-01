package dev.kalle.aichat

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.view.MotionEvent
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap

internal val LocalFloatingInput = staticCompositionLocalOf<(() -> Unit)?> { null }

@Composable
internal fun rememberPopOut(id: String, controller: NotesController): () -> Unit {
    val activity = LocalActivity.current
    var explain by rememberSaveable(id) { mutableStateOf(false) }
    var opening by rememberSaveable(id) { mutableStateOf(false) }
    fun open() {
        if (activity == null || controller.ui.value.editor != id) return
        opening = true
        FloatingNoteService.open(activity, controller)
    }
    val settings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (activity != null && Settings.canDrawOverlays(activity)) open()
    }
    val error = FloatingNoteService.failure
    LaunchedEffect(opening, FloatingNoteService.visible, error) {
        if (opening && FloatingNoteService.visible) {
            opening = false
            activity?.moveTaskToBack(true)
        } else if (error != null) opening = false
    }
    if (explain || error != null) {
        fun dismiss() {
            explain = false
            FloatingNoteService.failure = null
        }
        AlertDialog(
            onDismissRequest = ::dismiss,
            title = { Text(if (error == null) "Display over other apps".ui() else "Couldn’t open floating note".ui()) },
            text = { Text(error ?: "Select Sir Knote in Android settings, allow display over other apps, then come back.".ui()) },
            confirmButton = {
                TextButton(onClick = {
                    dismiss()
                    if (Settings.canDrawOverlays(activity)) open() else try {
                        settings.launch(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${activity?.packageName}")))
                    } catch (e: RuntimeException) {
                        FloatingNoteService.failure = e.message ?: "Display over other apps".ui()
                    }
                }) { Text(if (error == null) "Open settings".ui() else "Retry".ui()) }
            },
            dismissButton = { TextButton(onClick = ::dismiss) { Text("Cancel".ui()) } }
        )
    }
    return {
        if (Settings.canDrawOverlays(activity)) open() else explain = true
    }
}

@Composable
internal fun FloatingNote(controller: NotesController, edit: () -> Unit, move: (Float, Float) -> Unit,
                          resize: (Float, Float) -> Unit, returnToEditor: () -> Unit, close: () -> Unit) {
    val state by controller.ui.collectAsState()
    val note = state.openNote
    if (note == null) {
        LaunchedEffect(Unit) { close() }
        return
    }
    val context = LocalContext.current
    val iconSize = with(LocalDensity.current) { 22.dp.roundToPx() }
    val icon = remember(context, iconSize) {
        context.applicationInfo.loadIcon(context.packageManager).toBitmap(iconSize, iconSize).asImageBitmap()
    }
    val editor = remember(note.id) { NoteFileEditor(controller, note, context) }
    editor.note = note
    CompositionLocalProvider(LocalNoteFileEditor provides editor, LocalFloatingInput provides edit) {
        Box(Modifier.fillMaxSize().clip(Corner).background(Night).border(1.dp, Line, Corner)) {
            Column(Modifier.fillMaxSize().padding(1.dp)) {
                Box(Modifier.fillMaxWidth().background(Panel)) {
                    // Only the uncovered header receives drags. Title selection and actions win hit testing.
                    Box(Modifier.matchParentSize().windowDrag("Move window".ui(), move))
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Glyph(R.drawable.ic_notes_grip, Modifier.size(36.dp).padding(8.dp), Mint)
                        Box(Modifier.weight(1f)) {
                            NoteTextField(note.title, "Title".ui(), { title ->
                                controller.edit(note.id, "title:${note.id}") { it.copy(title = title) }
                            }, Type.entry.copy(color = Ink),
                                Modifier.widthIn(min = 56.dp).width(IntrinsicSize.Max).padding(end = 6.dp),
                                singleLine = true, fillHeight = false)
                        }
                        WindowAction("Return to app".ui(), returnToEditor) {
                            Image(icon, contentDescription = null, modifier = Modifier.size(22.dp))
                        }
                        WindowAction("Close".ui(), close) {
                            Glyph(R.drawable.ic_close, Modifier.size(28.dp))
                        }
                    }
                }
                state.error?.let { Text(it.messageText(), style = Type.tiny, color = Danger, maxLines = 2) }
                // Independent scroll and focus, same rows, controller, undo history and save queue.
                NoteEditorContents(note, state.copy(match = null, focusNew = null, tagsRequest = null),
                    controller, task = {}, complete = null)
            }
            Canvas(Modifier.align(Alignment.BottomEnd).size(32.dp).windowDrag("Resize window".ui(), resize)) {
                val edge = 6.dp.toPx()
                for (length in listOf(7.dp.toPx(), 13.dp.toPx())) {
                    drawLine(Mint, Offset(size.width - edge - length, size.height - edge),
                        Offset(size.width - edge, size.height - edge - length), 1.5.dp.toPx())
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WindowAction(label: String, action: () -> Unit, content: @Composable () -> Unit) {
    TooltipBox(positionProvider = TooltipDefaults.rememberTooltipPositionProvider(),
        tooltip = { PlainTooltip { Text(label) } }, state = rememberTooltipState()) {
        Box(Modifier.size(44.dp, 36.dp).clickable(role = Role.Button, onClick = action)
            .semantics { contentDescription = label }, contentAlignment = Alignment.Center) { content() }
    }
}

// Screen coordinates remain stable as WindowManager moves the view under the pointer.
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun Modifier.windowDrag(label: String, drag: (Float, Float) -> Unit): Modifier {
    val last = remember { FloatArray(2) }
    return semantics { contentDescription = label }.pointerInteropFilter { event ->
        if (event.actionMasked == MotionEvent.ACTION_MOVE) drag(event.rawX - last[0], event.rawY - last[1])
        last[0] = event.rawX
        last[1] = event.rawY
        true
    }
}
