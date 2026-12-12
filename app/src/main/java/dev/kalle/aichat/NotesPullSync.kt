package dev.kalle.aichat

import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp

// Only unused downward scroll at the top counts. Row dragging and horizontal browsing never do.
@Composable
internal fun Modifier.notesPullSync(enabled: Boolean, refresh: () -> Unit, hint: (String?) -> Unit): Modifier {
    val onRefresh by rememberUpdatedState(refresh)
    val onHint by rememberUpdatedState(hint)
    val threshold = with(LocalDensity.current) { 144.dp.toPx() }
    val connection = remember(enabled, threshold) {
        object : NestedScrollConnection {
            var distance = 0f
            fun update(value: Float) {
                distance = value
                onHint(when { value >= threshold -> "Release to sync".ui(); value > 0 -> "Pull to sync".ui(); else -> null })
            }
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (!enabled || source != NestedScrollSource.UserInput || distance == 0f || available.y >= 0) return Offset.Zero
                val consumed = maxOf(available.y, -distance)
                update(distance + consumed)
                return Offset(0f, consumed)
            }
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (!enabled || source != NestedScrollSource.UserInput || available.y <= 0) return Offset.Zero
                update((distance + available.y).coerceAtMost(threshold * 1.5f))
                return Offset(0f, available.y)
            }
            override suspend fun onPreFling(available: Velocity): Velocity {
                val pulled = distance > 0
                val refresh = enabled && distance >= threshold
                update(0f)
                if (refresh) onRefresh()
                return if (pulled) available else Velocity.Zero
            }
        }
    }
    LaunchedEffect(enabled) { onHint(null) }
    return nestedScroll(connection)
}
