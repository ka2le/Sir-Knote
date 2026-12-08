package dev.kalle.aichat

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

internal class NoteFileStore(private val context: Context) {
    private val directory = File(context.filesDir, "note-files")
    fun file(file: NoteFile) = File(File(directory, file.id), file.name)
    fun import(uri: Uri, insertion: FileInsertion): NoteFile {
        val resolver = context.contentResolver
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: uri.lastPathSegment ?: "file"
        return requireNotNull(resolver.openInputStream(uri)) { "Could not open $name" }.use {
            import(it, name, resolver.getType(uri), insertion)
        }
    }
    fun import(input: InputStream, rawName: String, rawMime: String?, insertion: FileInsertion, id: String = newId()): NoteFile {
        require(id.matches(Regex("[a-fA-F0-9-]{36}")))
        val name = safeFileName(rawName)
        val inferred = MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
        val mime = rawMime?.takeIf { it.isNotBlank() && it != "application/octet-stream" } ?: inferred ?: "application/octet-stream"
        val attached = NoteFile(id, name, mime, insertion.field, insertion.start)
        val target = file(attached)
        check(target.parentFile!!.mkdirs() || target.parentFile!!.isDirectory) { "Could not store $name" }
        val temporary = File(target.parentFile, ".importing")
        try {
            var bytes = 0L
            temporary.outputStream().use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val count = input.read(buffer); if (count < 0) break
                    bytes += count
                    require(bytes <= MAX_BYTES) { "$name is larger than 200 MB" }
                    output.write(buffer, 0, count)
                }
            }
            require(bytes > 0) { "$name is empty" }
            check(temporary.renameTo(target)) { "Could not finish storing $name" }
            return attached.copy(bytes = bytes)
        } catch (e: Throwable) { temporary.delete(); target.delete(); target.parentFile?.delete(); throw e }
    }
    fun incoming(podcast: String, comment: String): File {
        require(podcast.isNotBlank() && podcast.length <= 256 && comment.isNotBlank() && comment.length <= 256)
        val key = MessageDigest.getInstance("SHA-256").digest("$podcast:$comment".toByteArray()).joinToString("") { "%02x".format(it) }
        return File(context.cacheDir, "podcast-clips/$key.part").also { it.parentFile!!.mkdirs() }
    }
    fun remove(file: NoteFile) { file(file).delete(); file(file).parentFile?.delete() }
    companion object {
        const val MAX_BYTES = 200L * 1024 * 1024
        fun safeFileName(raw: String): String {
            var name = raw.substringAfterLast('/').substringAfterLast('\\').filter { it.code >= 32 }.trim().ifBlank { "file" }
            if (name == "." || name == "..") name = "file"
            val extension = name.substringAfterLast('.', "").takeIf { it.length in 1..16 }?.let { ".$it" }.orEmpty()
            if (name.toByteArray().size > 240) {
                var stem = name.removeSuffix(extension)
                while ((stem + extension).toByteArray().size > 240) stem = stem.dropLast(1)
                name = stem + extension
            }
            return name
        }
    }
}
