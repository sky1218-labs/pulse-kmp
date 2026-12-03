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

/** Gating: haptics off in Settings resolves every kind to null. */
object HapticPolicy {

    fun resolve(kind: HapticKind, enabled: Boolean): HapticKind? =
        if (enabled) kind else null

    fun toggleKind(nowOn: Boolean): HapticKind =
        if (nowOn) HapticKind.TOGGLE_ON else HapticKind.TOGGLE_OFF
}
