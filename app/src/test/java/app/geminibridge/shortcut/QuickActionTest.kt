package app.geminibridge.shortcut

import app.geminibridge.mapping.BridgeAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QuickActionTest {
    @Test
    fun parsesKnownIds() {
        assertEquals(QuickAction.LIVE, QuickAction.fromId("live"))
        assertEquals(QuickAction.TRANSLATE, QuickAction.fromId("translate"))
        assertEquals(QuickAction.PHONE_PHOTO, QuickAction.fromId("phone_photo"))
    }

    @Test
    fun unknownOrNullIsNull() {
        assertNull(QuickAction.fromId(null))
        assertNull(QuickAction.fromId("bogus"))
    }

    @Test
    fun mapsToBridgeActions() {
        assertEquals(BridgeAction.TOGGLE_LIVE, QuickAction.LIVE.bridgeAction)
        assertEquals(BridgeAction.OPEN_TRANSLATE, QuickAction.TRANSLATE.bridgeAction)
        assertNull(QuickAction.PHONE_PHOTO.bridgeAction)
    }
}
