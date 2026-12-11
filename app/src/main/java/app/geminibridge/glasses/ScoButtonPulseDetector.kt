package app.geminibridge.glasses

/**
 * Detects the glasses hardware button press during an active Gemini Live (HFP/SCO) session.
 *
 * In HFP call mode, the glasses firmware remaps the physical shutter button to HFP call-hangup
 * (`stopScoUsingVirtualVoiceCall`), causing Bluetooth SCO to briefly drop (12 -> 10) and then
 * immediately reopen (10 -> 11/12) within ~100-500 ms while Gemini Live remains active.
 * Ending Live or powering off the glasses drops SCO without reopening it, so this pulse check
 * cleanly distinguishes a live photo button press from normal hangup/disconnect.
 */
class ScoButtonPulseDetector(
    private val maxPulseWindowMs: Long = 1_500L,
    private val minSessionMs: Long = 3_000L,
) {
    private var lastDropAtMs: Long? = null

    @Synchronized
    fun reset() {
        lastDropAtMs = null
    }

    /**
     * @param scoUpForMs 끊기기 직전 통화 음성이 이어진 시간. 화면 기준 Live 판단(liveActive)은 화면이 꺼지거나
     *   다른 화면이 앞에 오면 false 가 된다(2026-12-11 12:45 실측: 그래서 사진 버튼 3번이 버려짐).
     *   통화가 [minSessionMs] 넘게 이어지던 중의 펄스는 Live(또는 번역) 세션 안의 버튼으로 본다.
     */
    @Synchronized
    fun onAudioStateChanged(
        prevState: Int,
        newState: Int,
        liveActive: Boolean,
        nowMs: Long,
        scoUpForMs: Long = 0L,
    ): Boolean {
        if (prevState == STATE_AUDIO_CONNECTED && newState == STATE_AUDIO_DISCONNECTED) {
            lastDropAtMs = if (liveActive || scoUpForMs >= minSessionMs) nowMs else null
            return false
        }
        if (newState == STATE_AUDIO_CONNECTING || newState == STATE_AUDIO_CONNECTED) {
            val droppedAt = lastDropAtMs ?: return false
            lastDropAtMs = null
            return nowMs - droppedAt in 0L..maxPulseWindowMs
        }
        return false
    }

    companion object {
        const val STATE_AUDIO_DISCONNECTED = 10
        const val STATE_AUDIO_CONNECTING = 11
        const val STATE_AUDIO_CONNECTED = 12
    }
}
