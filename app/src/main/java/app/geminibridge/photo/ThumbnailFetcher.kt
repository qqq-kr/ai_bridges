package app.geminibridge.photo

import android.graphics.BitmapFactory
import android.os.SystemClock
import app.geminibridge.log.EventLog
import com.oudmon.ble.base.communication.ILargeDataResponse
import com.oudmon.ble.base.communication.LargeDataHandler
import com.oudmon.ble.base.communication.bigData.resp.PictureThumbnailsResponse
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

object ThumbnailFetcher {
    private const val MAX_BYTES = 4 * 1024 * 1024

    /** 2026-12-10 실측: Live 일시정지 직후엔 1~2번째 시도가 1초 안에 끊기곤 한다(4패킷→0패킷) — 4번까지 다시 받는다. */
    private const val MAX_ATTEMPTS = 4
    private const val SETTLE_MS = 250L
    private const val QUIET_MS = 200L
    private const val DRAIN_LIMIT_MS = 1_500L

    private val busy = AtomicBoolean(false)

    interface Transport {
        fun attach(callback: (ByteArray) -> Unit)
        fun request(index: Int)
        fun detach()
    }

    suspend fun fetchLatest(
        timeoutMs: Long = 60_000L,
        ahead: Int = 2,
        stallMs: Long = 4_500L,
        onProgress: ((received: Int, total: Int) -> Unit)? = null,
    ): ByteArray? {
        if (!busy.compareAndSet(false, true)) {
            EventLog.add("photo", "썸네일 수신 중복 요청 무시")
            return null
        }
        return try {
            app.geminibridge.glasses.BleLinkTuner.tuneForFastTransfer()
            receive(
                transport = SdkTransport(),
                timeoutMs = timeoutMs,
                ahead = ahead,
                stallMs = stallMs,
                decode = ::isCompleteJpeg,
                onProgress = onProgress,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            EventLog.add("photo", "썸네일 수신 실패: ${e.message}")
            null
        } finally {
            busy.set(false)
        }
    }

    internal suspend fun receive(
        transport: Transport,
        timeoutMs: Long = 8_000L,
        ahead: Int = 1,
        stallMs: Long = 4_500L,
        settleMs: Long = SETTLE_MS,
        quietMs: Long = QUIET_MS,
        drainLimitMs: Long = DRAIN_LIMIT_MS,
        clock: () -> Long = SystemClock::elapsedRealtime,
        decode: (ByteArray) -> Boolean = ::isCompleteJpeg,
        onProgress: ((received: Int, total: Int) -> Unit)? = null,
    ): ByteArray? {
        val lock = Any()
        var currentAttempt: Attempt? = null
        var lastPacketAt = clock()

        try {
            transport.attach { frame ->
                synchronized(lock) {
                    lastPacketAt = clock()
                    currentAttempt?.accept(frame)
                }
            }
            delay(settleMs)

            val deadline = clock() + timeoutMs
            repeat(MAX_ATTEMPTS) { attemptNum ->
                val remaining = deadline - clock()
                if (remaining <= 0L) return null

                val attempt = Attempt(
                    ahead = ahead.coerceIn(1, 4),
                    onProgress = onProgress,
                ) { index -> transport.request(index) }
                val startedAt = clock()
                synchronized(lock) {
                    currentAttempt = attempt
                    lastPacketAt = startedAt
                    attempt.start()
                }
                val bytes = try {
                    awaitWithStall(
                        attempt = attempt,
                        startedAt = startedAt,
                        deadline = deadline,
                        stallMs = stallMs,
                        clock = clock,
                        lastPacket = { synchronized(lock) { lastPacketAt } },
                    )
                } finally {
                    synchronized(lock) { currentAttempt = null }
                }

                if (bytes != null && decode(bytes)) {
                    EventLog.add("photo", "썸네일 수신 성공 (${bytes.size} bytes, packets=${attempt.nextIndex})")
                    return bytes
                }

                EventLog.add("photo", "썸네일 시도 #${attemptNum + 1} 실패 (packets=${attempt.nextIndex}, bytes=${attempt.bytes.size()})")
                if (attemptNum < MAX_ATTEMPTS - 1) {
                    drain(clock, quietMs, drainLimitMs) { synchronized(lock) { lastPacketAt } }
                }
            }
            return null
        } finally {
            synchronized(lock) { currentAttempt = null }
            withContext(NonCancellable) {
                try {
                    drain(clock, quietMs, drainLimitMs) { synchronized(lock) { lastPacketAt } }
                } finally {
                    synchronized(lock) { transport.detach() }
                }
            }
        }
    }

    private suspend fun awaitWithStall(
        attempt: Attempt,
        startedAt: Long,
        deadline: Long,
        stallMs: Long,
        clock: () -> Long,
        lastPacket: () -> Long,
    ): ByteArray? {
        while (true) {
            withTimeoutOrNull(100L) { attempt.result.await() }
            if (attempt.result.isCompleted) return attempt.result.await()
            val now = clock()
            if (now >= deadline) return null
            if (now - maxOf(startedAt, lastPacket()) >= stallMs) return null
        }
    }

    private suspend fun drain(
        clock: () -> Long,
        quietMs: Long,
        drainLimitMs: Long,
        lastPacket: () -> Long,
    ): Boolean {
        val started = clock()
        while (clock() - maxOf(started, lastPacket()) < quietMs) {
            if (clock() - started >= drainLimitMs) return false
            delay(minOf(quietMs, 50L))
        }
        return true
    }

    internal fun isCompleteJpeg(bytes: ByteArray): Boolean {
        if (bytes.size !in 4..MAX_BYTES) return false
        if (bytes[0] != 0xFF.toByte() || bytes[1] != 0xD8.toByte()) return false
        if (bytes[bytes.lastIndex - 1] != 0xFF.toByte() || bytes.last() != 0xD9.toByte()) return false
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let {
            it.recycle()
            true
        } ?: false
    }

    private class Attempt(
        private val ahead: Int,
        private val onProgress: ((received: Int, total: Int) -> Unit)? = null,
        private val request: (Int) -> Unit,
    ) {
        val result = CompletableDeferred<ByteArray?>()
        val bytes = ByteArrayOutputStream()
        var nextIndex = 0
        private var totalCount = -1
        private var requested = -1

        fun start() {
            requested = 0
            request(0)
        }

        fun accept(frame: ByteArray) {
            if (result.isCompleted) return
            if (frame.size < 11) {
                result.complete(null)
                return
            }
            val count = u16(frame, 7)
            val index = u16(frame, 9)
            if (nextIndex == 0 && index != 0) return
            if (count == 0) {
                result.complete(null)
                return
            }
            if (index < nextIndex) return
            if (index != nextIndex ||
                index >= count ||
                (totalCount != -1 && totalCount != count) ||
                frame.size == 11 ||
                bytes.size() + frame.size - 11 > MAX_BYTES
            ) {
                result.complete(null)
                return
            }
            totalCount = count
            bytes.write(frame, 11, frame.size - 11)
            nextIndex++
            onProgress?.let { cb -> runCatching { cb(nextIndex, totalCount) } }
            if (nextIndex == totalCount) {
                result.complete(bytes.toByteArray())
                return
            }
            try {
                val lastToRequest = minOf(nextIndex + ahead - 1, totalCount - 1)
                while (requested < lastToRequest) {
                    request(++requested)
                }
            } catch (e: Exception) {
                result.completeExceptionally(e)
            }
        }

        private fun u16(data: ByteArray, offset: Int): Int =
            (data[offset].toInt() and 0xFF) or ((data[offset + 1].toInt() and 0xFF) shl 8)
    }

    private class SdkTransport : Transport {
        private val sdk = LargeDataHandler.getInstance()
        private val requestPacket = LargeDataHandler::class.java
            .getDeclaredMethod("syncPictureThumbnails", Int::class.javaPrimitiveType)
            .apply { isAccessible = true }
        private var handler: ILargeDataResponse<PictureThumbnailsResponse>? = null

        override fun attach(callback: (ByteArray) -> Unit) {
            val owned = ILargeDataResponse<PictureThumbnailsResponse> { opcode, response ->
                if ((opcode and 0xFF) == 0xFD && response.subData != null) {
                    callback(response.subData)
                }
            }
            check(sdk.respMap.putIfAbsent(-3, owned) == null) {
                "Thumbnail response slot (-3) is already owned"
            }
            handler = owned
        }

        override fun request(index: Int) {
            requestPacket.invoke(sdk, index)
        }

        override fun detach() {
            handler?.let { sdk.respMap.remove(-3, it) }
            handler = null
        }
    }
}
