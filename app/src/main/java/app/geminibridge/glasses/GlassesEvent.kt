package app.geminibridge.glasses

sealed interface GlassesEvent {
    data object AiButton : GlassesEvent
    data object PhotoReady : GlassesEvent

    /** 녹음 버튼 2회로 안경이 스스로 찍은 AI 사진이 준비됨(0x02, byte9=2). Live 중엔 펌웨어가 녹음 버튼을 막아 오지 않는다. */
    data object GlassesAiPhoto : GlassesEvent

    data class MediaCount(
        val photos: Int,
        val videos: Int,
        val audio: Int,
        val flag: Int,
    ) : GlassesEvent

    /**
     * 0x0B 안경 온도(°C). 2026-12-10 실측: 녹음(음성 버튼 길게)·동영상(사진 2회) 중에만 3초마다 온다
     * — 새로 오기 시작하면 '안경이 녹음/녹화를 시작했다'는 뜻.
     */
    data class Temperature(val celsius: Int) : GlassesEvent

    data class WifiIp(val ip: String) : GlassesEvent
    data class WifiError(val code: Int) : GlassesEvent

    data class Battery(val raw: ByteArray) : GlassesEvent {
        override fun equals(other: Any?): Boolean =
            this === other || (other is Battery && raw.contentEquals(other.raw))

        override fun hashCode(): Int = raw.contentHashCode()
    }

    data class Unknown(val type: Int) : GlassesEvent
}
