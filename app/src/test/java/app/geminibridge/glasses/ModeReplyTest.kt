package app.geminibridge.glasses

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModeReplyTest {
    private fun r(err: Int, ing: Int) = ControlReply(1, 1, err, ing, null, 0, 0, 0)

    @Test
    fun shutterAcceptedWhenErrMinus1_realLog() {
        // 03:00:13.853 [02 01 01] → err=-1 ing=0 이후 사진 030014985 생성
        assertFalse(ModeReply.isBusy(r(err = -1, ing = 0)))
    }

    @Test
    fun shutterRefusedWhileTransferModeOrAiPhoto_realLog() {
        // 03:00:25.645 err=0 ing=4 (전송 모드 종료 1.1초 뒤) → 사진 안 생김
        assertTrue(ModeReply.isBusy(r(err = 0, ing = 4)))
        // 02:59:54.056 err=0 ing=6 (AI 촬영 중)
        assertTrue(ModeReply.isBusy(r(err = 0, ing = 6)))
    }

    @Test
    fun noReplyIsNotTreatedAsBusy() {
        assertFalse(ModeReply.isBusy(null))
    }
}
