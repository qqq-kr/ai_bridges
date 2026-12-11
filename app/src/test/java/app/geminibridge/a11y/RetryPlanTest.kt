package app.geminibridge.a11y

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RetryPlanTest {
    private val photoSeq = listOf(
        Target.START_LIVE, Target.LIVE_ATTACH_PLUS, Target.LIVE_ATTACH_PHOTO,
        Target.PICKER_FIRST_PHOTO, Target.PICKER_DONE, Target.LIVE_PROMPT_INPUT, Target.SEND_PHOTO,
    )

    @Test fun live_start_failure_restarts_from_start() =
        assertEquals(0, RetryPlan.restartIndex(Target.START_LIVE, photoSeq))

    @Test fun picker_failure_restarts_from_attach_plus() {
        assertEquals(1, RetryPlan.restartIndex(Target.PICKER_FIRST_PHOTO, photoSeq))
        assertEquals(1, RetryPlan.restartIndex(Target.LIVE_ATTACH_PHOTO, photoSeq))
        assertEquals(1, RetryPlan.restartIndex(Target.PICKER_DONE, photoSeq))
    }

    @Test fun send_failure_retries_only_send() =
        assertEquals(6, RetryPlan.restartIndex(Target.SEND_PHOTO, photoSeq))

    @Test fun attach_step_without_plus_in_remaining_list_retries_itself() =
        assertEquals(0, RetryPlan.restartIndex(Target.PICKER_DONE, listOf(Target.PICKER_DONE, Target.SEND_PHOTO)))

    @Test fun unrelated_targets_are_not_retried() {
        assertNull(RetryPlan.restartIndex(Target.SEND_PHOTO, listOf(Target.START_LIVE)))
    }

    /** 2026-12-11 18:36 Seeker: 번역 앱이 다시 뜨는 중이라 8초 안에 버튼을 못 찾았다 — 번역 앱을 다시 띄워 한 번 더 */
    @Test fun translate_entry_failure_restarts_entry() =
        assertEquals(0, RetryPlan.restartIndex(Target.TRANSLATE_ENTRY, listOf(Target.TRANSLATE_ENTRY)))

    /** '시작'은 진입 단계가 실행 중에 끼워 넣는 단계라 목록에는 진입만 있다 */
    @Test fun translate_start_failure_restarts_from_entry() =
        assertEquals(0, RetryPlan.restartIndex(Target.TRANSLATE_START, listOf(Target.TRANSLATE_ENTRY)))
}
