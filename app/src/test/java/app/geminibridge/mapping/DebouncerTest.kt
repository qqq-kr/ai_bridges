package app.geminibridge.mapping

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DebouncerTest {
    @Test
    fun suppressesSameKeyWithinWindowAndAllowsDifferentKeyOrAfterWindow() {
        var now = 0L
        val debouncer = Debouncer(windowMs = 1_000L, now = { now })

        assertTrue(debouncer.allow(ButtonKey.AI))

        now = 500L
        assertFalse(debouncer.allow(ButtonKey.AI))

        now = 600L
        assertTrue(debouncer.allow(ButtonKey.PHOTO))

        now = 1_001L
        assertTrue(debouncer.allow(ButtonKey.AI))
    }
}
