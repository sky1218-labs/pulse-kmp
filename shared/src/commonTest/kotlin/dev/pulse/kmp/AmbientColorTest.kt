package dev.pulse.kmp

import dev.pulse.kmp.ui.AmbientColor
import dev.pulse.kmp.ui.Rgb
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AmbientColorTest {

    @Test
    fun luminanceExtremes() {
        assertEquals(1.0, AmbientColor.relativeLuminance(Rgb(255, 255, 255)), 0.0001)
        assertEquals(0.0, AmbientColor.relativeLuminance(Rgb(0, 0, 0)), 0.0001)
    }

    @Test
    fun contrastWhiteBlackIs21() {
        assertEquals(21.0, AmbientColor.contrastRatio(Rgb(255, 255, 255), Rgb(0, 0, 0)), 0.01)
    }

    @Test
    fun darkenedColourKeepsWhiteTextReadable() {
        // Bright / saturated artwork averages must still end up ≥ 4.5:1 vs white.
        val samples = listOf(
            Rgb(255, 255, 255),
            Rgb(255, 200, 40),
            Rgb(80, 200, 120),
            Rgb(60, 120, 255),
            Rgb(200, 60, 60),
            Rgb(128, 128, 128),
        )
        for (sample in samples) {
            val darkened = AmbientColor.darkenForAmbient(sample)
            val ratio = AmbientColor.contrastRatio(AmbientColor.WHITE, darkened)
            assertTrue(ratio >= 4.5, "contrast $ratio < 4.5 for $sample -> $darkened")
        }
    }

    @Test
    fun darkenedColourIsDarkerAndDesaturated() {
        val darkened = AmbientColor.darkenForAmbient(Rgb(255, 0, 0))
        assertTrue(darkened.r < 255)
        // 30% desaturation toward luma lifts the zero channels above 0.
        assertTrue(darkened.g > 0 && darkened.b > 0)
    }

    @Test
    fun blackStaysBlack() {
        assertEquals(Rgb(0, 0, 0), AmbientColor.darkenForAmbient(Rgb(0, 0, 0)))
    }
}
