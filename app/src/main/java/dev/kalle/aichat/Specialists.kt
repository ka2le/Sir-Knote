package dev.kalle.aichat

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract as Docs
import java.io.File
import java.security.MessageDigest

internal data class SpecialistPackage(val name: String, val size: Long, val sha: String, val graphBytes: Long,
                                      val textEnd: Long, val adapterBytes: Int, val indexBytes: Int, val small: Boolean)
// Keep the previous single-file releases usable during and after a package update.
// Only the drafter differs. Adapter offsets and the direct KV graph are unchanged.
internal const val E2B_ORIGINAL_PACKAGE_SHA = "41c56144871e54b90d80cf8755b249d04f29ee955c96cf1c191a7a1e8292bf67"
internal const val E4B_ORIGINAL_PACKAGE_SHA = "7b955e340d370a994ddd3528ed421b9e6e6065c12e20eb40419ccaff5378b7d3"
internal fun SpecialistPackage.acceptsHash(hash: String) = hash == sha ||
    (name == "notes-assistant-gemma-4-E2B-v2-package.litertlm" && hash == E2B_ORIGINAL_PACKAGE_SHA) ||
    (name == "notes-assistant-gemma-4-E4B-v2-package.litertlm" && hash == E4B_ORIGINAL_PACKAGE_SHA)

internal fun specialistPackage(name: String) = specialistPackages.singleOrNull { it.name.equals(name, true) }

internal enum class Specialist(val suffix: String, val limit: Int) {
    SORT("sort", 160), TAGS("tags", 64), REPAIR("repair", 8);

    // Stable package order, independent of enum order.
    val slot get() = when (this) { SORT -> 0; TAGS -> 1; REPAIR -> 2 }

    companion object {
        fun select(mode: PromptMode, system: String): Specialist? = when {
            mode == PromptMode.SORT && system.startsWith(ShoppingSort.INSERT_RULE) -> REPAIR
            mode == PromptMode.SORT && system.startsWith(ShoppingSort.SORT_RULE) -> SORT
            mode == PromptMode.TAGS && system.startsWith(CompactTags.RULE + "\n") -> TAGS
            else -> null
        }
    }
}

/** Verify the whole release, then materialize just the three small runtime adapter files. */
internal fun loadSpecialists(context: Context, model: ModelFile, graph: ModelAccess, stop: StopRequest,
                             status: (String) -> Unit): Map<Specialist, String> {
    if (!isSpecialistBundle(model.name)) return emptyMap()
    val pack = specialistPackage(model.name)
    val stem = model.name.replace("-package.litertlm", "-finetune.litertlm", true).substringBeforeLast('.')
    fun verify(input: java.io.InputStream, name: String) {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(512 * 1024)
        while (true) {
            stop.check()
            val count = input.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
        }
        val hash = digest.digest().hexDigest()
        val verified = specialistPackage(name)?.acceptsHash(hash) ?: (specialistHashes[name.lowercase()] == hash)
        check(verified) { "Incorrect or incomplete Notes Assistant file: $name" }
    }
    status("Verifying Notes Assistant…")
    graph.readAt { verify(it, model.name) }
    val directory = File(context.cacheDir, "notes-assistant").apply { mkdirs() }
    return Specialist.entries.associateWith { task ->
        val name = "$stem-" + task.suffix + ".tflite"
        val file = File(directory, specialistHashes.getValue(name.lowercase()) + ".tflite")
        if (!file.exists()) {
            val uri = model.uri
            val sibling = if (pack != null) null else if (uri.scheme == "file") {
                Uri.fromFile(File(File(checkNotNull(uri.path)).parentFile, name))
            } else {
                require(uri.authority == "com.android.externalstorage.documents" && Docs.isTreeUri(uri)) {
                    "Select the folder containing the Notes Assistant model and adapters."
                }
                val id = Docs.getDocumentId(uri)
                check(id.endsWith(model.name))
                Docs.buildDocumentUriUsingTree(uri, id.dropLast(model.name.length) + name)
            }
            val temp = File.createTempFile("adapter", ".partial", directory)
            try {
                fun extract(input: java.io.InputStream) {
                    temp.outputStream().use { out ->
                        val buffer = ByteArray(256 * 1024)
                        var left = pack?.adapterBytes ?: (64 * 1024 * 1024)
                        while (left > 0) {
                            stop.check()
                            val n = input.read(buffer, 0, minOf(buffer.size, left))
                            if (n < 0) break
                            out.write(buffer, 0, n)
                            left -= n
                        }
                        if (pack != null) check(left == 0) { "Incomplete adapter: $name" }
                    }
                }
                if (pack != null) graph.readAt(pack.graphBytes + task.slot * pack.adapterBytes, ::extract)
                else checkNotNull(context.contentResolver.openInputStream(checkNotNull(sibling))).use(::extract)
                temp.inputStream().use { verify(it, name) }
                check(temp.renameTo(file)) { "Could not cache $name" }
            } finally { temp.delete() }
        } else file.inputStream().use { verify(it, name) }
        file.absolutePath
    }
}
