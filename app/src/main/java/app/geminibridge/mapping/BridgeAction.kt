package app.geminibridge.mapping

enum class BridgeAction(val labelKo: String) {
    NONE("동작 안 함"),
    TOGGLE_LIVE("Gemini Live 토글"),
    OPEN_GEMINI("Gemini 열기"),
    SHARE_PHOTO("사진 Gemini 공유"),
    LIVE_CAMERA_SHARE("실시간 영상 + Live 화면공유"),
    OPEN_TRANSLATE("구글 번역(실시간 번역)"),
}

enum class ButtonKey {
    AI,
    PHOTO,
}
