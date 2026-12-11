package app.geminibridge.a11y

/**
 * 구글 번역 실시간 번역이 같은 말을 계속 다시 번역하는지 본다(사용자 보고: 아무도 말 안 하는데 수십 번 반복).
 * 화면의 대화 글 목록에서 마지막 줄이 최근 windowLines 줄 안에 minRepeats 번 이상 나오면 반복으로 본다.
 * 원문·번역이 번갈아 나오므로 '연속'이 아니라 '창 안의 횟수'로 센다.
 */
class TranslateRepeatDetector(
    private val windowLines: Int = 12,
    private val minRepeats: Int = 4,
    private val cooldownMs: Long = 30_000L,
) {
    private var lastTriggerMs: Long? = null

    fun onTranscript(lines: List<String>, nowMs: Long): Boolean {
        val recent = lines.map { it.trim() }.filter { it.isNotEmpty() }.takeLast(windowLines)
        val last = recent.lastOrNull() ?: return false
        if (recent.count { it == last } < minRepeats) return false
        val prev = lastTriggerMs
        if (prev != null && nowMs - prev < cooldownMs) return false
        lastTriggerMs = nowMs
        return true
    }
}
