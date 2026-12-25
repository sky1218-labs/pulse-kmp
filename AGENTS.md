# AGENTS.md — working rules for this repo

Pulse (KMP). Read `docs/MAINTENANCE.md` first (build/test/release/
pitfalls), `docs/COLOR_PALETTE.md` before changing UI, and
`docs/VERSIONS.md` before changing versions. `docs/UI.md` is a
legacy design contract — where it conflicts with COLOR_PALETTE or
`PulseTokens.kt`, they win.

## Standing principles

- **Native first, minimal dependencies, smallest APK:** new needs
  check Android/Compose/Media3 official APIs before any third-party
  library. Adding a library requires a written reason + size cost
  in `docs/DECISIONS.md`. Report the APK size delta per release.
- **Comments: necessary only.** Keep decision rationale, known-
  pitfall warnings, complex-logic notes, public API docs. No
  version markers ("added in v1.0.x"), no restating the code.
  History narrative goes in DECISIONS, not comments.
- **Docs move with code:** every release updates `CHANGELOG.md`
  (the in-app updater renders it) and non-trivial changes add a
  `docs/DECISIONS.md` entry in the same change.
- **Verification before release:** full tests + lint + CI green
  (including the emulator `launch-test` gates) + release green +
  APK unpack checks (package, versionCode, permissions, service
  declaration, signing cert unchanged). Emulator passes never
  substitute for real-device confirmation — list device-pending
  items explicitly.

## Release & history rules (2026-12-04)

- Commits stack forward with history kept. **Never squash** to a
  single commit.
- **Never delete** old Releases, tags, or Actions records unless
  the user explicitly says so.
- Version bump lives in `gradle/libs.versions.toml`
  (`versionName`/`versionCode`); tag `v*` triggers the signed
  release workflow. Signing secrets are injected via Gradle
  properties / CI secrets only — never write credential values
  into code, docs, or logs.

## Performance rules

- **Haptics by default:** every tappable element uses the Pulse
  wrappers in `ui/PulseControls.kt` (`PulseButton`,
  `PulseIconButton`, `Modifier.pulseClickable`, …) or a shared
  component with built-in feedback; raw Material3 buttons /
  `Modifier.clickable` outside PulseControls fail
  `HapticCoverageTest`. Dismissal (outside tap / Back) vibrates too.
- **Progress isolation:** playback position updates must never recompose
  the whole screen. Keep position in its own state/flow leaf (slider +
  time labels), not in screen-level state.
- **Debounced persist:** library writes go through the debounced
  repository path. Never write `library.json` per position tick.
- **Commit on release:** sliders (seek, volume, speed, settings) show a
  local draft while dragging and commit once on release.
- **Same-queue fast path:** tapping a track in the already-loaded queue
  jumps within the queue instead of rebuilding it.
- **Background timing lives in the native service:** the sleep timer
  runs in the playback service/alarm, never in UI timers.
- **Artwork extraction** runs off the main thread, cached per path,
  never on the play-tap path.

## Compatibility rules

- This is a standalone app: package name `dev.pulse.kmp`, its own
  release signing keystore, version line starting at 1.0.0
  (versionCode 1). It has no upgrade relationship with any earlier
  Pulse codebase; do not reintroduce compatibility shims for them.
- `library.json` schema changes are additive only (defaults for new
  fields), so this app's own older builds keep reading newer files.
- minSdk is 24. Any API 26+ call needs an SDK guard (lint `NewApi`
  must stay clean).

## Version rules

- Exact-pin everything (version catalog + wrapper + lockfiles). No
  alpha/beta/rc in the release path. See `docs/VERSIONS.md` for the
  locked set and the upgrade policy.
- All visual values come from `PulseTokens.kt`. No raw hex or arbitrary
  spacing in components.
