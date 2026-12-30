package dev.pulse.kmp.ui

/** Semantic haptic kinds (docs/DECISIONS.md (w)); Android maps each to platform `HapticFeedbackType`. */
enum class HapticKind {
    TAP,
    TOGGLE_ON,
    TOGGLE_OFF,
    LONG_PRESS,
    SLIDER_TICK,
    SLIDER_RELEASE,
    CONFIRM,
    REJECT,
    DRAG_START,
    DRAG_END,
}

object HapticPolicy {

    fun resolveIfEnabled(kind: HapticKind, isEnabled: Boolean): HapticKind? =
        if (isEnabled) kind else null

    fun kindForToggleState(isNowOn: Boolean): HapticKind =
        if (isNowOn) HapticKind.TOGGLE_ON else HapticKind.TOGGLE_OFF
}
