# AGENTS.md — working rules for this repo

Pulse (KMP). Read `docs/UI.md` and `docs/VERSIONS.md` before changing
UI or versions.

## Performance rules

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
