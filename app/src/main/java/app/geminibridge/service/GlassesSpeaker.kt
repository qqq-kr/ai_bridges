package app.geminibridge.service

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.speech.tts.TextToSpeech
import app.geminibridge.log.EventLog
import java.util.Locale

/**
 * 안경 스피커로만 짧은 안내를 말한다. 안경 출력 장치가 없으면 말하지 않는다 — 폰 스피커로 새면 안 된다(설계 실패 조건).
 * - 평소: 안경의 미디어 출력(A2DP)
 * - Live·번역 중(통화 음성 SCO 켜짐): 통화 음성 경로(USAGE_VOICE_COMMUNICATION) — 실측으로 확인할 것
 */
class GlassesSpeaker(ctx: Context, private val glassesName: () -> String?) {
    private val audio = ctx.getSystemService(AudioManager::class.java)
    private var ready = false
    private val tts: TextToSpeech = TextToSpeech(ctx.applicationContext) { status ->
        ready = status == TextToSpeech.SUCCESS
        if (ready) tts.language = Locale.KOREAN
        EventLog.add("status", "안내 음성 준비 ${if (ready) "완료" else "실패($status)"}")
    }

    /** 안경 출력 장치(없으면 null) — 폰 스피커로 새지 않게 안경으로 가는 경로만 고른다 */
    private fun glassesOutput(inCall: Boolean): AudioDeviceInfo? {
        val wanted = if (inCall) AudioDeviceInfo.TYPE_BLUETOOTH_SCO else AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
        val name = glassesName()
        return audio?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)?.firstOrNull { d ->
            d.type == wanted && (name.isNullOrBlank() || d.productName?.toString()?.contains(name, ignoreCase = true) == true)
        }
    }

    /** 사진 버튼을 받아들였다는 짧은 "띵"(약 0.15초). 안경 출력이 없으면 울리지 않는다. */
    fun beep(inCall: Boolean): Boolean {
        if (glassesOutput(inCall) == null) {
            EventLog.add("status", "안경 출력 없음 — 확인음 생략")
            return false
        }
        val stream = if (inCall) AudioManager.STREAM_VOICE_CALL else AudioManager.STREAM_MUSIC
        return runCatching {
            val tone = android.media.ToneGenerator(stream, 80)
            tone.startTone(android.media.ToneGenerator.TONE_PROP_BEEP, 150)
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ tone.release() }, 400L)
            EventLog.add("status", "사진 버튼 확인음(${if (inCall) "통화" else "미디어"})")
            true
        }.getOrElse {
            EventLog.add("status", "확인음 실패: ${it.message}")
            false
        }
    }

    /** 말했으면 true. 안경 출력이 없거나 음성 엔진이 준비 안 됐으면 false(호출한 쪽이 무음 알림으로 대신한다). */
    fun speak(text: String, inCall: Boolean): Boolean {
        if (!ready) return false
        val device = glassesOutput(inCall)
        if (device == null) {
            EventLog.add("status", "안경 출력(${if (inCall) "통화" else "미디어"}) 없음 — 말하지 않음: $text")
            return false
        }
        val usage = if (inCall) AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE
        tts.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(usage)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build(),
        )
        val r = tts.speak(text, TextToSpeech.QUEUE_ADD, null, "status-${System.nanoTime()}")
        EventLog.add("status", "안경 음성(${if (inCall) "통화" else "미디어"}, ${device.productName}): $text → ${if (r == TextToSpeech.SUCCESS) "ok" else "실패"}")
        return r == TextToSpeech.SUCCESS
    }

    fun shutdown() = runCatching { tts.shutdown() }
}
