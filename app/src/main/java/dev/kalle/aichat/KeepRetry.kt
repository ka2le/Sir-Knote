package dev.kalle.aichat

/** Retry spacing for failed requests; Google can request a longer wait. */
internal fun keepRetryDelay(failures: Int, serverSeconds: Int = 0): Long {
    val exponential = (30_000L shl (failures - 1).coerceIn(0, 5)).coerceAtMost(900_000L)
    return maxOf(exponential, serverSeconds.coerceIn(0, 3600) * 1000L)
}
