package app.geminibridge.glasses

import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GlassesCommandQueueTest {
    private fun reply(dataType: Int, workType: Int = 0, err: Int = 0, ing: Int = 0, ip: String? = null) =
        ControlReply(dataType, workType, err, ing, ip, 0, 0, 0)

    @Test
    fun modeCommandMatchesOnlyItsOwnWorkType() {
        val transferMode = byteArrayOf(0x02, 0x01, 0x04)
        assertTrue(ControlReplyMatcher.matches(transferMode, reply(dataType = 1, workType = 4)))
        assertFalse(ControlReplyMatcher.matches(transferMode, reply(dataType = 1, workType = 1)))
        assertFalse(ControlReplyMatcher.matches(transferMode, reply(dataType = 3)))
    }

    @Test
    fun queryCommandMatchesByDataType() {
        val wifiIp = byteArrayOf(0x02, 0x03)
        assertTrue(ControlReplyMatcher.matches(wifiIp, reply(dataType = 3, ip = "192.168.6.1")))
        assertFalse(ControlReplyMatcher.matches(wifiIp, reply(dataType = 1, workType = 4)))
        assertTrue(ControlReplyMatcher.matches(byteArrayOf(0x02, 0x04), reply(dataType = 4)))
    }

    /** 단일 콜백 슬롯(respMap[65])을 흉내 낸다: 새 send 가 이전 콜백을 덮어쓴다. */
    private class SingleSlotTransport : GlassesCommandQueue.Transport {
        val sent = mutableListOf<ByteArray>()
        var slot: ((ControlReply?) -> Unit)? = null
        override fun send(command: ByteArray, onReply: (ControlReply?) -> Unit) {
            sent += command
            slot = onReply
        }
        fun deliver(r: ControlReply) = slot?.invoke(r)
    }

    @Test
    fun secondCommandWaitsUntilFirstReplied() = runTest {
        val t = SingleSlotTransport()
        val q = GlassesCommandQueue(t)
        val first = async { q.send(byteArrayOf(0x02, 0x01, 0x04), timeoutMs = 5_000) }
        val second = async { q.send(byteArrayOf(0x02, 0x03), timeoutMs = 5_000) }
        runCurrent()
        assertEquals("두 번째 명령은 첫 응답 전까지 보내지 않는다", 1, t.sent.size)
        t.deliver(reply(dataType = 1, workType = 4, err = 0))
        runCurrent()
        assertEquals(2, t.sent.size)
        t.deliver(reply(dataType = 3, ip = "192.168.6.1"))
        assertEquals(4, first.await()!!.glassWorkType)
        assertEquals("192.168.6.1", second.await()!!.p2pIp)
    }

    @Test
    fun mismatchedReplyIsIgnoredAndTimesOut() = runTest {
        val t = SingleSlotTransport()
        val q = GlassesCommandQueue(t)
        val r = async { q.send(byteArrayOf(0x02, 0x03), timeoutMs = 1_000) }
        runCurrent()
        t.deliver(reply(dataType = 1, workType = 4)) // 다른 명령의 늦은 응답
        assertNull(r.await())
    }

    @Test
    fun timeoutReleasesQueueForNextCommand() = runTest {
        val t = SingleSlotTransport()
        val q = GlassesCommandQueue(t)
        launch { q.send(byteArrayOf(0x02, 0x01, 0x09), timeoutMs = 500) }
        val next = async { q.send(byteArrayOf(0x02, 0x04), timeoutMs = 5_000) }
        delay(600)
        assertEquals(2, t.sent.size)
        t.deliver(reply(dataType = 4))
        assertEquals(4, next.await()!!.dataType)
    }
}
