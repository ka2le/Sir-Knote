package dev.kalle.aichat

import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process

/** Exposes only the linked list's rows, never the notes database or its metadata. */
class BooksProvider : ContentProvider() {
    override fun onCreate() = true
    private fun authorize() {
        if (Binder.getCallingUid() == Process.myUid()) return
        val manager = requireNotNull(context).packageManager
        val packages = manager.getPackagesForUid(Binder.getCallingUid()).orEmpty()
        val digest = "0EA9999AA96059A4FD19A543B0DC0DA759235772B6F5D0C00D5951C167435C89"
            .chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        if ("dev.kalle.leaf" !in packages || !manager.hasSigningCertificate("dev.kalle.leaf", digest, PackageManager.CERT_INPUT_SHA256))
            throw SecurityException("This book list is shared only with Readwing")
    }
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        authorize()
        val input = extras ?: Bundle()
        require(input.getInt("version", 1) == 1) { "Unsupported book-list connection version" }
        if (method.startsWith("notes")) return ReadingNotesRepository.get(requireNotNull(context)).call(method, input)
        val repository = BooksRepository.get(requireNotNull(context))
        val note = when (method) {
            "read" -> repository.read()
            "connect" -> repository.connect(requireNotNull(input.getString("token")), BooksWire.decode(input.getString("items", "[]")))
            "apply" -> repository.apply(requireNotNull(input.getString("token")),
                BooksWire.decode(input.getString("before", "[]")), BooksWire.decode(input.getString("after", "[]")))
            else -> throw IllegalArgumentException("Unknown book-list operation")
        }
        return Bundle().apply {
            putInt("version", 1); putBoolean("exists", note != null); putLong("revision", note?.revision ?: 0)
            putString("items", BooksWire.encode(note?.rows().orEmpty().filter { it.text.isNotBlank() || it.meta.isNotEmpty() }))
        }
    }
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = throw SecurityException("Use the books interface")
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw SecurityException("Use the books interface")
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = throw SecurityException("Use the books interface")
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = throw SecurityException("Use the books interface")
}
