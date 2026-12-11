package app.geminibridge.gemini

/** 잠금 해제를 기다리는 동작 하나(가장 최근 누름만). windowMs 안에 꺼내야 유효하다. */
class PendingUnlock<T>(private val windowMs: Long) {
    private var item: T? = null
    private var setAtMs = 0L

    @Synchronized
    fun set(value: T, nowMs: Long) {
        item = value
        setAtMs = nowMs
    }

    @Synchronized
    fun take(nowMs: Long): T? {
        val v = item ?: return null
        item = null
        return if (nowMs - setAtMs < windowMs) v else null
    }

    @Synchronized
    fun clear() {
        item = null
    }
}
