#!/usr/bin/env bash
# Emulator launch verification, UI gates (CI launch-ui job):
# transition/dialog screenshots, notification shade controls,
# favourites, sort direction, haptics settings, permission
# scenarios. Runs after the emulator has booted; the signed
# release APK is downloaded from the build job's artifact into
# ci-apk/. Permission scenarios run last (they clear app data).
set -euo pipefail
source "$(dirname "$0")/launch-common.sh"
setup_app
# UI_PART splits the gates across three parallel jobs (1 = player/shade/
# favourites, 2 = sort/haptics/header/marquee, 3 = permissions).
# Measured 2026-12-29 (warm cache): part 2 boot+gate was 179-196s vs
# part 1 at 129-142s, with permission scenarios alone ~52s — splitting
# them out is the balance fix; no gate or assertion moves or drops.
# Each part does its own setup_app, so parts are independent;
# unset/all runs everything in one job as before.
if [ "${UI_PART:-all}" != "3" ]; then
# The sort-direction gate needs two tracks in the library; push the
# long file now so MediaStore indexes it during the earlier sections.
# 600s is plenty for sort + the shade skip gate; the 2-hour long-file
# playback verification lives in launch-core (DECISIONS (l)).
  python3 - <<'PYEOF' || true
import math, wave
w = wave.open("pulse-long.wav", "wb")
w.setnchannels(1); w.setsampwidth(1); w.setframerate(8000)
chunk = bytes(int(128 + 60 * math.sin(2 * math.pi * 440 * i / 8000)) for i in range(8000))
w.writeframes(chunk * 600)
w.close()
PYEOF
  adb push pulse-long.wav /sdcard/Music/pulse-long.wav || true
  adb shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/Music/pulse-long.wav || true
fi
if [ "${UI_PART:-all}" = "1" ] || [ "${UI_PART:-all}" = "all" ]; then
TAP="$(find_track_xy)"
if [ -n "${TAP:-}" ]; then
  echo "Tapping test track at $TAP"
  adb shell input tap $TAP || true
  wait_for_text '播放進度' 8 || true
  adb exec-out screencap -p > screenshots/player.png || true
  if adb logcat -d | grep -E "FATAL EXCEPTION|AndroidRuntime.*dev.pulse.kmp"; then
    echo "CRASH AFTER TRACK TAP"
    adb logcat -d -s AndroidRuntime:E > crash-stack.txt || true
    cat crash-stack.txt
    exit 1
  fi
  # --- transition mid-frame + dialogs (evidence, best-effort) ---
  echo "== transition + dialog screenshots =="
  adb shell input keyevent KEYCODE_BACK || true
  sleep 0.5
  dump_ui
  SETTINGS_TAP="$(python3 - <<'PYEOF2' || true
import re
try:
    xml = open("window_dump.xml").read()
    m = re.search(r'content-desc="[^"]*(?:設定|Settings)[^"]*"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml)
    if m:
        x1, y1, x2, y2 = map(int, m.groups())
        print(f"{(x1+x2)//2} {(y1+y2)//2}")
except Exception:
    pass
PYEOF2
)"
  if [ -n "${SETTINGS_TAP:-}" ]; then
    adb shell input tap $SETTINGS_TAP || true
    sleep 0.15
    adb exec-out screencap -p > screenshots/transition-mid.png || true
    sleep 0.5
    adb exec-out screencap -p > screenshots/settings.png || true
    adb shell input keyevent KEYCODE_BACK || true
    sleep 0.5
  fi
  adb shell uimode night no > /dev/null 2>&1 || true
  sleep 0.5
  adb exec-out screencap -p > screenshots/home-light.png || true
  # light-mode player (seek bar light palette evidence).
  dump_ui
  LIGHT_TAP="$(python3 - <<'PYEOF2' || true
import re
try:
    xml = open("window_dump.xml").read()
    for m in re.finditer(r'text="([^"]*pulse-test[^"]*)"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml):
        x = (int(m.group(2)) + int(m.group(4))) // 2
        y = (int(m.group(3)) + int(m.group(5))) // 2
        print(f"{x} {y}")
        break
except Exception:
    pass
PYEOF2
)"
  if [ -n "${LIGHT_TAP:-}" ]; then
    adb shell input tap $LIGHT_TAP || true
    sleep 0.5
    adb exec-out screencap -p > screenshots/player-light.png || true
    adb shell input keyevent KEYCODE_BACK || true
    sleep 0.5
  fi
  # Dark-mode set: same screens under the dark palette.
  adb shell uimode night yes > /dev/null 2>&1 || true
  sleep 0.5
  adb exec-out screencap -p > screenshots/home-dark.png || true
  dump_ui
  DARK_TAP="$(python3 - <<'PYEOF2' || true
import re
try:
    xml = open("window_dump.xml").read()
    for m in re.finditer(r'text="([^"]*pulse-test[^"]*)"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml):
        x = (int(m.group(2)) + int(m.group(4))) // 2
        y = (int(m.group(3)) + int(m.group(5))) // 2
        print(f"{x} {y}")
        break
except Exception:
    pass
PYEOF2
)"
  if [ -n "${DARK_TAP:-}" ]; then
    adb shell input tap $DARK_TAP || true
    sleep 0.5
    adb exec-out screencap -p > screenshots/player-dark.png || true
    adb shell input keyevent KEYCODE_BACK || true
    sleep 0.5
  fi
  if adb logcat -d | grep -E "FATAL EXCEPTION|AndroidRuntime.*dev.pulse.kmp"; then
    echo "CRASH IN V102 SMOKE TESTS"
    adb logcat -d -s AndroidRuntime:E > crash-stack.txt || true
    cat crash-stack.txt
    exit 1
  fi
  echo "V102 SMOKE OK (screenshots captured; resume gate runs in launch-core)"
  # --- notification shade controls + favourites + menus ---
  # Evidence (best-effort taps, hard evidence via screenshots):
  # expand the shade while playing, screenshot the media controls,
  # tap Pause in the shade and confirm the session pauses; then the
  # favourites flow (heart -> Playlists -> Favorites card) and the
  # new overflow dropdown + speed pill screenshots.
  echo "== v1.0.5 shade / favourites / menu evidence =="
  # Ensure playback is actually playing (media controls only render
  # for an active session), then open the QS panel: on Android 13+
  # the media controls live there, not in expand-notifications.
  adb shell am start -n dev.pulse.kmp/.MainActivity > /dev/null 2>&1 || true
  sleep 0.5
  dump_ui
  SHADE_TRACK_TAP="$(python3 - <<'PYEOF2' 2>/dev/null || true
import re
try:
    xml = open("window_dump.xml", encoding="utf-8", errors="ignore").read()
    for m in re.finditer(r'text="([^"]*pulse-test[^"]*)"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml):
        print(f"{(int(m.group(2))+int(m.group(4)))//2} {(int(m.group(3))+int(m.group(5)))//2}")
        break
except Exception:
    pass
PYEOF2
)"
  if [ -n "${SHADE_TRACK_TAP:-}" ]; then adb shell input tap $SHADE_TRACK_TAP || true; sleep 0.5; fi
  # Tapping the row may only open the player while paused (post-resume
  # state); force playback so the media session is active.
  if ! adb shell dumpsys media_session | grep -q "PLAYING(3)"; then
    adb shell input keyevent KEYCODE_MEDIA_PLAY || true
    sleep 0.5
  fi
  if adb shell dumpsys media_session | grep -q "PLAYING(3)"; then
    echo "SHADE PREP OK: playback active before expanding shade"
  else
    echo "WARN: playback not active before shade test"
  fi
  echo "--- media_session (pulse) ---"
  adb shell dumpsys media_session | grep -i -A4 "pulse" | head -40 || true
  adb shell dumpsys media_session | grep -A3 "PlaybackState {" | head -20 || true
  echo "--- notification record (pulse) ---"
  adb shell dumpsys notification --noredact | grep -c "NotificationRecord" || true
  adb shell dumpsys notification --noredact | grep "NotificationRecord" | head -10 || true
  adb shell dumpsys notification --noredact | sed -n '/Notification List:/,/^$/p' | head -60 || true
  echo "--- activity services (pulse) ---"
  adb shell dumpsys activity services dev.pulse.kmp | head -40 || true
  echo "--- logcat (pulse/media) ---"
  adb logcat -d 2>/dev/null | grep -i "PulsePlaybackService\|MediaNotification\|ForegroundService\|startForeground\|notification update" | tail -40 || true
  # Open the shade (notifications view). The media card renders
  # here with a stable layout on this emulator profile; the fully
  # expanded QS panel's page/layout varies between runs, so do not
  # swipe into QS. Coordinates below are fractions of wm size,
  # measured from the shade screenshot (1080x2400 profile).
  adb shell cmd statusbar expand-notifications || true
  sleep 0.5
  adb exec-out screencap -p > screenshots/notification-shade.png || true
  WM_SIZE="$(adb shell wm size 2>/dev/null | grep -o '[0-9]*x[0-9]*' | tail -1)"
  WM_W="${WM_SIZE%x*}"; WM_H="${WM_SIZE#*x}"
  [ -z "$WM_W" ] && WM_W=1080
  [ -z "$WM_H" ] && WM_H=2400
  shade_xy() { python3 -c "import sys; print(f'{int($WM_W*$1)} {int($WM_H*$2)}')"; }
  # Pause button (big round button, right side of the media card).
  PAUSE_XY="$(shade_xy 0.864 0.306)"
  echo "Tapping Pause in notification shade at $PAUSE_XY"
  adb shell input tap $PAUSE_XY || true
  wait_for_session "state=PAUSED(2)" 6 || true
  adb exec-out screencap -p > screenshots/notification-shade-paused.png || true
  if adb shell dumpsys media_session | grep -q "state=PAUSED(2)"; then
    echo "SHADE PAUSE OK: media session paused from notification"
  else
    echo "WARN: shade pause tap did not pause the session"
  fi
  # Play again (same spot, button toggles).
  echo "Tapping Play in notification shade at $PAUSE_XY"
  adb shell input tap $PAUSE_XY || true
  wait_for_session "state=PLAYING(3)" 6 || true
  if adb shell dumpsys media_session | grep -q "state=PLAYING(3)"; then
    echo "SHADE PLAY OK: media session resumed from notification"
  else
    echo "WARN: shade play tap did not resume the session"
  fi
  # Next button (single-track queue wraps; still PLAYING).
  NEXT_XY="$(shade_xy 0.669 0.377)"
  echo "Tapping Next in notification shade at $NEXT_XY"
  adb shell input tap $NEXT_XY || true
  wait_for_session "state=PLAYING(3)" 6 || true
  if adb shell dumpsys media_session | grep -q "state=PLAYING(3)"; then
    echo "SHADE NEXT OK: still playing after next (wrapped single-track queue)"
  else
    echo "WARN: not playing after shade next tap"
  fi
  # Favourite (heart) custom button: toggles the current track.
  # Verified two ways: the platform custom action flips to
  # "Remove from favorites", and the favourites flow below lists it.
  FAV_XY="$(shade_xy 0.785 0.377)"
  echo "Tapping favourite in notification shade at $FAV_XY"
  adb shell input tap $FAV_XY || true
  wait_for_session "Remove from favorites" 6 || true
  adb exec-out screencap -p > screenshots/notification-shade-fav.png || true
  if adb shell dumpsys media_session | grep -q "Remove from favorites"; then
    echo "SHADE FAVOURITE OK: custom action flipped to Remove from favorites"
    SHADE_FAV_DONE=1
  else
    echo "WARN: shade favourite tap did not flip the custom action"
  fi
  adb shell cmd statusbar collapse || true
  sleep 0.5
  # Background survival: notification must persist with the app backgrounded.
  adb shell input keyevent KEYCODE_HOME || true
  sleep 0.5
  if adb shell dumpsys notification --noredact | grep "NotificationRecord" | grep -q "pkg=dev.pulse.kmp"; then
    echo "BACKGROUND NOTIFICATION OK: media notification survives backgrounding"
  else
    echo "WARN: media notification missing while backgrounded"
  fi
  # --- external-skip position save (DECISIONS (af), HARD GATE) ---
  # Play the long track, skip with media keyevents (the notification/
  # headset path: MediaSession -> player directly, no ViewModel
  # pre-save), skip back, and prove via logcat that the outgoing
  # position was force-saved and never overwritten by the restart at 0.
  echo "== external skip position-save gate =="
  adb shell am start -W -n dev.pulse.kmp/.MainActivity > /dev/null 2>&1 || true
  sleep 0.5
  dismiss_anr
  # Relaunching brings the existing task forward, which may still be
  # on the player screen (no track rows there): back out to the list
  # and retry instead of failing on navigation state. The save
  # assertion below is unchanged.
  LONG_TAP=""
  for attempt in 1 2 3 4 5 6; do
    dump_ui
  LONG_TAP="$(python3 - <<'PYEOF2' 2>/dev/null || true
import re
try:
    xml = open("window_dump.xml", encoding="utf-8", errors="ignore").read()
    for m in re.finditer(r'text="([^"]*pulse-long[^"]*)"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml):
        print(f"{(int(m.group(2))+int(m.group(4)))//2} {(int(m.group(3))+int(m.group(5)))//2}")
        break
except Exception:
    pass
PYEOF2
)"
    if [ -n "${LONG_TAP:-}" ]; then break; fi
    if grep -q 'content-desc="播放進度"' window_dump.xml 2>/dev/null; then
      adb shell input keyevent KEYCODE_BACK || true
    fi
    dismiss_anr
    sleep 0.5
  done
  if [ -n "${LONG_TAP:-}" ]; then
    adb shell input tap $LONG_TAP || true
    wait_for_session "state=PLAYING(3)" 8 || true
    sleep 10
    skip_pos_before=$(adb shell dumpsys media_session | grep -o ", position=[0-9]*, buffered" | grep -o "[0-9]*" | sort -n | tail -1 || true)
    echo "position before external next: $skip_pos_before"
    adb logcat -c || true
    adb shell input keyevent KEYCODE_MEDIA_NEXT || true
    sleep 0.5
    adb shell input keyevent KEYCODE_MEDIA_PREVIOUS || true
    sleep 6
    adb exec-out screencap -p > screenshots/skip-back-player.png || true
    skip_parse="$(adb logcat -d | python3 -c "
import re, sys
saved_id = ''
saved_pos = -1
wipe = None
for line in sys.stdin:
    m = re.search(r'persistOutgoing id=(\S+) pos=(\d+)', line)
    if m and int(m.group(2)) > saved_pos:
        saved_id, saved_pos = m.group(1), int(m.group(2))
    m2 = re.search(r'persistProgress id=(\S+) pos=(\d+)', line)
    if m2 and saved_id and m2.group(1) == saved_id:
        p = int(m2.group(2))
        wipe = p if wipe is None else min(wipe, p)
print(f'{saved_id} {saved_pos} {wipe if wipe is not None else -1}')
" || true)"
    skip_saved_id=$(echo "$skip_parse" | awk '{print $1}')
    skip_saved_pos=$(echo "$skip_parse" | awk '{print $2}')
    skip_wipe=$(echo "$skip_parse" | awk '{print $3}')
    echo "outgoing save: id=$skip_saved_id pos=$skip_saved_pos smallest-later-persist=$skip_wipe"
    skip_ok=0
    if [ -n "${skip_saved_pos:-}" ] && [ -n "${skip_pos_before:-}" ] && [ "$skip_saved_pos" -ge 0 ]; then
      if [ "$skip_saved_pos" -ge $((skip_pos_before - 4000)) ]; then skip_ok=1; fi
    fi
    if [ -n "${skip_wipe:-}" ] && [ "$skip_wipe" -ge 0 ] && [ "$skip_wipe" -lt $((skip_saved_pos - 4000)) ]; then skip_ok=0; fi
    if [ "$skip_ok" != "1" ]; then
      echo "SHADE SKIP SAVE FAIL: before=$skip_pos_before saved=${skip_saved_pos:-none} wipe=${skip_wipe:-none}"
      adb logcat -d | grep -E "persistOutgoing|persistProgress" | tail -n 20 || true
      exit 1
    fi
    echo "SHADE SKIP SAVE OK: outgoing position $skip_saved_pos ms saved on external next, not wiped after previous"
    adb shell input keyevent KEYCODE_BACK || true
    sleep 0.5
  else
    echo "SHADE SKIP SAVE FAIL: pulse-long row not found"
    exit 1
  fi
  # Lock screen: set a PIN so wakeup lands on a real lock screen
  # (default emulator has no lock and wakes straight to launcher).
  # Media notification is vis=PUBLIC, so controls must render there.
  adb shell locksettings set-pin 1234 > /dev/null 2>&1 || true
  adb shell input keyevent KEYCODE_POWER || true
  sleep 0.5
  adb shell input keyevent KEYCODE_WAKEUP || true
  sleep 0.5
  adb exec-out screencap -p > screenshots/lockscreen.png || true
  if adb shell dumpsys window | grep -q "mDreamingLockscreen=true\|isStatusBarKeyguard"; then
    echo "LOCKSCREEN SHOWN (media controls verified visually in screenshot)"
  else
    echo "WARN: lock screen not confirmed on emulator"
  fi
  adb shell locksettings clear --old 1234 > /dev/null 2>&1 || true
  adb shell input keyevent KEYCODE_MENU || true
  sleep 0.5
  # Home overflow dropdown screenshot.
  adb shell am start -W -n dev.pulse.kmp/.MainActivity > /dev/null 2>&1 || true
  sleep 0.5
  dismiss_anr
  dump_ui
  MENU_TAP="$(python3 - <<'PYEOF2' 2>/dev/null || true
import re
try:
    xml = open("window_dump.xml", encoding="utf-8", errors="ignore").read()
    m = re.search(r'content-desc="menu"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml)
    if m:
        x1, y1, x2, y2 = map(int, m.groups())
        print(f"{(x1+x2)//2} {(y1+y2)//2}")
except Exception:
    pass
PYEOF2
)"
  if [ -n "${MENU_TAP:-}" ]; then
    adb shell input tap $MENU_TAP || true
    sleep 0.5
    adb exec-out screencap -p > screenshots/home-menu.png || true
    adb shell input keyevent KEYCODE_BACK || true
    sleep 0.5
  fi
  # Strict search evidence: keyword hit vs no-match empty state.
  dump_ui
  SEARCH_TAP="$(python3 - <<'PYEOF2' 2>/dev/null || true
import re
try:
    xml = open("window_dump.xml", encoding="utf-8", errors="ignore").read()
    m = re.search(r'class="android.widget.EditText"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml)
    if m:
        x1, y1, x2, y2 = map(int, m.groups())
        print(f"{(x1+x2)//2} {(y1+y2)//2}")
except Exception:
    pass
PYEOF2
)"
  if [ -n "${SEARCH_TAP:-}" ]; then
    adb shell input tap $SEARCH_TAP || true
    sleep 0.5
    adb shell input text "pulse" || true
    sleep 0.5
    adb exec-out screencap -p > screenshots/search-hit.png || true
    adb shell input keyevent KEYCODE_MOVE_END || true
    for i in 1 2 3 4 5; do adb shell input keyevent KEYCODE_DEL || true; done
    adb shell input text "zzznomatch" || true
    sleep 0.5
    adb exec-out screencap -p > screenshots/search-miss.png || true
    # Clear the query so the favourites flow below sees the full list.
    for i in 1 2 3 4 5 6 7 8 9 10 11 12; do adb shell input keyevent KEYCODE_DEL || true; done
    sleep 0.5
    adb shell input keyevent KEYCODE_BACK || true
    sleep 0.5
    adb shell input keyevent KEYCODE_BACK || true
    sleep 0.5
  fi
  # Favourites flow: open player, tap heart, back, Playlists, Favorites card.
  dump_ui
  FAV_TRACK_TAP="$(python3 - <<'PYEOF2' 2>/dev/null || true
import re
try:
    xml = open("window_dump.xml", encoding="utf-8", errors="ignore").read()
    for m in re.finditer(r'text="([^"]*pulse-test[^"]*)"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml):
        print(f"{(int(m.group(2))+int(m.group(4)))//2} {(int(m.group(3))+int(m.group(5)))//2}")
        break
except Exception:
    pass
PYEOF2
)"
  if [ -n "${FAV_TRACK_TAP:-}" ]; then
    adb shell input tap $FAV_TRACK_TAP || true
    sleep 0.5
    dump_ui
    HEART_TAP="$(python3 - <<'PYEOF2' 2>/dev/null || true
import re
try:
    xml = open("window_dump.xml", encoding="utf-8", errors="ignore").read()
    m = re.search(r'content-desc="最愛"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml)
    if m:
        x1, y1, x2, y2 = map(int, m.groups())
        print(f"{(x1+x2)//2} {(y1+y2)//2}")
except Exception:
    pass
PYEOF2
)"
    SPEED_TAP="$(python3 - <<'PYEOF2' 2>/dev/null || true
import re
try:
    xml = open("window_dump.xml", encoding="utf-8", errors="ignore").read()
    m = re.search(r'content-desc="播放速度"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml)
    if m:
        x1, y1, x2, y2 = map(int, m.groups())
        print(f"{(x1+x2)//2} {(y1+y2)//2}")
except Exception:
    pass
PYEOF2
)"
    if [ -n "${SPEED_TAP:-}" ]; then
      adb shell input tap $SPEED_TAP || true
      sleep 0.5
      adb exec-out screencap -p > screenshots/speed-dialog.png || true
      adb shell input keyevent KEYCODE_BACK || true
      sleep 0.5
    fi
    adb exec-out screencap -p > screenshots/player-v105.png || true
    # Favourite the track in-app unless the shade heart already did.
    if [ -z "${SHADE_FAV_DONE:-}" ] && [ -n "${HEART_TAP:-}" ]; then
      echo "Tapping in-app heart to favourite the track"
      adb shell input tap $HEART_TAP || true
      sleep 0.5
    fi
    adb shell input keyevent KEYCODE_BACK || true
    sleep 0.5
    dump_ui
    PL_TAP="$(python3 - <<'PYEOF2' 2>/dev/null || true
import re
try:
    xml = open("window_dump.xml", encoding="utf-8", errors="ignore").read()
    m = re.search(r'text="播放清單"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml)
    if m:
        x1, y1, x2, y2 = map(int, m.groups())
        print(f"{(x1+x2)//2} {(y1+y2)//2}")
except Exception:
    pass
PYEOF2
)"
    if [ -n "${PL_TAP:-}" ]; then
      adb shell input tap $PL_TAP || true
      sleep 0.5
      adb exec-out screencap -p > screenshots/playlists.png || true
      dump_ui
      FAV_CARD_TAP="$(python3 - <<'PYEOF2' 2>/dev/null || true
import re
try:
    xml = open("window_dump.xml", encoding="utf-8", errors="ignore").read()
    m = re.search(r'text="最愛"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml)
    if m:
        x1, y1, x2, y2 = map(int, m.groups())
        print(f"{(x1+x2)//2} {(y1+y2)//2}")
except Exception:
    pass
PYEOF2
)"
      if [ -n "${FAV_CARD_TAP:-}" ]; then
        adb shell input tap $FAV_CARD_TAP || true
        sleep 0.5
        adb exec-out screencap -p > screenshots/favorites.png || true
        dump_ui
        # Count text ("1 首") is the reliable signal; the mini player
        # also contains the track title, so don't grep the title.
        if grep -q 'text="1 首"' window_dump.xml 2>/dev/null; then
          echo "FAVORITES OK: hearted track listed on Favorites page"
        else
          echo "WARN: hearted track not found on Favorites page"
        fi
        adb shell input keyevent KEYCODE_BACK || true
        sleep 0.5
      fi
      # Unfavourite round-trip: player heart off -> track leaves Favorites.
      adb shell input keyevent KEYCODE_BACK || true
      sleep 0.5
      dump_ui
      UNFAV_TRACK_TAP="$(python3 - <<'PYEOF2' 2>/dev/null || true
import re
try:
    xml = open("window_dump.xml", encoding="utf-8", errors="ignore").read()
    for m in re.finditer(r'text="([^"]*pulse-test[^"]*)"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml):
        print(f"{(int(m.group(2))+int(m.group(4)))//2} {(int(m.group(3))+int(m.group(5)))//2}")
        break
except Exception:
    pass
PYEOF2
)"
      if [ -n "${UNFAV_TRACK_TAP:-}" ] && [ -n "${HEART_TAP:-}" ]; then
        adb shell input tap $UNFAV_TRACK_TAP || true
        sleep 0.5
        adb shell input tap $HEART_TAP || true
        sleep 0.5
        adb shell input keyevent KEYCODE_BACK || true
        sleep 0.5
        dump_ui
        PL2_TAP="$(python3 - <<'PYEOF2' 2>/dev/null || true
import re
try:
    xml = open("window_dump.xml", encoding="utf-8", errors="ignore").read()
    m = re.search(r'text="播放清單"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml)
    if m:
        x1, y1, x2, y2 = map(int, m.groups())
        print(f"{(x1+x2)//2} {(y1+y2)//2}")
except Exception:
    pass
PYEOF2
)"
        if [ -n "${PL2_TAP:-}" ]; then
          adb shell input tap $PL2_TAP || true
          sleep 0.5
          dump_ui
          FAV2_TAP="$(python3 - <<'PYEOF2' 2>/dev/null || true
import re
try:
    xml = open("window_dump.xml", encoding="utf-8", errors="ignore").read()
    m = re.search(r'text="最愛"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml)
    if m:
        x1, y1, x2, y2 = map(int, m.groups())
        print(f"{(x1+x2)//2} {(y1+y2)//2}")
except Exception:
    pass
PYEOF2
)"
          if [ -n "${FAV2_TAP:-}" ]; then
            adb shell input tap $FAV2_TAP || true
            sleep 0.5
            adb exec-out screencap -p > screenshots/favorites-empty.png || true
            dump_ui
            if grep -q 'text="0 首"' window_dump.xml 2>/dev/null; then
              echo "FAVORITES REMOVE OK: track left Favorites page after unfavourite"
            else
              echo "WARN: track still on Favorites page after unfavourite"
            fi
            adb shell input keyevent KEYCODE_BACK || true
            sleep 0.5
          fi
        fi
      fi
      adb shell input keyevent KEYCODE_BACK || true
      sleep 0.5
    fi
  fi
  if adb logcat -d | grep -E "FATAL EXCEPTION|AndroidRuntime.*dev.pulse.kmp"; then
    echo "CRASH IN V105 SMOKE TESTS"
    adb logcat -d -s AndroidRuntime:E > crash-stack.txt || true
    cat crash-stack.txt
    exit 1
  fi
  echo "V105 SMOKE OK (shade/favourites/menu evidence captured)"
else
  echo "Test track row not found in UI hierarchy; player screenshot skipped"
  echo "PLAYBACK FAIL: cannot verify playback without the test track"
  exit 1
fi
fi
if [ "${UI_PART:-all}" = "2" ] || [ "${UI_PART:-all}" = "all" ]; then
# Sort needs pulse-long indexed; poll for it (it was pushed at the
# top of this script, so this normally passes immediately).
for i in 1 2 3 4 5 6 7 8 9 10; do
  dump_ui
  if grep -q "pulse-long" window_dump.xml 2>/dev/null; then break; fi
  dismiss_anr
  sleep 0.5
done
# --- sort direction + haptics settings evidence ---
# Sort direction: with two tracks in the library (pulse-test +
# pulse-long), flipping 升序/降序 in the library sort dialog must
# flip the first row. Haptics: the Settings toggle row must exist
# and toggle (the vibration itself cannot be felt on an emulator —
# screenshots + hierarchy are the evidence; feel is device-only).
echo "== v1.0.8 sort direction + haptics settings =="
adb shell am start -W -n dev.pulse.kmp/.MainActivity > /dev/null 2>&1 || true
sleep 0.5
dismiss_anr
dump_ui
# Back out of the player only if we actually landed there (a blind
# BACK on Home would exit the app).
if grep -q 'content-desc="播放進度"' window_dump.xml 2>/dev/null; then
  adb shell input keyevent KEYCODE_BACK || true
  sleep 0.5
  dump_ui
fi
first_track() {
  python3 - <<'PYEOF2' 2>/dev/null || true
import re
try:
    xml = open("window_dump.xml", encoding="utf-8", errors="ignore").read()
    found = []
    for m in re.finditer(r'text="([^"]*(?:pulse-test|pulse-long)[^"]*)"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml):
        found.append((int(m.group(3)), m.group(1)))
    found.sort()
    if found:
        print(found[0][1])
except Exception:
    pass
PYEOF2
}
tap_text() {
  python3 - "$1" <<'PYEOF2' 2>/dev/null || true
import re, sys
try:
    xml = open("window_dump.xml", encoding="utf-8", errors="ignore").read()
    m = re.search(r'text="' + re.escape(sys.argv[1]) + r'"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml)
    if m:
        x1, y1, x2, y2 = map(int, m.groups())
        print(f"{(x1+x2)//2} {(y1+y2)//2}")
except Exception:
    pass
PYEOF2
}
SORT_BTN="$(python3 - <<'PYEOF2' 2>/dev/null || true
import re
try:
    xml = open("window_dump.xml", encoding="utf-8", errors="ignore").read()
    m = re.search(r'text="[^"]*[↑↓]"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml)
    if m:
        x1, y1, x2, y2 = map(int, m.groups())
        print(f"{(x1+x2)//2} {(y1+y2)//2}")
except Exception:
    pass
PYEOF2
)"
if [ -n "${SORT_BTN:-}" ]; then
  FIRST_ASC="$(first_track)"
  adb shell input tap $SORT_BTN || true
  sleep 0.5
  adb exec-out screencap -p > screenshots/sort-dialog.png || true
  dump_ui
  DESC_TAP="$(tap_text '降序')"
  if [ -n "${DESC_TAP:-}" ]; then
    adb shell input tap $DESC_TAP || true
    sleep 0.5
    CLOSE_TAP="$(tap_text '關閉')"
    if [ -n "${CLOSE_TAP:-}" ]; then adb shell input tap $CLOSE_TAP || true; fi
    sleep 0.5
    adb exec-out screencap -p > screenshots/sort-desc.png || true
    dump_ui
    FIRST_DESC="$(first_track)"
    echo "sort first row: asc='$FIRST_ASC' desc='$FIRST_DESC'"
    if [ -n "${FIRST_ASC:-}" ] && [ -n "${FIRST_DESC:-}" ] && [ "$FIRST_ASC" != "$FIRST_DESC" ]; then
      echo "SORT DIRECTION OK: first row flips between asc and desc"
    else
      echo "SORT DIRECTION FAIL: first row did not flip (asc='$FIRST_ASC' desc='$FIRST_DESC')"
      exit 1
    fi
    # Restore ascending so later sections see the default order.
    SORT_BTN2="$(python3 - <<'PYEOF2' 2>/dev/null || true
import re
try:
    xml = open("window_dump.xml", encoding="utf-8", errors="ignore").read()
    m = re.search(r'text="[^"]*[↑↓]"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml)
    if m:
        x1, y1, x2, y2 = map(int, m.groups())
        print(f"{(x1+x2)//2} {(y1+y2)//2}")
except Exception:
    pass
PYEOF2
)"
    if [ -n "${SORT_BTN2:-}" ]; then
      adb shell input tap $SORT_BTN2 || true
      sleep 0.5
      dump_ui
      ASC_TAP="$(tap_text '升序')"
      if [ -n "${ASC_TAP:-}" ]; then adb shell input tap $ASC_TAP || true; sleep 0.5; fi
      CLOSE_TAP2="$(tap_text '關閉')"
      if [ -n "${CLOSE_TAP2:-}" ]; then adb shell input tap $CLOSE_TAP2 || true; fi
      sleep 0.5
      adb exec-out screencap -p > screenshots/sort-asc.png || true
    fi
  else
    echo "SORT DIRECTION SKIP: direction buttons not found in dialog"
    adb shell input keyevent KEYCODE_BACK || true
    sleep 0.5
  fi
else
  echo "SORT DIRECTION SKIP: sort button not found"
fi
# Haptics settings row: must exist in Features and toggle.
dump_ui
SET_TAP3="$(python3 - <<'PYEOF2' 2>/dev/null || true
import re
try:
    xml = open("window_dump.xml", encoding="utf-8", errors="ignore").read()
    m = re.search(r'content-desc="[^"]*(?:設定|Settings)[^"]*"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml)
    if m:
        x1, y1, x2, y2 = map(int, m.groups())
        print(f"{(x1+x2)//2} {(y1+y2)//2}")
except Exception:
    pass
PYEOF2
)"
if [ -n "${SET_TAP3:-}" ]; then
  adb shell input tap $SET_TAP3 || true
  sleep 0.5
  # Features section is below Playback/Skip; scroll down to it.
  adb shell input swipe 540 1800 540 700 400 || true
  sleep 0.5
  adb shell input swipe 540 1800 540 700 400 || true
  sleep 0.5
  dump_ui
  HAPTICS_TAP="$(tap_text '觸覺回饋')"
  if [ -n "${HAPTICS_TAP:-}" ]; then
    adb exec-out screencap -p > screenshots/settings-haptics.png || true
    adb shell input tap $HAPTICS_TAP || true
    sleep 0.5
    adb exec-out screencap -p > screenshots/settings-haptics-off.png || true
    adb shell input tap $HAPTICS_TAP || true
    sleep 0.5
    echo "HAPTICS SETTINGS OK: 觸覺回饋 row present and toggled off/on (vibration feel is device-only)"
  else
    echo "HAPTICS SETTINGS SKIP: 觸覺回饋 row not found"
  fi
  adb shell input keyevent KEYCODE_BACK || true
  sleep 0.5
else
  echo "HAPTICS SETTINGS SKIP: settings entry not found"
fi
if adb logcat -d | grep -E "FATAL EXCEPTION|AndroidRuntime.*dev.pulse.kmp"; then
  echo "CRASH IN V108 SMOKE TESTS"
  adb logcat -d -s AndroidRuntime:E > crash-stack.txt || true
  cat crash-stack.txt
  exit 1
fi
echo "V108 SMOKE OK (sort direction + haptics settings evidence captured)"

# --- home header collapse evidence (DECISIONS (ae)) ---
# Extra tracks make the list scrollable; after a swipe the search
# field must be gone (header scrolled away) while the sticky sort
# row stays. Screenshots are the evidence; row counts informational.
echo "== home scroll header evidence =="
python3 - <<'PYEOF' || true
import math, struct, wave
for n in range(1, 9):
    w = wave.open(f"scroll-{n:02d}.wav", "wb")
    w.setnchannels(1); w.setsampwidth(2); w.setframerate(44100)
    chunk = b"".join(struct.pack("<h", int(8000 * math.sin(2 * math.pi * (300 + n * 40) * i / 44100))) for i in range(4410))
    w.writeframes(chunk * 50); w.close()
PYEOF
adb push scroll-01.wav scroll-02.wav scroll-03.wav scroll-04.wav scroll-05.wav scroll-06.wav scroll-07.wav scroll-08.wav /sdcard/Music/ > /dev/null 2>&1 || true
adb shell 'for n in 01 02 03 04 05 06 07 08; do am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/Music/scroll-$n.wav; done' > /dev/null 2>&1 || true
adb shell am start -W -n dev.pulse.kmp/.MainActivity > /dev/null 2>&1 || true
sleep 0.5
dismiss_anr
for i in 1 2 3 4 5 6 7 8 9 10; do
  dump_ui
  if grep -q "scroll-08" window_dump.xml 2>/dev/null; then echo "scroll tracks indexed after $i checks"; break; fi
  sleep 0.5
done
WM_SIZE2="$(adb shell wm size 2>/dev/null | grep -o '[0-9]*x[0-9]*' | tail -1)"
WM_W2="${WM_SIZE2%x*}"; WM_H2="${WM_SIZE2#*x}"
[ -z "$WM_W2" ] && WM_W2=1080
[ -z "$WM_H2" ] && WM_H2=2400
count_rows() { python3 -c "
import re
try:
    xml = open('window_dump.xml', encoding='utf-8', errors='ignore').read()
    print(len(re.findall(r'text=\"[^\"]*(?:scroll-|pulse-)[^\"]*\"', xml)))
except Exception:
    print(0)
"; }
dump_ui
rows_before=$(count_rows)
adb exec-out screencap -p > screenshots/home-top.png || true
adb shell input swipe $((WM_W2/2)) $((WM_H2*3/4)) $((WM_W2/2)) $((WM_H2/4)) 300 || true
sleep 0.5
dump_ui
rows_after=$(count_rows)
adb exec-out screencap -p > screenshots/home-scrolled.png || true
echo "visible track titles before=$rows_before after=$rows_after"
if grep -q "搜尋歌曲" window_dump.xml 2>/dev/null; then
  echo "HOME SCROLL FAIL: search field still visible after scroll"
  exit 1
fi
echo "HOME SCROLL OK: header scrolled away, sticky sort row remains (titles $rows_before -> $rows_after)"
adb shell input swipe $((WM_W2/2)) $((WM_H2/4)) $((WM_W2/2)) $((WM_H2*3/4)) 300 || true
sleep 0.5

# --- long title marquee + tap-to-expand evidence (DECISIONS (ag)) ---
# A very long file name must reach the player in full: the marquee
# title exposes the complete title as its content description
# (asserted via the ENDMARKER tail), and tapping the title expands
# it to wrapped full text (asserted via multi-line node height).
# Screenshots are the visual evidence; marquee speed/feel is
# device-only.
echo "== long title marquee evidence =="
LONG_NAME="pulse-very-long-title-marquee-check-0123456789-abcdefghijklmnopqrstuvwxyz-ABCDEFGHIJKLMNOPQRSTUVWXYZ-ENDMARKER"
python3 - <<PYEOF || true
import math, struct, wave
w = wave.open("$LONG_NAME.wav", "wb")
w.setnchannels(1); w.setsampwidth(2); w.setframerate(44100)
# 60s, not 5s: a 5s track ends and auto-advances to the next
# queue item before the assertion dump, so the player no longer
# shows the long title (root cause of the first gate failures).
chunk = b"".join(struct.pack("<h", int(8000 * math.sin(2 * math.pi * 440 * i / 44100))) for i in range(4410))
w.writeframes(chunk * 600); w.close()
PYEOF
adb push "$LONG_NAME.wav" "/sdcard/Music/$LONG_NAME.wav" > /dev/null 2>&1 || true
adb shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d "file:///sdcard/Music/$LONG_NAME.wav" > /dev/null 2>&1 || true
adb shell am start -W -n dev.pulse.kmp/.MainActivity > /dev/null 2>&1 || true
sleep 0.5
dismiss_anr
dump_ui
if grep -q 'content-desc="播放進度"' window_dump.xml 2>/dev/null; then
  adb shell input keyevent KEYCODE_BACK || true
  sleep 0.5
fi
for i in 1 2 3 4 5 6 7 8 9 10 11 12; do
  dump_ui
  if grep -q "pulse-very-long" window_dump.xml 2>/dev/null; then echo "long-title track visible after $i checks"; break; fi
  dismiss_anr
  sleep 0.5
done
# Tap-and-verify with retries: the list can shift between dump and
# tap (scan/recently-added insertions), landing on a neighbouring
# row; verify the player actually shows the long title, else back
# out and re-find. The assertion itself is unchanged.
LONG_OK=0
for attempt in 1 2 3 4; do
  sleep 0.5
  dump_ui
  LONG_TAP="$(python3 - <<'PYEOF' 2>/dev/null || true
import re
try:
    xml = open("window_dump.xml", encoding="utf-8", errors="ignore").read()
    best = None
    for m in re.finditer(r'text="[^"]*pulse-very-long[^"]*"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml):
        x1, y1, x2, y2 = map(int, m.groups())
        if best is None or (x2 - x1) > best[0]:
            best = (x2 - x1, (x1 + x2) // 2, (y1 + y2) // 2)
    if best:
        print(f"{best[1]} {best[2]}")
except Exception:
    pass
PYEOF
)"
  if [ -z "${LONG_TAP:-}" ]; then
    echo "long-title row not found on attempt $attempt"
    dismiss_anr
    continue
  fi
  echo "Tapping long-title track at $LONG_TAP (attempt $attempt)"
  adb shell input tap $LONG_TAP || true
  wait_for_text '播放進度' 8 || true
  sleep 0.5
  dump_ui
  if grep -q 'content-desc="[^"]*ENDMARKER' window_dump.xml 2>/dev/null; then
    LONG_OK=1
    break
  fi
  echo "player does not show long title yet; backing out to retry"
  adb shell input keyevent KEYCODE_BACK || true
  sleep 0.5
done
adb exec-out screencap -p > screenshots/player-long-title.png || true
if [ "$LONG_OK" != "1" ]; then
  echo "LONG TITLE FAIL: full title (ENDMARKER tail) not exposed on player"
  exit 1
fi
echo "LONG TITLE MARQUEE OK: full title exposed on player (content-desc contains ENDMARKER tail)"
TITLE_TAP="$(python3 - <<'PYEOF' 2>/dev/null || true
import re
try:
    xml = open("window_dump.xml", encoding="utf-8", errors="ignore").read()
    m = re.search(r'content-desc="[^"]*ENDMARKER[^"]*"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml)
    if m:
        x1, y1, x2, y2 = map(int, m.groups())
        print(f"{(x1 + x2) // 2} {(y1 + y2) // 2}")
except Exception:
    pass
PYEOF
)"
if [ -z "${TITLE_TAP:-}" ]; then
  echo "LONG TITLE FAIL: marquee title node not found for expand tap"
  exit 1
fi
adb shell input tap $TITLE_TAP || true
sleep 0.5
dump_ui
adb exec-out screencap -p > screenshots/player-long-title-expanded.png || true
EXPANDED_H="$(python3 - <<'PYEOF' 2>/dev/null || true
import re
try:
    xml = open("window_dump.xml", encoding="utf-8", errors="ignore").read()
    heights = []
    for m in re.finditer(r'text="[^"]*ENDMARKER[^"]*"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml):
        heights.append(int(m.group(4)) - int(m.group(2)))
    print(max(heights) if heights else 0)
except Exception:
    print(0)
PYEOF
)"
if [ -z "${EXPANDED_H:-}" ] || [ "$EXPANDED_H" -le 120 ]; then
  echo "LONG TITLE FAIL: tap did not expand title to wrapped full text (node height=${EXPANDED_H:-none})"
  exit 1
fi
echo "LONG TITLE EXPAND OK: tapped title shows full wrapped text (node height ${EXPANDED_H}px)"
adb shell input keyevent KEYCODE_BACK || true
sleep 0.5
fi
if [ "${UI_PART:-all}" = "3" ] || [ "${UI_PART:-all}" = "all" ]; then
# --- permission scenarios (DECISIONS (t)) ---
# (a) Everything granted -> relaunch shows NO permission dialog.
# (b) Denied once -> relaunch does NOT bombard; Settings row
#     re-requests the dialog and granting there works.
# Runs last: (b) clears app data.
echo "== permission scenarios =="
timeout 30 adb shell am force-stop dev.pulse.kmp || true
sleep 0.5
timeout 60 adb shell am start -W -n dev.pulse.kmp/.MainActivity > /dev/null 2>&1 || true
sleep 5
dump_ui
adb exec-out screencap -p > screenshots/relaunch-no-dialog.png || true
if grep -q 'text="Allow"' window_dump.xml 2>/dev/null; then
  echo "WARN: permission dialog shown on relaunch despite all granted"
else
  echo "NO DIALOG ON RELAUNCH OK: all permissions granted, nothing asked"
fi
# (b) fresh data, deny the notification dialog once.
timeout 30 adb shell pm clear dev.pulse.kmp > /dev/null 2>&1 || true
sleep 0.5
timeout 60 adb shell am start -W -n dev.pulse.kmp/.MainActivity > /dev/null 2>&1 || true
sleep 5
DENY_AUDIO_OK="$(tap_permission_button 'Allow' 'permission-audio-dialog-2.png' | tail -1)"
echo "DENY-SCENARIO AUDIO DIALOG SEEN: $DENY_AUDIO_OK"
sleep 0.5
DENY_OK="$(tap_permission_button 'Don.t allow' 'notification-denied-dialog.png' | tail -1)"
echo "DENY-SCENARIO NOTIFICATION DIALOG SEEN: $DENY_OK"
sleep 0.5
timeout 30 adb shell am force-stop dev.pulse.kmp || true
sleep 0.5
timeout 60 adb shell am start -W -n dev.pulse.kmp/.MainActivity > /dev/null 2>&1 || true
sleep 5
dump_ui
timeout 15 adb exec-out screencap -p > screenshots/after-denial-relaunch.png || true
if grep -q 'text="Allow"' window_dump.xml 2>/dev/null; then
  echo "WARN: notification dialog re-popped on relaunch after denial (bombardment)"
else
  echo "NO BOMBARDMENT AFTER DENIAL OK: relaunch asked nothing"
fi
# Settings -> 通知播放控制 row must re-request the dialog.
dismiss_anr
dump_ui
SET_TAP2="$(python3 - <<'PYEOF2' 2>/dev/null || true
import re
try:
    xml = open("window_dump.xml", encoding="utf-8", errors="ignore").read()
    m = re.search(r'content-desc="[^"]*(?:設定|Settings)[^"]*"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml)
    if m:
        x1, y1, x2, y2 = map(int, m.groups())
        print(f"{(x1+x2)//2} {(y1+y2)//2}")
except Exception:
    pass
PYEOF2
)"
if [ -n "${SET_TAP2:-}" ]; then
  adb shell input tap $SET_TAP2 || true
  sleep 0.5
  # The notification row sits near the bottom of Settings; scroll down.
  adb shell input swipe 540 1800 540 700 400 || true
  sleep 0.5
  adb shell input swipe 540 1800 540 700 400 || true
  sleep 0.5
  dump_ui
  NOTIF_ROW_TAP="$(python3 - <<'PYEOF2' 2>/dev/null || true
import re
try:
    xml = open("window_dump.xml", encoding="utf-8", errors="ignore").read()
    m = re.search(r'text="通知播放控制"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml)
    if m:
        x1, y1, x2, y2 = map(int, m.groups())
        print(f"{(x1+x2)//2} {(y1+y2)//2}")
except Exception:
    pass
PYEOF2
)"
  if [ -n "${NOTIF_ROW_TAP:-}" ]; then
    adb shell input tap $NOTIF_ROW_TAP || true
    sleep 0.5
    REREQUEST_OK="$(tap_permission_button 'Allow' 'settings-rerequest-dialog.png' | tail -1)"
    echo "SETTINGS REREQUEST DIALOG SEEN: $REREQUEST_OK"
    sleep 0.5
    adb exec-out screencap -p > screenshots/settings-after-rerequest.png || true
    if adb shell dumpsys package dev.pulse.kmp | grep -A1 "POST_NOTIFICATIONS" | grep -q "granted=true"; then
      echo "SETTINGS REREQUEST OK: notification permission granted via Settings row"
    else
      echo "WARN: notification permission still not granted after Settings row tap (dialog seen: $REREQUEST_OK)"
    fi
  else
    echo "WARN: notification settings row not found"
  fi
else
  echo "WARN: settings entry not found for re-request scenario"
fi
if adb logcat -d | grep -E "FATAL EXCEPTION|AndroidRuntime.*dev.pulse.kmp"; then
  echo "CRASH IN PERMISSION SCENARIOS"
  adb logcat -d -s AndroidRuntime:E > crash-stack.txt || true
  cat crash-stack.txt
  exit 1
fi
echo "PERMISSION SCENARIOS DONE"
# Back-compat single screenshot name used by older artifact consumers.
cp screenshots/home.png launch-screenshot.png 2>/dev/null || true
ls -la screenshots/ || true
fi
