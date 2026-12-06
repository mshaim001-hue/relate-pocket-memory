package dev.underdot.pocketmemory.relay

internal const val RETRY_BASE_MS = 2_000L
internal const val RETRY_CAP_MS = 60_000L

/** 2s, 4s, 8s, 16s, 32s, then 60s. Resets to zero after a successful connect. */
internal fun retryDelayMs(attempt: Int): Long {
    val shift = attempt.coerceIn(0, 5)
    return (RETRY_BASE_MS shl shift).coerceAtMost(RETRY_CAP_MS)
}
