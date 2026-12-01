package dev.kalle.aichat

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** One atomic encrypted record, excluded from Android backup. Tokens never enter preferences. */
class CloudCredentials(context: Context) {
    private val file = AtomicFile(File(context.noBackupFilesDir,"chatgpt-accounts.enc"))
    private val alias = "sirknote-chatgpt-v1"
    private fun key(): SecretKey {
        val store=KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return (store.getKey(alias,null) as? SecretKey) ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
    fun load(): JSONObject {
        // API 28 AtomicFile can recover its .bak after an interrupted replacement.
        if(!file.baseFile.exists() && !File(file.baseFile.path+".bak").exists()) return JSONObject().put("host","urn:uuid:${UUID.randomUUID()}").put("accounts",JSONArray())
        val bytes=file.openRead().use { it.readBytes() }
        require(bytes.size in 29..1048576) { "Invalid credential storage" }
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE,key(),GCMParameterSpec(128,bytes.copyOfRange(0,12)))
        return JSONObject(String(cipher.doFinal(bytes.copyOfRange(12,bytes.size)),Charsets.UTF_8))
    }
    fun save(json: JSONObject) {
        val cipher=Cipher.getInstance("AES/GCM/NoPadding"); cipher.init(Cipher.ENCRYPT_MODE,key())
        val bytes=cipher.iv+cipher.doFinal(json.toString().toByteArray(Charsets.UTF_8))
        val output=file.startWrite()
        try { output.write(bytes); file.finishWrite(output) } catch(t: Throwable) { file.failWrite(output); throw t }
    }
}
