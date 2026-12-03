package dev.pulse.kmp.ui

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

/**
 * Light haptic feedback — ported from the design spec's haptics.ts:
 * a 10ms tick, only on playback controls, primary confirmations and
 * sleep-timer setting. Never during scrolling or dragging.
 */
class PulseHaptics(context: Context) {
    private val vibrator: Vibrator? =
        context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator

    fun tick() {
        val v = vibrator ?: return
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                v.vibrate(VibrationEffect.createOneShot(10L, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                v.vibrate(10L)
            }
        } catch (t: Throwable) {
            // Haptics are best-effort; never crash a tap for them.
        }
    }
}

@Composable
fun rememberPulseHaptics(): PulseHaptics {
    val context = LocalContext.current
    return remember(context) { PulseHaptics(context) }
}
