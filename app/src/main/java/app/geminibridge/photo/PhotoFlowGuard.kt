package app.geminibridge.photo

/**
 * 사진 흐름이 도는 중이거나 막 끝난 직후(Gemini 가 답하기 시작하기 전)의 사진 누름을 막는다.
 * 2026-12-11 실측: 첫 흐름 직후 두 번째 누름이 새 흐름을 시작해 Live 를 X 로 끄고, 사진 칩이 입력창에 남아 멈췄다.
 * - 성공(finish): 그 뒤 quietMs 동안 계속 막는다.
 * - 실패(abort): 바로 풀어 다시 누를 수 있게 한다.
 * - 어떤 이유로 끝 신호가 안 와도 maxHoldMs 가 지나면 풀린다.
 */
class PhotoFlowGuard(
    private val quietMs: Long = 8_000L,
    private val maxHoldMs: Long = 60_000L,
) {
    private var startedAtMs: Long? = null
    private var busyUntilMs: Long = Long.MIN_VALUE

    /** 사진 흐름이 도는 중이거나 끝난 직후의 조용한 구간인지 */
    @Synchronized
    fun isBusy(nowMs: Long): Boolean {
        val started = startedAtMs
        return (started != null && nowMs - started < maxHoldMs) || nowMs < busyUntilMs
    }

    @Synchronized
    fun tryBegin(nowMs: Long): Boolean {
        if (isBusy(nowMs)) return false
        startedAtMs = nowMs
        busyUntilMs = Long.MIN_VALUE
        return true
    }

    @Synchronized
    fun finish(nowMs: Long) {
        startedAtMs = null
        busyUntilMs = nowMs + quietMs
    }

    @Synchronized
    fun abort() {
        startedAtMs = null
        busyUntilMs = Long.MIN_VALUE
    }
}
