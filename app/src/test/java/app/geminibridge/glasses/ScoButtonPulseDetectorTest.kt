package app.geminibridge.glasses

import app.geminibridge.glasses.ScoButtonPulseDetector.Companion.STATE_AUDIO_CONNECTED
import app.geminibridge.glasses.ScoButtonPulseDetector.Companion.STATE_AUDIO_CONNECTING
import app.geminibridge.glasses.ScoButtonPulseDetector.Companion.STATE_AUDIO_DISCONNECTED
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScoButtonPulseDetectorTest {
    @Test
    fun triggersOnceOnDropAndImmediateReconnectDuringLive() {
        val detector = ScoButtonPulseDetector(maxPulseWindowMs = 1_500L)

        // 12 -> 10 drop
        assertFalse(detector.onAudioStateChanged(STATE_AUDIO_CONNECTED, STATE_AUDIO_DISCONNECTED, liveActive = true, nowMs = 1_000L))
        // 10 -> 11 reconnect 80ms later -> triggers
        assertTrue(detector.onAudioStateChanged(STATE_AUDIO_DISCONNECTED, STATE_AUDIO_CONNECTING, liveActive = true, nowMs = 1_080L))
        // 11 -> 12 completion 45ms later -> must NOT double-trigger
        assertFalse(detector.onAudioStateChanged(STATE_AUDIO_CONNECTING, STATE_AUDIO_CONNECTED, liveActive = true, nowMs = 1_125L))
    }

    @Test
    fun doesNotTriggerWhenLiveInactiveOrReconnectTooLate() {
        val detector = ScoButtonPulseDetector(maxPulseWindowMs = 1_500L)

        // Not in Live
        assertFalse(detector.onAudioStateChanged(STATE_AUDIO_CONNECTED, STATE_AUDIO_DISCONNECTED, liveActive = false, nowMs = 1_000L))
        assertFalse(detector.onAudioStateChanged(STATE_AUDIO_DISCONNECTED, STATE_AUDIO_CONNECTED, liveActive = false, nowMs = 1_100L))

        // Reconnect too late (e.g., manual restart later)
        assertFalse(detector.onAudioStateChanged(STATE_AUDIO_CONNECTED, STATE_AUDIO_DISCONNECTED, liveActive = true, nowMs = 2_000L))
        assertFalse(detector.onAudioStateChanged(STATE_AUDIO_DISCONNECTED, STATE_AUDIO_CONNECTED, liveActive = true, nowMs = 5_000L))
    }

    // 2026-12-11 12:45 Seeker: 화면이 꺼져 접근성의 Live 판단이 false 였지만 통화가 22초째 이어지던 중의 펄스 = 사진 버튼
    @Test
    fun pulseCountsWhenCallWasUpLongEvenIfScreenSaysNotLive() {
        val d = ScoButtonPulseDetector()
        assertFalse(d.onAudioStateChanged(12, 10, liveActive = false, nowMs = 1_000, scoUpForMs = 22_340))
        assertTrue(d.onAudioStateChanged(10, 12, liveActive = false, nowMs = 1_005))
    }

    @Test
    fun shortCallPulseWithoutLiveIsIgnored() {
        val d = ScoButtonPulseDetector()
        assertFalse(d.onAudioStateChanged(12, 10, liveActive = false, nowMs = 1_000, scoUpForMs = 1_000))
        assertFalse(d.onAudioStateChanged(10, 12, liveActive = false, nowMs = 1_005))
    }
}
