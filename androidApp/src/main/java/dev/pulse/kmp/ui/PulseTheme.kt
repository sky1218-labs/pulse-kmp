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

/** Material 3 theme built exclusively from [PulseTokens]; platform sans, no bundled font. */
val LocalPulsePalette = staticCompositionLocalOf { PulseTokens.DarkPalette }

val pulsePalette: PulseTokens.Palette
    @Composable get() = LocalPulsePalette.current

private fun pulseColorScheme(palette: PulseTokens.Palette, isDarkTheme: Boolean) = if (isDarkTheme) {
    darkColorScheme(
        primary = PulseTokens.Accent,
        onPrimary = Color.White,
        primaryContainer = palette.interactive,
        onPrimaryContainer = palette.text,
        secondary = palette.accentLight,
        onSecondary = Color.White,
        background = palette.bg,
        onBackground = palette.text,
        surface = palette.surface,
        onSurface = palette.text,
        surfaceVariant = palette.interactive,
        onSurfaceVariant = palette.textSecondary,
        surfaceContainer = palette.surface,
        surfaceContainerHigh = palette.elevated,
        surfaceContainerHighest = palette.elevated,
        outline = palette.border,
        outlineVariant = palette.divider,
        error = PulseTokens.ErrorDark,
        onError = Color(0xFF1A0505),
    )
} else {
    lightColorScheme(
        primary = PulseTokens.Accent,
        onPrimary = Color.White,
        primaryContainer = palette.interactive,
        onPrimaryContainer = palette.text,
        secondary = palette.accentLight,
        onSecondary = Color.White,
        background = palette.bg,
        onBackground = palette.text,
        surface = palette.surface,
        onSurface = palette.text,
        surfaceVariant = palette.interactive,
        onSurfaceVariant = palette.textSecondary,
        surfaceContainer = palette.surface,
        surfaceContainerHigh = palette.elevated,
        surfaceContainerHighest = palette.elevated,
        outline = palette.border,
        outlineVariant = palette.divider,
        error = PulseTokens.Error,
        onError = Color.White,
    )
}

private fun pulseTextStyle(
    fontSizeSp: Float,
    lineHeightSp: Float,
    fontWeight: FontWeight = FontWeight.Normal,
) = TextStyle(
    fontFamily = FontFamily.SansSerif,
    fontWeight = fontWeight,
    fontSize = fontSizeSp.sp,
    lineHeight = lineHeightSp.sp,
)

private val PulseTypography = Typography(
    displayLarge = pulseTextStyle(30f, 36f, FontWeight.Bold),
    headlineMedium = pulseTextStyle(22f, 26.4f, FontWeight.Bold),
    headlineSmall = pulseTextStyle(22f, 26.4f, FontWeight.Bold),
    titleLarge = pulseTextStyle(16f, 19.2f, FontWeight.SemiBold),
    titleMedium = pulseTextStyle(16f, 19.2f, FontWeight.SemiBold),
    titleSmall = pulseTextStyle(13f, 15.6f, FontWeight.SemiBold),
    bodyLarge = pulseTextStyle(15f, 21.75f),
    bodyMedium = pulseTextStyle(15f, 21.75f),
    bodySmall = pulseTextStyle(13f, 18.85f),
    labelLarge = pulseTextStyle(13f, 15.6f, FontWeight.Medium),
    labelMedium = pulseTextStyle(13f, 15.6f, FontWeight.Medium),
    labelSmall = pulseTextStyle(12f, 14.4f),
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

/** Tabular (monospace-digit) variant for time labels. */
val TextStyle.tabular: TextStyle get() = copy(fontFeatureSettings = "tnum")
