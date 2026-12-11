package app.geminibridge.glasses

/**
 * 02 01 X(모드 명령) 응답 해석. 실측(2026-12-10)과 참고 구현(SyncChecks.kt:31-41)이 일치:
 * errorCode == 0 → 안경이 다른 작업 중이라 거절(workTypeIng = 그 작업: 1/6 카메라·AI 촬영, 4 전송 모드 …).
 * 셔터(02 01 01)는 err=-1 일 때 실제로 사진이 생겼다.
 */
object ModeReply {
    fun isBusy(reply: ControlReply?): Boolean =
        reply != null && reply.dataType == 1 && reply.errorCode == 0
}
