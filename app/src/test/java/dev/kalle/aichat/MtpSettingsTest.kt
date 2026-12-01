package dev.kalle.aichat

import org.junit.Assert.*
import org.junit.Test

class MtpSettingsTest {
    @Test fun preservesSupportedCountsAndMigratesMissingOrInvalidValuesToThree() {
        assertEquals(3, DEFAULT_MTP_DRAFT_TOKENS)
        for (count in 1..16) assertEquals(count, savedMtpDraftTokens(count))
        for (invalid in listOf(Int.MIN_VALUE, -1, 0, 17, Int.MAX_VALUE)) assertEquals(3, savedMtpDraftTokens(invalid))
    }
}
