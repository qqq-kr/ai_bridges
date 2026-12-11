package app.geminibridge.log

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class EventLogTest {
    private lateinit var originalLogcat: (String, String) -> Unit

    @Before
    fun setUp() {
        originalLogcat = EventLog.logcat
        EventLog.logcat = { _, _ -> }
        EventLog.clear()
    }

    @After
    fun tearDown() {
        EventLog.clear()
        EventLog.logcat = originalLogcat
    }

    @Test
    fun keepsLast200Lines() {
        for (i in 0 until 205) {
            EventLog.add("test", "msg$i")
        }

        val current = EventLog.lines.value
        assertEquals(200, current.size)
        assertTrue("Expected first line to contain msg5, got: ${current.first()}", current.first().contains("msg5"))
        assertTrue("Expected last line to contain msg204, got: ${current.last()}", current.last().contains("msg204"))
    }
}
