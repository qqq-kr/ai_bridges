package app.geminibridge.a11y

import org.junit.Assert.assertEquals
import org.junit.Test

class StepTimingsTest {
    @Test
    fun formatsSecondsWithTotalFirst() = assertEquals(
        "사진 흐름 1.8s: START_LIVE 1.2 / LIVE_ATTACH_PLUS 0.6",
        StepTimings.format("사진 흐름", listOf(Target.START_LIVE to 1_200L, Target.LIVE_ATTACH_PLUS to 600L)),
    )

    @Test
    fun formatsEmpty() = assertEquals("사진 흐름 0.0s:", StepTimings.format("사진 흐름", listOf()))
}
