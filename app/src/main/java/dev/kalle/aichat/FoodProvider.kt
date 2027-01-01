package dev.kalle.aichat

import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import kotlinx.coroutines.runBlocking
import org.json.JSONObject

/** No general notes interface. Even other apps signed by the same developer cannot use this provider. */
class FoodProvider : ContentProvider() {
    // The existing phone packages have independent signing histories.
    private val foodSigner = "6b90fe44e363da68951188a4cb530c5ce4e66346c390ef4ec57361cfbd9cc4eb"
        .chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    override fun onCreate() = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val app = requireNotNull(context)
        val uid = Binder.getCallingUid()
        val manager = app.packageManager
        if (callingPackage != "dev.kalle.food" || "dev.kalle.food" !in manager.getPackagesForUid(uid).orEmpty() ||
            !manager.hasSigningCertificate("dev.kalle.food", foodSigner, PackageManager.CERT_INPUT_SHA256))
            throw SecurityException("This interface is for Food App only")
        require(extras != null && extras.getInt("version") == FoodWire.VERSION) { "Unsupported food-list version" }
        val raw = requireNotNull(extras.getString("request"))
        val token = Binder.clearCallingIdentity()
        try {
            val response = if (raw.length > FoodWire.MAX_CHARS) """{"error":"too_large"}"""
                else runBlocking { FoodConnection.get(app).call(app, method, JSONObject(raw)) }
            return Bundle().apply {
                putInt("version", FoodWire.VERSION)
                putString("response", response)
            }
        } finally { Binder.restoreCallingIdentity(token) }
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = denied()
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = denied()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = denied()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = denied()
    private fun denied(): Nothing = throw SecurityException("Use the food-list interface")
}
