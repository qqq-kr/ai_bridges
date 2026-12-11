package app.geminibridge.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WifiTransportPolicyTest {
    @Test
    fun defaultModeIsBle() {
        assertEquals(CaptureMode.BLE_CLEAR, WifiTransportPolicy.DEFAULT_MODE)
    }

    @Test
    fun rtspTriedOnlyWhenWifiNotMarkedUnavailable() {
        assertTrue(WifiTransportPolicy.shouldTryRtsp(wifiUnavailable = false, rtspFailedThisProcess = false))
        assertFalse(WifiTransportPolicy.shouldTryRtsp(wifiUnavailable = true, rtspFailedThisProcess = false))
        assertFalse(WifiTransportPolicy.shouldTryRtsp(wifiUnavailable = false, rtspFailedThisProcess = true))
    }

    @Test
    fun wifiPhotoOnlyInWifiModeAndWhenAvailable() {
        assertTrue(WifiTransportPolicy.shouldTryWifiPhoto(CaptureMode.WIFI_HD, wifiUnavailable = false))
        assertFalse(WifiTransportPolicy.shouldTryWifiPhoto(CaptureMode.WIFI_HD, wifiUnavailable = true))
        assertFalse(WifiTransportPolicy.shouldTryWifiPhoto(CaptureMode.BLE_CLEAR, wifiUnavailable = false))
    }

    @Test
    fun cycleSkipsWifiModeWhenWifiUnavailable() {
        // 2026-12-10 실측: 모드 순환 중 Wi-Fi원본을 지나가며 불가 기록이 지워져 RTSP 20초 대기가 재발했다.
        val seen = generateSequence(WifiTransportPolicy.DEFAULT_MODE) { WifiTransportPolicy.next(it, wifiUnavailable = true) }
            .take(10)
            .toSet()
        assertFalse(CaptureMode.WIFI_HD in seen)
    }

    @Test
    fun cycleVisitsEveryModeWhenWifiAvailable() {
        val seen = generateSequence(WifiTransportPolicy.DEFAULT_MODE) { WifiTransportPolicy.next(it, wifiUnavailable = false) }
            .take(CaptureMode.entries.size + 1)
            .toList()
        assertEquals(CaptureMode.entries.toSet(), seen.take(CaptureMode.entries.size).toSet())
        assertEquals(WifiTransportPolicy.DEFAULT_MODE, seen.last())
    }
}
