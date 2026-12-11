package app.geminibridge.service

import app.geminibridge.glasses.BatteryReading
import org.junit.Assert.assertEquals
import org.junit.Test

class StatusAnnouncerTest {
    private fun speak(t: String) = listOf(Announcement.Speak(t))
    private fun silent(t: String) = listOf(Announcement.SilentNotice(t))
    private val none = emptyList<Announcement>()

    /** 연결 안내까지 끝난 상태 */
    private fun connected(a: StatusAnnouncer, pct: Int = 64) {
        a.onConnected(0)
        a.onBattery(100, BatteryReading(pct, false), busy = false)
    }

    @Test
    fun connectSpeaksWithFirstBattery() {
        val a = StatusAnnouncer()
        assertEquals(none, a.onConnected(0))
        assertEquals(speak("안경이 연결되었습니다. 배터리 64퍼센트"), a.onBattery(500, BatteryReading(64, false), busy = false))
    }

    @Test
    fun connectFlushesWithoutBatteryAfterTimeout() {
        val a = StatusAnnouncer()
        a.onConnected(0)
        assertEquals(none, a.tick(2_999))
        assertEquals(speak("안경이 연결되었습니다"), a.tick(3_000))
    }

    @Test
    fun shortDropIsSilent() {
        val a = StatusAnnouncer()
        connected(a)
        assertEquals(none, a.onDisconnected(10_000, 50))
        assertEquals(none, a.onConnected(13_000))
        assertEquals(none, a.onBattery(13_500, BatteryReading(50, false), busy = false))
        assertEquals(none, a.tick(20_000))
    }

    @Test
    fun longDropNotifiesSilently() {
        val a = StatusAnnouncer()
        connected(a)
        a.onDisconnected(10_000, 50)
        assertEquals(none, a.tick(14_999))
        assertEquals(silent("안경 연결이 끊겼습니다"), a.tick(15_000))
        assertEquals(none, a.tick(16_000))
    }

    @Test
    fun deadBatteryDropMessage() {
        val a = StatusAnnouncer()
        connected(a, pct = 5)
        a.onDisconnected(1_000, 5)
        assertEquals(silent("배터리가 다 되어 연결이 끊겼습니다"), a.tick(6_000))
    }

    @Test
    fun reconnectAfterLongDropAnnouncesAgain() {
        val a = StatusAnnouncer()
        connected(a)
        a.onDisconnected(10_000, 50)
        a.tick(15_000)
        a.onConnected(30_000)
        assertEquals(speak("안경이 연결되었습니다. 배터리 49퍼센트"), a.onBattery(30_200, BatteryReading(49, false), busy = false))
    }

    @Test
    fun batteryWarnsOncePerThreshold() {
        val a = StatusAnnouncer()
        connected(a, pct = 30)
        assertEquals(speak("안경 배터리 20퍼센트"), a.onBattery(1_000, BatteryReading(20, false), busy = false))
        assertEquals(none, a.onBattery(2_000, BatteryReading(21, false), busy = false))
        assertEquals(none, a.onBattery(3_000, BatteryReading(20, false), busy = false))
        assertEquals(speak("안경 배터리 10퍼센트"), a.onBattery(4_000, BatteryReading(10, false), busy = false))
        assertEquals(none, a.onBattery(5_000, BatteryReading(9, false), busy = false))
    }

    @Test
    fun twentyDeferredWhileBusy() {
        val a = StatusAnnouncer()
        connected(a, pct = 30)
        assertEquals(none, a.onBattery(1_000, BatteryReading(20, false), busy = true))
        assertEquals(speak("안경 배터리 20퍼센트"), a.onBusyEnded(2_000))
        assertEquals(none, a.onBusyEnded(3_000))
    }

    @Test
    fun tenSpeaksEvenWhileBusy() {
        val a = StatusAnnouncer()
        connected(a, pct = 15)
        assertEquals(speak("안경 배터리 10퍼센트"), a.onBattery(1_000, BatteryReading(10, false), busy = true))
    }

    @Test
    fun connectDeferredWhileBusy() {
        val a = StatusAnnouncer()
        a.onConnected(0)
        assertEquals(none, a.onBattery(500, BatteryReading(64, false), busy = true))
        assertEquals(speak("안경이 연결되었습니다. 배터리 64퍼센트"), a.onBusyEnded(5_000))
    }

    @Test
    fun chargingResetsThresholds() {
        val a = StatusAnnouncer()
        connected(a, pct = 30)
        a.onBattery(1_000, BatteryReading(20, false), busy = false)
        assertEquals(none, a.onBattery(2_000, BatteryReading(25, true), busy = false))
        assertEquals(speak("안경 배터리 20퍼센트"), a.onBattery(3_000, BatteryReading(20, false), busy = false))
    }

    @Test
    fun firstReadingBelowThresholdIsNotRepeatedAsWarning() {
        // 연결 안내가 이미 배터리를 말했으면 같은 값으로 경고를 또 하지 않는다
        val a = StatusAnnouncer()
        a.onConnected(0)
        assertEquals(speak("안경이 연결되었습니다. 배터리 15퍼센트"), a.onBattery(100, BatteryReading(15, false), busy = false))
        assertEquals(none, a.onBattery(200, BatteryReading(15, false), busy = false))
        assertEquals(speak("안경 배터리 10퍼센트"), a.onBattery(300, BatteryReading(10, false), busy = false))
    }
}
