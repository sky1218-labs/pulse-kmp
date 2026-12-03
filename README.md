# Pulse

Local-first music player for Android. Kotlin Multiplatform + Jetpack
Compose + Media3. No account. No cloud.

Pulse plays the music files already on your phone: automatic MediaStore
scanning (no folder picking — grant audio access once and your library
fills itself), per-track playback position memory, playlists, sleep
timer, playback speed, and full notification / lock-screen controls via
a native Media3 `MediaSessionService` foreground service.

| Library | Now Playing |
| --- | --- |
| ![Pulse library screen with automatically scanned tracks](docs/screenshots/home.png) | ![Pulse Now Playing screen with artwork placeholder, progress and playback controls](docs/screenshots/player.png) |
| ![Pulse precise seek dialog with hour minute second wheels](docs/screenshots/seek.png) | ![Pulse sleep timer dialog with presets and custom time](docs/screenshots/sleep.png) |
| ![Pulse settings screen with unified sliders, switches and single-row speed presets](docs/screenshots/settings.png) | ![Pulse library screen in light mode](docs/screenshots/home-light.png) |
| ![Pulse media controls in the notification shade with favourite and seek buttons](docs/screenshots/notification-shade.png) | ![Pulse Favorites page listing hearted tracks](docs/screenshots/favorites.png) |

## Download

Get the latest APK from
[Releases](https://github.com/sky1218-labs/pulse-kmp/releases):
`pulse-android-arm64-v8a.apk` for most modern phones,
`pulse-android-armeabi-v7a.apk` for older 32-bit devices, or the
universal APK.

## Installing — read this

- This is a **standalone app** (package `dev.pulse.kmp`, its own
  signing key, version line starting at 1.0.0). It has no upgrade
  relationship with any earlier Pulse build.
- If an older Pulse app is on your phone, **uninstall it first**,
  then install this one. Playlists, favourites and playback positions
  start fresh; your music files on the device are not touched.
- Minimum Android version: **API 24 (Android 7.0)**.

## Features

- Plays MP3 / FLAC / WAV / AAC / OGG / M4A from your device
  (automatic MediaStore scan, manual rescan available), embedded artwork shown
  everywhere including the Now Playing ambient backdrop
- Per-track position memory — long tracks resume where you left off
  (positions stored in framework SQLite; 40–50 hour files supported)
- Playlists (create / rename / drag-reorder / sort with ascending or
  descending direction), favourites page, strict keyword search
- Sleep timer (timed with live remaining-time display, end-of-track,
  optional fade-out), playback speed 0.5×–2.0×, skip forward/back,
  precise seek by entering hours:minutes:seconds
- Notification & lock-screen controls (play/pause, previous/next,
  favourite, seek), background playback
  (Media3 MediaSessionService foreground service)
- Haptic feedback on taps and controls (can be turned off in Settings)
- In-app update check with the full changelog rendered as Markdown
- English / 繁體中文 / 简体中文
- Charcoal design system with light + dark themes (see `docs/UI.md`)

## Project layout

```
shared/      Kotlin Multiplatform shared logic (commonMain):
             models, sorting, playlist sort, scan merge, version
             compare, i18n strings, artwork ambient-colour math.
             Unit-tested on the JVM (jvmTest). iOS targets declared
             for structure only — no iOS app is shipped.
androidApp/  Jetpack Compose UI + Media3 playback (ExoPlayer +
             MediaSessionService), MediaStore scanner, library.json
             persistence. Design tokens in ui/PulseTokens.kt.
docs/        MAINTENANCE.md (maintenance handbook: build, test,
             release checklist, pitfalls), DECISIONS.md (decision
             log), VERSIONS.md (locked versions), COLOR_PALETTE.md,
             KMP_BEST_PRACTICES.md, UI.md (legacy design contract),
             UI_AUDIT.md (spec vs implementation)
```

## Building

JDK 17 + Android SDK (platform 37.1, build-tools 36.0.0):

```bash
./gradlew :shared:jvmTest :androidApp:testDebugUnitTest
./gradlew :androidApp:assembleRelease :androidApp:bundleRelease
```

Release signing is read from Gradle properties (never committed):
`pulse.keystoreFile`, `pulse.keystorePassword`, `pulse.keyAlias`,
`pulse.keyPassword` — pass via `-P`, `~/.gradle/gradle.properties`,
`local.properties`, or the matching `PULSE_*` environment variables.
Without them the release build is unsigned.

CI (`.github/workflows/ci.yml`) runs tests + debug build on every push
and PR. Tagging `v*` runs the release workflow: signed APKs (arm64-v8a,
armeabi-v7a, universal) + AAB, signature verification, and a GitHub
Release. All versions are exact-pinned — see `docs/VERSIONS.md`.

## License

GPL-3.0. See `LICENSE`.
