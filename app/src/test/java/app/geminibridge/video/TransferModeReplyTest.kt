package app.geminibridge.video

import app.geminibridge.glasses.ControlReply
import org.junit.Assert.assertEquals
import org.junit.Test

class TransferModeReplyTest {
    private fun r(err: Int, ing: Int = 0) = ControlReply(1, 4, err, ing, null, 0, 0, 0)

    @Test
    fun errorCode1MeansWifiDirectOn() {
        // 참고 구현 GlassesMediaSyncCoordinator.kt:860, 실측 02:33 성공 때 err=1
        assertEquals(TransferModeReply.ON, TransferModeReply.of(r(err = 1)))
    }

    @Test
    fun errorCode0MeansBusy() {
        // 참고 구현 SyncChecks.kt:31-41 — workTypeIng 1/6=카메라. 실측 02:40 셔터 직후 err=0 → 안경이 Wi-Fi 안 켬
        assertEquals(TransferModeReply.BUSY, TransferModeReply.of(r(err = 0, ing = 1)))
    }

    @Test
    fun busyButAlreadyInTransferModeCountsAsOn() {
        assertEquals(TransferModeReply.ON, TransferModeReply.of(r(err = 0, ing = 4)))
    }

    @Test
    fun noReplyIsDistinct() {
        assertEquals(TransferModeReply.NO_REPLY, TransferModeReply.of(null))
    }
}
