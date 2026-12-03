package dev.pulse.kmp.ui

import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Artwork → ambient colour for the Now Playing backdrop.
 *
 * Ported 1:1 from the design spec's `src/utils/artworkColor.ts`: the
 * average colour of the current track's artwork is desaturated 30%
 * toward its own luma, scaled toward black (start 0.35, ×0.85 steps,
 * at most 10), until white text on it keeps WCAG AA contrast (≥ 4.5:1).
 *
 * Pure logic only — bitmap decoding and averaging live in the Android
 * layer, which feeds the average RGB in here. Results are cached in
 * memory per artwork by the caller; nothing is persisted.
 */
data class Rgb(val r: Int, val g: Int, val b: Int)

object AmbientColor {

    val WHITE = Rgb(255, 255, 255)

    /** sRGB relative luminance (WCAG 2.x). */
    fun relativeLuminance(color: Rgb): Double {
        fun channel(v: Int): Double {
            val s = v / 255.0
            return if (s <= 0.03928) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(color.r) + 0.7152 * channel(color.g) + 0.0722 * channel(color.b)
    }

    /** WCAG contrast ratio between two colours (1–21). */
    fun contrastRatio(a: Rgb, b: Rgb): Double {
        val la = relativeLuminance(a)
        val lb = relativeLuminance(b)
        val hi = max(la, lb)
        val lo = min(la, lb)
        return (hi + 0.05) / (lo + 0.05)
    }

    /**
     * Darken a colour for use as the Now Playing ambient gradient stop:
     * desaturate 30% toward its own luma, scale toward black, then keep
     * scaling (×0.85 steps) until white text on it reaches 4.5:1 contrast.
     */
    fun darkenForAmbient(color: Rgb): Rgb {
        val luma = 0.2126 * color.r + 0.7152 * color.g + 0.0722 * color.b
        fun desat(v: Int): Double = v + (luma - v) * 0.3
        var scale = 0.35
        var out = Triple(desat(color.r) * scale, desat(color.g) * scale, desat(color.b) * scale)
        var i = 0
        while (i < 10 && contrastRatio(WHITE, out.toRgb()) < 4.5 && scale > 0.02) {
            scale *= 0.85
            out = Triple(desat(color.r) * scale, desat(color.g) * scale, desat(color.b) * scale)
            i++
        }
        return out.toRgb()
    }

    private fun Triple<Double, Double, Double>.toRgb(): Rgb = Rgb(
        first.roundToInt().coerceIn(0, 255),
        second.roundToInt().coerceIn(0, 255),
        third.roundToInt().coerceIn(0, 255),
    )
}
