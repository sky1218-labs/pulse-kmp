package dev.pulse.kmp.ui

import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/** Pure ambient-color logic; artwork decoding lives in the Android layer. */
data class Rgb(val red: Int, val green: Int, val blue: Int)

object AmbientColor {

    val WHITE = Rgb(255, 255, 255)

    // WCAG 2.x luminance weights, shared by luminance and luma below.
    private const val RED_WEIGHT = 0.2126
    private const val GREEN_WEIGHT = 0.7152
    private const val BLUE_WEIGHT = 0.0722

    private const val DESATURATION_FRACTION = 0.3
    private const val INITIAL_SCALE = 0.35
    private const val SCALE_STEP = 0.85
    private const val MIN_SCALE = 0.02
    private const val MAX_DARKEN_STEPS = 10
    private const val MIN_WHITE_CONTRAST = 4.5

    fun relativeLuminance(color: Rgb): Double {
        fun linearizeChannel(channelValue: Int): Double {
            val normalized = channelValue / 255.0
            return if (normalized <= 0.03928) normalized / 12.92
            else ((normalized + 0.055) / 1.055).pow(2.4)
        }
        return RED_WEIGHT * linearizeChannel(color.red) +
            GREEN_WEIGHT * linearizeChannel(color.green) +
            BLUE_WEIGHT * linearizeChannel(color.blue)
    }

    fun contrastRatio(a: Rgb, b: Rgb): Double {
        val firstLuminance = relativeLuminance(a)
        val secondLuminance = relativeLuminance(b)
        val higher = max(firstLuminance, secondLuminance)
        val lower = min(firstLuminance, secondLuminance)
        return (higher + 0.05) / (lower + 0.05)
    }

    /** Desaturate toward luma, then scale toward black until white text reaches 4.5:1. */
    fun darkenForAmbient(color: Rgb): Rgb {
        val luma = RED_WEIGHT * color.red + GREEN_WEIGHT * color.green + BLUE_WEIGHT * color.blue
        fun desaturate(channelValue: Int): Double =
            channelValue + (luma - channelValue) * DESATURATION_FRACTION
        fun scaled(scale: Double) =
            Triple(desaturate(color.red) * scale, desaturate(color.green) * scale, desaturate(color.blue) * scale)

        var scale = INITIAL_SCALE
        var result = scaled(scale)
        var step = 0
        while (step < MAX_DARKEN_STEPS &&
            contrastRatio(WHITE, result.toRgb()) < MIN_WHITE_CONTRAST && scale > MIN_SCALE
        ) {
            scale *= SCALE_STEP
            result = scaled(scale)
            step++
        }
        return result.toRgb()
    }

    private fun Triple<Double, Double, Double>.toRgb(): Rgb = Rgb(
        first.roundToInt().coerceIn(0, 255),
        second.roundToInt().coerceIn(0, 255),
        third.roundToInt().coerceIn(0, 255),
    )
}
