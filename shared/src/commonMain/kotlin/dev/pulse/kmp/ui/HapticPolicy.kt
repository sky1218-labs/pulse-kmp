package dev.pulse.kmp.ui

/**
 * Semantic haptic kinds for the whole app (v1.0.8, docs/DECISIONS.md
 * (w)). UI code names *what happened* (a tap, a toggle, a slider
 * release); the Android side maps each kind to the platform
 * `HapticFeedbackType` with the matching official semantics, so
 * intensity stays consistent and restrained everywhere instead of
 * each call site inventing its own vibration.
 */
enum class HapticKind {
    /** Ordinary tap / navigation / list-item press. The lightest tick. */
    TAP,

    /** A switch or toggle turned on. */
    TOGGLE_ON,

    /** A switch or toggle turned off. */
    TOGGLE_OFF,

    /** Long-press recognised (e.g. drag handle grabbed). */
    LONG_PRESS,

    /** Slider/wheel detent while scrubbing — only at steps, never continuous. */
    SLIDER_TICK,

    /** Slider released (value committed). */
    SLIDER_RELEASE,

    /** Primary confirmation (start timer, jump, download, create). */
    CONFIRM,

    /** Destructive confirmation (delete). */
    REJECT,

    /** Drag-reorder item picked up. */
    DRAG_START,

    /** Drag-reorder item dropped. */
    DRAG_END,
}

/**
 * Pure gating logic: when the user turned haptics off in Settings,
 * every kind resolves to null (no feedback at all). Kept in shared
 * code so the rule is unit-tested without a device.
 */
object HapticPolicy {

    fun resolve(kind: HapticKind, enabled: Boolean): HapticKind? =
        if (enabled) kind else null

    /** Toggle direction helper so call sites cannot mix on/off up. */
    fun toggleKind(nowOn: Boolean): HapticKind =
        if (nowOn) HapticKind.TOGGLE_ON else HapticKind.TOGGLE_OFF
}
