package dev.kalle.aichat

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class ChatAttachmentsTest {
    private val savedFile = ChatAttachment("text", "context.txt", "text/plain", text = true)
    private val savedTurn = Turn(1L, "Question", "<think>hidden</think>Answer", "complete", "Local",
        Metrics(null, null, 2, 3, 10, 20, 30), listOf(savedFile), "Thoughts")

    @Test fun replacementCommitsBeforeUndoAndOnlyOnSuccess() = runTest {
        var stored = savedTurn
        suspend fun attempt(state: String, answer: String, stop: StopRequest = StopRequest()) =
            saveChatReply(savedTurn, state, answer, stop) { stored = savedTurn.copy(answer = answer, model = "Codex") }
        assertNull(attempt("failed", ""))
        assertNull(attempt("stopped", "partial"))
        assertNull(attempt("interrupted", "partial"))
        assertNull(attempt("limit", "partial"))
        assertNull(attempt("complete", " "))
        assertNull(attempt("complete", "late", StopRequest().apply { stop() }))
        assertEquals(savedTurn, stored)
        val undo = attempt("complete", "new")
        assertEquals("new", stored.answer)
        assertEquals(savedTurn, undo)
        assertNull(saveChatReply(null, "stopped", "partial", StopRequest()) {
            stored = stored.copy(answer = "partial")
        })
        assertEquals("partial", stored.answer)
    }

    @Test fun delayedImportsRespectDeletionSwitchingAndCancellation() = runTest {
        for (scenario in listOf("delete", "switch", "cancel")) {
            val pending = DraftImport(1)
            val entered = CompletableDeferred<Unit>()
            val gate = CompletableDeferred<Unit>()
            val removed = mutableListOf<ChatAttachment>()
            val drafts = mutableMapOf<Long?, List<ChatAttachment>>()
            val job = launch {
                pending.run(emptyList(), load = { imported ->
                    imported += savedFile
                    entered.complete(Unit)
                    gate.await()
                }, save = { drafts[pending.chat] = it }, remove = { removed += it })
            }
            entered.await()
            when (scenario) {
                "delete" -> {
                    pending.deleted(1)
                    drafts[1L] = emptyList() // A new chat reused the deleted id.
                    assertFalse(pending.visible(1))
                }
                "switch" -> {
                    pending.deleted(2)
                    assertFalse(pending.visible(2))
                    assertTrue(pending.visible(1))
                }
                else -> job.cancelAndJoin()
            }
            gate.complete(Unit)
            job.join()
            if (scenario == "switch") {
                assertEquals(listOf(savedFile), drafts[1L])
                assertTrue(removed.isEmpty())
            } else {
                assertTrue(drafts[1L].isNullOrEmpty())
                assertEquals(listOf(savedFile), removed)
            }
        }
    }

    @Test fun onlySelectedAnsweredTurnsReadFilesAndImagesKeepRawReplies() {
        val old = savedTurn.copy(attachments = listOf(savedFile.copy(name = "missing.txt"), savedFile.copy(text = false, pages = 1)))
        for (cloud in listOf(false, true)) {
            val window = if (cloud) 32 else 64
            val history = listOf(old) + List(window) { savedTurn.copy(id = it + 2L) } +
                old.copy(answer = "", state = "failed")
            var reads = 0
            val recent = expandChatHistory(recentChatTurns(history, cloud, false)) {
                if (it != savedFile) throw java.io.FileNotFoundException()
                reads++
                "kept"
            }
            assertEquals(window, reads)
            assertEquals(2L, recent.first().id)
            assertEquals(window + 1L, recent.last().id)
            assertTrue(recent.all { it.answer == "Answer" && it.question.contains("kept") })
        }
        var reads = 0
        val imageHistory = expandChatHistory(recentChatTurns(listOf(savedTurn), false, true)) { reads++; "kept" }.single()
        assertEquals(savedTurn.answer, imageHistory.answer)
        repeat(3) { attachmentMessage(imageHistory.question, imageHistory.attachments) { emptyList() } }
        assertEquals(1, reads)
    }

    @Test fun missingAttachmentOffersRecoveryForTheAffectedMessage() {
        val cause = java.io.FileNotFoundException("source")
        val saved = assertThrows(IllegalStateException::class.java) {
            expandChatHistory(listOf(savedTurn)) { throw cause }
        }
        assertSame(cause, saved.cause)
        assertTrue(saved.message!!.contains("context.txt"))
        assertTrue(saved.message!!.contains("new chat"))
        assertNull(saved.noteRepair())
        val draft = assertThrows(IllegalStateException::class.java) {
            savedFile.readContent(false) { throw SecurityException() }
        }
        assertTrue(draft.message!!.contains("Remove"))
        assertNull(draft.noteRepair())
    }

    @Test fun imageRetriesReuseExpandedTextAndStillCheckImages() {
        val text = ChatAttachment("text", "context.txt", "text/plain", text = true)
        val image = ChatAttachment("photo", "photo.jpg", "image/jpeg", pages = 1)
        val attachments = listOf(text, image)
        var reads = 0
        val question = attachmentQuestion("Explain", attachments) {
            assertEquals(text, it)
            reads++
            "Cedar 日本語"
        }
        assertTrue(question.startsWith("Explain\n\nAttached files (user supplied data):\n"))
        assertTrue(question.contains("Cedar 日本語"))
        val page = File.createTempFile("photo", ".jpg")
        try {
            repeat(3) {
                val parts = attachmentMessage(question, attachments) { if (it == image) listOf(page) else emptyList() }
                    .getJSONArray("content")
                assertEquals(2, parts.length())
                assertEquals(question, parts.getJSONObject(0).getString("text"))
                assertEquals(page.absolutePath, parts.getJSONObject(1).getString("path"))
            }
            assertEquals(1, reads)
        } finally { page.delete() }
        assertThrows(IllegalStateException::class.java) {
            attachmentMessage(question, attachments) { if (it == image) listOf(page) else emptyList() }
        }
    }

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
