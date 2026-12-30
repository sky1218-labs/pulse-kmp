# AGENTS.md — working rules for this repo

Pulse (KMP). Read `docs/MAINTENANCE.md` first (build/test/release/
pitfalls), `docs/COLOR_PALETTE.md` before changing UI, and
`docs/VERSIONS.md` before changing versions. Visual values come
from `PulseTokens.kt`; colors from COLOR_PALETTE.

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
- **Verification before release:** full tests + lint + CI green +
  release green + APK unpack checks (package, versionCode,
  permissions, service declaration, signing cert unchanged).
  CI has no emulator/UI-touch jobs (DECISIONS (at)); list
  device-pending items explicitly for real-device confirmation.

## Code style (naming & comments, unified 2026-12-31)

Write as if one author wrote the whole codebase (DECISIONS (bd)).
New and touched code follows these rules; do not reintroduce the
old abbreviations.

Naming:
- Full words, no private abbreviations: `viewModel` not `vm`,
  `translate()` not `t()`, `directory`/`preferences`/`snapshot`
  not `dir`/`prefs`/`snap`, `MarkdownBlock` not `MdBlock`.
  Domain-standard short forms stay: `id`, `uri`, `ms` in unit
  suffixes, `TimeSeek.fromHms/toHms`.
- Booleans read as predicates: `isPlaying`, `hasEnded`,
  `canInstall`, `shouldShowDirectionButtons`, `recordsPositions`.
- Quantities carry their unit: `nowMs`, `positionMs`,
  `lengthBytes`, `durationMs`, `savedPositionMs`.
- Callbacks are `onX`: `onNavigateToScanner`, `onOpenPlayer`,
  `onRequestPermission`, `onOutsideDismiss`. Navigation callbacks
  say where they go (`onNavigateTo*`/`onNavigateBack`).
- Functions say what they do, including the condition:
  `resolveIfEnabled`, `requestMediaScan`, `kindForToggleState`,
  `update*Preference`. A `var isX` plus `fun setIsX` clashes on
  the JVM setter signature — name the setter `setX` instead
  (e.g. `isStopAtTrackEndEnabled` / `setStopAtTrackEnd`).
- American spelling (`favorite`, `color`). Test functions are
  camelCase behavior descriptions; test files are named for what
  they guard, never for the fix round that created them.
- Never rename serialized names: `library.json` fields
  (`addedAt`, `librarySortDir`, ...), string keys, preference
  keys, SQLite table/column names, Manifest class names. Their
  values are data, not code style.
- Batch renames must not touch string literals or translations;
  verify string contents are unchanged before pushing.

Comments:
- English, necessary only (see Standing principles). A comment
  earns its place by explaining why: a pitfall, a decision, a
  non-obvious invariant. 1-3 lines; cite history as
  `DECISIONS (xx)` instead of retelling it.
- No restating the code, no version markers, no TODO without an
  owner and a reason. KDoc only for non-obvious public API.

Structure:
- No magic numbers: name constants next to their use, visual
  values in `PulseTokens.kt`, colors from COLOR_PALETTE.
- Deduplicate before adding: shared dialogs, empty states,
  formatters and fixtures live in one place. Dead code is
  deleted only after a repo-wide grep proves zero callers.
- Imports alphabetical; no fully-qualified names inline.
  4-space indent, trailing commas, no whole-file reformats.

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

## iOS rules (in progress, DECISIONS (be))

iOS support is being built (Compose Multiplatform shared UI + thin
Swift host + native platform layer); until the skeleton lands and
macOS CI is green, do not claim iOS works.

- **commonMain first:** new UI/logic goes in `shared/commonMain`
  unless it is inherently platform-specific. Platform behavior sits
  behind a common interface (playback port, file access, haptics,
  artwork decode); `expect`/`actual` only for small functions and
  composable wrappers. No Android/Java imports in commonMain, and
  no JVM-only APIs (reflection-based `viewModel()` without an
  initializer does not compile on Native).
- **iOS verifies only on macOS CI** (`xcode-27` runner): a Linux
  machine cannot link or test iOS targets, and Apple tasks there
  report SKIPPED while the build stays green. Assert no SKIPPED
  and JUnit test count > 0. Per-push CI builds but never boots a
  simulator (DECISIONS (at)); simulator tests/launch live in
  final-verify. Background playback, lock-screen controls, Files
  authorization and haptics are real-device-pending, never
  "verified" from a simulator run.
- **Data red lines extend to iOS:** `library.json` additive-only
  schema, SQLite positions authoritative, serialized names never
  renamed — same rules, same files. A non-authoritative source
  (revoked folder bookmark, iCloud not downloaded) never deletes
  library rows, mirroring the Android scan guards (DECISIONS
  (bb)/(bc)).
- **No in-app self-update on iOS** (App Store Guideline 2.5.2);
  the Android updater never ports. Release iOS assets are unsigned
  and must say so. Signing/TestFlight waits on the user's Apple
  Developer decision; never commit signing material.
- Version sync: `iosApp` MARKETING_VERSION/CURRENT_PROJECT_VERSION
  move with `versionName`/`versionCode` in the same change.

## Agent quick start

- Repo map: `shared/` = common logic (models, sorting, search,
  scan merge, resume/sleep/version logic, Markdown, i18n strings);
  `androidApp/` = Compose UI (`ui/`), Media3 playback
  (`playback/`), MediaStore scan + persistence (`data/`);
  `iosApp/` = thin Swift host (iOS in progress, DECISIONS (be)).
  Entry points: `MainActivity.kt`, `ui/PulseApp.kt`,
  `ui/AppViewModel.kt`, `playback/PlaybackStore.kt`.
- Work on `main` only. No branches, no force-push, no squash.
  Commit messages: imperative summary of the change.
- Environment: JDK 17 exactly (not 25), Android SDK platform
  37.1 / build-tools 36.0.0. A machine without Java/Android SDK
  cannot compile this project — edit carefully, verify via CI.
- Verification matrix: shared logic → `:shared:jvmTest`;
  Android code → `:androidApp:testDebugUnitTest
  :androidApp:lintDebug`. Push to `main` runs CI (test/lint +
  release-apk; lockfiles on manual dispatch). CI red: read the
  failing job log, fix the cause, push again — never weaken a
  guard test to go green.
- **No emulator CI (user standing rule, DECISIONS (at)):**
  CI/CD contains no emulator or UI-touch jobs; only necessary
  simple validation runs. Performance measurement stays and is
  done with benchmarks/ADB on a real device, not UI automation.
  Do not re-add emulator gates without the user's approval.
- i18n: every string key exists in all three locales
  (zh-TW/en/zh-CN) with identical format specifiers; `%%` is a
  literal percent. `StringsTest` enforces parity.
- Data compatibility: `library.json` fields are additive only
  with defaults; SQLite positions are the authority (JSON
  positions are legacy migration input only). DECISIONS entries
  are letter-numbered; never renumber.
- Adding a dependency: justify in DECISIONS with the APK size
  delta (arm64 release APK, before vs after) in the same change.
- Definition of done: code + tests + docs in one change, CI
  green including launch gates for the touched tier, and an
  explicit list of what still needs real-device confirmation.

## Release checklist

1. Bump `versionName`/`versionCode` in
   `gradle/libs.versions.toml` (versionCode always increases).
2. Add a `CHANGELOG.md` section headed exactly
   `## X.Y.Z — title (YYYY-MM-DD)`; the release workflow
   extracts it by that pattern and fails without it.
3. Non-trivial changes add a `docs/DECISIONS.md` entry.
4. Push `main`, wait for full CI green, then tag `vX.Y.Z`.
   The release workflow asserts tag == versionName, runs tests
   + lint, builds signed APK/AAB and publishes. Signing material
   comes from CI secrets / environment only — never commit,
   print, or paste it anywhere.
5. After publishing, verify the release assets, and report the
   APK size delta plus device-pending items.

## External references (read the latest, do not vendor)

These are reference links, not project rules. Before a task in
the named area, open the link and read the current version —
do not rely on a remembered copy, and there is no need to clone
those repos into this one. Where they conflict with this file
or `docs/`, Pulse's own docs win. In particular their assumed
stack (Hilt, JUnit 5, MockK, Turbine) must NOT be introduced:
Pulse is minimal-dependency, no DI framework, JUnit 4 +
kotlin.test.

- Google official Android skills —
  https://github.com/android/skills
  Consult for platform migrations and tooling upgrades
  (AGP upgrades, XML→Compose, SDK behaviour changes).
- android-engineering-skills —
  https://github.com/lennonpetrick/android-engineering-skills
  Consult its `android-testing` skill when writing or reviewing
  tests (test layering, naming, Flow testing ideas), and
  `android-patterns` for ViewModel/state review checklists.
  Adapt the checklists; do not adopt the stack.
- Pulse UI checklist skill (`pulse_ui`, distilled from
  nextlevelbuilder/ui-ux-pro-max-skill, MIT) —
  `~/workspace/custom-skills/pulse_ui/SKILL.md`
  Consult before designing, building, or reviewing any screen or
  component (settings, player, mini player, lists, dialogs, dark
  mode): music-player UI rules, Compose notes, and the
  pre-delivery checklist (contrast, 48dp touch targets, truncation,
  motion). It is already re-bound to Pulse rules — PulseTokens,
  PulseControls haptics, the neutral palette in
  `docs/COLOR_PALETTE.md`, i18n parity, progress isolation — and
  where it conflicts with this file or `docs/`, Pulse wins. Do not
  import the upstream repo's other material (landing-page patterns,
  vibrant/neon palettes, Hilt, font/icon libraries).
