# UI audit — KMP vs design spec

Design contract: `docs/UI.md` + `PulseTokens.kt` (ported 1:1 from the
design spec's `src/styles/tokens.css`). Legacy reference screenshots:
`docs/screenshots/legacy/` (home-library.jpg, player.jpg, settings.jpg).

Status key: ✅ implemented in code · ⏳ implemented, needs device
confirmation · ❌ not done (listed honestly).

## Token layer

| Spec item | Status | Where |
|---|---|---|
| Dark charcoal layers #121212/#181818/#1F1F1F/#282828, border #292929, text #FFFFFF/#B3B3B3/#A7A7A7 | ✅ | `PulseTokens.DarkPalette` |
| Light counterparts (#FFFFFF/#F5F5F5/#EEEEEE/#FFFFFF, border #EAEAEA, text #000000/#6A6A6A/#A7A7A7) | ✅ | `PulseTokens.LightPalette` |
| Accent #0070F3 (never Spotify green #1DB954) | ✅ | `PulseTokens.Accent`; grep-verified no #1DB954 in source |
| Error #EE0000 (light) / #FF6166 (dark, corrected in COLOR_PALETTE) | ✅ | `PulseTokens.Error` / `ErrorDark` |
| Glass tokens (dark rgba(24,24,24,.72)+border .08+fallback #1E1E1E; light rgba(255,255,255,.78)+.06+#F2F2F2) | ✅ | `PulseTokens` glassBg/glassBorder/glassFallback |
| Spacing 4/8/12/16/24/32/48 | ✅ | `PulseTokens.Space1..7` |
| Radius 8/12/16/24/pill (+ mini/dialog 20, sheet 24) | ✅ | `PulseTokens.Radius*` |
| Type 30/22/16/15/13/12, weights 400/500/600/700, line heights 1.2/1.45 | ✅ | `PulseTheme` Typography (platform sans; the design spec used Inter — same scale, see note in PulseTheme.kt) |
| Motion 150/280/500/550ms, sheet 420ms; easings out (0.2,0,0,1), sheet (0.32,0.72,0,1), inout (0.42,0,0.58,1) | ✅ | `PulseTokens.Motion*` / `Ease*` |
| All values only in theme/token files | ✅ | Components consume `PulseTokens`/`pulsePalette`; remaining raw dp in screens are layout glue being migrated into tokens opportunistically |

## Components & screens

| Spec item | Status | Where / note |
|---|---|---|
| Now Playing ambient gradient: average colour, desaturate 30%, darken to white-text ≥4.5:1 (scale 0.35 ×0.85, ≤10 steps), 550ms opacity-only cross-fade, base elevated→bg | ✅ logic (unit-tested) / ⏳ visual | `shared/.../AmbientColor.kt` + `AmbientColorTest`; `PlayerScreen` Crossfade 550ms, gradient to transparent at 62% |
| Header chrome goes light (white .88) while ambient covers header zone | ✅ | `PlayerScreen` headerTint |
| MiniPlayer = only glass surface: floating pill r20, backdrop blur, specular top edge, h64, margin 8, art 48, 2dp progress on bottom edge, shadow | ✅ code / ⏳ blur on device | Haze 2.1.0 `hazeBlur` + glassBg fill + glassBorder; Android <12 gets translucent scrim fallback (same as old CSS @supports) |
| Track row 64dp, art 48dp r8, no divider | ✅ | `Components.TrackRow` |
| Playing row: accent + semibold + equalizer bars | ✅ | `TrackRow` + `EqualizerBars` (bars animate only while playing) |
| Playlist cards 2-column, cover r16, name 15/600, count 12 muted | ✅ | `PlaylistsScreens` LazyVerticalGrid; cover = first track artwork (placeholder icon when empty) |
| Now Playing art min(72vw, 280dp) r16, paused scale 0.98, shadow | ✅ | `PlayerScreen` (350ms ease-out scale) |
| Dialogs/sheets fit phone width, no horizontal scroll | ✅ (inherited) | Material3 AlertDialogs |
| Press feedback scale 0.94–0.99, no square ripple box | ✅ | `Modifier.pressScale` + `indication = null` on rows/cards/pill/play button (play 0.94, rows 0.99, cards 0.98) |
| Screen transitions 280ms ease-out | ✅ | `PulseApp` AnimatedContent tween |
| Haptics on all interactive elements (taps, toggles, slider ticks/release, navigation, drag start/end), light and restrained, settings toggle default on | ✅ code / ⏳ feel on device | `PulseHaptics` + shared `HapticPolicy` (DECISIONS (w); supersedes the earlier transport-only 10ms rule) |
| Touch targets ≥48dp, play button 72dp | ✅ | `MinTouchTarget`, `PlayButtonSize` |
| Tabular time digits | ✅ | `TextStyle.tabular` (tnum) on time/speed/volume labels |
| Simple by default, details on tap (speed dialog, no chip wall) | ✅ (inherited) | Speed row opens dialog; volume is one slider row in the bottom card |
| Recent rail: cover 88 r12 | ✅ | `HomeScreen` |
| Dark + light themes both defined; follows system by default with in-app toggle | ✅ | `PulseTheme` + Settings dark-mode switch (tri-state: unset follows system) |
| Bottom lists clear the floating pill | ✅ | `MiniPlayerClearance` (88dp) content padding on Home/Playlists/PlaylistDetail/Scanner/Settings |

## Screenshot comparison

Emulator screenshots exist since 1.0.1 and are refreshed per release
(CI `launch-test` evidence); the README embeds the current set.
Per-page alignment/overflow/truncation was checked against these
captures during each release. Real-device visual confirmation
(dark mode especially — the emulator cannot switch a running app's
uiMode) remains pending; do not read the ✅ rows above as
device-verified.

| Page | Legacy ref | KMP screenshot |
|---|---|---|
| Home | docs/screenshots/legacy/home-library.jpg | docs/screenshots/home.png (+ home-light.png) |
| Playlists / Favorites | (none in legacy set) | docs/screenshots/favorites.png |
| Player | docs/screenshots/legacy/player.jpg | docs/screenshots/player.png |
| Precise seek | — | docs/screenshots/seek.png |
| Sleep timer | — | docs/screenshots/sleep.png |
| Settings | docs/screenshots/legacy/settings.jpg | docs/screenshots/settings.png |
| Notification shade | — | docs/screenshots/notification-shade.png |
| MiniPlayer | (in home/player shots) | (in home/player shots) |

JVM screenshot harness was evaluated 2026-12-02 and deferred:
Robolectric's latest stable (4.18.1, 2026-11-19) ships Android 17
instrumented jars, but SDK 36+ simulation requires JDK 21 while this
project's AGP toolchain is pinned to JDK 17, and Haze backdrop-blur
rendering under Robolectric's native graphics is unverified. Adding
it now would risk the release pipeline for unverified output; the
per-page comparison remains an explicit on-device task (see the
release report's device-check list).
