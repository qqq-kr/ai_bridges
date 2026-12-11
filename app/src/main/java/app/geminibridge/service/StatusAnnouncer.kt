package app.geminibridge.service

import app.geminibridge.glasses.BatteryReading

sealed interface Announcement {
    /** 안경 스피커로 말한다 */
    data class Speak(val text: String) : Announcement

    /** 소리·진동 없는 폰 알림 */
    data class SilentNotice(val text: String) : Announcement
}

/**
 * 연결·끊김·배터리 안내를 언제 무엇으로 할지 정한다(설계 5.6). 시각은 호출하는 쪽이 넘긴다.
 * - 끊긴 뒤 graceMs 안에 다시 붙으면 끊김·연결 안내 둘 다 생략
 * - 연결 안내는 첫 배터리 값과 함께, connectBatteryWaitMs 안에 안 오면 배터리 없이
 * - 배터리 20%·10% 각 한 번(충전하면 초기화). 20% 와 연결 안내는 Live·번역 중이면 끝난 뒤, 10% 는 즉시
 */
class StatusAnnouncer(
    private val graceMs: Long = 5_000L,
    private val connectBatteryWaitMs: Long = 3_000L,
) {
    private var connectPendingSinceMs: Long? = null
    private var disconnectedAtMs: Long? = null
    private var disconnectBattery: Int? = null
    private var disconnectNotified = false
    private var warned20 = false
    private var warned10 = false
    private val deferred = mutableListOf<Announcement>()

    @Synchronized
    fun onConnected(nowMs: Long): List<Announcement> {
        val dropAt = disconnectedAtMs
        disconnectedAtMs = null
        if (dropAt != null && !disconnectNotified) {
            // 잠깐 끊겼다 바로 붙음 — 조용히 넘어간다
            return emptyList()
        }
        disconnectNotified = false
        connectPendingSinceMs = nowMs
        return emptyList()
    }

    @Synchronized
    fun onDisconnected(nowMs: Long, lastBattery: Int?): List<Announcement> {
        connectPendingSinceMs = null
        if (disconnectedAtMs == null) {
            disconnectedAtMs = nowMs
            disconnectBattery = lastBattery
            disconnectNotified = false
        }
        return emptyList()
    }

    @Synchronized
    fun onBattery(nowMs: Long, reading: BatteryReading, busy: Boolean): List<Announcement> {
        if (reading.charging) {
            warned20 = false
            warned10 = false
            deferred.removeAll { it is Announcement.Speak && it.text.startsWith(BATTERY_PREFIX) }
        }
        val pct = reading.percent
        if (connectPendingSinceMs != null) {
            connectPendingSinceMs = null
            // 연결 안내가 배터리를 이미 말하니, 같은 값으로 경고를 또 하지 않는다
            if (!reading.charging) {
                if (pct <= 20) warned20 = true
                if (pct <= 10) warned10 = true
            }
            return deliver(Announcement.Speak("$CONNECTED_TEXT. 배터리 ${pct}퍼센트"), busy)
        }
        if (reading.charging) return emptyList()
        if (pct <= 10 && !warned10) {
            warned10 = true
            warned20 = true
            deferred.removeAll { it is Announcement.Speak && it.text.startsWith(BATTERY_PREFIX) }
            return listOf(Announcement.Speak("$BATTERY_PREFIX ${pct}퍼센트"))
        }
        if (pct <= 20 && !warned20) {
            warned20 = true
            return deliver(Announcement.Speak("$BATTERY_PREFIX ${pct}퍼센트"), busy)
        }
        return emptyList()
    }

    @Synchronized
    fun onBusyEnded(nowMs: Long): List<Announcement> {
        val out = deferred.toList()
        deferred.clear()
        return out
    }

    /** 1초마다 부른다: 연결 후 배터리 대기 만료, 끊김 유예 경과를 처리한다. */
    @Synchronized
    fun tick(nowMs: Long, busy: Boolean = false): List<Announcement> {
        val out = mutableListOf<Announcement>()
        val pendingSince = connectPendingSinceMs
        if (pendingSince != null && nowMs - pendingSince >= connectBatteryWaitMs) {
            connectPendingSinceMs = null
            out += deliver(Announcement.Speak(CONNECTED_TEXT), busy)
        }
        val dropAt = disconnectedAtMs
        if (dropAt != null && !disconnectNotified && nowMs - dropAt >= graceMs) {
            disconnectNotified = true
            val dead = (disconnectBattery ?: 100) <= 5
            out += Announcement.SilentNotice(if (dead) "배터리가 다 되어 연결이 끊겼습니다" else "안경 연결이 끊겼습니다")
        }
        return out
    }

    private fun deliver(a: Announcement, busy: Boolean): List<Announcement> {
        if (!busy) return listOf(a)
        deferred += a
        return emptyList()
    }

    private companion object {
        const val CONNECTED_TEXT = "안경이 연결되었습니다"
        const val BATTERY_PREFIX = "안경 배터리"
    }
}
