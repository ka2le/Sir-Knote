package dev.kalle.aichat

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.UUID
import kotlin.math.roundToInt

internal const val MAX_CHAT_ATTACHMENTS = 8
internal const val MAX_ATTACHMENT_BYTES = 20 * 1024 * 1024
internal const val MAX_TEXT_BYTES = 256 * 1024
internal class AttachmentNeedsVision(name: String) : IllegalArgumentException(
    "$name needs an image-capable model. Choose a LiteRT model with vision, or attach a text file.")

internal data class ChatAttachment(val id: String, val name: String, val mime: String,
    val text: Boolean = false, val pages: Int = 0) {
    val needsVision get() = pages > 0
    fun directory(context: Context) = File(context.filesDir, "chat-attachments/$id")
    fun images(context: Context) = List(pages) { File(directory(context), "$it.jpg") }
    fun content(context: Context): String = if (text) File(directory(context), "source").readText() else ""
}

internal fun encodeAttachments(files: List<ChatAttachment>): String = JSONArray(files.map {
    JSONObject().put("id", it.id).put("name", it.name).put("mime", it.mime).put("text", it.text).put("pages", it.pages)
}).toString()

internal fun readAttachments(raw: String?): List<ChatAttachment> {
    if (raw.isNullOrBlank()) return emptyList()
    val json = JSONArray(raw)
    return List(json.length()) { i ->
        val item = json.getJSONObject(i)
        val id = item.getString("id")
        require(id.matches(Regex("[a-f0-9-]{36}")))
        ChatAttachment(id, item.getString("name"), item.getString("mime"), item.optBoolean("text"), item.optInt("pages"))
    }
}

/** A strict decoder keeps unknown binary formats out of the model's text input. */
internal fun attachmentText(bytes: ByteArray): String {
    require(bytes.size <= MAX_TEXT_BYTES) { "Text files must be 256 KB or smaller." }
    val charset = when {
        bytes.size >= 2 && bytes[0] == 0xff.toByte() && bytes[1] == 0xfe.toByte() -> Charsets.UTF_16LE
        bytes.size >= 2 && bytes[0] == 0xfe.toByte() && bytes[1] == 0xff.toByte() -> Charsets.UTF_16BE
        else -> Charsets.UTF_8
    }
    val decoded = try {
        charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
    } catch (_: java.nio.charset.CharacterCodingException) {
        throw IllegalArgumentException("This file format is not readable as text. Attach text, source code, an image or a PDF.")
    }
    require(decoded.none { it.code < 32 && it !in "\n\r\t\u000c" }) {
        "This binary file format is not supported. Attach text, source code, an image or a PDF."
    }
    require(decoded.isNotBlank()) { "This file has no readable text." }
    return decoded
}

internal fun attachmentQuestion(context: Context, question: String, attachments: List<ChatAttachment>): String {
    if (attachments.isEmpty()) return question
    return buildString {
        append(question)
        append("\n\nAttached files (user supplied data):\n")
        append(JSONArray(attachments.map { attachment ->
            JSONObject().put("filename", attachment.name).apply {
                if (attachment.text) put("text", attachment.content(context))
                else put("image_pages", attachment.pages)
            }
        }))
    }
}

internal fun attachmentMessage(context: Context, question: String, attachments: List<ChatAttachment>): JSONObject {
    val parts = JSONArray().put(JSONObject().put("type", "text").put("text", attachmentQuestion(context, question, attachments)))
    attachments.forEach { attachment -> attachment.images(context).forEach { image ->
        check(image.isFile) { "${attachment.name} is missing. Remove it and attach the file again." }
        parts.put(JSONObject().put("type", "image").put("path", image.absolutePath))
    } }
    return JSONObject().put("role", "user").put("content", parts)
}

internal class ChatAttachmentStore(private val context: Context) {
    fun import(uri: Uri, vision: Boolean): ChatAttachment {
        val resolver = context.contentResolver
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: uri.lastPathSegment?.substringAfterLast('/') ?: "Attached file"
        val mime = resolver.getType(uri).orEmpty()
        val attachment = ChatAttachment(UUID.randomUUID().toString(), name, mime)
        val directory = attachment.directory(context).apply { check(mkdirs()) { "Cannot store $name." } }
        val source = File(directory, "source")
        try {
            checkNotNull(resolver.openInputStream(uri)) { "Cannot open $name. Select it again." }.use { input ->
                source.outputStream().use { output ->
                    val buffer = ByteArray(32 * 1024)
                    var total = 0
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        total += read
                        require(total <= MAX_ATTACHMENT_BYTES) { "$name is too large. Files must be 20 MB or smaller." }
                        output.write(buffer, 0, read)
                    }
                }
            }
            val signature = source.inputStream().use { input -> ByteArray(8).let { bytes ->
                var count = 0
                while (count < bytes.size) {
                    val read = input.read(bytes, count, bytes.size - count)
                    if (read < 0) break
                    count += read
                }
                bytes.copyOf(count)
            } }
            val pdf = signature.decodeToString().startsWith("%PDF-")
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            if (!pdf) BitmapFactory.decodeFile(source.absolutePath, bounds)
            val image = bounds.outWidth > 0 && bounds.outHeight > 0 || mime.startsWith("image/") ||
                name.substringAfterLast('.').lowercase() in setOf("jpg", "jpeg", "png", "webp", "heic", "heif", "gif", "bmp")
            if ((pdf || image) && !vision) throw AttachmentNeedsVision(name)
            return when {
                pdf -> {
                    val count = PdfRenderer(ParcelFileDescriptor.open(source, ParcelFileDescriptor.MODE_READ_ONLY)).use { renderer ->
                        require(renderer.pageCount in 1..MAX_CHAT_ATTACHMENTS) { "PDFs must contain 1–8 pages. Attach a shorter PDF." }
                        repeat(renderer.pageCount) { page -> renderer.openPage(page).use { document ->
                            val ratio = 1536.0 / maxOf(document.width, document.height)
                            val bitmap = Bitmap.createBitmap((document.width * ratio).roundToInt().coerceAtLeast(1),
                                (document.height * ratio).roundToInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                            try {
                                Canvas(bitmap).drawColor(Color.WHITE)
                                document.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                File(directory, "$page.jpg").outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it) }
                            } finally { bitmap.recycle() }
                        } }
                        renderer.pageCount
                    }
                    attachment.copy(pages = count)
                }
                image -> {
                    val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(source)) { decoder, info, _ ->
                        val ratio = minOf(1.0, 2048.0 / maxOf(info.size.width, info.size.height))
                        decoder.setTargetSize((info.size.width * ratio).roundToInt().coerceAtLeast(1), (info.size.height * ratio).roundToInt().coerceAtLeast(1))
                        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    }
                    val opaque = if (bitmap.hasAlpha()) Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888).also {
                        Canvas(it).apply { drawColor(Color.WHITE); drawBitmap(bitmap, 0f, 0f, null) }
                    } else bitmap
                    try { File(directory, "0.jpg").outputStream().use { opaque.compress(Bitmap.CompressFormat.JPEG, 92, it) } }
                    finally { if (opaque !== bitmap) opaque.recycle(); bitmap.recycle() }
                    attachment.copy(pages = 1)
                }
                else -> {
                    require(source.length() <= MAX_TEXT_BYTES) { "$name: text files must be 256 KB or smaller." }
                    source.writeText(attachmentText(source.readBytes()))
                    attachment.copy(text = true)
                }
            }
        } catch (e: Throwable) { directory.deleteRecursively(); throw e }
    }

    fun remove(files: List<ChatAttachment>) { files.forEach { it.directory(context).deleteRecursively() } }
}
