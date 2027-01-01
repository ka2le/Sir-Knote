package dev.kalle.aichat

import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

internal fun ByteArray.prefixDigest() = MessageDigest.getInstance("SHA-256").digest(this)
internal fun ByteArray.hexDigest() = joinToString("") { "%02x".format(it) }

// Single writer under Inference.gate. Never serialize user input, raw tokens or decoded text.
// The tensors can still reveal system instructions. Keep them private and out of backups.
internal class PrefixStore @JvmOverloads constructor(private val directory: File, private val identity: String,
    now: () -> Long = android.os.SystemClock::elapsedRealtime) {
    private class Snapshot(val file: File, val key: ByteArray, val bytes: ByteArray, var dirty: Boolean)
    private var discarded = false
    private val memory = RetainedCache<String, Snapshot>(3, PROMPT_IDLE_MS, now) {
        if (it.dirty && !discarded) persist(it)
    }
    val idleCache: RetainedCache<*, *> get() = memory
    fun close(discard: Boolean = false) {
        discarded = discard
        memory.clear()
    }

    fun get(slot: String, tokens: IntArray, size: Int, report: (String) -> Unit, create: () -> ByteArray): ByteArray {
        require(slot == "TAGS" || slot == "SORT" || slot == "REPAIR")
        require(size in 1..32 * 1024 * 1024)
        val key = "gemma-kv-v1/$identity/$slot/${tokens.joinToString(",")}".encodeToByteArray().prefixDigest()
        val file = File(directory, slot)
        val previous = memory[slot]
        if (previous != null && previous.key.contentEquals(key) && previous.bytes.size == size) {
            report("RAM")
            return previous.bytes
        }
        val saved = try {
            if (file.length() == 64L + size) DataInputStream(file.inputStream().buffered()).use { stream ->
                val id = ByteArray(32).also(stream::readFully)
                if (!id.contentEquals(key)) return@use null
                val digest = ByteArray(32).also(stream::readFully)
                ByteArray(size).also(stream::readFully).takeIf { it.prefixDigest().contentEquals(digest) && stream.read() == -1 }
            } else null
        } catch (_: IOException) { null }
        val value = saved ?: create().also { check(it.size == size) }
        // A new route or catalog supersedes the old snapshot in this task's single slot.
        // Keep the old value intact if creating its replacement failed or was cancelled.
        previous?.dirty = false
        memory.put(slot, Snapshot(file, key, value, dirty = saved == null))
        report(if (saved == null) "built" else "disk")
        return value
    }

    private fun persist(snapshot: Snapshot) {
        val temp = File(directory, snapshot.file.name + ".tmp")
        try {
            directory.mkdirs()
            temp.outputStream().buffered().use { out ->
                out.write(snapshot.key)
                out.write(snapshot.bytes.prefixDigest())
                out.write(snapshot.bytes)
            }
            Files.move(temp.toPath(), snapshot.file.toPath(),
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: IOException) {
            // A full or evicted cache directory must not prevent engine shutdown.
        } finally { temp.delete() }
    }
}
