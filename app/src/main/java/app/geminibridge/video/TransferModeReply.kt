package app.geminibridge.video

import app.geminibridge.glasses.ControlReply

/**
 * 02 01 04(Wi-Fi 전송 모드) 응답 해석.
 * 근거: CyanBridge GlassesMediaSyncCoordinator.kt:860 (dataType==1 && errorCode==1 → Wi-Fi Direct 켜짐),
 * 참고 구현 SyncChecks.kt:31-41 (errorCode==0 → 바쁨, workTypeIng 1/6=카메라 2=영상 5=OTA 7=AI 8=녹음, 4=이미 전송 모드).
 */
enum class TransferModeReply {
    ON,
    BUSY,
    NO_REPLY,
    ;

    companion object {
        private const val WORK_TRANSFER = 4

        fun of(reply: ControlReply?): TransferModeReply = when {
            reply == null -> NO_REPLY
            reply.errorCode == 1 -> ON
            reply.workTypeIng == WORK_TRANSFER -> ON
            else -> BUSY
        }
    }
}
