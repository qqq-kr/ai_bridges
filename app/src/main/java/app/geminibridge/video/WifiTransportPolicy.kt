package app.geminibridge.video

/**
 * 안경 Wi-Fi(RTSP 실시간 / Wi-Fi Direct 원본) 시도 여부 규칙.
 *
 * 실측(2026-12-10, Seeker + W610 안경): 이 안경은 02 01 14 01 / 02 01 04 어느 쪽에도
 * Wi-Fi Direct 피어로 나타나지 않고 0x08 IP 도 보내지 않았다. 매번 Wi-Fi 를 기다리면
 * 버튼→첫 프레임이 20~68초가 걸리므로, 한 번 실패하면 기억해 두고 BLE 로 바로 간다.
 * 불가로 기록된 동안에는 모드 버튼 순환에서도 Wi-Fi 원본을 건너뛴다
 * (순환 중 지나가기만 해도 기록을 지우던 방식은 RTSP 20초 대기를 재발시켰다).
 */
object WifiTransportPolicy {
    val DEFAULT_MODE: CaptureMode = CaptureMode.BLE_CLEAR

    fun shouldTryRtsp(wifiUnavailable: Boolean, rtspFailedThisProcess: Boolean): Boolean =
        !wifiUnavailable && !rtspFailedThisProcess

    fun shouldTryWifiPhoto(mode: CaptureMode, wifiUnavailable: Boolean): Boolean =
        mode == CaptureMode.WIFI_HD && !wifiUnavailable

    fun next(mode: CaptureMode, wifiUnavailable: Boolean): CaptureMode {
        val all = CaptureMode.entries.filter { !(wifiUnavailable && it == CaptureMode.WIFI_HD) }
        val idx = all.indexOf(mode)
        return all[(idx + 1) % all.size]
    }
}
