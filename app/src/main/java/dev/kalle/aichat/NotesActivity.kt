package dev.kalle.aichat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

internal data class NotesActivity(
    val message: String, val busy: Boolean = false, val failed: Boolean = false,
    val noteId: String? = null, val stamp: Long = System.nanoTime(),
    val repair: NoteRepair? = null, val detail: String? = null, val routeId: String? = null,
)

// Detailed Keep diagnostics remain in its manager; the editor shares one small status area.
internal fun shortActivityError(message: String, keep: Boolean = false): String {
    val text = message.lowercase()
    return when {
        listOf("authentication", "unauthorized", "token", "bad_auth", "sign-in", "credentials").any { it in text } ->
            if (keep) "Invalid Keep token" else "Sign in again"
        "429" in text || "limiting" in text || "rate limit" in text || "rate_limited" in text -> "Too many requests"
        "timeout" in text || "timed out" in text -> "Request timed out"
        "conflict" in text -> "Review Keep conflict"
        "choose a model" in text -> "Choose a model"
        !keep && "store-order" in text -> "Choose store order"
        "changed while" in text || "changed. run" in text -> "Changed; try again"
        "cut off" in text || "finish" in text -> "Reply cut off"
        "match" in text || "omitted" in text || "model returned" in text || "expected" in text -> "Invalid model reply"
        "model file" in text || "model unavailable" in text -> "Model unavailable"
        keep && ("missing" in text || "unavailable" in text) -> "Keep entry unavailable"
        else -> if (keep) "Failed to fetch" else "Action failed"
    }
}

@Composable
internal fun visibleNotesActivity(activity: NotesActivity?): NotesActivity? {
    fun remaining() = 5_000L - (System.nanoTime() - (activity?.stamp ?: 0L)) / 1_000_000L
    var visible by remember(activity) { mutableStateOf(activity?.takeIf { it.busy || it.failed || remaining() > 0 }) }
    LaunchedEffect(activity) {
        if (activity != null && !activity.busy && !activity.failed) { delay(remaining().coerceAtLeast(0)); visible = null }
    }
    return visible
}

@Composable
internal fun NotesActivityIndicator(activity: NotesActivity?, modifier: Modifier = Modifier, repair: ((NoteRepair) -> Unit)? = null) {
    var details by remember(activity) { mutableStateOf(false) }
    Box(modifier.heightIn(min = 48.dp).semantics { liveRegion = LiveRegionMode.Polite }, contentAlignment = Alignment.Center) {
        if (activity?.busy == true) CircularProgressIndicator(
            Modifier.size(18.dp).semantics { contentDescription = activity.message.messageText() }, color = Mint, strokeWidth = 1.5.dp)
        else if (activity != null) Row(verticalAlignment = Alignment.CenterVertically) {
            Text(activity.message.messageText(), Modifier.weight(1f, fill = false).then(if (activity.failed) Modifier.clickable(onClickLabel = "Error details".ui()) { details = true } else Modifier)
                .padding(horizontal = 4.dp), style = Type.tiny, color = if (activity.failed) Danger else Muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (activity.repair != null && repair != null) Tool(R.drawable.ic_open_link, activity.repair.label.ui(), tint = Danger) { repair(activity.repair) }
        }
    }
    if (details && activity != null) AlertDialog(onDismissRequest = { details = false }, containerColor = Panel,
        title = { Text(activity.message.messageText()) }, text = { Text(activity.detail?.messageText() ?: activity.message.messageText()) },
        confirmButton = { QuietButton("Close".ui()) { details = false } })
}
