package dev.kalle.aichat

import androidx.compose.animation.core.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.*
import kotlinx.coroutines.delay

internal enum class KeepPhase { IDLE, SYNCING, SUCCESS, FAILED }
internal data class KeepEntryActivity(val phase: KeepPhase, val error: String? = null, val stamp: Long = System.nanoTime())

@Composable
internal fun KeepIndicator(activity: KeepEntryActivity?, modifier: Modifier = Modifier, open: (() -> Unit)? = null) {
    var success by remember(activity) { mutableStateOf(activity?.phase == KeepPhase.SUCCESS &&
        System.nanoTime() - activity.stamp < 3_000_000_000L) }
    LaunchedEffect(activity) {
        if (success && activity != null) {
            delay((3_000L - (System.nanoTime() - activity.stamp) / 1_000_000L).coerceAtLeast(0))
            success = false
        }
    }
    val busy = activity?.phase == KeepPhase.SYNCING
    val angle = if (busy) {
        val rotation by rememberInfiniteTransition(label = "Keep sync").animateFloat(0f, 360f,
            infiniteRepeatable(tween(1100, easing = LinearEasing)), label = "Keep sync rotation")
        rotation
    } else 0f
    val status = when {
        busy -> "Syncing Google Keep".ui()
        activity?.phase == KeepPhase.FAILED -> activity.error?.messageText() ?: "Google Keep sync failed".ui()
        success -> "Google Keep sync complete".ui()
        else -> "Linked to Google Keep".ui()
    }
    Box(modifier.then(if (open != null) Modifier.clickable(role = Role.Button, onClickLabel = "Open Google Keep".ui(), onClick = open) else Modifier)
        .semantics { contentDescription = "Linked to Google Keep".ui(); stateDescription = status; liveRegion = LiveRegionMode.Polite }) {
        Glyph(R.drawable.ic_keep_sync, Modifier.fillMaxSize().rotate(angle), when {
            activity?.phase == KeepPhase.FAILED -> Danger
            success -> Color(0xFF8FB49A)
            else -> Muted
        })
    }
}
