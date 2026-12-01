package dev.kalle.aichat

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ModelLibrarySheet(vm: ChatViewModel, dismiss: () -> Unit, chooseFile: () -> Unit) {
    val library = vm.modelLibrary
    val state by library.state.collectAsStateWithLifecycle()
    val ui by vm.ui.collectAsStateWithLifecycle()
    val selected by vm.selectedLocal.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var linkError by remember { mutableStateOf<String?>(null) }
    val folder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> uri?.let(library::chooseFolder) }
    val defaultFolder = Uri.parse("content://com.android.externalstorage.documents/document/primary%3ADownload")
    val selectFolder = { folder.launch(state.folder ?: defaultFolder) }
    DisposableEffect(state.downloading) {
        val window = (context as? Activity)?.window
        if (state.downloading != null) window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
    fun source(url: String) {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            .onFailure { linkError = "No browser is available to open this source." }
    }
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Panel, contentColor = Ink, dragHandle = { BottomSheetDefaults.DragHandle(color = Line) }) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 22.dp, end = 22.dp, bottom = 28.dp)) {
            SheetTitle("Models")
            TextButton(onClick = chooseFile, enabled = !ui.busy && !state.busy) { Text("Open model file") }
            Caps("SAVED", Modifier.padding(top = 12.dp, bottom = 6.dp))
            if (state.models.isEmpty()) Text("No saved models", color = Muted, style = Type.small, modifier = Modifier.padding(vertical = 12.dp))
            state.models.forEach { model ->
                val active = selected?.uri == model.uri && ui.model?.uri?.scheme != "codex"
                Row(Modifier.fillMaxWidth().clickable(enabled = !ui.busy, role = Role.RadioButton) { vm.chooseSaved(model) }
                    .heightIn(min = 56.dp).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(model.name, color = if (active) Mint else Ink, style = Type.small)
                        Text(if (active) "Selected" else if (model.gguf) "GGUF" else "LiteRT-LM", color = Muted, style = Type.tiny)
                    }
                    RadioButton(active, onClick = null, enabled = !ui.busy)
                }
                if (active) {
                    val capable = model.canMtp
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Multi-token prediction", color = Ink, style = Type.small)
                            Text(when {
                                !model.gguf && capable -> "Bundled drafter"
                                model.draftName != null -> model.draftName
                                model.gguf && modelCatalog.any { it.filename == model.name && it.companion != null } -> "Download its matching companion, then select this model"
                                model.gguf -> "No matching MTP companion"
                                model.bundledMtp == null -> "Select this model to inspect MTP"
                                else -> "Unavailable in this bundle"
                            }, color = Muted, style = Type.tiny)
                        }
                        Switch(capable && model.mtp, onCheckedChange = vm::setMtp, enabled = capable && !ui.busy, colors = switchColors())
                    }
                    if (capable && model.gguf) {
                        var count by remember(model.uri, model.draftTokens) { mutableIntStateOf(model.draftTokens) }
                        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("Draft tokens", Modifier.weight(1f), color = Ink, style = Type.small)
                            Text(count.toString(), color = Mint, style = Type.small)
                        }
                        Slider(count.toFloat(), { count = it.roundToInt() }, enabled = model.mtp && !ui.busy,
                            valueRange = MIN_MTP_DRAFT_TOKENS.toFloat()..MAX_MTP_DRAFT_TOKENS.toFloat(), steps = MAX_MTP_DRAFT_TOKENS - MIN_MTP_DRAFT_TOKENS - 1,
                            onValueChangeFinished = { vm.setMtpDraftTokens(count) },
                            modifier = Modifier.semantics { contentDescription = "MTP draft tokens"; stateDescription = "$count draft tokens" })
                    } else if (capable) {
                        Text("Draft tokens · fixed by LiteRT bundle", color = Muted, style = Type.tiny, modifier = Modifier.padding(bottom = 8.dp))
                    }
                }
                Hairline()
            }
            Caps("DOWNLOAD FOLDER", Modifier.padding(top = 24.dp, bottom = 6.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(selectFolder, enabled = !state.busy, modifier = Modifier.weight(1f)) { Text(state.folderName) }
                TextButton(library::refresh, enabled = state.folder != null && !state.busy) { Text("Scan") }
            }
            if (state.busy) {
                if (state.total > 0) {
                    LinearProgressIndicator(progress = { (state.bytes.toDouble() / state.total).toFloat().coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth(), color = Mint)
                    Text(String.format(Locale.ROOT, "%.2f / %.2f GB", state.bytes / 1e9, state.total / 1e9), color = Muted, style = Type.tiny)
                } else LinearProgressIndicator(Modifier.fillMaxWidth(), color = Mint)
                TextButton(library::cancel) { Text("Cancel") }
            }
            if (state.status.isNotBlank()) Text(state.status, color = Muted, style = Type.tiny)
            (linkError ?: state.error ?: ui.error)?.let { Text(it, color = MaterialTheme.colorScheme.error, style = Type.small, modifier = Modifier.padding(vertical = 8.dp)) }
            Caps("DOWNLOADS", Modifier.padding(top = 24.dp, bottom = 6.dp))
            modelCatalog.forEach { entry ->
                val available = state.files.any { it.name == entry.filename }
                Column(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
                    Text(entry.title, color = Ink, style = Type.small)
                    Text(entry.detail, color = Muted, style = Type.tiny)
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        TextButton({ library.download(entry) }, enabled = state.folder != null && !state.busy && !available) {
                            Text(if (available) "Added" else "Download")
                        }
                        TextButton({ source(entry.page) }, enabled = !state.busy) { Text("Source") }
                    }
                }
                Hairline()
            }
        }
    }
}
