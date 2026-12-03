package dev.pulse.kmp.ui

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * Pulse design tokens — the single source of truth for every visual value.
 *
 * Ported 1:1 from the design spec's `src/styles/tokens.css` (see
 * docs/UI.md). Components and screens consume ONLY these tokens (via
 * [PulseTheme]); raw hex / arbitrary spacing live here and nowhere else.
 *
 * Palette DNA: charcoal layers, Pulse blue accent #0070F3.
 * Never Spotify green (#1DB954). Full rationale + measured WCAG
 * contrast ratios: docs/COLOR_PALETTE.md (v1.0.2).
 */
object PulseTokens {

    // ---- Spacing — 4pt grid (4/8/12/16/24/32/48) ----
    val Space1 = 4.dp
    val Space2 = 8.dp
    val Space3 = 12.dp
    val Space4 = 16.dp
    val Space5 = 24.dp
    val Space6 = 32.dp
    val Space7 = 48.dp

    // ---- Radii — 8 / 12 / 16 / 24 / pill, plus named one-offs ----
    val Radius1 = 8.dp
    val Radius2 = 12.dp
    val Radius3 = 16.dp
    val Radius4 = 24.dp
    val RadiusPill = 999.dp
    val RadiusArt = Radius2 // 12dp artwork corners
    val RadiusMini = 20.dp // MiniPlayer floating pill
    val RadiusDialog = 20.dp // centred dialogs
    val RadiusSheet = 24.dp // bottom sheets

    // ---- Motion — animate transform / opacity only ----
    const val MotionFastMs = 150
    const val MotionMediumMs = 280
    const val MotionSlowMs = 500
    const val MotionSlowerMs = 550
    const val MotionSheetMs = 420
    val EaseOut = CubicBezierEasing(0.2f, 0f, 0f, 1f)
    val EaseSheet = CubicBezierEasing(0.32f, 0.72f, 0f, 1f)
    val EaseInOut = CubicBezierEasing(0.42f, 0f, 0.58f, 1f)

    // ---- Accent & status (theme-independent) ----
    val Accent = Color(0xFF0070F3)
    val AccentHover = Color(0xFF3291FF)
    val AccentDark = Color(0xFF0761D1)
    val Error = Color(0xFFEE0000)
    /** Error on dark surfaces (Geist red-900): #EE0000 is only 4.14:1 on #121212. */
    val ErrorDark = Color(0xFFFF6166)
    val Warning = Color(0xFFF5A623)

    // ---- Component geometry ----
    val TrackRowHeight = 64.dp
    val TrackArtSize = 48.dp
    val TrackArtRadius = Radius1 // 8dp in rows
    val RecentArtSize = 88.dp
    val MiniPlayerHeight = 64.dp
    val MiniPlayerArtSize = 48.dp
    val MiniPlayerMargin = 8.dp
    /** Bottom scroll padding so list content clears the floating MiniPlayer. */
    val MiniPlayerClearance = 88.dp
    val PlayButtonSize = 72.dp
    val MinTouchTarget = 48.dp

    // ---- Thin slider (Now Playing scrubber v1.0.3; every slider v1.0.4) ----
    // Apple Music / Spotify language: a thin line at rest that grows
    // while scrubbing, with a small round thumb (docs/DECISIONS.md
    // (q) + (r)). Shared by PulseSeekBar and PulseSlider via
    // PulseThinSlider. The touch area stays MinTouchTarget tall;
    // only the visuals are thin.
    val SeekTrackHeight = 3.dp
    val SeekTrackHeightActive = 5.dp
    val SeekThumbSize = 10.dp
    val SeekThumbSizeActive = 16.dp
    val SeekHaloSize = 30.dp
    const val SeekHaloAlpha = 0.18f

    /** One theme's full token set. Field names mirror tokens.css variables. */
    data class Palette(
        val bg: Color,
        val surface: Color,
        val interactive: Color,
        val elevated: Color,
        val border: Color,
        val text: Color,
        val textSecondary: Color,
        val textMuted: Color,
        val textHint: Color,
        val textFaint: Color,
        val divider: Color,
        val rowHover: Color,
        val accentLight: Color,
        val progressTrack: Color,
        val progressFill: Color,
        val sliderFill: Color,
        val sliderTrack: Color,
        val playBg: Color,
        val playFg: Color,
        val ctaBg: Color,
        val ctaFg: Color,
        val switchOn: Color,
        val switchOff: Color,
        val switchThumbOn: Color,
        val switchThumbOff: Color,
        /** The one glass surface (MiniPlayer): translucent fill + specular top edge. */
        val glassBg: Color,
        val glassBorder: Color,
        val glassFallback: Color,
    )

    val DarkPalette = Palette(
        bg = Color(0xFF121212),
        surface = Color(0xFF181818),
        interactive = Color(0xFF1F1F1F),
        elevated = Color(0xFF282828),
        border = Color(0xFF292929),
        text = Color(0xFFFFFFFF),
        textSecondary = Color(0xFFB3B3B3),
        textMuted = Color(0xFFA7A7A7),
        textHint = Color(0xFF8F8F8F),
        textFaint = Color(0xFF5A5A5A),
        divider = Color(0x14FFFFFF), // rgba(255,255,255,0.08)
        rowHover = Color(0x14FFFFFF), // rgba(255,255,255,0.08)
        accentLight = Color(0xFF3291FF),
        progressTrack = Color(0xFF333333),
        progressFill = Color(0xFFFFFFFF),
        sliderFill = Color(0xFFFFFFFF),
        sliderTrack = Color(0xFF333333),
        playBg = Color(0xFFFFFFFF),
        playFg = Color(0xFF000000),
        ctaBg = Color(0xFFFFFFFF),
        ctaFg = Color(0xFF000000),
        switchOn = Color(0xFF0070F3),
        switchOff = Color(0xFF3A3A3A),
        switchThumbOn = Color(0xFFFFFFFF),
        switchThumbOff = Color(0xFFD6D6D6),
        glassBg = Color(0xB8181818), // rgba(24,24,24,0.72)
        glassBorder = Color(0x14FFFFFF), // rgba(255,255,255,0.08)
        glassFallback = Color(0xFF1E1E1E),
    )

    val LightPalette = Palette(
        bg = Color(0xFFFFFFFF),
        surface = Color(0xFFF5F5F5),
        interactive = Color(0xFFEEEEEE),
        elevated = Color(0xFFFFFFFF),
        border = Color(0xFFEAEAEA),
        text = Color(0xFF000000),
        textSecondary = Color(0xFF6A6A6A),
        textMuted = Color(0xFF767676),
        textHint = Color(0xFF767676),
        textFaint = Color(0xFFA7A7A7),
        divider = Color(0x14000000), // rgba(0,0,0,0.08)
        rowHover = Color(0x0D000000), // rgba(0,0,0,0.05)
        accentLight = Color(0xFF0070F3),
        progressTrack = Color(0xFFEAEAEA),
        progressFill = Color(0xFF0070F3),
        sliderFill = Color(0xFF0070F3),
        sliderTrack = Color(0xFFD6D6D6),
        playBg = Color(0xFF0070F3),
        playFg = Color(0xFFFFFFFF),
        ctaBg = Color(0xFF0070F3),
        ctaFg = Color(0xFFFFFFFF),
        switchOn = Color(0xFF0070F3),
        switchOff = Color(0xFFE4E4E7),
        switchThumbOn = Color(0xFFFFFFFF),
        switchThumbOff = Color(0xFF71717A),
        glassBg = Color(0xC7FFFFFF), // rgba(255,255,255,0.78)
        glassBorder = Color(0x0F000000), // rgba(0,0,0,0.06)
        glassFallback = Color(0xFFF2F2F2),
    )
}
