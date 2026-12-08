package dev.kalle.aichat

import org.junit.Assert.*
import org.junit.Test

class ChatReasoningTest {
    @Test fun splitsLeadingBlocksAndLeavesTheAnswerIntact() {
        val reply = chatReply(" \n<ThInK>First **step**.</tHiNk>\n<thinking>Second step.</thinking>\nThe answer.")
        assertEquals("First **step**.\n\nSecond step.", reply.thinking)
        assertEquals("The answer.", reply.answer)
        assertFalse(reply.thinkingOpen)
    }

    @Test fun everyStreamingPrefixKeepsThinkingOutOfTheAnswer() {
        val block = "<think>Check the numbers.</think>"
        for (end in 1 until block.length) {
            val reply = chatReply(block.take(end))
            assertEquals("Prefix $end", "", reply.answer)
            assertTrue("Prefix $end", reply.thinkingOpen)
            assertFalse(reply.thinking.contains('<'))
        }
        assertEquals("42", chatReply(block + "42").answer)
        assertFalse(chatReply(block).thinkingOpen)
    }

    @Test fun interruptedThinkingRemainsAvailableWithoutAFakeAnswer() {
        val reply = chatReply("<think>Still checking")
        assertEquals("Still checking", reply.thinking)
        assertEquals("", reply.answer)
        assertTrue(reply.thinkingOpen)
    }

    @Test fun answerExamplesAndUserTextAreNotParsedAsThinking() {
        for (answer in listOf("Ordinary answer", "Use <think> as a tag.", "```xml\n<think>Example</think>\n```", "<thing>literal</thing>")) {
            assertEquals(answer, chatReply(answer).answer)
            assertEquals("", chatReply(answer).thinking)
        }
    }

    @Test fun thoughtOnlyBlocksAndSummaryCombineWithoutLosingContent() {
        assertEquals("one\n\ntwo", combinedThinking("one", "two"))
        assertEquals("one", combinedThinking("", "one"))
        assertEquals("", chatReply("<think></think>").thinking)
    }
}
