package app.geminibridge.a11y

import app.geminibridge.mapping.BridgeAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LiveClickPlanTest {
    @Test
    fun plansStartOrEndWhenToggleLiveAndA11yEnabled() {
        assertEquals(
            ClickStep.Click(Target.START_LIVE),
            LiveClickPlan.plan(BridgeAction.TOGGLE_LIVE, a11yEnabled = true, liveActive = false),
        )
        assertEquals(
            ClickStep.Click(Target.END_LIVE),
            LiveClickPlan.plan(BridgeAction.TOGGLE_LIVE, a11yEnabled = true, liveActive = true),
        )
    }

    @Test
    fun fallsBackToLaunchOnlyWhenA11yDisabled() {
        assertEquals(
            ClickStep.LaunchOnly,
            LiveClickPlan.plan(BridgeAction.TOGGLE_LIVE, a11yEnabled = false, liveActive = false),
        )
        assertEquals(
            ClickStep.LaunchOnly,
            LiveClickPlan.plan(BridgeAction.OPEN_GEMINI, a11yEnabled = false, liveActive = false),
        )
    }

    @Test
    fun returnsNullForNonLaunchActions() {
        assertNull(LiveClickPlan.plan(BridgeAction.SHARE_PHOTO, a11yEnabled = true, liveActive = false))
        assertNull(LiveClickPlan.plan(BridgeAction.NONE, a11yEnabled = true, liveActive = false))
    }

    @Test
    fun plansSendThenStartLiveOrInLiveAttachForShare() {
        assertEquals(
            listOf(Target.SEND_PHOTO, Target.START_LIVE),
            LiveClickPlan.planShare(a11yEnabled = true, liveActive = false),
        )
        assertEquals(
            listOf(
                Target.LIVE_ATTACH_PLUS,
                Target.LIVE_ATTACH_PHOTO,
                Target.PICKER_FIRST_PHOTO,
                Target.PICKER_DONE,
            ),
            LiveClickPlan.planShare(a11yEnabled = true, liveActive = true),
        )
        assertEquals(
            emptyList<Target>(),
            LiveClickPlan.planShare(a11yEnabled = false, liveActive = true),
        )
    }
}
