package app.geminibridge.mapping

class Debouncer(
    private val windowMs: Long = 1_000L,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val lastAllowed = mutableMapOf<ButtonKey, Long>()

    @Synchronized
    fun allow(key: ButtonKey): Boolean {
        val current = now()
        val previous = lastAllowed[key]
        if (previous != null && current - previous < windowMs) {
            return false
        }
        lastAllowed[key] = current
        return true
    }
}
