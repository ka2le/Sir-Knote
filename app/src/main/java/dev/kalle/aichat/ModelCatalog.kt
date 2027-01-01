package dev.kalle.aichat

import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

internal data class ModelDownload(
    val id: String, val title: String, val detail: String, val repo: String, val revision: String,
    val filename: String, val size: Long, val sha256: String, val companion: String? = null,
    val draft: Boolean = false,
) {
    val page get() = "https://huggingface.co/$repo"
    val url get() = "$page/resolve/$revision/$filename?download=true"
}

// Pinned Hugging Face revisions, sizes and LFS SHA-256 metadata checked 2026-11-21; MiniCPM5 checked 2026-12-03.
internal val modelCatalog = listOf(
    ModelDownload("minicpm5-15b-q4-kl", "MiniCPM5 15B A2.5B · Q4_K_L", "10.59 GB · GGUF · 2.5B active parameters",
        "bartowski/MiniCPM5-15B-A2.5B-GGUF", "8af4eab0f09d09d81cfcaaa5b6e6b85be3ee128a",
        "MiniCPM5-15B-A2.5B-Q4_K_L.gguf", 10591204640L, "20d9bdedc560f40a9c9b2489660d289850e82d132604dfa2ad787f050348f913"),
    ModelDownload("e2b-lite", "Gemma 4 E2B · LiteRT", "2.59 GB · CPU / GPU · bundled MTP",
        "litert-community/gemma-4-E2B-it-litert-lm", "2e12bfd869b2962984f97a1f2a26807316d534cc",
        "gemma-4-E2B-it.litertlm", 2588147712L, "181938105e0eefd105961417e8da75903eacda102c4fce9ce90f50b97139a63c"),
    ModelDownload("e4b-lite", "Gemma 4 E4B · LiteRT", "3.66 GB · CPU / GPU · bundled MTP",
        "litert-community/gemma-4-E4B-it-litert-lm", "f254b5ba6e36f7d89cc7892e268e9877bc20f0a0",
        "gemma-4-E4B-it.litertlm", 3659530240L, "0b2a8980ce155fd97673d8e820b4d29d9c7d99b8fa6806f425d969b145bd52e0"),
    ModelDownload("e4b-lite-qat", "Gemma 4 E4B · LiteRT QAT", "3.25 GB · community conversion · text only · no MTP · 4K context",
        "DarrenJiaImbue/gemma-4-E4B-it-qat-litertlm", "a9c6beea02917b453bd60045cb6ee23e14d91535",
        "gemma-4-E4B-it-qat.litertlm", 3254493296L, "39628c0b53c5f2ba47e5ef8804f0a796d8b1780e34d2f4c840fd97d7b3b550d9"),
    ModelDownload("e4b-q8", "Gemma 4 E4B · Q8_0", "8.03 GB · GGUF · optional MTP companion",
        "ggml-org/gemma-4-E4B-it-GGUF", "8903cb408c7df39cde2ed15fac397e6d7be92951",
        "gemma-4-E4B-it-Q8_0.gguf", 8031237344L, "49008e7cc7edadf154c8748904a89ee86eb6905d220aac568f6b7b92ca6aa0c6", "e4b-q8-mtp"),
    ModelDownload("e4b-q8-mtp", "E4B Q8_0 · MTP companion", "98.7 MB · pair with E4B Q8_0",
        "ggml-org/gemma-4-E4B-it-GGUF", "8903cb408c7df39cde2ed15fac397e6d7be92951",
        "mtp-gemma-4-E4B-it-Q8_0.gguf", 98653280L, "f38ae62962657c7a6303c49bbb147e9ae23634e911cfa532fac0818c2e18b665", draft = true),
    ModelDownload("e4b-qat", "Gemma 4 E4B · QAT Q4_0", "5.15 GB · official QAT GGUF",
        "google/gemma-4-E4B-it-qat-q4_0-gguf", "4b4a2c1d584be7264f87aac328a1bc739ce81b6c",
        "gemma-4-E4B_q4_0-it.gguf", 5154941280L, "676c35070db6dbe52f93e9c864ee0fba4eddea94b9c875d9cb10daff453fbaee", "e4b-qat-mtp"),
    ModelDownload("e4b-qat-mtp", "E4B QAT · MTP companion", "98.7 MB · QAT assistant · community conversion",
        "cascade-tech/gemma-4-E4B-it-qat-q4_0-unquantized-assistant-gguf", "3fd2bebe459bbbfc4161c32e91cf4cef4b568b93",
        "gemma-4-E4B-it-qat-assistant-q8_0.gguf", 98671040L, "4216d488258de0b66204f51b662cea2b75c643ebbd874672bdc75236d1003b9f", draft = true),
)

internal const val NOTES_ASSISTANT_E2B = "notes-assistant-gemma-4-E2B-finetune.litertlm"
internal const val NOTES_ASSISTANT_E4B = "notes-assistant-gemma-4-E4B-finetune.litertlm"

internal fun isSpecialistBundle(name: String) = specialistPackage(name) != null ||
    name.equals("notes-assistant-gemma-4-E2B-v2-finetune.litertlm", true) ||
        name.equals("notes-assistant-gemma-4-E4B-v2-finetune.litertlm", true)

private fun isNotesAssistantBundle(name: String) =
    name.equals(NOTES_ASSISTANT_E2B, true) || name.equals(NOTES_ASSISTANT_E4B, true) ||
        isSpecialistBundle(name)

internal fun usesCompactShopping(name: String): Boolean =
    isNotesAssistantBundle(name) || (name.startsWith("willys-v2-") && name.endsWith(".litertlm"))

internal fun isModelCompanion(name: String): Boolean {
    if (isNotesAssistantBundle(name)) return false
    if (name.equals("willys-v2-trained-mtp.litertlm", true) || name.equals("willys-v2-stock-mtp.litertlm", true)) return false
    return name.contains("mtp", true) || name.contains("assistant", true) || name.contains("mmproj", true)
}

/** Never publish a short response, HTML error page, extra data, or corrupt model. */
internal fun copyModelDownload(input: InputStream, output: OutputStream, expected: ModelDownload,
                               check: () -> Unit, progress: (Long) -> Unit) {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(256 * 1024)
    var count = 0L
    while (true) {
        check()
        val n = input.read(buffer)
        if (n < 0) break
        require(count + n <= expected.size) { "Unexpected download size. Retry from the model source." }
        output.write(buffer, 0, n)
        digest.update(buffer, 0, n)
        count += n
        progress(count)
    }
    check()
    require(count == expected.size) { "Incomplete download. Retry to download the complete model." }
    require(digest.digest().joinToString("") { "%02x".format(it) } == expected.sha256) { "Model checksum mismatch. Retry the download." }
}
