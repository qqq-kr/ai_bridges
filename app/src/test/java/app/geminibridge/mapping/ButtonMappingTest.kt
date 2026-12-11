package app.geminibridge.mapping

import app.geminibridge.glasses.GlassesEvent
import org.junit.Assert.assertEquals
import org.junit.Test

class ButtonMappingTest {
    @Test
    fun defaultMappingRoutesAiAndPhotoAndIgnoresOthers() {
        val mapping = ButtonMapping()
        assertEquals(BridgeAction.TOGGLE_LIVE, mapping.actionFor(GlassesEvent.AiButton))
        assertEquals(BridgeAction.SHARE_PHOTO, mapping.actionFor(GlassesEvent.PhotoReady))
        assertEquals(BridgeAction.NONE, mapping.actionFor(GlassesEvent.Unknown(9)))
        assertEquals(BridgeAction.NONE, mapping.actionFor(GlassesEvent.Battery(byteArrayOf(0, 0, 0, 0, 0, 0, 5, 80))))
    }

    @Test
    fun recordLongPressDefaultsToTranslate() {
        assertEquals(BridgeAction.OPEN_TRANSLATE, ButtonMapping().aiLong)
        assertEquals(BridgeAction.NONE, ButtonMapping().actionFor(GlassesEvent.Temperature(40)))
    }

    @Test
    fun customAiMappingIsRespected() {
        val mapping = ButtonMapping(ai = BridgeAction.OPEN_GEMINI)
        assertEquals(BridgeAction.OPEN_GEMINI, mapping.actionFor(GlassesEvent.AiButton))
    }
}
