package app.geminibridge.a11y

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslateRepeatDetectorTest {
    private val echo = listOf("A", "감사합니다", "A", "감사합니다", "A", "감사합니다", "A")

    @Test
    fun fourRepeatsTrigger() = assertTrue(TranslateRepeatDetector().onTranscript(echo, 0))

    @Test
    fun threeRepeatsDoNotTrigger() =
        assertFalse(TranslateRepeatDetector().onTranscript(listOf("A", "감사합니다", "A", "감사합니다", "A"), 0))

    @Test
    fun cooldownSuppresses() {
        val d = TranslateRepeatDetector()
        assertTrue(d.onTranscript(echo, 0))
        assertFalse(d.onTranscript(echo, 10_000))
        assertTrue(d.onTranscript(echo, 31_000))
    }

    @Test
    fun blankIgnored() = assertFalse(TranslateRepeatDetector().onTranscript(listOf("", " ", "", "", ""), 0))

    @Test
    fun onlyRecentWindowCounts() {
        // 오래전 4번 + 최근 다른 문장 12줄이면 반복 아님
        val lines = List(4) { "A" } + List(12) { "B$it" } + listOf("A")
        assertFalse(TranslateRepeatDetector().onTranscript(lines, 0))
    }
}
