package dev.kalle.aichat

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.system.Os
import android.system.OsConstants
import java.io.Closeable
import java.io.DataInputStream
import java.io.File

internal data class ModelFile(val uri: Uri, val name: String, val gguf: Boolean,
    val mtp: Boolean = true, val draftUri: Uri? = null, val draftName: String? = null,
    val bundledMtp: Boolean? = null, val draftTokens: Int = DEFAULT_MTP_DRAFT_TOKENS,
    val vision: Boolean = false) {
    val canMtp get() = if (gguf) draftUri != null else bundledMtp == true
    companion object {
        fun select(context: Context, uri: Uri, persist: Boolean = true): ModelFile {
            val resolver = context.contentResolver
            val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            } ?: "Local model"
            val signature = ByteArray(8)
            val stream = checkNotNull(resolver.openInputStream(uri)) { "The selected file could not be opened." }
            DataInputStream(stream).use { it.readFully(signature) }
            val gguf = signature.decodeToString(0, 4) == "GGUF"
            require(gguf || signature.decodeToString() == "LITERTLM") { "Choose a GGUF or LiteRT-LM language model." }
            if (persist && !android.provider.DocumentsContract.isTreeUri(uri))
                resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            val model = ModelFile(uri, name, gguf)
            if (gguf) return model
            return ModelAccess.open(context, model, StopRequest(), {}).use { access ->
                NativeModelFiles.prepare("liblitertlm_jni.so")
                com.google.ai.edge.litertlm.ModelInfo.from(access.file.absolutePath).use { info ->
                    require(info is com.google.ai.edge.litertlm.ModelInfo.Llm) { "Choose a LiteRT-LM language model." }
                    model.copy(bundledMtp = info.hasSpeculativeDecodingSupport(), vision = info.inputModalities().vision &&
                        info.supportedBackends(com.google.ai.edge.litertlm.Modality.VISION).any {
                            it == com.google.ai.edge.litertlm.BackendType.CPU || it == com.google.ai.edge.litertlm.BackendType.GPU
                        })
                }
            }
        }
    }
}

// The link supports native metadata reads. NativeModelFiles routes actual reads
// through fresh authorized descriptors; /proc/self/fd cannot be reopened on all Android versions.
internal class ModelAccess private constructor(val file: File, private val fd: ParcelFileDescriptor?) : Closeable {
    override fun close() {
        NativeModelFiles.forget(file.absolutePath)
        try { file.delete() } finally { fd?.close() }
    }
    companion object {
        private var swept = false
        @Synchronized private fun newPath(context: Context, suffix: String): File {
            val directory = File(context.cacheDir, "model-access").apply { mkdirs() }
            if (!swept) {
                directory.listFiles()?.forEach { it.delete() }
                swept = true
            }
            return File(directory, "${java.util.UUID.randomUUID()}$suffix")
        }
        fun open(context: Context, model: ModelFile, stop: StopRequest, status: (String) -> Unit): ModelAccess {
            val resolver = context.contentResolver
            val suffix = if (model.gguf) ".gguf" else ".litertlm"
            val file = newPath(context, suffix)
            val fd = try { resolver.openFileDescriptor(model.uri, "r") }
                catch (_: java.io.FileNotFoundException) { null }
            if (fd != null) {
                try {
                    Os.lseek(fd.fileDescriptor, 0L, OsConstants.SEEK_SET)
                    check(fd.statSize >= 8) { "The model file is incomplete." }
                    Os.symlink("/proc/self/fd/${fd.fd}", file.absolutePath)
                    NativeModelFiles.register(file.absolutePath, context, model.uri)
                    return ModelAccess(file, fd)
                } catch (_: Exception) {
                    file.delete()
                    fd.close()
                }
            }
            status("Preparing model file…")
            try {
                checkNotNull(resolver.openInputStream(model.uri)).use { input ->
                    file.outputStream().use { output ->
                        val buffer = ByteArray(256 * 1024)
                        while (true) {
                            stop.check()
                            val n = input.read(buffer)
                            if (n < 0) break
                            output.write(buffer, 0, n)
                        }
                    }
                }
                return ModelAccess(file, null)
            } catch (e: Throwable) {
                file.delete()
                throw e
            }
        }
    }
}
