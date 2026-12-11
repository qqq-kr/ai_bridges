package app.geminibridge.glasses

import app.geminibridge.log.EventLog
import com.oudmon.ble.base.communication.LargeDataHandler
import com.oudmon.ble.base.communication.bigData.resp.GlassModelControlResponse
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** glassesControl 응답에서 판단에 쓰는 필드 (SDK GlassModelControlResponse 사본 — 테스트 가능하게). */
data class ControlReply(
    val dataType: Int,
    val glassWorkType: Int,
    val errorCode: Int,
    val workTypeIng: Int,
    val p2pIp: String?,
    val imageCount: Int,
    val videoCount: Int,
    val recordCount: Int,
) {
    fun summary(): String =
        "dataType=$dataType workType=$glassWorkType err=$errorCode ing=$workTypeIng" +
            (if (p2pIp != null) " ip=$p2pIp" else "") +
            (if (dataType == 4) " media=$imageCount/$videoCount/$recordCount" else "")
}

/**
 * 응답이 어느 명령의 것인지 판별한다. SDK GlassModelControlResponse.acceptData 디컴파일 결과:
 * byte[7]=dataType, dataType==1 이면 byte[8]=glassWorkType(요청한 모드), byte[9]=errorCode, byte[10]=workTypeIng.
 * 명령 02 0X … 의 응답 dataType 은 X, 02 01 Y … 의 응답은 glassWorkType=Y 로 가정한다.
 */
object ControlReplyMatcher {
    fun matches(command: ByteArray, reply: ControlReply): Boolean {
        if (command.size < 2) return false
        val expectedType = command[1].toInt() and 0xFF
        if (reply.dataType != expectedType) return false
        if (expectedType == 1 && command.size >= 3) {
            return reply.glassWorkType == (command[2].toInt() and 0xFF)
        }
        return true
    }
}

/**
 * 벤더 SDK 의 glassesControl() 은 응답 콜백을 respMap[65] **한 칸**에만 저장한다(바이트코드 확인).
 * 명령을 겹쳐 보내면 앞 명령의 응답이 뒤 명령의 콜백으로 간다 — 예: 02 01 04 응답이 02 03(IP 조회)
 * 콜백으로 가서 엉터리 IP(6.1.0.0)가 되거나, 전송 모드 응답이 "없음"으로 보였다(2026-12-10 실측).
 * 이 큐는 명령을 한 번에 하나씩 보내고, 응답을 명령과 대조해 맞는 것만 돌려준다.
 */
class GlassesCommandQueue(
    private val transport: Transport,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {
    fun interface Transport {
        fun send(command: ByteArray, onReply: (ControlReply?) -> Unit)
    }

    private val mutex = Mutex()

    suspend fun send(command: ByteArray, timeoutMs: Long = DEFAULT_TIMEOUT_MS): ControlReply? =
        mutex.withLock {
            val hex = command.toHex()
            val deferred = CompletableDeferred<ControlReply>()
            val sentAt = System.nanoTime()
            runCatching {
                transport.send(command) { reply ->
                    if (reply == null) return@send
                    if (ControlReplyMatcher.matches(command, reply)) {
                        deferred.complete(reply)
                    } else {
                        log("cmd", "응답 불일치 무시 [$hex] ← ${reply.summary()}")
                    }
                }
            }.onFailure { error ->
                log("cmd", "명령 전송 실패 [$hex]: ${error.message}")
                return@withLock null
            }
            val result = withTimeoutOrNull(timeoutMs) { deferred.await() }
            val ms = (System.nanoTime() - sentAt) / 1_000_000
            if (result != null) {
                log("cmd", "[$hex] → ${result.summary()} (${ms}ms)")
            } else {
                log("cmd", "[$hex] 응답 없음 (${timeoutMs}ms)")
            }
            result
        }

    /** 결과를 기다리지 않는 호출자용. 순서는 send 와 같은 줄을 따른다. */
    fun enqueue(
        command: ByteArray,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        onReply: ((ControlReply?) -> Unit)? = null,
    ) {
        scope.launch {
            val reply = send(command, timeoutMs)
            onReply?.invoke(reply)
        }
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS = 2_500L

        /** 테스트에서 android.util.Log 를 피하려고 교체 가능. */
        @Volatile
        var log: (String, String) -> Unit = { tag, msg -> EventLog.add(tag, msg) }

        private fun ByteArray.toHex(): String = joinToString(" ") { "%02X".format(it.toInt() and 0xFF) }
    }
}

/** 앱 전역 단일 큐 — 모든 glassesControl 호출은 이것을 거친다. */
object GlassesCommands {
    val queue = GlassesCommandQueue(
        transport = { command, onReply ->
            LargeDataHandler.getInstance().glassesControl(command) { _, rsp ->
                onReply(rsp?.toReply())
            }
        },
    )

    private fun GlassModelControlResponse.toReply() = ControlReply(
        dataType = dataType,
        glassWorkType = glassWorkType,
        errorCode = errorCode,
        workTypeIng = workTypeIng,
        p2pIp = p2pIp,
        imageCount = imageCount,
        videoCount = videoCount,
        recordCount = recordCount,
    )
}
