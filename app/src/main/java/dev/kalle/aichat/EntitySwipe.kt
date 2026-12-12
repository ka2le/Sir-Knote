package dev.kalle.aichat

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.clearAndSetSemantics
import kotlinx.coroutines.launch
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import kotlin.math.abs

// Freeze browsing order while editing; insert newly created entries at the newer end.
internal fun <T> navigationOrder(previous: List<T>?, latest: List<T>): List<T> {
    if (previous == null) return latest
    val live = latest.toHashSet()
    val known = previous.toHashSet()
    return latest.filterNot { it in known } + previous.filter { it in live }
}

/** A deliberate drag, with no velocity shortcut: pulling back always cancels. */
@Composable
internal fun EntityPager(
    key: Any?, modifier: Modifier = Modifier, enabled: Boolean = true,
    canNavigate: (Boolean) -> Boolean, navigate: (Boolean) -> Unit,
    preview: @Composable (Boolean) -> Unit, content: @Composable () -> Unit,
) {
    val onNavigate by rememberUpdatedState(navigate)
    val canMove by rememberUpdatedState(canNavigate)
    var drag by remember(key) { mutableFloatStateOf(0f) }
    var settling by remember(key) { mutableStateOf(false) }
    var width by remember { mutableIntStateOf(1) }
    val scope = rememberCoroutineScope()
    Box(modifier.clipToBounds().onSizeChanged { width = it.width }.pointerInput(key, enabled) {
        if (!enabled) return@pointerInput
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Final)
            if (settling) return@awaitEachGesture
            var horizontal = false
            var released = false
            try {
                while (true) {
                    // Once claimed, consume before child text fields see further moves.
                    val event = awaitPointerEvent(if (horizontal) PointerEventPass.Main else PointerEventPass.Final)
                    val pointer = event.changes.find { it.id == down.id } ?: break
                    if (event.changes.count { it.pressed } > 1) break
                    val delta = pointer.position - down.position
                    if (!horizontal) {
                        if (pointer.isConsumed) break // code scrolling / list handles
                        if (abs(delta.y) > viewConfiguration.touchSlop && abs(delta.y) >= abs(delta.x)) break
                        if (abs(delta.x) > viewConfiguration.touchSlop && abs(delta.x) > abs(delta.y) * 1.5f) horizontal = true
                    }
                    if (horizontal) {
                        drag = if (canMove(delta.x < 0)) delta.x.coerceIn(-width.toFloat(), width.toFloat()) else delta.x * .12f
                        pointer.consume()
                    }
                    if (!pointer.pressed) { released = true; break }
                }
            } finally {
                val newer = drag < 0
                val commit = released && horizontal && canMove(newer) && abs(drag) >= width * .30f
                if (drag != 0f) {
                    settling = true
                    scope.launch {
                        try {
                            animate(drag, if (commit) (if (newer) -width.toFloat() else width.toFloat()) else 0f,
                                animationSpec = tween(180)) { value, _ -> drag = value }
                            if (commit) onNavigate(newer)
                        } finally { drag = 0f; settling = false }
                    }
                }
            }
        }
    }) {
        if (drag != 0f && canMove(drag < 0)) {
            Box(Modifier.fillMaxSize().graphicsLayer { translationX = drag * .18f }
                .clearAndSetSemantics { }.pointerInput(Unit) {
                    awaitEachGesture { awaitFirstDown(requireUnconsumed = false); do {
                        val event = awaitPointerEvent(); event.changes.forEach { it.consume() }
                    } while (event.changes.any { it.pressed }) }
                }) { preview(drag < 0) }
        }
        Box(Modifier.fillMaxSize().graphicsLayer { translationX = drag; shadowElevation = if (drag == 0f) 0f else 12.dp.toPx() }
            .background(Night)) { content() }
        if (drag != 0f && canMove(drag < 0)) {
            Text(if (abs(drag) >= width * .30f) "Release to open".ui() else "Swipe to open · pull back to cancel".ui(),
                Modifier.align(Alignment.BottomCenter).padding(12.dp).background(Panel).padding(8.dp),
                color = Mint, style = Type.small)
        }
    }
}
