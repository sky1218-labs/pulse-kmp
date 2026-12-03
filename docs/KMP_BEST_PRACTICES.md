# KMP best-practice verification (2026-12-02)

Written for the 1.0.0 launch-crash hardening. Each topic: official
source, what it says, how Pulse complies, and what was changed in
1.0.0 because of it. Sources checked 2026-12-02.

## 1. Project structure & source sets

- Official: Kotlin Multiplatform project-structure docs —
  shared code lives in `commonMain`, platform code in
  `androidMain`/`iosMain`/`jvmMain`; targets are declared in the
  `kotlin {}` block; common code may only use multiplatform libraries.
  https://kotlinlang.org/docs/mobile/discover-kmm-project.html
- Pulse: `shared` module (commonMain logic + android/ios/jvm actuals)
  + `androidApp` (Android application). Matches the official layout.
  No change needed.

## 2. Shared logic + native UI vs shared UI (Compose Multiplatform)

- Official: JetBrains' Compose Multiplatform / Jetpack Compose
  relationship doc — CMP extends Jetpack Compose to iOS/desktop/web,
  shares compiler+runtime, and on Android resolves to Google's
  Jetpack artifacts; CMP releases lag Jetpack Compose by ~1–3 months.
  https://www.jetbrains.com.cn/en-us/help/kotlin-multiplatform-dev/compose-multiplatform-and-jetpack-compose.html
- Pulse ships Android only, so it uses Jetpack Compose directly
  (no CMP layer, no version lag). Shared logic + native UI is the
  officially supported KMP pattern. No change.

## 3. expect/actual usage

- Official: expect/actual functions & properties are stable;
  expect/actual *classes* are still Beta in Kotlin 2.4.
  https://kotlinlang.org/docs/mobile/discover-kmm-project.html
- Pulse uses exactly one expect/actual **function**
  (`platformMediaUri`, android/jvm/ios actuals) — stable API, correct
  use. No expect classes. No change.

## 4. kotlinx.serialization in KMP + release builds

- Official: kotlinx.serialization README (Android section) — the
  library ships consumer ProGuard rules (`rules/common.pro`) that keep
  serializers for retained `@Serializable` classes; classes with
  **named companion objects** need extra app-side rules.
  https://raw.githubusercontent.com/Kotlin/kotlinx.serialization/master/README.md
- Pulse models have no named companions (verified by grep), so the
  shipped consumer rules cover them. 1.0.0 still adds explicit
  app-side keep rules to `proguard-rules.pro` (defense in depth) and
  turns minify OFF for the fix release (see §6).

## 5. Media3 on the Android side of a KMP app

- Media3 is an Android-only library; in KMP it belongs in the Android
  app module (not commonMain), hosted in a `MediaSessionService` —
  Google's documented architecture for background playback +
  notification/lock-screen controls (also the architecture the
  earlier native build used successfully).
- Pulse: ExoPlayer + MediaSessionService in `androidApp`, shared
  module stays platform-free. Correct placement. 1.0.0 hardens
  `onCreate`/`onPlaybackResumption` so service init can degrade
  instead of crashing the process (the Flutter original wrapped its
  audio-service init the same way).

## 6. Release builds: R8 / minify / shrink

- Official Android guidance: `isMinifyEnabled` runs R8
  (shrink/optimize/obfuscate); `isShrinkResources` removes unused
  resources based on R8's usage analysis and needs minify on.
  Libraries ship consumer keep rules inside their AARs; app-side
  `proguard-rules.pro` covers reflection entry points R8 cannot see.
- An earlier pre-release build violated the practical half of this: minify+shrink ON with
  an **empty** `proguard-rules.pro`, and CI never launched the
  release build (debug tests only). The device crash is consistent
  with a release-only failure, though not proven (no logcat).
- 1.0.0: minify OFF + shrink OFF (shrink depends on minify), full
  keep rules written for a future re-enable behind a device-verified
  candidate. Trade-off: larger APK, zero R8 risk.
- **Superseded in 1.0.1:** minify + shrink re-enabled with the
  complete keep rules, gated by the CI `launch-test` job launching
  the signed minified APK on an emulator. Current state lives in
  `docs/VERSIONS.md` (Release build).

## 7. Version compatibility matrix

- Compose BOM is the single source for Compose library versions.
  Official BOM mapping (2026.09.00 → 2026.11.01) lists
  `androidx.compose.material:material-icons-extended` → **1.7.8** and
  `material-icons-core` → 1.7.8.
  https://developer.android.com/develop/ui/compose/bom/bom-mapping?from=2026.09.00&to=2026.11.01
- An earlier build pinned icons-extended 1.7.8 standalone — numerically
  identical to the BOM value, so there was **no version mismatch**
  (suspect excluded by the official mapping table). 1.0.0 removes
  the standalone pin and lets the BOM manage it, so it can never
  drift from the Compose line again.
- Kotlin 2.4.21 / AGP 9.3.3 / Gradle 9.7.1 / JDK 17 / compileSdk 37.1:
  see `docs/VERSIONS.md` (AGP capped by the JetBrains KMP
  compatibility table). Unchanged in 1.0.0.

## Flutter original (pulse-orig) comparison — why it never crashed

| Aspect | Flutter pulse-orig (no crash) | KMP pre-release build (crash) |
|---|---|---|
| applicationId | `dev.pulse.app` (separate app) | `dev.pulse.kmp` (standalone app, own package + signing key) |
| Release shrink | minify+shrink ON **with full proguard-rules.pro** (flutter/media_kit/audio_service/drift keeps) | minify+shrink ON with **empty** rules |
| Startup guard | `runZonedGuarded` global error handler; AudioService.init in try/catch with fallback handler | No global guard; service/ViewModel init exceptions fatal |
| Startup work before first frame | Method-channel registration only; DB via Drift with migrations | JSON load + MediaController connect + queue restore + update check + polling, all in init |
| Persistence | Drift SQLite, schema migrations, never cleared on startup | `library.json`, decode failures silently discarded data (fixed in 1.0.0: corrupt files are backed up) |
| Playback host | audio_service `AudioService` (mediaPlayback) | Media3 `MediaSessionService` (mediaPlayback) — equivalent role |

1.0.0 closes the KMP-side gaps: minify off + real keep rules,
try/catch degradation on every startup stage, corrupt-data backup
instead of silent discard, BOM-managed icons, API-31 gate for the
Haze blur first frame.


## 8. Animation, glass & native-first dependencies (v1.0.2)

- **Animate transform/opacity only.** Screen transitions slide
  full-width opaque pages (draw-phase work); no size animation on
  full-screen content, no cross-fades between opaque screens
  (AnimatedContent renders both pages during a transition — a fade
  or partial slide shows both at once). Animated state is read in
  /layout lambdas, never in composition, per the
  Android Developers animation-performance guidance (phase
  deferral).
- **Glass is a budget, not a theme.** One blurred surface
  (MiniPlayer via Haze), blur radius capped (20dp), suspended
  during transitions, API < 31 falls back to the glass-token fill.
  Dialogs use opaque neutral surfaces — backdrop blur there costs
  a full-window re-render for no legibility gain.
- **Native first, smallest APK.** New needs check framework/
  Compose/Media3 APIs before any third-party library. One-table
  storage = framework SQLiteOpenHelper (zero dependencies);
  a library is added only when native cannot do it or is clearly
  worse, with the reason + size cost recorded in
  docs/DECISIONS.md (p). Exact-pinned versions + lockfiles
  always (see §7).
