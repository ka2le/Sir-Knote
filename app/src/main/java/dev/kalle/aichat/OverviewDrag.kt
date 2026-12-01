package dev.kalle.aichat

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import kotlin.math.abs

internal const val PinnedDividerKey = "overview-pinned-divider"

internal class OverviewDrag {
    var source by mutableStateOf<Note?>(null)
    var finger by mutableStateOf(Offset.Zero)
    var grab by mutableStateOf(Offset.Zero)
    var width by mutableIntStateOf(0)
    var slot by mutableStateOf<OverviewDrop?>(null)
    var holding by mutableStateOf(false)

    fun target(grid: LazyGridState, notes: List<Note>) {
        val info = grid.layoutInfo.visibleItemsInfo
        val divider = info.find { it.key == PinnedDividerKey }
        if (divider != null && finger.y >= divider.offset.y && finger.y <= divider.offset.y + divider.size.height) {
            slot = OverviewDrop(null, after = false, pinned = finger.y < divider.offset.y + divider.size.height / 2f)
            return
        }
        val entries = notes.associateBy { it.id }
        val nearest = info.filter { it.key in entries }.minByOrNull {
            // Distance to the tile rectangle, then its centre. This respects uneven grid rows.
            val dx = maxOf(it.offset.x - finger.x, 0f, finger.x - it.offset.x - it.size.width)
            val dy = maxOf(it.offset.y - finger.y, 0f, finger.y - it.offset.y - it.size.height)
            dx * dx + dy * dy + .001f * (abs(finger.x - it.offset.x - it.size.width / 2f) + abs(finger.y - it.offset.y - it.size.height / 2f))
        } ?: return
        val note = entries[nearest.key] ?: return
        val after = when {
            finger.y < nearest.offset.y -> false
            finger.y > nearest.offset.y + nearest.size.height -> true
            else -> finger.x >= nearest.offset.x + nearest.size.width / 2f
        }
        slot = OverviewDrop(note.id, after, note.pinned)
    }

    fun clear() { source = null; slot = null }
}

// Observe at grid level: scrolling the source off screen must not cancel a drag.
@Composable
internal fun Modifier.overviewDrag(grid: LazyGridState, notes: List<Note>, drag: OverviewDrag,
                                   menu: (String?) -> Unit, drop: (String, OverviewDrop) -> Unit): Modifier {
    val currentNotes by rememberUpdatedState(notes)
    val onMenu by rememberUpdatedState(menu)
    val onDrop by rememberUpdatedState(drop)
    LaunchedEffect(drag.source?.id, grid) {
        if (drag.source == null) return@LaunchedEffect
        var previous = withFrameMillis { it }
        while (true) {
            val frame = withFrameMillis { it }
            val height = grid.layoutInfo.viewportSize.height.toFloat()
            val edge = (height * .14f).coerceAtLeast(1f)
            val strength = when {
                drag.finger.y < edge -> -((edge - drag.finger.y) / edge).coerceIn(0f, 1f)
                drag.finger.y > height - edge -> ((drag.finger.y - height + edge) / edge).coerceIn(0f, 1f)
                else -> 0f
            }
            if (strength != 0f && grid.scrollBy(strength * height * (frame - previous).coerceIn(0, 32) / 1000f) != 0f)
                drag.target(grid, currentNotes)
            previous = frame
        }
    }
    return pointerInput(grid) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val tile = grid.layoutInfo.visibleItemsInfo.find {
                down.position.x >= it.offset.x && down.position.x < it.offset.x + it.size.width &&
                    down.position.y >= it.offset.y && down.position.y < it.offset.y + it.size.height
            } ?: return@awaitEachGesture
            val note = currentNotes.find { it.id == tile.key } ?: return@awaitEachGesture
            val held = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
            drag.holding = true
            onMenu(note.id)
            var released = false
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val pointer = event.changes.find { it.id == held.id } ?: break
                    if (pointer.isConsumed || event.changes.count { it.pressed } > 1) { onMenu(null); break }
                    if (!pointer.pressed) {
                        released = true
                        if (drag.source != null) drag.slot?.let { onDrop(note.id, it) }
                        pointer.consume()
                        break
                    }
                    if (drag.source == null && (pointer.position - held.position).getDistance() > viewConfiguration.touchSlop) {
                        onMenu(null)
                        drag.source = note
                        drag.grab = held.position - Offset(tile.offset.x.toFloat(), tile.offset.y.toFloat())
                        drag.width = tile.size.width
                    }
                    if (drag.source != null) { drag.finger = pointer.position; drag.target(grid, currentNotes) }
                    pointer.consume()
                }
            } finally {
                if (!released) onMenu(null)
                drag.holding = false
                drag.clear()
            }
        }
    }
}
