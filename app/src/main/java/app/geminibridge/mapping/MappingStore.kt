package app.geminibridge.mapping

import android.content.Context

class MappingStore(ctx: Context) {
    private val prefs = ctx.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): ButtonMapping {
        val ai = parseAction(prefs.getString(KEY_AI, null), BridgeAction.TOGGLE_LIVE)
        val photo = parseAction(prefs.getString(KEY_PHOTO, null), BridgeAction.SHARE_PHOTO)
        val aiDouble = parseAction(prefs.getString(KEY_AI_DOUBLE, null), BridgeAction.SHARE_PHOTO)
        val aiLong = parseAction(prefs.getString(KEY_AI_LONG, null), BridgeAction.OPEN_TRANSLATE)
        return ButtonMapping(ai = ai, photo = photo, aiDouble = aiDouble, aiLong = aiLong)
    }

    fun save(m: ButtonMapping) {
        prefs.edit()
            .putString(KEY_AI, m.ai.name)
            .putString(KEY_PHOTO, m.photo.name)
            .putString(KEY_AI_DOUBLE, m.aiDouble.name)
            .putString(KEY_AI_LONG, m.aiLong.name)
            .apply()
    }

    fun loadPhotoPrompt(): String = migratePrompt(prefs.getString(KEY_PHOTO_PROMPT, null))

    fun savePhotoPrompt(prompt: String) {
        prefs.edit().putString(KEY_PHOTO_PROMPT, prompt).apply()
    }

    private fun parseAction(raw: String?, fallback: BridgeAction): BridgeAction {
        if (raw.isNullOrBlank()) return fallback
        return runCatching { BridgeAction.valueOf(raw) }.getOrDefault(fallback)
    }

    companion object {
        /** 2026-12-11 사용자 요청: 첨부 뒤 질문은 짧게 */
        const val DEFAULT_PHOTO_PROMPT = "사진을 설명해 줘"
        private val OLD_DEFAULT_PROMPTS = setOf(
            "이 사진을 설명해 줘",
            "사진에 글자가 있으면 한국어로 번역해서 읽어 줘. 메뉴면 음식이 어떤 요리인지 짧게 설명해 줘. 글자가 없으면 무엇이 보이는지 설명해 줘.",
        )

        /** 저장값이 없거나 예전 기본 질문이면 지금 기본 질문으로 바꾼다(사용자가 직접 고친 질문은 그대로). */
        fun migratePrompt(stored: String?): String =
            if (stored.isNullOrBlank() || stored in OLD_DEFAULT_PROMPTS) DEFAULT_PHOTO_PROMPT else stored
        private const val PREFS_NAME = "mapping"
        private const val KEY_AI = "ai_action"
        private const val KEY_PHOTO = "photo_action"
        private const val KEY_AI_DOUBLE = "ai_double_action"
        private const val KEY_AI_LONG = "ai_long_action"
        private const val KEY_PHOTO_PROMPT = "photo_prompt"
    }
}
