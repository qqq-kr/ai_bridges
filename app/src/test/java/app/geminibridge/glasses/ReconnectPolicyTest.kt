package app.geminibridge.glasses

import org.junit.Assert.assertEquals
import org.junit.Test

class ReconnectPolicyTest {
    @Test
    fun backsOffExponentiallyUpTo30Seconds() {
        assertEquals(2_000L, ReconnectPolicy.delayMs(0))
        assertEquals(4_000L, ReconnectPolicy.delayMs(1))
        assertEquals(8_000L, ReconnectPolicy.delayMs(2))
        assertEquals(16_000L, ReconnectPolicy.delayMs(3))
        assertEquals(30_000L, ReconnectPolicy.delayMs(4))
        assertEquals(30_000L, ReconnectPolicy.delayMs(50))
    }
}
