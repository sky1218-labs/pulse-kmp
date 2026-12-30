package dev.pulse.kmp.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback

/** App-wide haptics (DECISIONS (w), (ai)); gating lives in shared [HapticPolicy]. */
class PulseHaptics(
    private val feedback: HapticFeedback,
    private val isEnabled: Boolean,
) {
    /** Perform [kind] unless off. [force] bypasses the toggle (confirming the toggle itself was just turned ON). */
    fun perform(kind: HapticKind, force: Boolean = false) {
        if (!force && HapticPolicy.resolveIfEnabled(kind, isEnabled) == null) return
        try {
            feedback.performHapticFeedback(typeFor(kind))
        } catch (error: Throwable) {
            // Haptics are best-effort; never crash a tap for them.
        }
    }

    fun tap() = perform(HapticKind.TAP)

    fun toggle(isNowOn: Boolean) = perform(HapticPolicy.kindForToggleState(isNowOn))

    fun longPress() = perform(HapticKind.LONG_PRESS)

    fun sliderTick() = perform(HapticKind.SLIDER_TICK)

    fun sliderRelease() = perform(HapticKind.SLIDER_RELEASE)

    fun confirm() = perform(HapticKind.CONFIRM)

    fun reject() = perform(HapticKind.REJECT)

    fun dragStart() = perform(HapticKind.DRAG_START)

    fun dragEnd() = perform(HapticKind.DRAG_END)

    private fun typeFor(kind: HapticKind): HapticFeedbackType = when (kind) {
        HapticKind.TAP -> HapticFeedbackType.VirtualKey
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

/** The Settings haptics toggle, provided at the app root. */
val LocalPulseHapticsEnabled = compositionLocalOf { true }

@Composable
fun rememberPulseHaptics(): PulseHaptics {
    val feedback = LocalHapticFeedback.current
    val isEnabled = LocalPulseHapticsEnabled.current
    return remember(feedback, isEnabled) { PulseHaptics(feedback, isEnabled) }
}
