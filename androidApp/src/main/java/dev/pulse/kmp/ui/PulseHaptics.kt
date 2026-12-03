package dev.pulse.kmp.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback

/**
 * App-wide haptic feedback (v1.0.8, docs/DECISIONS.md (w)).
 *
 * One central helper: UI code calls semantic methods ([tap],
 * [toggle], [sliderRelease], …) and this class maps them to the
 * official Compose [HapticFeedbackType] constants via
 * [LocalHapticFeedback]. Going through the platform haptic path
 * (instead of the old raw `Vibrator.vibrate(10ms)`) means the
 * system touch-feedback setting is respected automatically, and
 * each platform picks its own light, short effect — Apple-style
 * restraint rather than a fixed buzz.
 *
 * [enabled] is the user's Settings toggle ("觸覺回饋", default on),
 * provided through [LocalPulseHapticsEnabled]; when off, nothing
 * vibrates anywhere. The gating rule itself lives in shared
 * [HapticPolicy] and is unit-tested.
 */
class PulseHaptics(
    private val feedback: HapticFeedback,
    private val enabled: Boolean,
) {
    /** Perform [kind] unless haptics are off. [force] bypasses the
     *  toggle for the one case that needs it: confirming the toggle
     *  itself was just turned ON (it was still off at tap time). */
    fun perform(kind: HapticKind, force: Boolean = false) {
        if (!force && HapticPolicy.resolve(kind, enabled) == null) return
        try {
            feedback.performHapticFeedback(typeFor(kind))
        } catch (t: Throwable) {
            // Haptics are best-effort; never crash a tap for them.
        }
    }

    /** Light tick for ordinary taps and navigation. */
    fun tap() = perform(HapticKind.TAP)

    /** Back-compat name for the pre-1.0.8 call sites. */
    fun tick() = tap()

    /** Switch/toggle feedback, direction-aware. */
    fun toggle(nowOn: Boolean) = perform(HapticPolicy.toggleKind(nowOn))

    fun longPress() = perform(HapticKind.LONG_PRESS)

    /** Detent while scrubbing a slider/wheel — steps only, never continuous. */
    fun sliderTick() = perform(HapticKind.SLIDER_TICK)

    /** Slider released, value committed. */
    fun sliderRelease() = perform(HapticKind.SLIDER_RELEASE)

    /** Primary confirmation (start, jump, download, create…). */
    fun confirm() = perform(HapticKind.CONFIRM)

    /** Destructive confirmation (delete…). */
    fun reject() = perform(HapticKind.REJECT)

    fun dragStart() = perform(HapticKind.DRAG_START)

    fun dragEnd() = perform(HapticKind.DRAG_END)

    private fun typeFor(kind: HapticKind): HapticFeedbackType = when (kind) {
        HapticKind.TAP -> HapticFeedbackType.TextHandleMove
        HapticKind.TOGGLE_ON -> HapticFeedbackType.ToggleOn
        HapticKind.TOGGLE_OFF -> HapticFeedbackType.ToggleOff
        HapticKind.LONG_PRESS -> HapticFeedbackType.LongPress
        HapticKind.SLIDER_TICK -> HapticFeedbackType.SegmentTick
        HapticKind.SLIDER_RELEASE -> HapticFeedbackType.GestureEnd
        HapticKind.CONFIRM -> HapticFeedbackType.Confirm
        HapticKind.REJECT -> HapticFeedbackType.Reject
        HapticKind.DRAG_START -> HapticFeedbackType.LongPress
        HapticKind.DRAG_END -> HapticFeedbackType.GestureEnd
    }
}

/** The Settings "觸覺回饋" toggle, provided at the app root. */
val LocalPulseHapticsEnabled = compositionLocalOf { true }

@Composable
fun rememberPulseHaptics(): PulseHaptics {
    val feedback = LocalHapticFeedback.current
    val enabled = LocalPulseHapticsEnabled.current
    return remember(feedback, enabled) { PulseHaptics(feedback, enabled) }
}
