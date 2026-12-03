package dev.pulse.kmp.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * Material 3 theme built exclusively from [PulseTokens].
 *
 * The design spec used Inter; on Android we use the platform sans
 * (Roboto) at the same type scale — bundling Inter would add APK weight
 * for no functional gain. Sizes/weights/line-heights are the tokens.css
 * values: 30/22/16/15/13/12, weights 400/500/600/700, line heights
 * 1.2 (tight) / 1.45 (body).
 */
val LocalPulsePalette = staticCompositionLocalOf { PulseTokens.DarkPalette }

/** The active Pulse palette (charcoal layers etc.) for components. */
val pulsePalette: PulseTokens.Palette
    @Composable get() = LocalPulsePalette.current

private fun pulseColorScheme(p: PulseTokens.Palette, dark: Boolean) = if (dark) {
    darkColorScheme(
        primary = PulseTokens.Accent,
        onPrimary = Color.White,
        primaryContainer = p.interactive,
        onPrimaryContainer = p.text,
        secondary = p.accentLight,
        onSecondary = Color.White,
        background = p.bg,
        onBackground = p.text,
        surface = p.surface,
        onSurface = p.text,
        surfaceVariant = p.interactive,
        onSurfaceVariant = p.textSecondary,
        surfaceContainer = p.surface,
        surfaceContainerHigh = p.elevated,
        surfaceContainerHighest = p.elevated,
        outline = p.border,
        outlineVariant = p.divider,
        error = PulseTokens.ErrorDark,
        onError = Color(0xFF1A0505),
    )
} else {
    lightColorScheme(
        primary = PulseTokens.Accent,
        onPrimary = Color.White,
        primaryContainer = p.interactive,
        onPrimaryContainer = p.text,
        secondary = p.accentLight,
        onSecondary = Color.White,
        background = p.bg,
        onBackground = p.text,
        surface = p.surface,
        onSurface = p.text,
        surfaceVariant = p.interactive,
        onSurfaceVariant = p.textSecondary,
        surfaceContainer = p.surface,
        surfaceContainerHigh = p.elevated,
        surfaceContainerHighest = p.elevated,
        outline = p.border,
        outlineVariant = p.divider,
        error = PulseTokens.Error,
        onError = Color.White,
    )
}

private val PulseTypography = Typography(
    displayLarge = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Bold,
        fontSize = 30.sp, lineHeight = 36.sp, // 30 × 1.2
    ),
    headlineMedium = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Bold,
        fontSize = 22.sp, lineHeight = 26.4.sp, // 22 × 1.2
    ),
    headlineSmall = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Bold,
        fontSize = 22.sp, lineHeight = 26.4.sp,
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp, lineHeight = 19.2.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp, lineHeight = 19.2.sp,
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold,
        fontSize = 13.sp, lineHeight = 15.6.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal,
        fontSize = 15.sp, lineHeight = 21.75.sp, // 15 × 1.45
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal,
        fontSize = 15.sp, lineHeight = 21.75.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal,
        fontSize = 13.sp, lineHeight = 18.85.sp, // 13 × 1.45
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium,
        fontSize = 13.sp, lineHeight = 15.6.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium,
        fontSize = 13.sp, lineHeight = 15.6.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal,
        fontSize = 12.sp, lineHeight = 14.4.sp,
    ),
)

private val PulseShapes = Shapes(
    extraSmall = RoundedCornerShape(PulseTokens.Radius1),
    small = RoundedCornerShape(PulseTokens.Radius1),
    medium = RoundedCornerShape(PulseTokens.Radius2),
    large = RoundedCornerShape(PulseTokens.Radius3),
    extraLarge = RoundedCornerShape(PulseTokens.RadiusDialog),
)

@Composable
fun PulseTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val palette = if (darkTheme) PulseTokens.DarkPalette else PulseTokens.LightPalette
    CompositionLocalProvider(LocalPulsePalette provides palette) {
        MaterialTheme(
            colorScheme = pulseColorScheme(palette, darkTheme),
            typography = PulseTypography,
            shapes = PulseShapes,
            content = content,
        )
    }
}

/** Tabular (monospace-digit) variant for time labels — tokens.css `tnum`. */
val TextStyle.tabular: TextStyle get() = copy(fontFeatureSettings = "tnum")
