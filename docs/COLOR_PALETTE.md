# Pulse color palette

The formal palette for Pulse KMP. Every visual value in the app comes
from `PulseTokens.kt` (mapped into Material 3 via `PulseTheme.kt`);
this document is the rationale, the swatches, and the measured
contrast numbers. The v1.0.2 UI work (dialogs, inputs, sliders,
switches, lists, player) is all built on this palette — no screen
invents its own colours.

## Research basis

- **Vercel Geist design system** (vercel.com/geist/color): dark-first,
  largely monochromatic — black canvas, white foreground, ten-stop
  neutral scales, functional hues (blue/red/amber/green) reserved for
  status. Classic accent blue is `#0070F3` (ds-blue-600); on dark
  surfaces the brighter `#52A8FF`/`#3291FF` family is used. Dark
  backgrounds `#0A0A0A`/`#000000`, dark grays `#1A1A1A`–`#EDEDED`,
  light background `#FFFFFF`, hairline border `#EAEAEA`, primary text
  `#171717`, secondary `#666666`. Borders (1px hairlines), not
  shadows, carry structure; hover/selected states shift one gray
  step, not hue.
- **Material 3 color system**: colours are assigned by *role*
  (primary, surface, onSurface, outline, …) from tonal palettes
  (HCT, tones 0–100); light primary ≈ tone 40, dark primary ≈ tone 80
  (brighter on dark); surfaces layer by tone (surface containers),
  not by saturated fills. Pulse keeps its own token names but maps
  them onto the M3 roles in `PulseTheme.kt` the same way.
- **Apple HIG (Dark Mode)**: dark mode is not an inversion — dimmer
  backgrounds, brighter foregrounds; *base vs elevated* background
  sets (elevated = brighter, for foreground layers); semantic label
  levels (primary/secondary/tertiary/quaternary); minimum contrast
  **4.5:1**, strive for 7:1 on small text.
- **WCAG 2.x AA**: normal text ≥ 4.5:1, large text and UI components
  ≥ 3:1. All ratios below were computed from the sRGB values
  (relative-luminance formula) on 2026-12-03.

## Principles

1. **Neutrals carry the UI.** Backgrounds, surfaces, text and borders
   are a gray ladder; hierarchy comes from lightness steps, never
   from saturation.
2. **Accent is punctuation.** `#0070F3` appears only on the focused
   border, the selected check/arrow, the checked switch track,
   primary actions and the light-theme filled slider segment. Dark
   mode never uses blue as a surface colour (no blue-on-black wash).
3. **Dark = dimmer base, brighter elevated** (Apple base/elevated):
   `#121212` → `#181818` → `#1F1F1F` → `#282828`.
4. **Every text colour passes AA on its background** (≥ 4.5:1);
   decorative/disabled greys are labelled as such.

## Dark palette

| Token | Hex | Use | Contrast on bg `#121212` |
|---|---|---|---|
| bg | `#121212` | screen background | — |
| surface | `#181818` | cards, bottom bar | — |
| interactive | `#1F1F1F` | inputs, chips, selected rows | — |
| elevated | `#282828` | dialogs, menus | — |
| border | `#292929` | hairline borders | decorative |
| text | `#FFFFFF` | primary text | **18.73:1** |
| textSecondary | `#B3B3B3` | secondary text | **8.93:1** |
| textMuted | `#A7A7A7` | muted labels | **7.79:1** |
| textHint | `#8F8F8F` | placeholders, hints (was `#6A6A6A`, 3.46:1 → **5.79:1**) | **5.79:1** |
| textFaint | `#5A5A5A` | disabled only (WCAG-exempt) | 2.72:1 |
| accentLight | `#3291FF` | accent text/icons on dark | **5.91:1** |
| accent | `#0070F3` | checked switch, focus border (white on it: 4.55:1) | 4.11:1 (UI ≥3:1 ✓) |
| errorDark | `#FF6166` | errors/destructive on dark (Geist red-900; `#EE0000` was 4.14:1) | **6.38:1** |
| progressFill / sliderFill | `#FFFFFF` | filled slider segment, thumb | — |
| progressTrack / sliderTrack | `#333333` | slider track | — |
| switchOff / switchThumbOff | `#3A3A3A` / `#D6D6D6` | off switch (thumb-on-track **7.83:1**; track outlined by `#8F8F8F` border, 5.79:1 on bg) | — |

## Light palette

| Token | Hex | Use | Contrast on `#FFFFFF` |
|---|---|---|---|
| bg / elevated | `#FFFFFF` | background, dialogs | — |
| surface | `#F5F5F5` | cards | — |
| interactive | `#EEEEEE` | inputs, chips, selected rows | — |
| border | `#EAEAEA` | hairline borders (Geist light-gray-200) | decorative |
| text | `#000000` | primary text (Geist uses `#171717`, 17.93:1; black kept for max contrast) | **21.00:1** |
| textSecondary | `#6A6A6A` | secondary text | **5.41:1** |
| textMuted | `#767676` | muted labels (was `#A7A7A7`, 2.41:1 → **4.54:1**) | **4.54:1** |
| textHint | `#6A6A6A` | placeholders on interactive `#EEEEEE` (was `#767676`, 3.91:1 there → **4.66:1**; 5.41:1 on white) | **5.41:1** |
| textFaint | `#A7A7A7` | disabled only (WCAG-exempt) | 2.41:1 |
| accent / progressFill | `#0070F3` | filled segment, primary actions | **4.55:1** |
| error | `#EE0000` | errors/destructive | **4.53:1** |
| sliderTrack | `#D6D6D6` | slider track | — |
| switchOff / switchThumbOff | `#E4E4E7` / `#71717A` | off switch (thumb-on-track **3.81:1**, UI ≥3:1 ✓; border `#767676`, 4.54:1) | — |

## What changed in v1.0.2 (and why)

- Dark `textHint` `#6A6A6A` → `#8F8F8F`: placeholders were below AA.
- Light `textMuted`/`textHint` `#A7A7A7` → `#767676`: the classic
  lightest AA gray on white.
- Dark error `#EE0000` → `#FF6166` (`ErrorDark`, dark scheme only):
  the brand red fails AA on charcoal; Geist's dark red passes.
- Switch-off pairs rebuilt (dark `#282828`/`#B3B3B3` and light
  `#D6D6D6`/`#A7A7A7` were ~1.7:1 and invisible on black — device
  report 2026-12-03). `PulseSwitch` also draws a visible border.
- Everything else (charcoal ladder, `#0070F3`, white-filled dark
  sliders) already matched Geist/M3/HIG and is unchanged.

Accent as *text* always uses `accentLight` (`#3291FF` dark,
5.91:1 on bg; `#0070F3` light, 4.55:1): plain `accent` text on dark
is only 4.11:1 and fails AA. Accent stays for fills, borders,
checked tracks and icons (UI components, ≥3:1). Destructive text
uses the theme `error` role (`#FF6166` dark / `#EE0000` light),
never a hard-coded red.

## Application

`PulseTokens` → `PulseTheme` M3 mapping: `primary` = accent,
`surface`/`surfaceContainer*` = surface/elevated ladder,
`surfaceVariant` = interactive, `onSurface` = text,
`onSurfaceVariant` = textSecondary, `outline` = border,
`error` = error/errorDark. Shared components (`PulseSlider`,
`PulseTextField`, `PulseSwitch`, `PulseSortDialog`, `TrackMenuHost`,
`PulseSpeedChips`) consume only these tokens, so dialogs, inputs,
bars, switches, lists and the player stay consistent in both modes.
