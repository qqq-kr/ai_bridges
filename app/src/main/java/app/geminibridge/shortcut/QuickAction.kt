package app.geminibridge.shortcut

import app.geminibridge.mapping.BridgeAction

/**
 * 안경 없이 폰에서 바로 시작하는 동작(빠른 설정 타일·앱 아이콘 길게 누르기·홈 화면 버튼).
 * PHONE_PHOTO 는 안경 대신 폰 카메라로 찍어 Live 에 붙이고 묻는다 — 기존 BridgeAction 에 없는 흐름이라 null.
 */
enum class QuickAction(val id: String, val labelKo: String, val bridgeAction: BridgeAction?) {
    LIVE("live", "Gemini Live", BridgeAction.TOGGLE_LIVE),
    TRANSLATE("translate", "실시간 번역", BridgeAction.OPEN_TRANSLATE),
    PHONE_PHOTO("phone_photo", "폰으로 찍어 묻기", null),
    ;

    companion object {
        fun fromId(id: String?): QuickAction? = entries.firstOrNull { it.id == id }
    }
}
