package app.geminibridge.a11y

/**
 * 자동 클릭 시퀀스의 한 단계가 시간 안에 안 끝났을 때 '어디서부터 다시 할지' 정한다.
 * - Live 켜기 실패 → 처음부터(Gemini 를 다시 앞으로 띄운 뒤)
 * - 첨부 메뉴·사진 선택기 단계 실패 → '+'(첨부) 단계부터 다시 (선택기가 열려 있으면 뒤로가기로 먼저 닫는다)
 * - 질문 입력·보내기 실패 → 그 단계만 다시 (이미 붙은 사진을 또 붙이지 않도록)
 * - 번역 진입·시작 실패 → 진입부터 다시(번역 앱을 다시 앞으로 띄운 뒤) — 앱이 막 다시 뜨는 중이면 버튼이 늦게 나온다
 * - 그 밖 → 다시 하지 않음
 */
object RetryPlan {
    private val ATTACH_STEPS = setOf(
        Target.LIVE_ATTACH_PLUS,
        Target.LIVE_ATTACH_PHOTO,
        Target.PICKER_FIRST_PHOTO,
        Target.PICKER_DONE,
    )

    /** 다시 시작할 단계 번호. null 이면 재시도하지 않는다. */
    fun restartIndex(failed: Target, targets: List<Target>): Int? {
        if (failed == Target.TRANSLATE_ENTRY || failed == Target.TRANSLATE_START) {
            return targets.indexOf(Target.TRANSLATE_ENTRY).takeIf { it >= 0 }
        }
        val i = targets.indexOf(failed)
        if (i < 0) return null
        return when (failed) {
            Target.START_LIVE -> i
            in ATTACH_STEPS -> targets.indexOf(Target.LIVE_ATTACH_PLUS).takeIf { it in 0..i } ?: i
            Target.LIVE_PROMPT_INPUT, Target.SEND_PHOTO -> i
            else -> null
        }
    }
}
