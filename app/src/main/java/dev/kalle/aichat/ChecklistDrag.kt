package dev.kalle.aichat

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import kotlin.math.abs

internal data class DropSlot(val id: String, val after: Boolean)
internal class ChecklistDrag(val editors: ChecklistEditors) {
    var item by mutableStateOf<CheckItem?>(null)
    var fingerY by mutableFloatStateOf(0f)
    var slot by mutableStateOf<DropSlot?>(null)

    fun target(list: LazyListState, items: List<CheckItem>) {
        val source = item ?: return
        val sameSection = items.asSequence().filter { it.checked == source.checked }.map { it.id }.toHashSet()
        val nearest = list.layoutInfo.visibleItemsInfo.filter { (it.key as? String)?.let(editors::row) in sameSection }
            .minByOrNull { abs(fingerY - it.offset - it.size / 2f) } ?: return
        val drop = DropSlot(editors.row(nearest.key as String), fingerY >= nearest.offset + nearest.size / 2f)
        slot = if (source.section) items.sectionDrop(source.id, drop) else drop
    }
    fun clear() { item = null; slot = null }
}

// Observe the handle at the list level so the gesture survives its original row scrolling off-screen.
// Keep the saved order stable until the user releases over a marked insertion point.
@Composable
internal fun Modifier.checklistDrag(note: Note, visibleItems: List<CheckItem>, list: LazyListState, drag: ChecklistDrag, handleWidth: Dp,
                                    move: (String, DropSlot) -> Unit): Modifier {
    val currentItems by rememberUpdatedState(visibleItems)
    val onDrop by rememberUpdatedState(move)
    LaunchedEffect(drag.item?.id, list) {
        if (drag.item == null) return@LaunchedEffect
        var previous = withFrameMillis { it }
        while (true) {
            val frame = withFrameMillis { it }
            val info = list.layoutInfo
            val height = info.viewportEndOffset - info.viewportStartOffset
            val edge = (height * .14f).coerceAtLeast(1f)
            val strength = when {
                drag.fingerY < edge -> -((edge - drag.fingerY) / edge).coerceIn(0f, 1f)
                drag.fingerY > height - edge -> ((drag.fingerY - height + edge) / edge).coerceIn(0f, 1f)
                else -> 0f
            }
            if (strength != 0f) {
                val delta = strength * height * (frame - previous).coerceIn(0, 32) / 1000f
                if (list.scrollBy(delta) != 0f) drag.target(list, currentItems)
            }
            previous = frame
        }
    }
    return pointerInput(note.id, list, handleWidth) {
        val handleEnd = handleWidth.toPx()
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (down.position.x > handleEnd) return@awaitEachGesture
            val row = list.layoutInfo.visibleItemsInfo.find { down.position.y >= it.offset && down.position.y < it.offset + it.size }
            val key = row?.key as? String ?: return@awaitEachGesture
            val id = drag.editors.row(key)
            val source = currentItems.find { it.id == id } ?: return@awaitEachGesture
            down.consume()
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val pointer = event.changes.find { it.id == down.id } ?: break
                    if (pointer.isConsumed || event.changes.count { it.pressed } > 1) break
                    val y = pointer.position.y
                    if (!pointer.pressed) {
                        if (drag.item != null) drag.slot?.let { onDrop(source.id, it) }
                        pointer.consume()
                        break
                    }
                    if (drag.item == null && abs(y - down.position.y) >= viewConfiguration.touchSlop) drag.item = source
                    if (drag.item != null) { drag.fingerY = y; drag.target(list, currentItems) }
                    pointer.consume()
                }
            } finally { drag.clear() }
        }
    }
}
