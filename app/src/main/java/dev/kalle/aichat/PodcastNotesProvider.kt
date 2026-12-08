package dev.kalle.aichat

import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process
import android.os.ParcelFileDescriptor

/** Only Buds signed with its existing app certificate can access podcast rows. */
class PodcastNotesProvider : ContentProvider() {
    override fun onCreate() = true
    private fun authorize() {
        if (Binder.getCallingUid() != Process.myUid()) {
            val manager = requireNotNull(context).packageManager
            val packages = manager.getPackagesForUid(Binder.getCallingUid()).orEmpty()
            val digest = "8A5506CAAB4957074462957E47F354E925DDB3496E0A9C46757015281C1DFFA8"
                .chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            if ("dev.kalle.podcasts" !in packages || !manager.hasSigningCertificate("dev.kalle.podcasts", digest, PackageManager.CERT_INPUT_SHA256))
                throw SecurityException("Podcast notes are shared only with Buds")
        }
    }
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        authorize()
        val input = extras ?: Bundle()
        require(input.getInt("version", 1) == 1) { "Unsupported podcast notes version" }
        return ReadingNotesRepository.get(requireNotNull(context)).podcastCall(method, input)
    }
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        authorize()
        require(mode == "w" && uri.pathSegments.size == 3 && uri.pathSegments[0] == "clips") { "Use the podcast clip upload interface" }
        val podcast = uri.pathSegments[1]; val comment = uri.pathSegments[2]
        ReadingNotesRepository.get(requireNotNull(context)).requirePodcastComment(podcast, comment)
        return ParcelFileDescriptor.open(NoteFileStore(requireNotNull(context)).incoming(podcast, comment),
            ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE)
    }
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = throw SecurityException("Use the podcast notes interface")
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw SecurityException("Use the podcast notes interface")
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = throw SecurityException("Use the podcast notes interface")
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = throw SecurityException("Use the podcast notes interface")
}
