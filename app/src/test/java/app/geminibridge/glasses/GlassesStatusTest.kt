package app.geminibridge.glasses

import org.junit.Assert.assertEquals
import org.junit.Test

class GlassesStatusTest {
    @Test
    fun connectedWithBattery() = assertEquals(
        "안경 연결됨 · 배터리 21%",
        GlassesStatus(link = LinkState.READY, battery = BatteryReading(21, false)).notificationText(),
    )

    @Test
    fun chargingSuffix() = assertEquals(
        "안경 연결됨 · 배터리 80% 충전 중",
        GlassesStatus(link = LinkState.READY, battery = BatteryReading(80, true)).notificationText(),
    )

    @Test
    fun connectedNoBattery() = assertEquals("안경 연결됨", GlassesStatus(link = LinkState.READY).notificationText())

    @Test
    fun reconnecting() = assertEquals("안경 재연결 중…", GlassesStatus(link = LinkState.CONNECTING).notificationText())

    @Test
    fun disconnected() = assertEquals("안경 연결 끊김", GlassesStatus(link = LinkState.DISCONNECTED).notificationText())
}
