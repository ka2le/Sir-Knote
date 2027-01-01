package dev.kalle.aichat

import android.net.Uri
import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import java.io.File

/** Shared upload entry point for notes and chat, each with its own icon. Picking or taking a photo imports it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FileUploadButton(enabled: Boolean = true, images: Boolean = true, icon: Int = R.drawable.ic_upload, iconSize: Dp = 20.dp,
                              beforePick: () -> Unit = {}, upload: (List<Uri>) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val context = LocalContext.current
    var cameraPath by rememberSaveable { mutableStateOf<String?>(null) }
    var cameraError by remember { mutableStateOf<String?>(null) }
    fun photoUri(file: File) = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments(), upload)
    val image = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) upload(listOf(uri))
    }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { saved ->
        val photo = cameraPath?.let(::File)
        cameraPath = null
        if (saved && photo != null && photo.length() > 0) {
            // Importers copy asynchronously. Keep the source until a later capture cleans the cache.
            upload(listOf(photoUri(photo)))
        } else {
            photo?.delete()
            if (saved) cameraError = "The camera did not save a photo. Try Camera again.".ui()
        }
    }
    Box {
        TooltipBox(positionProvider = TooltipDefaults.rememberTooltipPositionProvider(),
            tooltip = { PlainTooltip { Text("Upload files".ui()) } }, state = rememberTooltipState()) {
            Tool(icon, "Upload files".ui(), enabled = enabled, iconSize = iconSize) { menu = true }
        }
        Menu(menu, { menu = false }) {
            if (images) MenuAction("Image".ui()) {
                menu = false; beforePick()
                image.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            }
            MenuAction("File".ui()) { menu = false; beforePick(); files.launch(arrayOf("*/*")) }
            if (images) MenuAction("Camera".ui()) {
                menu = false; beforePick()
                try {
                    val directory = File(context.cacheDir, "camera-uploads").apply {
                        check(mkdirs() || isDirectory) { "Could not prepare photo storage".ui() }
                    }
                    val cutoff = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
                    directory.listFiles()?.filter { it.lastModified() < cutoff }?.forEach { it.delete() }
                    val photo = File.createTempFile("Photo-", ".jpg", directory)
                    cameraPath = photo.absolutePath
                    camera.launch(photoUri(photo))
                } catch (e: Exception) {
                    cameraPath?.let { File(it).delete() }; cameraPath = null
                    cameraError = if (e is ActivityNotFoundException) "No camera app is available. Install or enable a camera app, then try Camera again.".ui()
                        else ui("Could not open the camera. Try Camera again.\n@1", e.localizedMessage.orEmpty())
                }
            }
        }
    }
    cameraError?.let { message ->
        AlertDialog(onDismissRequest = { cameraError = null }, title = { Text("Camera".ui()) },
            text = { Text(message) }, confirmButton = { TextButton(onClick = { cameraError = null }) { Text("OK") } })
    }
}
