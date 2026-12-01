package dev.kalle.aichat

import org.junit.Assert.assertEquals
import org.junit.Test

class KeepRetryTest {
    @Test fun failureSpacingGrowsAndCaps() {
        assertEquals(30_000, keepRetryDelay(1))
        assertEquals(60_000, keepRetryDelay(2))
        assertEquals(120_000, keepRetryDelay(3))
        assertEquals(900_000, keepRetryDelay(100))
    }
    @Test fun serverRetryAfterIsHonoredWithinBounds() {
        assertEquals(120_000, keepRetryDelay(1, 120))
        assertEquals(3_600_000, keepRetryDelay(1, Int.MAX_VALUE))
        assertEquals(30_000, keepRetryDelay(1, -1))
    }
}
