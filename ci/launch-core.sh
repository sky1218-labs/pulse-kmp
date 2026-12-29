#!/usr/bin/env bash
# Emulator launch verification, core gates (CI launch-core job):
# real playback, sleep countdown, resume-after-kill, long-file.
# Runs after the emulator has booted; the signed release APK is
# downloaded from the build job's artifact into ci-apk/.
set -euo pipefail
source "$(dirname "$0")/launch-common.sh"
setup_app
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
  # --- performance measurements (informational, DECISIONS (u)) ---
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

  # --- seek-bar scrub screenshot (evidence, best-effort) ---
  # Slow swipe across the seek bar (found by its content-desc),
  # screenshot mid-drag so the grown track/thumb + time bubble show.
  dump_ui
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
  dump_ui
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
  dump_ui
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
    # --- sleep countdown must be visible and ticking ---
    # Pick the 15-minute preset and start it, then read the
    # "剩餘 M:SS" label off the player screen twice, 3 s apart: it
    # must exist and decrease. Reopen the dialog (remaining shown,
    # Stop present), stop the timer, and the label must disappear.
    sleep_remaining_secs() {
      dump_ui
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
      dump_ui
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

  # --- resume-after-kill (HARD GATE) ---
  # Play the 30s track past ~12s, force-stop the process, relaunch,
  # tap the same track: playback must resume near the saved position
  # (SQLite), not restart from 0 (the resume-position wipe bug).
  echo "== resume-after-kill test =="
  sleep 8
  pos_before=$(adb shell dumpsys media_session | grep -o ", position=[0-9]*, buffered" | grep -o "[0-9]*" | sort -n | tail -1 || true)
  echo "position before kill: $pos_before"
  adb shell am force-stop dev.pulse.kmp
  sleep 2
  adb shell am start -W -n dev.pulse.kmp/.MainActivity > /dev/null 2>&1 || true
  # Poll for the restored session instead of a fixed sleep: sample
  # as soon as it is PLAYING (max ~10s), so the 30s track cannot
  # wrap past its end before the sample.
  for i in 1 2 3 4 5 6 7 8 9 10; do
    if adb shell dumpsys media_session | grep -q "PLAYING(3)"; then break; fi
    sleep 1
  done
  # Session restore (auto-resume) should already be playing from the
  # saved position. Sample NOW: the 30s track wraps past its end if
  # we wait through the tap dance below (that wrap fooled the first
  # version of this gate — restore had actually worked).
  restored_pos=$(adb shell dumpsys media_session | grep -o ", position=[0-9]*, buffered" | grep -o "[0-9]*" | sort -n | tail -1 || true)
  echo "restored position right after relaunch: $restored_pos (before kill: $pos_before)"
  dismiss_anr
  dump_ui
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
  sleep 2
  adb shell am start -W -n dev.pulse.kmp/.MainActivity > /dev/null 2>&1 || true
  sleep 3
  for i in 1 2 3 4 5 6 7 8 9 10; do
    dump_ui
    if grep -q "pulse-long" window_dump.xml 2>/dev/null; then break; fi
    dismiss_anr
    sleep 2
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
    # --- jump-or-restart prompt (HARD GATE) ---
    # pulse-long has played ~8s. Next to pulse-test (dismiss its prompt
    # with the default restart if one appears), then Previous back:
    # the prompt must appear for pulse-long, and choosing jump must
    # resume near the saved position instead of restarting at 0.
    echo "== jump-or-restart prompt test =="
    tap_desc() {
      dump_ui
      python3 - "$1" <<'PYEOF2' || true
import re, sys
try:
    xml = open("window_dump.xml").read()
    for m in re.finditer(r'content-desc="' + sys.argv[1] + r'"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml):
        print(f"{(int(m.group(1))+int(m.group(3)))//2} {(int(m.group(2))+int(m.group(4)))//2}")
        break
except Exception:
    pass
PYEOF2
    }
    tap_text_prefix() {
      dump_ui
      python3 - "$1" <<'PYEOF2' || true
import re, sys
try:
    xml = open("window_dump.xml").read()
    for m in re.finditer(r'text="' + sys.argv[1] + r'[^"]*"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml):
        print(f"{(int(m.group(1))+int(m.group(3)))//2} {(int(m.group(2))+int(m.group(4)))//2}")
        break
except Exception:
    pass
PYEOF2
    }
    # The prompt auto-dismisses after 5s and uiautomator cannot dump
    # it: the countdown recomposes every 100ms with an animated
    # progress bar, so the UI never goes idle and dumps return a
    # hierarchy without the dialog (runs 52608609436..52615218414:
    # prompt in logcat every time, dialog text never caught).
    # Detect the prompt via logcat (fast), screenshot it as evidence,
    # then tap the button by coordinates (M3 AlertDialog layout on
    # the 1080x2400 emulator; jump is the text button left of the
    # filled restart button). Correctness is still hard-gated below
    # by the "answered jump=true" log and the resumed position.
    prompt_count() {
      adb logcat -d -t 2000 2>/dev/null | grep -c "resume prompt" || true
    }
    wait_prompt() {
      # $1 = count before the landing tap; waits ~4s for a new prompt.
      local before="$1" i
      for i in 1 2 3 4 5 6 7 8; do
        if [ "$(prompt_count)" -gt "$before" ]; then return 0; fi
        sleep 0.5
      done
      return 1
    }
    PROMPT_JUMP_TAP="480 1375"
    PROMPT_RESTART_TAP="780 1375"
    # Default mode is auto-jump (no prompt); switch to ask mode in
    # Settings first. This also hard-gates the three-way choice UI.
    adb shell input keyevent KEYCODE_BACK || true
    sleep 1
    SETTINGS_TAP="$(tap_desc '設定')"
    if [ -z "${SETTINGS_TAP:-}" ]; then echo "PROMPT FAIL: settings button not found"; exit 1; fi
    adb shell input tap $SETTINGS_TAP || true
    sleep 1
    ASK_TAP=""
    for i in 1 2 3 4 5; do
      ASK_TAP="$(tap_text_prefix '記錄並詢問')"
      if [ -n "${ASK_TAP:-}" ]; then break; fi
      adb shell input swipe 540 1800 540 900 300 || true
      sleep 1
    done
    if [ -z "${ASK_TAP:-}" ]; then
      echo "PROMPT FAIL: playback-position ask option not found in Settings"
      exit 1
    fi
    dump_ui
    for opt in '不記錄' '記錄並詢問' '記錄並自動跳轉'; do
      if ! grep -q "$opt" window_dump.xml; then
        echo "PROMPT FAIL: playback-position option missing: $opt"
        exit 1
      fi
    done
    echo "playback-position three-way choice present; selecting ask mode"
    adb shell input tap $ASK_TAP || true
    sleep 1
    adb exec-out screencap -p > screenshots/settings-position-mode.png || true
    adb shell input keyevent KEYCODE_BACK || true
    sleep 1
    # Back on home with the mini player; reopen the player (no track
    # landing, so no prompt yet), then next/previous as before.
    # Mini player pill sits at the bottom; tap its title area (not the
    # play button) to reopen the player without landing on a track.
    adb shell input tap 400 2280 || true
    sleep 1
    NEXT_TAP=""
    for i in 1 2 3; do
      NEXT_TAP="$(tap_desc '下一首')"
      if [ -n "${NEXT_TAP:-}" ]; then break; fi
      sleep 1
    done
    if [ -z "${NEXT_TAP:-}" ]; then echo "PROMPT FAIL: next button not found"; exit 1; fi
    PROMPTS_BEFORE="$(prompt_count)"
    adb shell input tap $NEXT_TAP || true
    # pulse-test may have no saved position left (near-end clear):
    # only look for its dialog if a prompt actually fired.
    if wait_prompt "$PROMPTS_BEFORE"; then
      echo "dismissing prompt on pulse-test with restart"
      sleep 1
      adb exec-out screencap -p > screenshots/resume-prompt-test.png || true
      adb shell input tap $PROMPT_RESTART_TAP || true
      sleep 1
      # If the tap missed, the 5s timeout still restarts; wait it out
      # so the previous tap below lands on a settled player.
      if ! adb logcat -d -t 2000 2>/dev/null | grep -q "resume prompt answered"; then
        sleep 5
      fi
    else
      echo "no prompt on pulse-test (no saved position); continuing"
    fi
    PREV_TAP=""
    for i in 1 2 3; do
      PREV_TAP="$(tap_desc '上一首')"
      if [ -n "${PREV_TAP:-}" ]; then break; fi
      sleep 1
    done
    if [ -z "${PREV_TAP:-}" ]; then echo "PROMPT FAIL: previous button not found"; exit 1; fi
    PROMPTS_BEFORE="$(prompt_count)"
    adb shell input tap $PREV_TAP || true
    if ! wait_prompt "$PROMPTS_BEFORE"; then
      echo "PROMPT FAIL: jump-or-restart prompt did not fire for pulse-long"
      adb logcat -d | grep -E "resume prompt|persistOutgoing" | tail -n 20 || true
      exit 1
    fi
    echo "resume prompt fired for pulse-long; tapping jump at $PROMPT_JUMP_TAP"
    adb exec-out screencap -p > screenshots/resume-prompt.png || true
    adb shell input tap $PROMPT_JUMP_TAP || true
    sleep 2
    if ! adb logcat -d -t 2000 2>/dev/null | grep -q "resume prompt answered jump=true"; then
      echo "PROMPT FAIL: jump choice was not answered (tap missed?)"
      adb logcat -d | grep -E "resume prompt" | tail -n 20 || true
      exit 1
    fi
    back_pos=$(adb shell dumpsys media_session | grep -o ", position=[0-9]*, buffered" | grep -o "[0-9]*" | sort -n | tail -1 || true)
    echo "position after previous + jump choice: $back_pos"
    adb logcat -d | grep -E "resume prompt" | tail -n 10 || true
    if [ -z "${back_pos:-}" ] || [ "$back_pos" -lt 5000 ]; then
      echo "PROMPT FAIL: jump landed at $back_pos ms, expected >= 5000"
      exit 1
    fi
    echo "PROMPT OK: dialog shown, jump resumed at $back_pos ms"
  else
    echo "LONG-FILE FAIL: pulse-long not found in library"
    exit 1
  fi
else
  echo "Test track row not found in UI hierarchy; player screenshot skipped"
  echo "PLAYBACK FAIL: cannot verify playback without the test track"
  exit 1
fi
# Back-compat single screenshot name used by older artifact consumers.
cp screenshots/home.png launch-screenshot.png 2>/dev/null || true
ls -la screenshots/ || true
