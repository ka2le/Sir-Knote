package dev.kalle.aichat

import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import kotlinx.coroutines.flow.first

// Keep LazyListState's own restoration. Only a movement from the top while typing
// can qualify for correction on the next visit. Unknown movements disqualify it.
internal class NotePageScroll(val previous: Int = 0) {
    private var automatic: Int? = 0

    fun keepPosition() { automatic = null }

    fun movedTo(offset: Int, typing: Boolean) {
        if (automatic == null || offset == automatic) return
        automatic = offset.takeIf { typing && it >= 0 }
    }

    fun save(offset: Int) = automatic?.takeIf { it > 0 && it == offset }

    fun canReveal(offset: Int, header: Int, body: Int, available: Int): Boolean =
        automatic != null && previous > 0 && previous == offset &&
            header > 0 && body > 0 && header + body <= available
}

private val LazyListState.headerOffset: Int
    get() = if (firstVisibleItemIndex == 0) firstVisibleItemScrollOffset else -1

@Composable
internal fun notePageScroll(note: Note, state: NotesUi, controller: NotesController, list: LazyListState): Modifier {
    val page = LocalPageFocus.current ?: return Modifier
    val normalVisit = remember(page) {
        page.restored == null && state.match == null && state.tagsRequest == null && note.noteType == NoteType.TEXT
    }
    // Consume the per-note marker even on a search visit so it cannot survive a different destination.
    val movement = rememberSaveable(saver = Saver<NotePageScroll, Int>(
        // A trip back to the overview, never a keyboard/selection restore during recreation.
        save = { if (controller.ui.value.editor == null) it.save(list.headerOffset) else null },
        restore = { NotePageScroll(it) }
    )) { NotePageScroll() }
    if (!normalVisit || state.match != null || note.files.isNotEmpty() || note.photos.isNotEmpty() || note.id in state.failed) {
        SideEffect { movement.keepPosition() }
        return Modifier
    }
    val density = LocalDensity.current
    val ime = WindowInsets.ime
    val accessibility = LocalContext.current.getSystemService(AccessibilityManager::class.java)
    LaunchedEffect(movement) {
        list.interactionSource.interactions.collect { if (it is DragInteraction.Start) movement.keepPosition() }
    }
    LaunchedEffect(movement) {
        if (movement.previous > 0 && state.focusNew == null) {
            val height = snapshotFlow { page.textHeight }.first { it > 0 }
            val info = list.layoutInfo
            val header = info.visibleItemsInfo.firstOrNull { it.key == "header" }?.size ?: 0
            if (page.active == null && ime.getBottom(density) == 0 && !list.isScrollInProgress &&
                movement.canReveal(list.headerOffset, header, height, info.viewportEndOffset - info.afterContentPadding)) {
                list.scrollToItem(0)
            }
        }
        if (list.headerOffset != 0) return@LaunchedEffect
        snapshotFlow { list.headerOffset }.collect { offset ->
            // Compose reports both accessibility scrolls and focus relocation as user input.
            movement.movedTo(offset, page.active != null && ime.getBottom(density) > 0 && accessibility?.isEnabled == false)
        }
    }
    return Modifier.onPreviewKeyEvent {
        if (it.key == Key.PageUp || it.key == Key.PageDown) movement.keepPosition()
        false
    }.pointerInput(movement) {
        awaitPointerEventScope {
            while (true) {
                if (awaitPointerEvent(PointerEventPass.Initial).type == PointerEventType.Scroll) movement.keepPosition()
            }
        }
    }
}
