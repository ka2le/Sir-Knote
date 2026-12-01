package dev.kalle.aichat

import org.junit.Assert.*
import org.junit.Test

class LitePrefillMetricsTest {
    @Test fun countsHistoryAndDraftAgainstTheWholePreparationTime() {
        // Multiple history chunks followed by the five-token generation suffix.
        val prepared = DraftPrefillResult(995, 5, false, false, true)
        assertEquals(1000, prepared.inputTokens)
        assertEquals(500.0, prepared.rate(2_000_000_000L)!!, 0.0001)
    }

    @Test fun preparedSuggestionsHaveNoPrefillRate() {
        val prepared = DraftPrefillResult(0, 0, true, false, true)
        assertNull(prepared.rate(12_000_000L))
        val saved = Metrics(prepared.rate(12_000_000L), 38.0, 0, 171, 133, 4371, 4504)
        val restored = Metrics.read(saved.encode())!!
        assertNull(restored.prefillRate)
        assertEquals(0, restored.inputTokens)
        assertTrue(restored.summary().startsWith("pp — "))
    }

    @Test fun cachedHistoryAndEarlierDraftWorkAreExcluded() {
        val suffixOnly = DraftPrefillResult(0, 5, true, true, true)
        assertEquals(5, suffixOnly.inputTokens)
        assertEquals(50.0, suffixOnly.rate(100_000_000L)!!, 0.0001)
        assertNull(suffixOnly.rate(0))
        assertNull(suffixOnly.rate(-1))
    }
}
