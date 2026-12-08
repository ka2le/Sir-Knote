package dev.kalle.aichat

import org.junit.Assert.*
import org.junit.Test

class ChatAttachmentsTest {
    @Test fun attachmentMetadataSurvivesHistoryAndDraftRoundTrip() {
        val files = listOf(
            ChatAttachment("12e45678-e89b-12d3-a456-426614174000", "a long filename 日本語.pdf", "application/pdf", pages = 3),
            ChatAttachment("12e45678-e89b-12d3-a456-426614174001", "notes.txt", "text/plain", text = true))
        assertEquals(files, readAttachments(encodeAttachments(files)))
        assertTrue(readAttachments(null).isEmpty())
        assertTrue(files.first().needsVision)
        assertFalse(files.last().needsVision)
    }

    @Test fun textFilesAcceptUnicodeAndUtf16Bom() {
        assertEquals("Ångström 日本語\n1\t2", attachmentText("Ångström 日本語\n1\t2".toByteArray()))
        assertEquals("hello", attachmentText(byteArrayOf(0xff.toByte(), 0xfe.toByte()) + "hello".toByteArray(Charsets.UTF_16LE)))
    }

    @Test fun binaryInvalidEncodingEmptyAndOversizedFilesAreRejected() {
        listOf(byteArrayOf(0, 1, 2), byteArrayOf(0xc3.toByte(), 0x28), " \n".toByteArray(), ByteArray(MAX_TEXT_BYTES + 1)).forEach {
            assertThrows(IllegalArgumentException::class.java) { attachmentText(it) }
        }
    }

    @Test fun metadataCannotEscapePrivateAttachmentDirectory() {
        assertThrows(IllegalArgumentException::class.java) {
            readAttachments("""[{"id":"../../outside","name":"bad.txt","mime":"text/plain"}]""")
        }
    }

    @Test fun imageConversationChunksProduceVisibleTextAndHonorStop() {
        val stop = StopRequest()
        val outputs = mutableListOf<String>()
        val stream = LiteMessageStream(stop, outputs::add)
        stream.onText("""{"role":"assistant","content":[{"type":"text","text":"A red "}]}""".toByteArray())
        stream.onText("""{"role":"assistant","content":[{"type":"text","text":"square."}]}""".toByteArray())
        assertEquals(listOf("A red ", "A red square."), outputs)
        stop.stop()
        assertTrue(stream.isStopped())
    }
}
