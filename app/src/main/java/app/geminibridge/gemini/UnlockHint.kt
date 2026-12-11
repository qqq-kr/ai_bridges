package app.geminibridge.gemini

/**
 * "휴대폰 잠금을 풀어 주세요" 안내를 할지.
 * 잠금 화면이 떠 있어도 Smart Lock(신뢰 기기)으로 풀린 상태면 인증 없이 바로 넘어가므로 말하지 않는다.
 * (KeyguardManager: isKeyguardLocked = 잠금 화면이 떠 있음, isDeviceLocked = 인증이 필요함)
 */
object UnlockHint {
    @Suppress("UNUSED_PARAMETER")
    fun shouldSpeak(keyguardShowing: Boolean, deviceLocked: Boolean): Boolean = deviceLocked
}
