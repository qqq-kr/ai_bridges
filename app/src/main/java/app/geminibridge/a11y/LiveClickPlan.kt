package app.geminibridge.a11y

import app.geminibridge.mapping.BridgeAction

sealed interface ClickStep {
    data object LaunchOnly : ClickStep
    data class Click(val target: Target) : ClickStep
}

object LiveClickPlan {
    fun plan(
        action: BridgeAction,
        a11yEnabled: Boolean,
        liveActive: Boolean,
    ): ClickStep? = when (action) {
        BridgeAction.TOGGLE_LIVE -> when {
            !a11yEnabled -> ClickStep.LaunchOnly
            liveActive -> ClickStep.Click(Target.END_LIVE)
            else -> ClickStep.Click(Target.START_LIVE)
        }
        BridgeAction.OPEN_GEMINI -> ClickStep.LaunchOnly
        BridgeAction.NONE, BridgeAction.SHARE_PHOTO, BridgeAction.LIVE_CAMERA_SHARE, BridgeAction.OPEN_TRANSLATE -> null
    }

    fun planShare(a11yEnabled: Boolean, liveActive: Boolean = false): List<Target> {
        if (!a11yEnabled) return emptyList()
        return if (liveActive) {
            listOf(
                Target.LIVE_ATTACH_PLUS,
                Target.LIVE_ATTACH_PHOTO,
                Target.PICKER_FIRST_PHOTO,
                Target.PICKER_DONE,
            )
        } else {
            listOf(Target.SEND_PHOTO, Target.START_LIVE)
        }
    }
}
