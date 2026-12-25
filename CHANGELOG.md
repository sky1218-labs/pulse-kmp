# Changelog

## 1.0.11 — every interaction vibrates, by construction (2026-12-25)

- **Every button and interaction now gives haptic feedback** (when
  the Settings haptics switch is on): play/pause, next/previous,
  seek, favourite, menus, settings switches, sliders, dialogs —
  including the paths that were missing it before: tapping outside
  a dialog or menu to dismiss it, the system Back button, links
  in update notes, and tapping a value on the sleep-timer wheel
  to roll to it.
- **Taps feel firmer**: ordinary taps now use the standard
  key-press haptic instead of the lightest text-handle tick, which
  was easy to miss. Toggle/confirm/delete/slider feedback keeps
  its distinct feel.
- Under the hood, all controls now come from one haptic-by-default
  component set and a CI test fails if a future button is added
  without vibration, so coverage cannot silently regress.
  See docs/DECISIONS.md (ai).

## 1.0.10 — long track names scroll instead of truncating (2026-12-25)

- **Long titles and artists are now fully readable on the player
  screen** (device report: a long audiobook file name was cut off
  with "…" and the rest could not be seen anywhere on the player).
  Title and artist now sit on one line each and scroll sideways
  (marquee, the standard Now Playing treatment) only when they are
  too wide to fit — short names stay still and centred exactly as
  before. **Tap the title** to expand it to the full wrapped name
  at once, tap again to collapse; switching tracks resets to the
  scrolling view. The favourite button is untouched.
- **The mini player scrolls long names too**: its title and artist
  marquee when they overflow instead of truncating; tapping the
  mini player still opens the player as before.
- **The track menu (⋮) title scrolls** when it is too long for the
  dialog. Track lists keep the one-line "…" truncation on purpose
  (a screen full of scrolling rows hurts readability and battery);
  the full name remains available in ⋮ → Track info, and now also
  by opening the player. Screen readers announce the full title
  everywhere the marquee is used.
- Implementation is the official Compose `Modifier.basicMarquee()`
  with an explicit overflow measurement so short centred titles do
  not jump left; zero new dependencies. See docs/DECISIONS.md (ag).

## 1.0.9 — position saving on every skip path, collapsing home header, haptics completion (2026-12-05)

- **Playback position is now force-saved on every track switch and
  pause, from every controller** (device report: skipping to the next
  track from the notification shade lost the previous track's
  position). External skips (notification, lock screen, headset) call
  the player directly and never passed the in-app pre-save; worse,
  returning to a track restarted at 0 let the periodic save overwrite
  its saved resume point with ~0. The playback service now reports
  every position discontinuity and pause to a force-save bridge
  (service-side fallback writes straight to SQLite when the UI is
  gone), a zero position can never overwrite a saved one, and the
  resume guard arms on any track change. Strategy unchanged where it
  was already right: event-driven saves first, throttled periodic
  saves as backup (5s cap, 10s background tick), all writes off the
  main thread. See docs/DECISIONS.md (af).
- **Home header scrolls away** (device report: the fixed top block
  left too little room for the track list). The home screen is now
  one list — title, actions, search and "recently added" scroll away
  with the tracks, scrolling back up brings them back, and only the
  slim count/sort row sticks. See docs/DECISIONS.md (ae).
- **Haptics completion pass**: every interactive element was audited
  page by page; five dialog buttons that lacked feedback (track-menu
  close/cancel buttons, update-dialog "later") now tick like the
  rest. See docs/DECISIONS.md (ad).

## 1.0.8 — haptic feedback, sort direction, Markdown update notes (2026-12-04)

- **Haptic feedback everywhere** (device request: every tappable
  element should vibrate lightly for interaction feel). All taps,
  toggles, sliders, list rows, menus, navigation, drag-reorder
  grab/drop, sleep/speed selections and confirmations now give a
  light, short tick through one central helper
  (`rememberPulseHaptics`) on the official Compose
  `LocalHapticFeedback` / `HapticFeedbackType` path — the system
  touch-feedback setting is respected, and intensities follow the
  official semantics (tap = lightest tick, toggle on/off distinct,
  long-press stronger, slider detents only at steps, never a
  continuous buzz; scrolling lists stay silent). Settings →
  Features gains a **Haptic feedback** switch (default on); off
  means no vibration anywhere. The old hand-rolled
  `Vibrator.vibrate(10ms)` (playback controls only) is replaced.
  See docs/DECISIONS.md (w).
- **Sort direction (ascending/descending) in every sort dialog**
  (device request). The playlist-list and playlist-detail sort
  dialogs now show the same 升序/降序 toggle the library dialog
  already had, with a neutral selected state; choices persist
  (`playlistSortDir`, `playlistTrackSortDir`). The playlist-detail
  dialog remains a one-shot reorder of the manual order — after
  applying, dragging freely is never overridden by a stored
  direction. See docs/DECISIONS.md (x).
- **Update dialog renders the full release notes as Markdown**
  (device request). The in-app update dialog previously showed a
  600-character plain-text excerpt; it now renders the complete
  GitHub Release body (headings, lists, bold, links) in a
  scrollable view, using a small dependency-free parser in shared
  code (unit-tested) instead of a Markdown library. The Release
  workflow now builds each release body from this changelog's
  section for that version, so the notes the app fetches are the
  complete per-version changes. See docs/DECISIONS.md (y).
- **Comment cleanup**: codebase comments trimmed to the necessary
  ones (decision rationale, known-pitfall warnings, public API
  docs); version-marker and restating comments removed
  (1,268 → 304 comment lines in Kotlin sources). No code changed —
  verified by comment-stripped comparison against the previous
  commit, and the full test suite re-run.

## 1.0.7 — sleep timer countdown display (2026-12-03)

- **The sleep timer now shows how much time is left** (device
  feedback: after setting the timer there was no way to see the
  remaining time). The player header next to the bedtime icon and
  the line under the volume card count down live (mm:ss /
  H:MM:SS, ticking every second), and reopening the sleep dialog
  shows the live remaining time with the existing Stop / Update
  actions. End-of-track mode shows its status text instead of a
  fake countdown. Root cause of the old behaviour: the remaining
  label was computed once per recomposition of the outer screen,
  which the progress-isolation design deliberately keeps rare, so
  it never ticked; the dialog only said "Timer is running". The
  countdown is display-only (shared `SleepRemaining` math + a leaf
  composable tick); the timer itself still runs in the playback
  service/alarm. See docs/DECISIONS.md (v).

## 1.0.6 — automatic permission requests + performance pass (2026-12-03)

- **All needed permissions are requested automatically on open**
  (device feedback: notification controls only appeared after
  manually enabling notifications in system settings — the app
  never showed the dialog). Root causes in 1.0.5: the "asked" flag
  was written *before* launching the dialog, so a dialog that never
  surfaced permanently blocked future requests; and both permission
  dialogs were launched back-to-back in `onCreate`, which can drop
  the second one. Now: permissions are requested in sequence (audio
  first, notification chained off its result), the asked-flag is
  written in the result callback, a new flag key gives upgraders
  exactly one auto-request, and granting mid-playback posts the
  media notification immediately. Settings rows re-request the
  dialog while possible and only fall back to system settings after
  a permanent denial; permanently denied permissions are never
  re-popped on launch. See docs/DECISIONS.md (t).
- **Performance pass** (device request: low consumption, very
  smooth): measured cold start, frame stats, memory and wake locks
  on the emulator before/after; the playback snapshot loop no
  longer polls every 500 ms while the app is backgrounded. See
  docs/DECISIONS.md (u) for the numbers (emulator figures, not a
  real-device promise).

## 1.0.5 — favorites entry + notification controls (2026-12-03)

- **Favorites are now reachable from Playlists** (device feedback:
  hearted songs could not be found): the Playlists tab gains a
  pinned Favorites card (heart cover + live count) opening a
  Favorites list with every hearted track — playable, unfavourite
  from the shared ⋮ menu. The heart flag already persisted
  (library.json + scan-merge); only the entry point was missing.
  Toggle/filter rules moved to shared `Favorites` with unit tests.
  See docs/DECISIONS.md (s).
- **Notification media controls fixed on real devices** (device
  feedback: no pause/skip in the shade): `POST_NOTIFICATIONS` was
  declared but never requested at runtime, so Android 13+ silently
  suppressed the media notification (CI pre-granted it, masking
  the bug). The app now asks once on first launch, and Settings →
  Other shows the live status with a shortcut to the system
  per-app notification settings. CI now proves the permission
  dialog appears instead of pre-granting. See docs/DECISIONS.md (s).
- **Richer media notification** (official Media3 pattern, researched
  before coding — see docs/DECISIONS.md (s)): cover art extracted
  from the audio file, plus custom notification buttons — favourite
  heart (filled/unfilled by state, syncs with the app), seek forward
  and seek back using the Settings skip seconds. Android 13+ shows
  five buttons (play/pause, previous, next, heart, seek-forward).
- **Player page slimmed down** (device feedback): the
  shuffle/repeat/heart/queue icon row is gone — the heart now sits
  beside the title, shuffle + repeat moved to Settings → Playback,
  the queue list view was removed (the queue still drives
  next/previous), and playback speed got a visible centred pill
  under the transport controls showing the current rate (tap for
  the preset chips + slider dialog; applies immediately, saved).
- **Overflow menus are real menus now** (device feedback: the
  library ⋯ opened a mostly-empty dialog): Home and playlist-card
  menus are compact dropdowns anchored to their buttons; the
  library menu offers Rescan, Sort, and Clear library (with a
  clearer confirm: lists/playlists/positions cleared, files kept).
- **Search is strict now**: every space-separated keyword must
  literally occur in the title/artist/album/file name
  (case-insensitive) for a track to appear — no fuzzy or
  unrelated results; the empty state names the keyword that
  matched nothing. Playlist-name search follows the same rule.

## 1.0.4 — every slider goes thin-line (2026-12-03)

- **All sliders now match the seek bar** (device feedback: volume,
  speed and settings still used the M3 default slider's long chunky
  bar): the seek bar's gesture/draw core became a shared
  `PulseThinSlider`; `PulseSlider` (player volume, speed dialog,
  settings default-volume / skip-seconds / sleep-fade sliders) is
  now a thin wrapper over it — same 3dp→5dp track, 10dp→16dp round
  thumb with halo while dragging, 48dp touch height, palette
  colours. Call sites, ranges, steps and commit-on-release
  behaviour are unchanged; zero new dependencies. See
  docs/DECISIONS.md (r).

## 1.0.3 — seek bar redesign (2026-12-03)

- **Now Playing seek bar redesigned** (device feedback: the M3
  default slider's chunky track + tall pill thumb looked heavy):
  Apple Music / Spotify language — a thin 3dp line at rest that
  grows to 5dp while scrubbing, a small round thumb (10dp → 16dp
  with a translucent halo while dragging), the bar inset from the
  screen edges, and small muted time labels under its ends. Touch
  area stays 48dp; drag-to-seek, tap-to-seek, the drag time bubble,
  precise h:m:s jump and 40–50h time formatting are unchanged.
  Built on Compose foundation gestures (zero new dependencies);
  see docs/DECISIONS.md (q).

## 1.0.2 — resume fix, UI overhaul, in-app updates (2026-12-03)

- **Playback positions actually save now**: a pending (unbound)
  player snapshot could overwrite the saved resume position with 0;
  fixed with a resume guard (Flutter parity), force-saves on
  pause/track-change/seek/background, and Flutter resume thresholds
  (saved position is used as-is; finished tracks restart). Positions
  moved to framework SQLite (single-row upsert); existing JSON
  positions migrate automatically on first launch. Same package +
  signing: in-place upgrades keep all data.
- **Page transitions no longer overlap**: opaque screens + full-width
  slides replace the quarter-slide/fade cross-render.
- **One design language everywhere** (docs/COLOR_PALETTE.md, Geist
  neutrals + WCAG AA): shared slider (progress/volume/speed/settings),
  shared text field (search, create/rename playlist), shared switch
  (off state visible in dark mode), neutral sort dialogs, speed
  presets on one row, drag time bubble on the seek bar.
- **Playlist drag-to-reorder** (long-press handle, sh.calvin.reorderable);
  up/down arrows removed. Every ⋮ menu works (Home, playlist, queue):
  play next, queue, add to playlist, favourite, info, remove from
  playlist, delete file, remove from library.
- **In-app updates**: startup check (24h throttle) + manual check,
  prompt with version + release notes, in-app APK download for this
  device's ABI with progress/retry and SHA-256 verification when the
  release provides it, then the system installer. Android still asks
  for the final install confirmation (sideloading cannot be silent).

## 1.0.1 — auto-scan, player fix, minified release (2026-12-02)

- **Auto-scan**: music is scanned automatically from MediaStore on
  launch / return to foreground / MediaStore changes. No folder
  picking, no scan button needed. First open shows the system audio
  permission dialog automatically; granting it scans immediately.
  `MANAGE_EXTERNAL_STORAGE` removed (permission minimisation).
- **Player page fix**: tapping a track could open a near-black blank
  player (only a dash) while the playback service was still binding.
  The tapped track now renders immediately, the no-track state shows
  a full placeholder player, and a failed first service bind retries
  on play.
- **Player crash fix**: opening the player for a track without
  artwork crashed with a NullPointerException — the ambient-colour
  cache was a `ConcurrentHashMap<String, Color?>`, which cannot hold
  null values. Found by the emulator launch test tapping a real
  track; misses are now tracked in a separate key set.
- **Minified release**: R8 minify + resource shrinking are back on
  with the full official keep rules, gated by the CI emulator launch
  test running the signed minified APK (install, launch, tap a
  track into the player, logcat fatal check).
- README now includes real app screenshots (emulator, this build).
- **Playback fix**: tracks now play via their MediaStore content URI
  instead of a raw `file://` path (scoped-storage safe), artwork
  extraction uses the same URI, and player errors are shown on the
  player page instead of failing silently. CI now verifies real
  playback (position advancing, media notification present).
- **Precise seek**: timer button beside the progress bar opens an
  h:m:s wheel dialog (restored from the Flutter original), with
  over-duration validation and clamping.
- **Sleep timer dialog** restored to the Flutter original layout
  (preset grid + custom h:m:s wheels + Stop/Cancel/Start).
- **Settings** restored to the Flutter original sections and
  switches (dark mode, auto-resume, resume-on-tap, open-player-on-
  resume).
- **Page transitions**: backdrop blur suspended during transitions,
  size animation disabled, ambient-colour work deferred past the
  transition — fixes visible jank when switching pages.

## 1.0.0 — first standalone release (2026-12-02)

Pulse KMP is a standalone Kotlin Multiplatform music player:
shared logic in `shared/commonMain`, native Jetpack Compose UI +
Media3 playback in `androidApp`. Own package name (`dev.pulse.kmp`),
own signing key, version line starts here (versionCode 1). It does
not upgrade any earlier Pulse build — uninstall older Pulse apps
first; playlists/positions start fresh, music files are untouched.

### Launch-crash hardening (built into 1.0.0)

- Release build ships with R8 minify/shrink **off** for the first
  release; `proguard-rules.pro` carries the official keep rules so
  minify can return behind a device-verified candidate.
- Every startup stage degrades instead of crashing: playback-service
  init, queue restore, playback resumption, MediaController connect,
  session restore, startup update check (try/catch +
  CoroutineExceptionHandler).
- Unreadable library/playback-state files are backed up
  (`*.corrupt-<ts>.bak`) instead of silently discarded.
- `material-icons-extended` is BOM-managed (BOM 2026.11.01 → 1.7.8).
- Haze backdrop blur is gated to API 31+; older devices use the
  glass-token fill with no blur.
- CI includes an emulator launch test: the signed release APK is
  installed on an emulator, `MainActivity` is started, and logcat is
  checked for fatal exceptions.

### Features

- Local playback (MP3/FLAC/WAV/AAC/OGG/M4A), MediaStore scan +
  folder import, per-track position memory, playlists, favourites
- Sleep timer (timed/end-of-track/fade-out), playback speed,
  skip controls, queue view
- Notification & lock-screen controls via Media3
  `MediaSessionService` foreground service, playback resumption
- English / 繁體中文 / 简体中文; charcoal design system with
  light + dark themes (`docs/UI.md`)
- Toolchain (all latest stable, exact-pinned — `docs/VERSIONS.md`):
  Kotlin 2.4.21, AGP 9.3.3, Gradle 9.7.1, JDK 17, compileSdk 37.1,
  Compose BOM 2026.11.01, Media3 1.11.1
- KMP best-practice verification: `docs/KMP_BEST_PRACTICES.md`
- 修正播放完全無聲：Manifest 的 MediaSessionService action 誤寫為 `androidx.media.session...`（少了 "3"），SessionToken 無法解析、MediaController 永遠連不上，改為官方 `androidx.media3.session.MediaSessionService` 後真播放驗證通過（位置前進、通知出現）。
