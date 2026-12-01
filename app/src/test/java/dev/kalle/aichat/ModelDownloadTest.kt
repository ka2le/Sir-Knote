package dev.kalle.aichat

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.concurrent.CancellationException

class ModelDownloadTest {
    private val data = "GGUF model fixture".toByteArray()
    private val expected = modelCatalog.first().copy(size = data.size.toLong(),
        sha256 = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) })

    @Test fun completeDownloadChecksContentAndReportsAllBytes() {
        val output = ByteArrayOutputStream()
        var progress = 0L
        copyModelDownload(data.inputStream(), output, expected, {}, { progress = it })
        assertArrayEquals(data, output.toByteArray())
        assertEquals(expected.size, progress)
    }

    @Test fun truncatedOversizedAndWrongContentCannotComplete() {
        listOf(data.copyOf(data.size - 1), data + 42.toByte(), data.copyOf().apply { this[0] = 0 }).forEach { body ->
            assertThrows(IllegalArgumentException::class.java) {
                copyModelDownload(body.inputStream(), ByteArrayOutputStream(), expected, {}, {})
            }
        }
    }

    @Test fun cancellationStopsBeforeWritingAndBeforeVerification() {
        val output = ByteArrayOutputStream()
        assertThrows(CancellationException::class.java) {
            copyModelDownload(data.inputStream(), output, expected, { throw CancellationException() }, {})
        }
        assertEquals(0, output.size())
        var cancel = false
        assertThrows(CancellationException::class.java) {
            copyModelDownload(data.inputStream(), output, expected, { if (cancel) throw CancellationException() }, { cancel = true })
        }
    }

    @Test fun catalogHasPinnedIndependentQ8AndQatCompanions() {
        assertEquals(modelCatalog.size, modelCatalog.map { it.id }.distinct().size)
        modelCatalog.forEach { model ->
            assertTrue(model.url.startsWith("https://huggingface.co/"))
            assertTrue(model.revision.matches(Regex("[a-f0-9]{40}")))
            assertTrue(model.sha256.matches(Regex("[a-f0-9]{64}")))
            assertTrue(model.size > 0)
            assertEquals(model.draft, isModelCompanion(model.filename))
            model.companion?.let { id -> assertTrue(modelCatalog.single { it.id == id }.draft) }
        }
        assertNotEquals(modelCatalog.single { it.id == "e4b-q8" }.companion, modelCatalog.single { it.id == "e4b-qat" }.companion)
    }
}
