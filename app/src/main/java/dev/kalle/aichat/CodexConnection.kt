package dev.kalle.aichat

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CodexConnection(vm: ChatViewModel, dismiss: () -> Unit) {
    val state by vm.cloud.state.collectAsStateWithLifecycle()
    val enabled by vm.codex.collectAsStateWithLifecycle()
    val app by vm.ui.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var browserError by remember { mutableStateOf("") }
    fun browse(url: String) {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }.onFailure {
            browserError = "No browser available".ui(); vm.cloud.cancelLogin()
        }
    }
    fun login(client: String?) { vm.cloud.signIn(client, ::browse) }
    ModalBottomSheet(onDismissRequest = dismiss, containerColor = Panel, contentColor = Ink,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        dragHandle = { BottomSheetDefaults.DragHandle(color = Line) }) {
        Column(Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(start = 22.dp, end = 22.dp, bottom = 26.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                SheetTitle("Codex")
                if (state.allowed) Caps("ChatGPT plan or credits".ui(), color = Mint)
            }
            val free = !state.busy && !app.busy
            if (state.signingIn) {
                Text(state.status.messageText(), color = Mint, style = Type.small)
                QuietButton("Cancel sign-in".ui(), action = vm.cloud::cancelLogin)
            } else {
                PrimaryButton(if (state.allowed) "Reauthorize ChatGPT".ui() else "Continue with ChatGPT".ui(), enabled = free) {
                    login(state.retryClient.ifBlank { state.active }.takeIf { it.isNotBlank() })
                }
                if (state.accounts.isNotEmpty()) {
                    Caps("Accounts".ui(), Modifier.padding(top = 10.dp))
                    state.accounts.forEach { account ->
                        Choice(account.label, account.client == state.active, free) { vm.cloud.select(account.client) }
                    }
                    QuietButton("Add account or workspace".ui(), enabled = free) { login(null) }
                }
                if (state.allowed) {
                    Row(Modifier.heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Use Codex".ui(), Modifier.weight(1f), color = Ink, style = Type.small.copy(fontSize = 15.5.sp))
                        Switch(enabled, { vm.setCodexEnabled(it) }, enabled = free && state.modelReady, colors = switchColors())
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Caps("Model".ui(), Modifier.weight(1f))
                        QuietButton("Refresh".ui(), enabled = free) { vm.cloud.refreshModels() }
                    }
                    state.models.forEach { model ->
                        Choice(model.name, model.slug == state.model, free) { vm.cloud.model(model.slug) }
                    }
                    QuietButton("Sign out".ui(), enabled = free, color = Danger) { if (enabled) vm.setCodexEnabled(false); vm.cloud.signOut() }
                }
            }
            if (state.busy) Text(state.status.messageText(), color = Muted, style = Type.small)
            if (state.error.isNotBlank()) Text(state.error.messageText(), color = Danger, style = Type.small)
            if (browserError.isNotBlank()) Text(browserError, color = Danger, style = Type.small)
            QuietButton("Manage usage".ui(), color = Muted) { browse("https://chatgpt.com/settings/usage") }
        }
    }
}

@Composable
private fun Choice(label: String, selected: Boolean, enabled: Boolean, choose: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = choose).heightIn(min = 46.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(7.dp).background(if (selected) Mint else Line, RoundedCornerShape(1.dp)))
        Text(label, Modifier.weight(1f), color = if (selected) Ink else Muted, style = Type.small.copy(fontSize = 15.sp),
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
