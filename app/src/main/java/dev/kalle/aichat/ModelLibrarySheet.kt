package dev.kalle.aichat

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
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
    val prefixModels by vm.prefixModels.collectAsStateWithLifecycle()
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
            .onFailure { linkError = "No browser is available to open this source.".ui() }
    }
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Panel, contentColor = Ink, dragHandle = { BottomSheetDefaults.DragHandle(color = Line) }) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 22.dp, end = 22.dp, bottom = 28.dp)) {
            SheetTitle("Models".ui())
            SettingsAction("Open model file".ui(), chooseFile, enabled = !ui.busy && !state.busy)
            val models = state.models
            if (models.isNotEmpty()) SettingsSection("Saved".ui())
            models.forEach { model ->
                val active = selected?.uri == model.uri && ui.model?.uri?.scheme != "codex"
                Row(Modifier.fillMaxWidth().selectable(active, enabled = !ui.busy, role = Role.RadioButton) { vm.chooseSaved(model) }
                    .heightIn(min = 52.dp).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(end = 8.dp)) {
                        val packageInfo = specialistPackage(model.name)
                        val label = if (packageInfo == null) model.name
                            else "Notes Assistant · Gemma 4 " + if (packageInfo.small) "E2B" else "E4B"
                        Text(label, color = if (active) Mint else Ink, style = Type.small)
                        val extension = if (model.gguf) ".gguf" else ".litertlm"
                        if (!model.name.endsWith(extension, ignoreCase = true)) {
                            Text(if (model.gguf) "GGUF" else "LiteRT-LM", color = Muted, style = Type.tiny)
                        }
                    }
                    Box(Modifier.width(52.dp), contentAlignment = Alignment.Center) {
                        RadioButton(active, onClick = null, enabled = !ui.busy)
                    }
                }
                if (active) Column(Modifier.padding(start = 16.dp)) {
                    val capable = model.canMtp
                    SettingsSwitch("Multi-token prediction".ui(), capable && model.mtp, vm::setMtp,
                        enabled = capable && !ui.busy, detail = when {
                            !model.gguf && capable -> "Bundled drafter".ui()
                            model.draftName != null -> model.draftName
                            model.gguf && modelCatalog.any { it.filename == model.name && it.companion != null } -> "Download its matching companion, then select this model".ui()
                            model.gguf -> "No matching MTP companion".ui()
                            model.bundledMtp == null -> "Select this model to inspect MTP".ui()
                            else -> "Unavailable in this bundle".ui()
                        })
                    if (capable && model.gguf) {
                        var count by remember(model.uri, model.draftTokens) { mutableIntStateOf(model.draftTokens) }
                        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("Draft tokens".ui(), Modifier.weight(1f), color = Ink, style = Type.small)
                            Text(count.toString(), color = Mint, style = Type.small)
                        }
                        Slider(count.toFloat(), { count = it.roundToInt() }, enabled = model.mtp && !ui.busy,
                            valueRange = MIN_MTP_DRAFT_TOKENS.toFloat()..MAX_MTP_DRAFT_TOKENS.toFloat(), steps = MAX_MTP_DRAFT_TOKENS - MIN_MTP_DRAFT_TOKENS - 1,
                            onValueChangeFinished = { vm.setMtpDraftTokens(count) },
                            modifier = Modifier.semantics { contentDescription = "MTP draft tokens".ui(); stateDescription = ui("@1 draft tokens", count) })
                    } else if (capable) {
                        Text("Draft tokens · fixed by LiteRT bundle".ui(), color = Muted, style = Type.tiny, modifier = Modifier.padding(bottom = 8.dp))
                    }
                    if (model.prefixCandidate) {
                        val key = remember(model.uri) { model.prefixId }
                        SettingsSwitch("Save prompt cache".ui(), key in prefixModels, vm::setDiskPrefix,
                            enabled = !ui.busy, detail = if (supportsDiskMtp(model.name))
                                "Saves prompt prefixes on this device. Sorting can use MTP on CPU. Turn off to clear.".ui()
                            else "Tagging and sorting use CPU without MTP. May be slower. Turn off to clear.".ui())
                    }
                }
                Hairline()
            }
            SettingsSection("Downloads".ui())
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                SettingsAction(if (state.folder == null) "Choose download folder".ui() else "Download folder".ui(),
                    selectFolder, Modifier.weight(1f), enabled = !state.busy, detail = state.folderName.takeIf { state.folder != null }?.let { if (it == "Internal storage" && state.folder?.let { folder -> android.provider.DocumentsContract.getTreeDocumentId(folder).endsWith(":") } == true) it.ui() else it })
                if (state.folder != null) TextButton(library::refresh, enabled = !state.busy) { Text("Scan".ui()) }
            }
            Hairline()
            if (state.busy) {
                if (state.total > 0) {
                    LinearProgressIndicator(progress = { (state.bytes.toDouble() / state.total).toFloat().coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth(), color = Mint)
                    Text(String.format(AppLanguage.locale, "%.2f / %.2f GB", state.bytes / 1e9, state.total / 1e9), color = Muted, style = Type.tiny)
                } else LinearProgressIndicator(Modifier.fillMaxWidth(), color = Mint)
                TextButton(library::cancel) { Text("Cancel".ui()) }
            }
            if (state.status.isNotBlank()) Text(state.status.messageText(), color = Muted, style = Type.tiny)
            (linkError ?: state.error ?: ui.error)?.let { Text(it.messageText(), color = MaterialTheme.colorScheme.error, style = Type.small, modifier = Modifier.padding(vertical = 8.dp)) }
            modelCatalog.forEach { entry ->
                val available = state.files.any { it.name == entry.filename }
                Column(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
                    Text(entry.title.ui(), color = Ink, style = Type.small)
                    Text(entry.detail.ui(), color = Muted, style = Type.tiny)
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        TextButton({ library.download(entry) }, enabled = state.folder != null && !state.busy && !available) {
                            Text(if (available) "Added".ui() else "Download".ui())
                        }
                        TextButton({ source(entry.page) }, enabled = !state.busy) { Text("Source".ui()) }
                    }
                }
                Hairline()
            }
        }
    }
}
