# Changelog

## 1.0.27 — second audit batch: favorites, seek bounds, accessibility (2027-01-01)

- **Notification favorite stays correct.** Toggling favorite from the
  notification while the app UI is closed no longer races the UI, the
  heart icon no longer reads the whole library on the main thread,
  and a failed library read no longer sticks as "not favorite".
- **Seeking past the end no longer ends the track.** Fast-forward
  clamps to the track duration instead of jumping past it and
  clearing the saved position.
- **Permission and delete dialogs do not stack** when the screen
  rotates while they are showing.
- **Artwork keeps up with fast skipping**: stale cover requests are
  dropped instead of queueing ahead of the current track.
- **Sleep fade cannot fight the alarm**: an old fade tick no longer
  overwrites the volume the alarm path restored.
- **Update installer access narrowed**: only the installer the system
  picks can read the downloaded update, not every app that handles
  APK files. Cancelling an install and downloading again now offers
  the installer again.
- **Accessibility**: track rows read as one TalkBack stop with a
  "now playing" state, sliders announce time or percent instead of
  raw numbers, and the wheel picker announces and follows its value.
- **Slider drags survive a second finger** and a duration change
  mid-drag.

## 1.0.26 — audit fixes: safer updates, steadier playback (2026-12-31)

- **Update downloads are verified before installing.** A downloaded
  update must now match this app's package, be a newer version and
  carry the same signing certificate, or it is deleted instead of
  handed to the installer. When GitHub does not provide a checksum,
  the download only uses the direct GitHub link, never a mirror.
  Downloads with unknown or absurd sizes are refused.
- **Broken files no longer trap playback.** A queue full of damaged
  files stops instead of skipping forever or getting stuck, a moved
  file can be repaired even in "stop after this track" mode, and
  pausing while a missing file is being checked is respected.
- **Skip seconds apply immediately.** Changing fast-forward/rewind
  seconds now updates notification and Bluetooth controls right
  away instead of after restarting playback.
- **Playlists keep temporarily missing tracks.** Sorting or
  reordering a playlist while its SD card is unmounted no longer
  permanently removes the missing tracks, and track counts agree
  between the overview and detail screens.
- **Sleep timer and resume prompt behave under races.** The sleep
  timer cannot fire twice and lose its hold, and seeking from the
  notification during the jump-or-restart prompt is no longer
  undone by the prompt timing out.
- **Small fixes.** Search counts match the list while typing,
  switching tracks no longer flashes the previous cover, settings
  switches toggle once, and a clock change cannot freeze the
  update check.

## 1.0.25 — maintenance: codebase cleanup, no behavior change (2026-12-31)

- **Internal cleanup only.** Comments, naming and duplicated code
  were unified across the whole codebase so future fixes are
  easier to make safely. Nothing about playback, the library or
  the interface changes in this version; it exists so the cleaned
  code can be verified on a real device.

## 1.0.24 — audit fixes: safer cleanup, steadier resume (2026-12-30)

- **Cleanup can no longer wipe tracks on an unmounted SD card.**
  Manual cleanup now uses the same guards as rescanning: no audio
  permission or an unmounted volume means nothing is deleted, and a
  zero-byte file (still downloading) is kept instead of removed.
- **Playing a track whose file moved no longer deletes it.** When
  playback hits a missing-file error, Pulse verifies the file first:
  if it still exists, playback switches to the file path and keeps
  the track, favourite and saved position.
- **Resume position is fresher and harder to lose.** Restarting
  playback from the notification after the app was killed now uses
  the latest saved position, a seek during the jump-or-restart
  prompt no longer overwrites it, and a corrupted library file
  restores from the last known-good copy.
- **Pause works while buffering.** The play/pause button follows
  your intent, so pausing during buffering or a phone call works.
- **Sorting and "recently added" are steadier.** Equal titles sort
  deterministically, and added dates come from the device library
  instead of the last scan time.
- **Small UI fixes.** Better text contrast in dark mode, empty
  playlists/search/favorites explain themselves, sleep and
  jump-to-time dialogs scroll on short screens, larger touch
  targets, and the update download can really be cancelled and
  verifies the file before installing.

## 1.0.23 — deleted files leave the library (2026-12-30)

- **Fixed: songs deleted outside Pulse stayed in the list and failed
  to play.** Rescanning now reconciles the whole library: entries
  whose files are gone are removed, together with their playlist
  rows, saved positions and queue references. A failed scan, a
  missing permission or an unmounted SD card never deletes anything,
  and files that still exist are never removed.
- **Playing a missing file no longer gets stuck.** Pulse removes the
  dead entry and moves on to the next track.
- **More formats found.** Audiobooks (.m4b) and podcasts are now
  picked up by the scan, and trashed/pending files are skipped.

## 1.0.22 — long-file jump landing check (2026-12-30)

- **Fixed: jumping back could land at a stale place after a long
  background listen.** Your position is now also saved regularly
  by the playback service itself, not only while the app screen
  is alive, and reopening the app resumes from that freshest
  saved position. Long-file (17-hour) position handling is
  covered by new tests.

## 1.0.21 — clearer resume prompt and settings (2026-12-30)

- **Jump is now the main button.** In the "jump or restart" prompt,
  jumping to your saved position is the highlighted button and
  starting over is the quieter one, with the countdown still on it.
  If you don't answer within 10 seconds it still starts over.
- **Roomier playback-position settings.** The three options have
  shorter descriptions and more breathing room, so they are easier
  to read at a glance.

## 1.0.20 — smoother resume prompt, longer to answer (2026-12-30)

- **The "jump or restart" prompt is smoother.** Its countdown no
  longer redraws the whole dialog, and the mini player's glass blur
  pauses while the prompt is up, so the dialog animates cleanly.
- **More time to answer.** The prompt now waits 10 seconds instead
  of 5 before defaulting to restart from the beginning.

## 1.0.19 — toolchain refresh (2026-12-30)

- **Fixed: "Remember and ask" never asked.** The prompt was being
  dismissed by the track skip's own autoplay signal before it could
  show, which also let the saved position be overwritten. It now
  shows as intended. Switching to "Don't remember" also asks
  whether to delete the positions saved so far.
- **Under-the-hood update.** Kotlin, the Android build tools and
  Compose libraries move to the newest stable versions that are
  officially tested together. No user-facing changes; install
  over the old version and everything stays.

## 1.0.18 — faster and lighter on modest phones (2026-12-30)

- **Smaller download.** Unused library code (including most of the
  bundled icon set) is no longer packaged, so the APK shrinks
  noticeably. Just install over the old version; your library,
  playlists and saved positions stay.
- **Smoother scrolling and searching.** Cover art is decoded at
  display size with bounded concurrency, library search/sort uses
  a precomputed index, and playback progress no longer redraws
  whole screens or the mini player.
- **Less background work.** Paused/background playback no longer
  rewrites its state file every few seconds, rescans of large
  libraries merge in linear time, and startup parses the library
  once instead of several times.
- **Notification artwork** no longer reads a whole audio file
  when a track has no embedded cover.

## 1.0.17 — choose how your last position is used (2026-12-30)

- **Next/previous now remember where you left each track.** Skipping
  away saved the position before, but coming back with next/previous
  always restarted from the beginning.
- **New Settings choice: Playback position**, three ways to pick
  from. *Remember and jump automatically* is the default, exactly
  like before: landing on a track jumps straight to where you
  stopped. *Remember and ask* shows a dialog first — whether you
  tap the track, skip to it, or it starts automatically after the
  previous track ends — and only jumps if you choose it; dismissing
  it or not answering within 5 seconds starts from the beginning
  (playback pauses while the question is up, including in the
  background, then continues on its own). *Don't remember* always
  starts from the beginning and records nothing; positions saved
  earlier are kept.

## 1.0.16 — renamed files show their new name, deleting no longer pauses playback (2026-12-29)

- **Renaming a file outside Pulse now shows the new name.** The list,
  player, mini player and notification follow the current file name
  instead of the old embedded title, so renaming a download in your
  file manager and rescanning (or just reopening Pulse) updates the
  name everywhere. Favourites, playlists and saved positions stay
  attached to the renamed file.
- **Deleting a track no longer pauses the music.** Removing a track
  that is not playing now leaves playback completely untouched.
  Deleting the track that is playing moves to the next track at its
  saved position instead of stopping.
- **Deleting no longer flashes the screen.** The list animates the
  removal, the delete dialog hands over to the system confirmation
  without a gap, and the automatic rescan after a delete no longer
  redraws the whole list when nothing changed.

## 1.0.15 — faster update downloads on slow networks (2026-12-28)

- **Update downloads no longer crawl in slow regions.** The APK
  download tries GitHub direct first; if that source is slow or
  stalls, it switches to a public GitHub download mirror and
  resumes where it left off instead of starting over. The file is
  still verified against the SHA-256 from GitHub before install,
  so a mirror can never substitute a different file.

## 1.0.14 — search matches Traditional and Simplified Chinese (2026-12-28)

- **Search now crosses Chinese scripts.** Typing 音乐 finds 音樂,
  and typing 音樂 finds 音乐 — in track search and playlist-name
  search alike. Character-level folding (OpenCC table), no phrase
  conversion, so results can only grow, never hide a real match.
- **Sleep timer shows once, top-right.** The duplicate countdown
  at the bottom of the player screen is gone.

## 1.0.13 — audit fixes: volume sticks, updates read right (2026-12-28)

- **Volume and speed now stick.** Adjusting volume or playback
  speed on the player screen is remembered, so reopening the app
  no longer resets volume to the old default.
- **Update download shows one percent sign** (it showed two),
  the update dialog no longer flashes between windows, checking
  says "checking" instead of "scanning", and a download can be
  cancelled.
- **Settings rows no longer flash** when tapped, and the whole
  settings page no longer redraws on every playback tick.
- **Your library is safer:** an automatic scan can no longer
  delete tracks, favorites or playlist entries when MediaStore
  temporarily returns partial results; removing missing files is
  now only the explicit cleanup action. Clearing data also
  clears saved positions, and a corrupted library file tries to
  restore from its backup.
- **Playback fixes:** after the sleep timer stops playback you
  can press play again, next/previous follow shuffle order,
  playback recovers after an error instead of staying stuck, and
  rewinding then pausing saves the new position.
- Search text and filters survive leaving a screen, the player
  fits small/landscape screens, dialogs scroll with large fonts,
  and lists stay smooth while a track is playing.

## 1.0.12 — ignore an update version (2026-12-25)

- **The update prompt can now ignore a version.** When a new
  version is found, the dialog offers Download, Later, and
  **Ignore this version**. Ignoring keeps that version silent on
  automatic checks; the next version prompts again. A manual
  check in Settings always shows the result, and the automatic
  check itself can still be turned off in Settings. Checks stay
  throttled to once a day, failures stay silent, and nothing
  about you is sent anywhere — the app only reads the public
  GitHub release list.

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

- Playback position is force-saved on every track switch and pause,
  from every controller (notification, lock screen, headset
  included); a zero position can never overwrite a saved one.
- Home header scrolls away with the list; only the count/sort row
  sticks.
- Haptics audit: five dialog buttons that lacked feedback now tick.

## 1.0.8 — haptic feedback, sort direction, Markdown update notes (2026-12-04)

- Haptic feedback on every tappable element through one helper on
  the official Compose path, with a Settings switch (default on).
- Ascending/descending sort direction in every sort dialog,
  persisted per list.
- Update dialog renders the full release notes as Markdown with a
  small dependency-free parser.
- Comment cleanup across the codebase.

## 1.0.7 — sleep timer countdown display (2026-12-03)

- Sleep timer shows live remaining time on the player and in the
  dialog; end-of-track mode shows its status instead.

## 1.0.6 — automatic permission requests + performance pass (2026-12-03)

- Audio and notification permissions are requested automatically,
  in sequence, on open; upgraders get exactly one auto-request.
- Performance pass: background snapshot polling reduced.

## 1.0.5 — favorites entry + notification controls (2026-12-03)

- Favorites page reachable from Playlists.
- Notification media controls fixed (runtime permission request),
  with cover art and custom favourite/seek buttons.
- Player page slimmed down; overflow menus are real dropdowns;
  search is strict keyword matching.

## 1.0.4 — every slider goes thin-line (2026-12-03)

- All sliders share the seek bar's thin-line design and gesture core.

## 1.0.3 — seek bar redesign (2026-12-03)

- Thin seek bar that grows while scrubbing, round thumb with halo,
  time labels under its ends.

## 1.0.2 — resume fix, UI overhaul, in-app updates (2026-12-03)

- Playback positions save reliably (SQLite, resume guard,
  force-saves); existing positions migrate automatically.
- Page transitions no longer overlap; one design language
  everywhere (shared slider, text field, switch, sort dialogs).
- Playlist drag-to-reorder; every ⋮ menu works.
- In-app updates with download progress and SHA-256 verification.

## 1.0.1 — auto-scan, player fix, minified release (2026-12-02)

- Music auto-scans from MediaStore; no folder picking.
- Player blank-page and no-artwork crash fixes.
- R8 minify back on, gated by the CI emulator launch test.
- Playback via MediaStore content URI; player errors shown.
- Precise h:m:s seek, sleep timer dialog, settings sections.

## 1.0.0 — first standalone release (2026-12-02)

First standalone Pulse: shared KMP logic, native Compose UI,
Media3 playback, own package (`dev.pulse.kmp`) and signing key.
Local playback with position memory, playlists, favourites, sleep
timer, playback speed, notification/lock-screen controls, and
English / 繁體中文 / 简体中文. (At the time it replaced an older,
differently-signed Pulse; updates since 1.0.0 install in place.)
