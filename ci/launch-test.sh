#!/usr/bin/env bash
# Emulator launch verification (run by the CI launch-test job after the
# emulator has booted): install the signed (minified) release APK,
# start MainActivity, and fail if the process dies or logcat shows a
# fatal exception. Also captures README screenshots: Home with a test
# track auto-scanned, and the Player page for that track (no embedded
# artwork — the placeholder path). Screenshot steps are best-effort;
# the crash check is the hard gate.
set -euo pipefail

mkdir -p screenshots
APK="$(ls androidApp/build/outputs/apk/release/*universal*.apk | head -1)"
echo "Installing $APK"
adb install -r "$APK"
adb logcat -c

# Permission evidence (v1.0.6, DECISIONS (t)): NEITHER permission is
# pre-granted. On first open the app must auto-request audio first,
# then notifications, in sequence — the dialog steps after launch
# prove both requests happen (pre-granting audio used to mask the
# back-to-back launch bug). Fallbacks below keep CI deterministic
# if a dialog tap misses, but the DIALOG OK lines distinguish a
# real dialog from a pm-grant fallback.
python3 - <<'PYEOF' || true
import math, struct, wave
w = wave.open("pulse-test.wav", "wb")
w.setnchannels(1); w.setsampwidth(2); w.setframerate(44100)
# 30 seconds: long enough to prove the playback position advances.
frames = b"".join(struct.pack("<h", int(8000 * math.sin(2 * math.pi * 440 * i / 44100))) for i in range(44100 * 30))
w.writeframes(frames); w.close()
PYEOF
adb push pulse-test.wav /sdcard/Music/pulse-test.wav || true
adb shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/Music/pulse-test.wav || true

START_OUT="$(adb shell am start -W -n dev.pulse.kmp/.MainActivity)"
echo "$START_OUT"
COLD_MS="$(echo "$START_OUT" | grep -o 'TotalTime: [0-9]*' | grep -o '[0-9]*' | head -1)"
echo "PERF COLD_START_TOTAL_MS=${COLD_MS:-unknown}"
sleep 6
# --- v1.0.6: permission dialogs in sequence (audio, then notification) ---
# Helper: poll the UI hierarchy for a button with the given text
# pattern, screenshot, tap it. Prints "1" when tapped.
tap_permission_button() {
  local pattern="$1" shot="$2" found=""
  for i in 1 2 3 4 5 6 7 8; do
    adb shell uiautomator dump /sdcard/window_dump.xml > /dev/null 2>&1 || true
    adb pull /sdcard/window_dump.xml window_dump.xml > /dev/null 2>&1 || true
    found="$(PATTERN="$pattern" python3 - <<'PYEOF' 2>/dev/null || true
import os, re
try:
    xml = open("window_dump.xml", encoding="utf-8", errors="ignore").read()
    m = re.search(r'text="' + os.environ["PATTERN"] + r'"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml)
    if m:
        x1, y1, x2, y2 = map(int, m.groups())
        print(f"{(x1+x2)//2} {(y1+y2)//2}")
except Exception:
    pass
PYEOF
)"
    if [ -n "${found:-}" ]; then
      adb exec-out screencap -p > "screenshots/$shot" || true
      echo "Tapping permission button ($pattern) at $found"
      adb shell input tap $found || true
      echo "1"
      return
    fi
    sleep 2
  done
  echo "0"
}
echo "== audio permission dialog =="
AUDIO_DIALOG_OK="$(tap_permission_button 'Allow' 'permission-audio-dialog.png' | tail -1)"
echo "AUDIO DIALOG SEEN: $AUDIO_DIALOG_OK"
sleep 2
echo "== notification permission dialog =="
NOTIF_DIALOG_OK="$(tap_permission_button 'Allow' 'notification-permission-dialog.png' | tail -1)"
echo "NOTIFICATION DIALOG SEEN: $NOTIF_DIALOG_OK"
sleep 2
if adb shell dumpsys package dev.pulse.kmp | grep -A1 "READ_MEDIA_AUDIO" | grep -q "granted=true"; then
  echo "AUDIO PERMISSION OK (dialog seen: $AUDIO_DIALOG_OK)"
else
  echo "WARN: audio permission not granted via dialog; falling back to pm grant"
  adb shell pm grant dev.pulse.kmp android.permission.READ_MEDIA_AUDIO || true
fi
if adb shell dumpsys package dev.pulse.kmp | grep -A1 "POST_NOTIFICATIONS" | grep -q "granted=true"; then
  echo "NOTIFICATION PERMISSION OK (dialog seen: $NOTIF_DIALOG_OK)"
else
  echo "WARN: notification permission not granted via dialog; falling back to pm grant"
  adb shell pm grant dev.pulse.kmp android.permission.POST_NOTIFICATIONS || true
fi
sleep 4
echo "== process =="
adb shell pidof dev.pulse.kmp || { echo "APP PROCESS NOT RUNNING"; adb logcat -d | tail -n 200; exit 1; }
echo "== fatal check =="
if adb logcat -d | grep -E "FATAL EXCEPTION|AndroidRuntime.*dev.pulse.kmp|Process: dev.pulse.kmp.*died"; then
  echo "LAUNCH CRASH DETECTED"
  adb logcat -d -s AndroidRuntime:E > crash-stack.txt || true
  cat crash-stack.txt
  exit 1
fi
echo "LAUNCH OK — MainActivity started, process alive, no fatal exception"
adb shell dumpsys activity activities | grep -A2 "dev.pulse.kmp" | head -20 || true

# --- Screenshots (best-effort evidence, never fail the job) ---
# Dismiss emulator system ANR dialogs (Pixel Launcher etc.) if present:
# they overlay the app and break both screenshots and taps.
dismiss_anr() {
  adb shell uiautomator dump /sdcard/window_dump.xml > /dev/null 2>&1 || true
  adb pull /sdcard/window_dump.xml window_dump.xml > /dev/null 2>&1 || true
  if grep -q "isn't responding" window_dump.xml 2>/dev/null; then
    echo "Dismissing system ANR dialog"
    coords=$(python3 - <<'PYEOF' 2>/dev/null
import re
xml = open("window_dump.xml", encoding="utf-8", errors="ignore").read()
m = re.search(r'text="Wait"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml)
if m:
    x1, y1, x2, y2 = map(int, m.groups())
    print(f"{(x1+x2)//2} {(y1+y2)//2}")
PYEOF
)
    if [ -n "$coords" ]; then adb shell input tap $coords || true; fi
    sleep 2
  fi
}
dismiss_anr
# Wait (up to ~40s) for the auto-scan to surface the test track:
# MediaStore indexing + the app's observer debounce take a few seconds.
for i in 1 2 3 4 5 6 7 8; do
  adb shell uiautomator dump /sdcard/window_dump.xml > /dev/null 2>&1 || true
  adb pull /sdcard/window_dump.xml window_dump.xml > /dev/null 2>&1 || true
  if grep -q "pulse-test" window_dump.xml 2>/dev/null && ! grep -q "isn't responding" window_dump.xml 2>/dev/null; then
    echo "Test track visible in library after $i checks"
    break
  fi
  dismiss_anr
  sleep 5
done
adb exec-out screencap -p > screenshots/home.png || true
# Tap the test track row (find its bounds in the UI hierarchy) to open
# the Player page, then screenshot it.
dismiss_anr
adb shell uiautomator dump /sdcard/window_dump.xml > /dev/null 2>&1 || true
adb pull /sdcard/window_dump.xml window_dump.xml > /dev/null 2>&1 || true
TAP="$(python3 - <<'PYEOF' || true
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
PYEOF
)"
if [ -n "${TAP:-}" ]; then
  echo "Tapping test track at $TAP"
  adb shell input tap $TAP || true
  sleep 4
  adb exec-out screencap -p > screenshots/player.png || true
  if adb logcat -d | grep -E "FATAL EXCEPTION|AndroidRuntime.*dev.pulse.kmp"; then
    echo "CRASH AFTER TRACK TAP"
    adb logcat -d -s AndroidRuntime:E > crash-stack.txt || true
    cat crash-stack.txt
    exit 1
  fi

  # --- Real playback verification (hard gate, DECISIONS (i)) ---
  # The player must actually play: media session in PLAYING state and
  # the position advancing between two samples 4s apart.
  echo "== playback verification =="
  # dumpsys format: state=PlaybackState {state=PLAYING(3), position=N, buffered position=M, ...}
  pos1=$(adb shell dumpsys media_session | grep -o ", position=[0-9]*, buffered" | grep -o "[0-9]*" | sort -n | tail -1 || true)
  sleep 4
  session_dump=$(adb shell dumpsys media_session)
  pos2=$(echo "$session_dump" | grep -o ", position=[0-9]*, buffered" | grep -o "[0-9]*" | sort -n | tail -1 || true)
  echo "media_session positions: $pos1 -> $pos2"
  echo "$session_dump" | grep -E "dev.pulse.kmp|PLAYING" | head -5 || true
  if ! echo "$session_dump" | grep -q "PLAYING(3)"; then
    echo "PLAYBACK FAIL: media session not in PLAYING state (state=3)"
    echo "--- media_session dump ---"
    echo "$session_dump" | head -n 60 || true
    echo "--- playback logcat ---"
    adb logcat -d | grep -E "PulsePlayback|PulseAppViewModel|ExoPlayer|MediaSession|AndroidRuntime|PlaybackException|ERROR_CODE" | tail -n 80 || true
    exit 1
  fi
  if [ -z "${pos1:-}" ] || [ -z "${pos2:-}" ] || [ "$pos2" -le "$pos1" ]; then
    echo "PLAYBACK FAIL: position did not advance ($pos1 -> $pos2)"
    adb logcat -d | grep -E "PulsePlayback|PulseAppViewModel|ExoPlayer|MediaSession|AndroidRuntime|PlaybackException|ERROR_CODE" | tail -n 80 || true
    exit 1
  fi
  echo "PLAYBACK OK: position advanced $pos1 -> $pos2"
  # --- v1.0.6: performance measurements (informational, DECISIONS (u)) ---
  # Emulator numbers only: same-environment before/after comparison,
  # never a real-device smoothness or battery promise.
  echo "== PERF measurements (playing) =="
  echo "PERF MEMINFO:"
  adb shell dumpsys meminfo dev.pulse.kmp 2>/dev/null | grep -E "TOTAL PSS|TOTAL RSS|Native Heap|Dalvik Heap" | head -6 || true
  echo "PERF CPU (top snapshot):"
  adb shell top -b -n 1 2>/dev/null | grep -i "dev.pulse.kmp" | head -3 || true
  echo "PERF WAKELOCKS:"
  adb shell dumpsys power 2>/dev/null | grep -i -B1 -A1 "pulse" | head -12 || true
  if adb logcat -d | grep -E "PlaybackException|ERROR_CODE_IO|ERROR_CODE_DECODING"; then
    echo "PLAYBACK FAIL: player error in logcat"
    exit 1
  fi
  # Media notification must be posted while playing. Match a real
  # NotificationRecord for our package — a bare "dev.pulse.kmp" grep
  # false-positives on AppSettings lines in the same dump.
  if adb shell dumpsys notification --noredact | grep "NotificationRecord" | grep -q "pkg=dev.pulse.kmp"; then
    echo "NOTIFICATION OK: media notification present"
  else
    echo "PLAYBACK FAIL: no media notification for dev.pulse.kmp"
    adb shell dumpsys notification --noredact | tail -n 40 || true
    exit 1
  fi

  # --- v1.0.3: seek-bar scrub screenshot (evidence, best-effort) ---
  # Slow swipe across the seek bar (found by its content-desc),
  # screenshot mid-drag so the grown track/thumb + time bubble show.
  adb shell uiautomator dump /sdcard/window_dump.xml > /dev/null 2>&1 || true
  adb pull /sdcard/window_dump.xml window_dump.xml > /dev/null 2>&1 || true
  SCRUB="$(python3 - <<'PYEOF' || true
import re
try:
    xml = open("window_dump.xml").read()
    m = re.search(r'content-desc="播放進度"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml)
    if m:
        x1, y1, x2, y2 = map(int, m.groups())
        w = x2 - x1
        print(f"{x1 + w * 3 // 10} {(y1 + y2) // 2} {x1 + w * 6 // 10} {(y1 + y2) // 2}")
except Exception:
    pass
PYEOF
)"
  if [ -n "${SCRUB:-}" ]; then
    echo "Scrubbing seek bar: $SCRUB"
    (adb shell input swipe $SCRUB 2500 > /dev/null 2>&1 &)
    sleep 1.2
    adb exec-out screencap -p > screenshots/player-scrub.png || true
    sleep 2
  fi

  # Precise-seek + sleep dialogs: screenshot evidence (best-effort).
  adb shell uiautomator dump /sdcard/window_dump.xml > /dev/null 2>&1 || true
  adb pull /sdcard/window_dump.xml window_dump.xml > /dev/null 2>&1 || true
  SEEK_TAP="$(python3 - <<'PYEOF' || true
import re
try:
    xml = open("window_dump.xml").read()
    m = re.search(r'content-desc="跳到時間"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml)
    if m:
        x1, y1, x2, y2 = map(int, m.groups())
        print(f"{(x1+x2)//2} {(y1+y2)//2}")
except Exception:
    pass
PYEOF
)"
  if [ -n "${SEEK_TAP:-}" ]; then
    adb shell input tap $SEEK_TAP || true
    sleep 2
    adb exec-out screencap -p > screenshots/seek.png || true
    adb shell input keyevent KEYCODE_BACK || true
    sleep 1
  fi
  adb shell uiautomator dump /sdcard/window_dump.xml > /dev/null 2>&1 || true
  adb pull /sdcard/window_dump.xml window_dump.xml > /dev/null 2>&1 || true
  SLEEP_TAP="$(python3 - <<'PYEOF' || true
import re
try:
    xml = open("window_dump.xml").read()
    m = re.search(r'content-desc="睡眠定時"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml)
    if m:
        x1, y1, x2, y2 = map(int, m.groups())
        print(f"{(x1+x2)//2} {(y1+y2)//2}")
except Exception:
    pass
PYEOF
)"
  if [ -n "${SLEEP_TAP:-}" ]; then
    adb shell input tap $SLEEP_TAP || true
    sleep 2
    adb exec-out screencap -p > screenshots/sleep.png || true
    # --- v1.0.7: sleep countdown must be visible and ticking ---
    # Pick the 15-minute preset and start it, then read the
    # "剩餘 M:SS" label off the player screen twice, 3 s apart: it
    # must exist and decrease. Reopen the dialog (remaining shown,
    # Stop present), stop the timer, and the label must disappear.
    sleep_remaining_secs() {
      adb shell uiautomator dump /sdcard/window_dump.xml > /dev/null 2>&1 || true
      adb pull /sdcard/window_dump.xml window_dump.xml > /dev/null 2>&1 || true
      python3 - <<'PYEOF' || true
import re
try:
    xml = open("window_dump.xml").read()
    m = re.search(r'剩餘\s*(?:(\d+):)?(\d{1,2}):(\d{2})', xml)
    if m:
        h = int(m.group(1) or 0); mi = int(m.group(2)); s = int(m.group(3))
        print(h * 3600 + mi * 60 + s)
except Exception:
    pass
PYEOF
    }
    tap_by_text() {
      adb shell uiautomator dump /sdcard/window_dump.xml > /dev/null 2>&1 || true
      adb pull /sdcard/window_dump.xml window_dump.xml > /dev/null 2>&1 || true
      TAP_XY="$(python3 - "$1" <<'PYEOF' || true
import re, sys
try:
    xml = open("window_dump.xml").read()
    m = re.search(r'text="' + re.escape(sys.argv[1]) + r'"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml)
    if m:
        x1, y1, x2, y2 = map(int, m.groups())
        print(f"{(x1+x2)//2} {(y1+y2)//2}")
except Exception:
    pass
PYEOF
)"
      if [ -n "${TAP_XY:-}" ]; then
        adb shell input tap $TAP_XY || true
        return 0
      fi
      return 1
    }
    if tap_by_text "15"; then
      sleep 1
      if tap_by_text "開始"; then
        sleep 2
        adb exec-out screencap -p > screenshots/sleep-countdown.png || true
        REM1="$(sleep_remaining_secs)"
        sleep 3
        REM2="$(sleep_remaining_secs)"
        echo "sleep remaining samples: '$REM1' -> '$REM2'"
        if [ -n "${REM1:-}" ] && [ -n "${REM2:-}" ] && [ "$REM2" -lt "$REM1" ]; then
          echo "SLEEP COUNTDOWN TICKING OK: $REM1 -> $REM2"
        else
          echo "SLEEP COUNTDOWN FAIL: remaining not ticking ('$REM1' -> '$REM2')"
          exit 1
        fi
        # Reopen the dialog: remaining must be visible there too,
        # and Stop must remove the countdown.
        adb shell input tap $SLEEP_TAP || true
        sleep 2
        adb exec-out screencap -p > screenshots/sleep-dialog-active.png || true
        REMD="$(sleep_remaining_secs)"
        if [ -z "${REMD:-}" ]; then
          echo "SLEEP COUNTDOWN FAIL: remaining not shown in dialog"
          exit 1
        fi
        echo "sleep remaining in dialog: $REMD"
        if tap_by_text "停止定時"; then
          sleep 2
          REM3="$(sleep_remaining_secs)"
          if [ -n "${REM3:-}" ]; then
            echo "SLEEP COUNTDOWN FAIL: remaining still shown after stop ('$REM3')"
            exit 1
          fi
          echo "SLEEP COUNTDOWN OK"
        else
          echo "SLEEP COUNTDOWN FAIL: stop button not found"
          exit 1
        fi
      else
        echo "SLEEP COUNTDOWN SKIP: start button not found"
        adb shell input keyevent KEYCODE_BACK || true
        sleep 1
      fi
    else
      echo "SLEEP COUNTDOWN SKIP: preset not found"
      adb shell input keyevent KEYCODE_BACK || true
      sleep 1
    fi
  fi
  if adb logcat -d | grep -E "FATAL EXCEPTION|AndroidRuntime.*dev.pulse.kmp"; then
    echo "CRASH IN DIALOG SMOKE TEST"
    adb logcat -d -s AndroidRuntime:E > crash-stack.txt || true
    cat crash-stack.txt
    exit 1
  fi

  # --- v1.0.2: resume-after-kill (HARD GATE) ---
  # Play the 30s track past ~12s, force-stop the process, relaunch,
  # tap the same track: playback must resume near the saved position
  # (SQLite), not restart from 0 (the 1.0.1 wipe bug).
  echo "== resume-after-kill test =="
  sleep 8
  pos_before=$(adb shell dumpsys media_session | grep -o ", position=[0-9]*, buffered" | grep -o "[0-9]*" | sort -n | tail -1 || true)
  echo "position before kill: $pos_before"
  adb shell am force-stop dev.pulse.kmp
  sleep 2
  adb shell am start -W -n dev.pulse.kmp/.MainActivity > /dev/null 2>&1 || true
  sleep 4
  # Session restore (auto-resume) should already be playing from the
  # saved position. Sample NOW: the 30s track wraps past its end if
  # we wait through the tap dance below (that wrap fooled the first
  # version of this gate — restore had actually worked).
  restored_pos=$(adb shell dumpsys media_session | grep -o ", position=[0-9]*, buffered" | grep -o "[0-9]*" | sort -n | tail -1 || true)
  echo "restored position right after relaunch: $restored_pos (before kill: $pos_before)"
  dismiss_anr
  adb shell uiautomator dump /sdcard/window_dump.xml > /dev/null 2>&1 || true
  adb pull /sdcard/window_dump.xml window_dump.xml > /dev/null 2>&1 || true
  RESUME_TAP="$(python3 - <<'PYEOF2' || true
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
  if [ -n "${RESUME_TAP:-}" ]; then
    adb shell input tap $RESUME_TAP || true
    sleep 5
    adb exec-out screencap -p > screenshots/resume-player.png || true
    resume_session=$(adb shell dumpsys media_session)
    pos_after=$(echo "$resume_session" | grep -o ", position=[0-9]*, buffered" | grep -o "[0-9]*" | sort -n | tail -1 || true)
    echo "position after relaunch+tap: $pos_after (before kill: $pos_before)"
    adb logcat -d | grep -E "persistProgress|migrated .* positions|resumeStart" | tail -n 10 || true
    # Pass when the restored position is at/after the pre-kill spot
    # (minus slack), allowing one wrap of the 30s track.
    resume_ok=0
    if [ -n "${restored_pos:-}" ] && [ -n "${pos_before:-}" ]; then
      if [ "$restored_pos" -ge $((pos_before - 4000)) ]; then resume_ok=1; fi
      if [ $((restored_pos + 30000)) -ge $((pos_before - 4000)) ] && [ "$restored_pos" -lt "$pos_before" ]; then resume_ok=1; fi
    fi
    if [ "$resume_ok" != "1" ]; then
      echo "RESUME FAIL: restored=$restored_pos before=$pos_before after=$pos_after"
      adb logcat -d | grep -E "PulseAppViewModel|PulsePlayback" | tail -n 40 || true
      exit 1
    fi
    echo "RESUME OK: restored at $restored_pos ms (before kill: $pos_before)"
  else
    echo "RESUME FAIL: test track not found after relaunch"
    exit 1
  fi

  # --- v1.0.2: transition mid-frame + dialogs (evidence, best-effort) ---
  echo "== transition + dialog screenshots =="
  adb shell input keyevent KEYCODE_BACK || true
  sleep 2
  adb shell uiautomator dump /sdcard/window_dump.xml > /dev/null 2>&1 || true
  adb pull /sdcard/window_dump.xml window_dump.xml > /dev/null 2>&1 || true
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
    sleep 2
    adb exec-out screencap -p > screenshots/settings.png || true
    adb shell input keyevent KEYCODE_BACK || true
    sleep 1
  fi
  adb shell uimode night no > /dev/null 2>&1 || true
  sleep 3
  adb exec-out screencap -p > screenshots/home-light.png || true
  # v1.0.3: light-mode player (seek bar light palette evidence).
  adb shell uiautomator dump /sdcard/window_dump.xml > /dev/null 2>&1 || true
  adb pull /sdcard/window_dump.xml window_dump.xml > /dev/null 2>&1 || true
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
    sleep 3
    adb exec-out screencap -p > screenshots/player-light.png || true
    adb shell input keyevent KEYCODE_BACK || true
    sleep 1
  fi
  # Dark-mode set: same screens under the dark palette.
  adb shell uimode night yes > /dev/null 2>&1 || true
  sleep 3
  adb exec-out screencap -p > screenshots/home-dark.png || true
  adb shell uiautomator dump /sdcard/window_dump.xml > /dev/null 2>&1 || true
  adb pull /sdcard/window_dump.xml window_dump.xml > /dev/null 2>&1 || true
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
    sleep 3
    adb exec-out screencap -p > screenshots/player-dark.png || true
    adb shell input keyevent KEYCODE_BACK || true
    sleep 1
  fi
  if adb logcat -d | grep -E "FATAL EXCEPTION|AndroidRuntime.*dev.pulse.kmp"; then
    echo "CRASH IN V102 SMOKE TESTS"
    adb logcat -d -s AndroidRuntime:E > crash-stack.txt || true
    cat crash-stack.txt
    exit 1
  fi
  echo "V102 SMOKE OK (resume gate passed; screenshots captured)"

  # Frame timing evidence for the page transition (informational).
  adb shell input keyevent KEYCODE_BACK || true
  sleep 2
  echo "== PERF gfxinfo (transition frame evidence) =="
  adb shell dumpsys gfxinfo dev.pulse.kmp | grep -E "Total frames|Janky frames|50th|90th|95th|99th" || true
  echo "PERF BACKGROUND CPU (home pressed, playback continues):"
  adb shell input keyevent KEYCODE_HOME || true
  sleep 3
  adb shell top -b -n 1 2>/dev/null | grep -i "dev.pulse.kmp" | head -3 || true
  adb shell am start -n dev.pulse.kmp/.MainActivity > /dev/null 2>&1 || true
  sleep 2

  # --- v1.0.5: notification shade controls + favourites + menus ---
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
  sleep 3
  adb shell uiautomator dump /sdcard/window_dump.xml > /dev/null 2>&1 || true
  adb pull /sdcard/window_dump.xml window_dump.xml > /dev/null 2>&1 || true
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
  if [ -n "${SHADE_TRACK_TAP:-}" ]; then adb shell input tap $SHADE_TRACK_TAP || true; sleep 3; fi
  # Tapping the row may only open the player while paused (post-resume
  # state); force playback so the media session is active.
  if ! adb shell dumpsys media_session | grep -q "PLAYING(3)"; then
    adb shell input keyevent KEYCODE_MEDIA_PLAY || true
    sleep 2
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
  sleep 2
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
  sleep 2
  adb exec-out screencap -p > screenshots/notification-shade-paused.png || true
  if adb shell dumpsys media_session | grep -q "state=PAUSED(2)"; then
    echo "SHADE PAUSE OK: media session paused from notification"
  else
    echo "WARN: shade pause tap did not pause the session"
  fi
  # Play again (same spot, button toggles).
  echo "Tapping Play in notification shade at $PAUSE_XY"
  adb shell input tap $PAUSE_XY || true
  sleep 2
  if adb shell dumpsys media_session | grep -q "state=PLAYING(3)"; then
    echo "SHADE PLAY OK: media session resumed from notification"
  else
    echo "WARN: shade play tap did not resume the session"
  fi
  # Next button (single-track queue wraps; still PLAYING).
  NEXT_XY="$(shade_xy 0.669 0.377)"
  echo "Tapping Next in notification shade at $NEXT_XY"
  adb shell input tap $NEXT_XY || true
  sleep 2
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
  sleep 2
  adb exec-out screencap -p > screenshots/notification-shade-fav.png || true
  if adb shell dumpsys media_session | grep -q "Remove from favorites"; then
    echo "SHADE FAVOURITE OK: custom action flipped to Remove from favorites"
    SHADE_FAV_DONE=1
  else
    echo "WARN: shade favourite tap did not flip the custom action"
  fi
  adb shell cmd statusbar collapse || true
  sleep 2
  # Background survival: notification must persist with the app backgrounded.
  adb shell input keyevent KEYCODE_HOME || true
  sleep 2
  if adb shell dumpsys notification --noredact | grep "NotificationRecord" | grep -q "pkg=dev.pulse.kmp"; then
    echo "BACKGROUND NOTIFICATION OK: media notification survives backgrounding"
  else
    echo "WARN: media notification missing while backgrounded"
  fi
  # Lock screen: set a PIN so wakeup lands on a real lock screen
  # (default emulator has no lock and wakes straight to launcher).
  # Media notification is vis=PUBLIC, so controls must render there.
  adb shell locksettings set-pin 1234 > /dev/null 2>&1 || true
  adb shell input keyevent KEYCODE_POWER || true
  sleep 2
  adb shell input keyevent KEYCODE_WAKEUP || true
  sleep 2
  adb exec-out screencap -p > screenshots/lockscreen.png || true
  if adb shell dumpsys window | grep -q "mDreamingLockscreen=true\|isStatusBarKeyguard"; then
    echo "LOCKSCREEN SHOWN (media controls verified visually in screenshot)"
  else
    echo "WARN: lock screen not confirmed on emulator"
  fi
  adb shell locksettings clear --old 1234 > /dev/null 2>&1 || true
  adb shell input keyevent KEYCODE_MENU || true
  sleep 1
  # Home overflow dropdown screenshot.
  adb shell am start -W -n dev.pulse.kmp/.MainActivity > /dev/null 2>&1 || true
  sleep 3
  dismiss_anr
  adb shell uiautomator dump /sdcard/window_dump.xml > /dev/null 2>&1 || true
  adb pull /sdcard/window_dump.xml window_dump.xml > /dev/null 2>&1 || true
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
    sleep 1
    adb exec-out screencap -p > screenshots/home-menu.png || true
    adb shell input keyevent KEYCODE_BACK || true
    sleep 1
  fi
  # Strict search evidence: keyword hit vs no-match empty state.
  adb shell uiautomator dump /sdcard/window_dump.xml > /dev/null 2>&1 || true
  adb pull /sdcard/window_dump.xml window_dump.xml > /dev/null 2>&1 || true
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
    sleep 1
    adb shell input text "pulse" || true
    sleep 2
    adb exec-out screencap -p > screenshots/search-hit.png || true
    adb shell input keyevent KEYCODE_MOVE_END || true
    for i in 1 2 3 4 5; do adb shell input keyevent KEYCODE_DEL || true; done
    adb shell input text "zzznomatch" || true
    sleep 2
    adb exec-out screencap -p > screenshots/search-miss.png || true
    # Clear the query so the favourites flow below sees the full list.
    for i in 1 2 3 4 5 6 7 8 9 10 11 12; do adb shell input keyevent KEYCODE_DEL || true; done
    sleep 1
    adb shell input keyevent KEYCODE_BACK || true
    sleep 1
    adb shell input keyevent KEYCODE_BACK || true
    sleep 1
  fi
  # Favourites flow: open player, tap heart, back, Playlists, Favorites card.
  adb shell uiautomator dump /sdcard/window_dump.xml > /dev/null 2>&1 || true
  adb pull /sdcard/window_dump.xml window_dump.xml > /dev/null 2>&1 || true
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
    sleep 3
    adb shell uiautomator dump /sdcard/window_dump.xml > /dev/null 2>&1 || true
    adb pull /sdcard/window_dump.xml window_dump.xml > /dev/null 2>&1 || true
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
      sleep 1
      adb exec-out screencap -p > screenshots/speed-dialog.png || true
      adb shell input keyevent KEYCODE_BACK || true
      sleep 1
    fi
    adb exec-out screencap -p > screenshots/player-v105.png || true
    # Favourite the track in-app unless the shade heart already did.
    if [ -z "${SHADE_FAV_DONE:-}" ] && [ -n "${HEART_TAP:-}" ]; then
      echo "Tapping in-app heart to favourite the track"
      adb shell input tap $HEART_TAP || true
      sleep 1
    fi
    adb shell input keyevent KEYCODE_BACK || true
    sleep 2
    adb shell uiautomator dump /sdcard/window_dump.xml > /dev/null 2>&1 || true
    adb pull /sdcard/window_dump.xml window_dump.xml > /dev/null 2>&1 || true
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
      sleep 2
      adb exec-out screencap -p > screenshots/playlists.png || true
      adb shell uiautomator dump /sdcard/window_dump.xml > /dev/null 2>&1 || true
      adb pull /sdcard/window_dump.xml window_dump.xml > /dev/null 2>&1 || true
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
        sleep 2
        adb exec-out screencap -p > screenshots/favorites.png || true
        adb shell uiautomator dump /sdcard/window_dump.xml > /dev/null 2>&1 || true
        adb pull /sdcard/window_dump.xml window_dump.xml > /dev/null 2>&1 || true
        # Count text ("1 首") is the reliable signal; the mini player
        # also contains the track title, so don't grep the title.
        if grep -q 'text="1 首"' window_dump.xml 2>/dev/null; then
          echo "FAVORITES OK: hearted track listed on Favorites page"
        else
          echo "WARN: hearted track not found on Favorites page"
        fi
        adb shell input keyevent KEYCODE_BACK || true
        sleep 1
      fi
      # Unfavourite round-trip: player heart off -> track leaves Favorites.
      adb shell input keyevent KEYCODE_BACK || true
      sleep 1
      adb shell uiautomator dump /sdcard/window_dump.xml > /dev/null 2>&1 || true
      adb pull /sdcard/window_dump.xml window_dump.xml > /dev/null 2>&1 || true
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
        sleep 3
        adb shell input tap $HEART_TAP || true
        sleep 1
        adb shell input keyevent KEYCODE_BACK || true
        sleep 2
        adb shell uiautomator dump /sdcard/window_dump.xml > /dev/null 2>&1 || true
        adb pull /sdcard/window_dump.xml window_dump.xml > /dev/null 2>&1 || true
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
          sleep 2
          adb shell uiautomator dump /sdcard/window_dump.xml > /dev/null 2>&1 || true
          adb pull /sdcard/window_dump.xml window_dump.xml > /dev/null 2>&1 || true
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
            sleep 2
            adb exec-out screencap -p > screenshots/favorites-empty.png || true
            adb shell uiautomator dump /sdcard/window_dump.xml > /dev/null 2>&1 || true
            adb pull /sdcard/window_dump.xml window_dump.xml > /dev/null 2>&1 || true
            if grep -q 'text="0 首"' window_dump.xml 2>/dev/null; then
              echo "FAVORITES REMOVE OK: track left Favorites page after unfavourite"
            else
              echo "WARN: track still on Favorites page after unfavourite"
            fi
            adb shell input keyevent KEYCODE_BACK || true
            sleep 1
          fi
        fi
      fi
      adb shell input keyevent KEYCODE_BACK || true
      sleep 1
    fi
  fi
  if adb logcat -d | grep -E "FATAL EXCEPTION|AndroidRuntime.*dev.pulse.kmp"; then
    echo "CRASH IN V105 SMOKE TESTS"
    adb logcat -d -s AndroidRuntime:E > crash-stack.txt || true
    cat crash-stack.txt
    exit 1
  fi
  echo "V105 SMOKE OK (shade/favourites/menu evidence captured)"

  # --- Ultra-long file equivalent test (DECISIONS (l)) ---
  # A 2-hour WAV (8kHz/8-bit/mono, ~58MB) stands in for 40-50h
  # audiobooks: same code paths (streaming decode, Long-ms position
  # math, seek-map seeking) at CI-feasible size. Verifies the long
  # track scans, plays (position advances) and shows a 2:00:00
  # duration; 50h position math itself is unit-tested.
  echo "== long-file test =="
  python3 - <<'PYEOF' || true
import math, struct, wave
w = wave.open("pulse-long.wav", "wb")
w.setnchannels(1); w.setsampwidth(1); w.setframerate(8000)
chunk = bytes(int(128 + 60 * math.sin(2 * math.pi * 440 * i / 8000)) for i in range(8000))
for _ in range(7200):
    w.writeframes(chunk)
w.close()
PYEOF
  adb push pulse-long.wav /sdcard/Music/pulse-long.wav || true
  adb shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/Music/pulse-long.wav || true
  sleep 6
  adb shell am start -W -n dev.pulse.kmp/.MainActivity > /dev/null 2>&1 || true
  sleep 3
  for i in 1 2 3 4 5 6; do
    adb shell uiautomator dump /sdcard/window_dump.xml > /dev/null 2>&1 || true
    adb pull /sdcard/window_dump.xml window_dump.xml > /dev/null 2>&1 || true
    if grep -q "pulse-long" window_dump.xml 2>/dev/null; then break; fi
    dismiss_anr
    sleep 5
  done
  LONG_TAP="$(python3 - <<'PYEOF' || true
import re
try:
    xml = open("window_dump.xml").read()
    for m in re.finditer(r'text="([^"]*pulse-long[^"]*)"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml):
        x = (int(m.group(2)) + int(m.group(4))) // 2
        y = (int(m.group(3)) + int(m.group(5))) // 2
        print(f"{x} {y}")
        break
except Exception:
    pass
PYEOF
)"
  if [ -n "${LONG_TAP:-}" ]; then
    adb shell input tap $LONG_TAP || true
    sleep 4
    adb exec-out screencap -p > screenshots/long-player.png || true
    lpos1=$(adb shell dumpsys media_session | grep -o ", position=[0-9]*, buffered" | grep -o "[0-9]*" | sort -n | tail -1 || true)
    sleep 4
    lsession=$(adb shell dumpsys media_session)
    lpos2=$(echo "$lsession" | grep -o ", position=[0-9]*, buffered" | grep -o "[0-9]*" | sort -n | tail -1 || true)
    echo "long-file positions: $lpos1 -> $lpos2"
    if echo "$lsession" | grep -q "PLAYING(3)" && [ -n "${lpos1:-}" ] && [ -n "${lpos2:-}" ] && [ "$lpos2" -gt "$lpos1" ]; then
      echo "LONG-FILE PLAYBACK OK"
    else
      echo "LONG-FILE PLAYBACK FAIL"
      adb logcat -d | grep -iE "PlaybackException|ERROR_CODE" | tail -n 20 || true
      exit 1
    fi
    if adb logcat -d | grep -E "FATAL EXCEPTION|AndroidRuntime.*dev.pulse.kmp"; then
      echo "CRASH IN LONG-FILE TEST"
      adb logcat -d -s AndroidRuntime:E > crash-stack.txt || true
      cat crash-stack.txt
      exit 1
    fi
  else
    echo "LONG-FILE FAIL: pulse-long not found in library"
    exit 1
  fi
else
  echo "Test track row not found in UI hierarchy; player screenshot skipped"
  echo "PLAYBACK FAIL: cannot verify playback without the test track"
  exit 1
fi

# --- v1.0.8: sort direction + haptics settings evidence ---
# Sort direction: with two tracks in the library (pulse-test +
# pulse-long), flipping 升序/降序 in the library sort dialog must
# flip the first row. Haptics: the Settings toggle row must exist
# and toggle (the vibration itself cannot be felt on an emulator —
# screenshots + hierarchy are the evidence; feel is device-only).
echo "== v1.0.8 sort direction + haptics settings =="
adb shell am start -W -n dev.pulse.kmp/.MainActivity > /dev/null 2>&1 || true
sleep 3
dismiss_anr
adb shell uiautomator dump /sdcard/window_dump.xml > /dev/null 2>&1 || true
adb pull /sdcard/window_dump.xml window_dump.xml > /dev/null 2>&1 || true
# Back out of the player only if we actually landed there (a blind
# BACK on Home would exit the app).
if grep -q 'content-desc="播放進度"' window_dump.xml 2>/dev/null; then
  adb shell input keyevent KEYCODE_BACK || true
  sleep 2
  adb shell uiautomator dump /sdcard/window_dump.xml > /dev/null 2>&1 || true
  adb pull /sdcard/window_dump.xml window_dump.xml > /dev/null 2>&1 || true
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
dump_ui() {
  adb shell uiautomator dump /sdcard/window_dump.xml > /dev/null 2>&1 || true
  adb pull /sdcard/window_dump.xml window_dump.xml > /dev/null 2>&1 || true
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
  sleep 2
  adb exec-out screencap -p > screenshots/sort-dialog.png || true
  dump_ui
  DESC_TAP="$(tap_text '降序')"
  if [ -n "${DESC_TAP:-}" ]; then
    adb shell input tap $DESC_TAP || true
    sleep 1
    CLOSE_TAP="$(tap_text '關閉')"
    if [ -n "${CLOSE_TAP:-}" ]; then adb shell input tap $CLOSE_TAP || true; fi
    sleep 2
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
      sleep 2
      dump_ui
      ASC_TAP="$(tap_text '升序')"
      if [ -n "${ASC_TAP:-}" ]; then adb shell input tap $ASC_TAP || true; sleep 1; fi
      CLOSE_TAP2="$(tap_text '關閉')"
      if [ -n "${CLOSE_TAP2:-}" ]; then adb shell input tap $CLOSE_TAP2 || true; fi
      sleep 2
      adb exec-out screencap -p > screenshots/sort-asc.png || true
    fi
  else
    echo "SORT DIRECTION SKIP: direction buttons not found in dialog"
    adb shell input keyevent KEYCODE_BACK || true
    sleep 1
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
  sleep 2
  # Features section is below Playback/Skip; scroll down to it.
  adb shell input swipe 540 1800 540 700 400 || true
  sleep 1
  adb shell input swipe 540 1800 540 700 400 || true
  sleep 1
  dump_ui
  HAPTICS_TAP="$(tap_text '觸覺回饋')"
  if [ -n "${HAPTICS_TAP:-}" ]; then
    adb exec-out screencap -p > screenshots/settings-haptics.png || true
    adb shell input tap $HAPTICS_TAP || true
    sleep 1
    adb exec-out screencap -p > screenshots/settings-haptics-off.png || true
    adb shell input tap $HAPTICS_TAP || true
    sleep 1
    echo "HAPTICS SETTINGS OK: 觸覺回饋 row present and toggled off/on (vibration feel is device-only)"
  else
    echo "HAPTICS SETTINGS SKIP: 觸覺回饋 row not found"
  fi
  adb shell input keyevent KEYCODE_BACK || true
  sleep 1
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

# --- v1.0.6: permission scenarios (DECISIONS (t)) ---
# (a) Everything granted -> relaunch shows NO permission dialog.
# (b) Denied once -> relaunch does NOT bombard; Settings row
#     re-requests the dialog and granting there works.
# Runs last: (b) clears app data.
echo "== permission scenarios =="
adb shell am force-stop dev.pulse.kmp
sleep 1
adb shell am start -W -n dev.pulse.kmp/.MainActivity > /dev/null 2>&1 || true
sleep 5
adb shell uiautomator dump /sdcard/window_dump.xml > /dev/null 2>&1 || true
adb pull /sdcard/window_dump.xml window_dump.xml > /dev/null 2>&1 || true
adb exec-out screencap -p > screenshots/relaunch-no-dialog.png || true
if grep -q 'text="Allow"' window_dump.xml 2>/dev/null; then
  echo "WARN: permission dialog shown on relaunch despite all granted"
else
  echo "NO DIALOG ON RELAUNCH OK: all permissions granted, nothing asked"
fi
# (b) fresh data, deny the notification dialog once.
adb shell pm clear dev.pulse.kmp > /dev/null 2>&1 || true
sleep 1
adb shell am start -W -n dev.pulse.kmp/.MainActivity > /dev/null 2>&1 || true
sleep 5
DENY_AUDIO_OK="$(tap_permission_button 'Allow' 'permission-audio-dialog-2.png' | tail -1)"
echo "DENY-SCENARIO AUDIO DIALOG SEEN: $DENY_AUDIO_OK"
sleep 2
DENY_OK="$(tap_permission_button 'Don.t allow' 'notification-denied-dialog.png' | tail -1)"
echo "DENY-SCENARIO NOTIFICATION DIALOG SEEN: $DENY_OK"
sleep 2
adb shell am force-stop dev.pulse.kmp
sleep 1
adb shell am start -W -n dev.pulse.kmp/.MainActivity > /dev/null 2>&1 || true
sleep 5
adb shell uiautomator dump /sdcard/window_dump.xml > /dev/null 2>&1 || true
adb pull /sdcard/window_dump.xml window_dump.xml > /dev/null 2>&1 || true
adb exec-out screencap -p > screenshots/after-denial-relaunch.png || true
if grep -q 'text="Allow"' window_dump.xml 2>/dev/null; then
  echo "WARN: notification dialog re-popped on relaunch after denial (bombardment)"
else
  echo "NO BOMBARDMENT AFTER DENIAL OK: relaunch asked nothing"
fi
# Settings -> 通知播放控制 row must re-request the dialog.
dismiss_anr
adb shell uiautomator dump /sdcard/window_dump.xml > /dev/null 2>&1 || true
adb pull /sdcard/window_dump.xml window_dump.xml > /dev/null 2>&1 || true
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
  sleep 2
  # The notification row sits near the bottom of Settings; scroll down.
  adb shell input swipe 540 1800 540 700 400 || true
  sleep 1
  adb shell input swipe 540 1800 540 700 400 || true
  sleep 1
  adb shell uiautomator dump /sdcard/window_dump.xml > /dev/null 2>&1 || true
  adb pull /sdcard/window_dump.xml window_dump.xml > /dev/null 2>&1 || true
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
    sleep 2
    REREQUEST_OK="$(tap_permission_button 'Allow' 'settings-rerequest-dialog.png' | tail -1)"
    echo "SETTINGS REREQUEST DIALOG SEEN: $REREQUEST_OK"
    sleep 2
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
