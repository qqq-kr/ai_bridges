package app.geminibridge.glasses

object ReconnectPolicy {
    private const val BASE_DELAY_MS = 2_000L
    private const val MAX_DELAY_MS = 30_000L

    fun delayMs(attempt: Int): Long {
        val safeAttempt = attempt.coerceAtLeast(0).coerceAtMost(10)
        return (BASE_DELAY_MS shl safeAttempt).coerceAtMost(MAX_DELAY_MS)
    }
}
