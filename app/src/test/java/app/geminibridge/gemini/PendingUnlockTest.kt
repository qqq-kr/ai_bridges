package app.geminibridge.gemini

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PendingUnlockTest {
    @Test
    fun takenBeforeDeadline() {
        val p = PendingUnlock<String>(windowMs = 30_000L)
        p.set("live", nowMs = 0)
        assertEquals("live", p.take(nowMs = 29_999))
    }

    @Test
    fun expiredAfterWindow() {
        val p = PendingUnlock<String>(windowMs = 30_000L)
        p.set("live", nowMs = 0)
        assertNull(p.take(nowMs = 30_000))
    }

    @Test
    fun takenOnlyOnce() {
        val p = PendingUnlock<String>(windowMs = 30_000L)
        p.set("live", nowMs = 0)
        p.take(nowMs = 1)
        assertNull(p.take(nowMs = 2))
    }

    @Test
    fun newerPressReplacesOlder() {
        val p = PendingUnlock<String>(windowMs = 30_000L)
        p.set("live", nowMs = 0)
        p.set("translate", nowMs = 10_000)
        assertEquals("translate", p.take(nowMs = 35_000))
    }

    @Test
    fun clearDropsPending() {
        val p = PendingUnlock<String>(windowMs = 30_000L)
        p.set("live", nowMs = 0)
        p.clear()
        assertNull(p.take(nowMs = 1))
    }
}
