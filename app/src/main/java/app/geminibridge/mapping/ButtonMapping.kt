package app.geminibridge.mapping

import app.geminibridge.glasses.GlassesEvent

data class ButtonMapping(
    val ai: BridgeAction = BridgeAction.TOGGLE_LIVE,
    val photo: BridgeAction = BridgeAction.SHARE_PHOTO,
    /** 녹음(AI) 버튼 2회: 촬영 → Live 에 사진 첨부 → 분석 요청 (안경 공식 앱의 'AI 빠른 이미지 분석' 자리). */
    val aiDouble: BridgeAction = BridgeAction.SHARE_PHOTO,
    /** 녹음 버튼 길게(Live 밖): 안경이 음성 녹음을 시작하고, 앱은 이것을 감지해 실행한다. */
    val aiLong: BridgeAction = BridgeAction.OPEN_TRANSLATE,
) {
    fun actionFor(event: GlassesEvent): BridgeAction = when (event) {
        GlassesEvent.AiButton -> ai
        GlassesEvent.PhotoReady -> photo
        GlassesEvent.GlassesAiPhoto -> aiDouble
        is GlassesEvent.MediaCount,
        is GlassesEvent.WifiIp,
        is GlassesEvent.WifiError,
        is GlassesEvent.Battery,
        is GlassesEvent.Temperature,
        is GlassesEvent.Unknown,
        -> BridgeAction.NONE
    }
}
