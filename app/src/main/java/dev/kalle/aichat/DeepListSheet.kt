package dev.kalle.aichat

import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.JSONException

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DeepListSheet(note: Note, controller: NotesController, copying: Boolean, dismiss: () -> Unit) {
    val context = LocalContext.current
    val clipboard = context.getSystemService(ClipboardManager::class.java)
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf("") }
    var plan by remember { mutableStateOf<DeepPastePlan?>(null) }
    var pendingFile by remember { mutableStateOf<String?>(null) }
    var working by remember { mutableStateOf(false) }
    fun done(label: String) {
        Toast.makeText(context, label, Toast.LENGTH_SHORT).show()
        dismiss()
    }
    suspend fun attempt(task: suspend () -> Unit) {
        working = true
        error = ""
        try { task() }
        catch (e: CancellationException) { throw e }
        catch (_: JSONException) { error = "Invalid JSON. Copy the full list object again." }
        catch (e: Exception) { error = e.localizedMessage?.take(220) ?: "Could not transfer this list." }
        catch (_: StackOverflowError) { error = "JSON is nested too deeply." }
        finally { working = false }
    }
    fun copyText(text: String, count: Int) {
        pendingFile = text
        require(text.length <= 340000) { "Too large for the clipboard. Save the JSON file or copy just the current list." }
        clipboard.setPrimaryClip(ClipData.newPlainText(note.heading, text))
        done(if (count > 0) "List copied with $count saved versions" else "List copied")
    }
    suspend fun review(raw: String) {
        plan = withContext(Dispatchers.Default) { note.previewDeepPaste(raw) }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch { attempt {
            val text = withContext(Dispatchers.IO) {
                val input = context.contentResolver.openInputStream(uri) ?: error("Cannot open this file.")
                input.bufferedReader().use { reader ->
                    val buffer = CharArray(8192)
                    buildString {
                        while (true) {
                            val count = reader.read(buffer)
                            if (count < 0) break
                            require(length + count <= DEEP_LIMIT) { "File too large. Paste a smaller list." }
                            append(buffer, 0, count)
                        }
                    }
                }
            }
            review(text)
        } }
    }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) scope.launch { attempt {
            val text = pendingFile ?: error("Copy the list again.")
            withContext(Dispatchers.IO) {
                val output = context.contentResolver.openOutputStream(uri, "wt") ?: error("Cannot save this file.")
                output.bufferedWriter().use { it.write(text) }
            }
            done("List saved")
        } }
    }
    LaunchedEffect(Unit) {
        attempt {
            if (copying) {
                val versions = controller.versions(note.id).filter { it.note.supportsDeepList }
                val data = withContext(Dispatchers.Default) { note.deepCopy(versions) }
                check(controller.ui.value.openNote == note) { "List changed. Copy it again." }
                copyText(data, versions.size)
            } else {
                val raw = clipboard.primaryClip?.getItemAt(0)?.text?.toString()
                require(!raw.isNullOrBlank()) { "Use Deep Copy on a list or open a JSON file." }
                review(raw)
            }
        }
    }

    if (copying && error.isBlank() && pendingFile == null) return
    ModalBottomSheet(onDismissRequest = dismiss, containerColor = Panel, contentColor = Ink,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        dragHandle = { BottomSheetDefaults.DragHandle(color = Line) }) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SheetTitle(if (copying) "Deep Copy" else "Deep Paste")
            val preview = plan
            if (working) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Mint)
            if (error.isNotBlank()) Text(error, style = Type.small, color = Danger)
            if (copying && !working) {
                if (pendingFile != null) PrimaryButton("Save JSON file") { save.launch("Sir-Knote-list.json") }
                MenuAction("Copy without history", color = Mint) {
                    scope.launch { attempt { copyText(withContext(Dispatchers.Default) { note.deepCopy(emptyList()) }, 0) } }
                }
            }
            if (preview != null && !working) {
                val result = preview.after
                Text(result.heading, style = Type.body, color = Ink)
                Text("${result.items.count { it.section }} sections · ${preview.added} new · ${preview.updated} edited",
                    style = Type.small, color = Muted)
                Text("Omitted entries stay. Saved versions are for reference only.", style = Type.small, color = Muted)
                if (preview.foodDetails) Text("Use Food App to import recipes and suggestion history. Only list rows transfer here.",
                    style = Type.small, color = Mint)
                if (preview.before == result) Text("List already up to date.", style = Type.small, color = Mint)
                else if (preview.before != note) Text("List changed. Open Deep Paste again.", style = Type.small, color = Danger)
                else PrimaryButton("Apply to list") {
                    if (controller.ui.value.openNote != preview.before) error = "List changed. Open Deep Paste again."
                    else {
                        controller.checkpointVersions()
                        controller.undoable(note.id, "List pasted") { result }
                        controller.checkpointVersions()
                        dismiss()
                    }
                }
                var all by remember(preview) { mutableStateOf(false) }
                val diff = preview.differences
                for (line in diff.take(if (all) 300 else 8)) Text(
                    (if (line.change > 0) "+ " else "− ") + line.text, style = Type.small,
                    color = if (line.change > 0) Mint else Danger)
                if (diff.size > 8) MenuAction(if (all) "Show less" else "Show ${minOf(diff.size, 300)} changes") { all = !all }
            }
            if (!copying && !working) MenuAction("Open JSON file", color = Mint) {
                open.launch(arrayOf("application/json", "text/*", "application/octet-stream"))
            }
            MenuAction("Cancel", action = dismiss)
        }
    }
}
