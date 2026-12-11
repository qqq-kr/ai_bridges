package app.geminibridge.photo

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoFlowGuardTest {
    @Test
    fun beginThenSecondBeginRejected() {
        val g = PhotoFlowGuard()
        assertTrue(g.tryBegin(0))
        assertFalse(g.tryBegin(100))
    }

    @Test
    fun quietWindowAfterFinish() {
        val g = PhotoFlowGuard()
        g.tryBegin(0)
        g.finish(1_000)
        assertFalse(g.tryBegin(8_999))
        assertTrue(g.tryBegin(9_000))
    }

    @Test
    fun abortReleasesImmediately() {
        val g = PhotoFlowGuard()
        g.tryBegin(0)
        g.abort()
        assertTrue(g.tryBegin(1))
    }

    @Test
    fun maxHoldReleasesStuckFlow() {
        val g = PhotoFlowGuard()
        g.tryBegin(0)
        assertTrue(g.tryBegin(60_000))
    }

    @Test
    fun busyWhileRunningAndQuietWindow() {
        val g = PhotoFlowGuard()
        assertFalse(g.isBusy(0))
        g.tryBegin(0)
        assertTrue(g.isBusy(5_000))
        g.finish(6_000)
        assertTrue(g.isBusy(13_999))
        assertFalse(g.isBusy(14_000))
    }
}
