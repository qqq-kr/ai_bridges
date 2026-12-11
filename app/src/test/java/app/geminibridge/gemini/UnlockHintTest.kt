package app.geminibridge.gemini

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UnlockHintTest {
    /** Smart Lock(신뢰 기기)으로 풀린 상태: 잠금 화면은 떠 있지만 인증이 필요 없다 — 안내하면 안 된다(18:18 Seeker) */
    @Test
    fun noHintWhenTrustedEvenIfLockScreenShowing() =
        assertFalse(UnlockHint.shouldSpeak(keyguardShowing = true, deviceLocked = false))

    @Test
    fun hintWhenAuthNeeded() =
        assertTrue(UnlockHint.shouldSpeak(keyguardShowing = true, deviceLocked = true))

    @Test
    fun noHintWhenUnlocked() =
        assertFalse(UnlockHint.shouldSpeak(keyguardShowing = false, deviceLocked = false))
}
