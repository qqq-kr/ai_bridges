package app.geminibridge.glasses

import android.os.SystemClock
import app.geminibridge.log.EventLog

/**
 * 진단용 원본 BLE 패킷 기록기. 실험 구간에서만 켠다(사진 전송 중엔 패킷이 수백 개라 끈다).
 * 참고: 참고 구현 AuthRawChannel — 벤더 SDK 가 버리는 0x41 지연 응답을 이 경로로 읽는다.
 */
object RawFrameLog {
    @Volatile
    private var untilMs = 0L

    fun enableFor(ms: Long, reason: String) {
        untilMs = SystemClock.elapsedRealtime() + ms
        EventLog.add("raw", "원본 패킷 기록 시작 (${ms / 1000}초, $reason)")
    }

    fun disable() {
        untilMs = 0L
    }

    private fun active() = SystemClock.elapsedRealtime() < untilMs

    fun onIncoming(uuid: String?, data: ByteArray?) {
        if (!active() || data == null) return
        EventLog.add("raw", "← ${uuid?.takeLast(8)} len=${data.size} ${data.hex()}")
    }

    fun onOutgoing(data: ByteArray?) {
        if (!active() || data == null) return
        EventLog.add("raw", "→ len=${data.size} ${data.hex()}")
    }

    private fun ByteArray.hex(): String =
        take(80).joinToString(" ") { "%02X".format(it.toInt() and 0xFF) } + if (size > 80) " …" else ""
}
