package app.geminibridge.photo

import java.io.ByteArrayOutputStream
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThumbnailFetcherTest {
    private fun frame(totalCount: Int, index: Int, payload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        repeat(7) { out.write(0) }
        out.write(totalCount and 0xFF)
        out.write((totalCount ushr 8) and 0xFF)
        out.write(index and 0xFF)
        out.write((index ushr 8) and 0xFF)
        out.write(payload)
        return out.toByteArray()
    }

    @Test
    fun reassemblesMultiPacketThumbnailAndDetachesCleanly() = runTest {
        val part0 = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0x01, 0x02)
        val part1 = byteArrayOf(0x03, 0x04, 0xFF.toByte(), 0xD9.toByte())
        var detached = false
        var now = 0L

        val transport = object : ThumbnailFetcher.Transport {
            private var cb: ((ByteArray) -> Unit)? = null
            override fun attach(callback: (ByteArray) -> Unit) {
                cb = callback
            }

            override fun request(index: Int) {
                when (index) {
                    0 -> cb?.invoke(frame(2, 0, part0))
                    1 -> cb?.invoke(frame(2, 1, part1))
                }
            }

            override fun detach() {
                detached = true
            }
        }

        val progress = mutableListOf<Pair<Int, Int>>()
        val result = ThumbnailFetcher.receive(
            transport = transport,
            timeoutMs = 5_000L,
            settleMs = 0L,
            quietMs = 0L,
            drainLimitMs = 10L,
            clock = { now.also { now += 100L } },
            decode = { it.size == 8 },
            onProgress = { r, t -> progress.add(r to t) },
        )

        assertArrayEquals(part0 + part1, result)
        assertTrue(detached)
        assertTrue(progress == listOf(1 to 2, 2 to 2))
    }

    @Test
    fun returnsNullOnMalformedOrEmptyTransfer() = runTest {
        var detached = false
        var now = 0L

        val transport = object : ThumbnailFetcher.Transport {
            private var cb: ((ByteArray) -> Unit)? = null
            override fun attach(callback: (ByteArray) -> Unit) {
                cb = callback
            }

            override fun request(index: Int) {
                cb?.invoke(byteArrayOf(1, 2, 3))
            }

            override fun detach() {
                detached = true
            }
        }

        val result = ThumbnailFetcher.receive(
            transport = transport,
            timeoutMs = 1_000L,
            settleMs = 0L,
            quietMs = 0L,
            drainLimitMs = 10L,
            clock = { now.also { now += 100L } },
            decode = { true },
        )

        assertNull(result)
        assertTrue(detached)
    }
}
