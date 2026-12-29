# Pulse

#### A local music player for Android that remembers where you stopped.

[Download](https://github.com/sky1218-labs/pulse-kmp/releases) ·
[Changelog](CHANGELOG.md)

## About

Pulse plays the music files already on your phone. No account, no
cloud, no ads. Grant audio access once and your library fills itself
from MediaStore — there is no folder picking.

It was built for long audio: audiobooks, lectures, multi-hour
recordings. Every track remembers its playback position, on every
skip path — in-app buttons, notification, lock screen, headset.
Long file names scroll instead of truncating, so you can actually
read what is playing.

This is a personal project, built and used by its author. It does a
small number of things and tries to do them well.

## Screenshots

| Library | Now Playing |
| --- | --- |
| ![Pulse library in dark mode with automatically scanned tracks, artwork and recently added row](docs/screenshots/home.png) | ![Pulse Now Playing screen in dark mode with embedded artwork, progress and playback controls](docs/screenshots/player.png) |
| ![Pulse precise seek dialog with hour minute second wheels](docs/screenshots/seek.png) | ![Pulse sleep timer dialog with presets and custom time](docs/screenshots/sleep.png) |
| ![Pulse settings screen in dark mode with appearance, language, sliders and speed presets](docs/screenshots/settings.png) | ![Pulse playlists page with Favorites and a user playlist](docs/screenshots/playlists.png) |
| ![Pulse media controls in the notification shade with favorite and seek buttons](docs/screenshots/notification-shade.png) | ![Pulse Favorites page listing hearted tracks](docs/screenshots/favorites.png) |

## Features

- Plays MP3 / FLAC / WAV / AAC / OGG / Opus / M4A from your device,
  with embedded artwork everywhere
- Per-track position memory, including 40–50 hour files — Settings
  picks how a saved position is used: jump there automatically
  (default), ask first (5-second prompt, defaults to starting over),
  or don't remember at all
- Long titles and artists scroll on the player and mini player;
  tap the title to see the full name at once
- Playlists with drag-to-reorder and sort direction, favorites,
  strict keyword search
- Sleep timer with live countdown and optional fade-out,
  playback speed 0.5×–2.0×, skip forward/back, precise
  hours:minutes:seconds seek
- Notification and lock-screen controls (play/pause, previous/next,
  favorite, seek) via a Media3 `MediaSessionService`
- Haptic feedback on every interaction, with a switch in Settings
- In-app update check that renders the full changelog
- English / 繁體中文 / 简体中文, light and dark themes

## Download

Get the latest APK from
[Releases](https://github.com/sky1218-labs/pulse-kmp/releases):
`pulse-android-arm64-v8a.apk` for most modern phones,
`pulse-android-armeabi-v7a.apk` for older 32-bit devices, or the
universal APK. Minimum Android version: **API 24 (Android 7.0)**.

Installing a newer APK updates the app in place — no need to
uninstall first. Playlists, settings and playback positions are
kept.

## Permissions

- Audio (`READ_MEDIA_AUDIO`, `READ_EXTERNAL_STORAGE` on older
  Android): to find and play your music files
- Notifications (`POST_NOTIFICATIONS`): for the media controls in
  the notification shade and on the lock screen
- Foreground service (`FOREGROUND_SERVICE`,
  `FOREGROUND_SERVICE_MEDIA_PLAYBACK`) and wake lock: to keep
  playing while the app is in the background
- Vibration (`VIBRATE`): haptic feedback on interactions
- Exact alarms (`SCHEDULE_EXACT_ALARM`): sleep-timer backup alarm
- Internet (`INTERNET`): only for the update check, which reads
  the public GitHub release list; no account, no analytics, and
  nothing about you or your library is sent
- Install packages (`REQUEST_INSTALL_PACKAGES`): only used when
  you tap install on a downloaded update APK

Audio and notification access are requested on first open; the
rest are declared capabilities used only for the features above.

## Building

JDK 17 and the Android SDK (platform 37.1, build-tools 36.0.0):

```bash
./gradlew :shared:jvmTest :androidApp:testDebugUnitTest
./gradlew :androidApp:assembleRelease
./gradlew -Ppulse.noSplits=true :androidApp:bundleRelease
```

Release signing comes from Gradle properties, never committed:
`pulse.keystoreFile`, `pulse.keystorePassword`, `pulse.keyAlias`,
`pulse.keyPassword` (or the matching `PULSE_*` environment
variables). Without them the release build is unsigned.

The code is Kotlin Multiplatform: shared logic in `shared/`,
Jetpack Compose UI and Media3 playback in `androidApp/`. CI runs
tests and lint on every push, plus emulator launch gates when the
UI or playback code changes; tagging `v*` publishes a signed
release. Versions are exact-pinned — see
[docs/VERSIONS.md](docs/VERSIONS.md). Maintenance rules, the
release checklist, and known pitfalls live in
[docs/MAINTENANCE.md](docs/MAINTENANCE.md); why things are built
the way they are is in [docs/DECISIONS.md](docs/DECISIONS.md).

## License

GPL-3.0. See [LICENSE](LICENSE).
