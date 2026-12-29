# Shared setup for the emulator launch verification jobs
# (launch-core / launch-ui): UI helpers, APK install, permission
# dialogs, launch + fatal check, test-track visibility. Sourced by
# ci/launch-core.sh and ci/launch-ui.sh; gate semantics live in
# those scripts. Split from the former single launch-test.sh so
# the two gate groups run in parallel jobs (DECISIONS (ac)).

# --- UI hierarchy helpers ---
# dump_ui: one adb round trip via exec-out (the old dump-to-file +
# pull pair cost two round trips and file IO on a slow emulator,
# ~33 times per run). Falls back to the file+pull method whenever
# the streamed dump is empty or malformed, so behaviour is never
# worse than before.
dump_ui() {
  timeout 20 adb exec-out uiautomator dump /dev/tty 2>/dev/null | sed -n '/<?xml/,$p' > window_dump.xml || true
  if ! grep -q "<hierarchy" window_dump.xml 2>/dev/null; then
    timeout 20 adb shell uiautomator dump /sdcard/window_dump.xml > /dev/null 2>&1 || true
    timeout 20 adb pull /sdcard/window_dump.xml window_dump.xml > /dev/null 2>&1 || true
  fi
}
# wait_for_text <grep-pattern> <timeout-seconds>: poll the UI
# hierarchy until the pattern appears. Returns 0 when found, 1 on
# timeout. Replaces fixed sleeps where a positive UI signal is
# being awaited — same worst-case budget, faster success path.
wait_for_text() {
  local pattern="$1" timeout="${2:-10}" waited=0
  while [ "$waited" -lt "$timeout" ]; do
    dump_ui
    if grep -q "$pattern" window_dump.xml 2>/dev/null; then
      return 0
    fi
    sleep 1
    waited=$((waited + 1))
  done
  return 1
}
# wait_for_session <grep-pattern> <timeout-seconds>: poll
# dumpsys media_session until the pattern appears (e.g. a state
# change after a notification-shade tap). Returns 0 when found.
wait_for_session() {
  local pattern="$1" timeout="${2:-6}" waited=0
  while [ "$waited" -lt "$timeout" ]; do
    if adb shell dumpsys media_session | grep -q "$pattern"; then
      return 0
    fi
    sleep 1
    waited=$((waited + 1))
  done
  return 1
}
# Dismiss emulator system ANR dialogs (Pixel Launcher etc.) if
# present: they overlay the app and break both screenshots and
# taps. Tapping "Wait" does not help when the launcher ANRs
# again immediately under boot load (seen 9 times in a row in
# the flaky run), so after repeated dismissals force-stop the
# launcher itself — it is a system app, not the app under test,
# and Android restarts it on demand.
ANR_DISMISSALS=0
dismiss_anr() {
  dump_ui
  if grep -q "isn't responding" window_dump.xml 2>/dev/null; then
    ANR_DISMISSALS=$((ANR_DISMISSALS + 1))
    echo "Dismissing system ANR dialog (count: $ANR_DISMISSALS)"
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
    if [ "$ANR_DISMISSALS" -ge 3 ]; then
      echo "ANR dialog keeps returning; force-stopping launcher"
      adb shell am force-stop com.google.android.apps.nexuslauncher || true
      adb shell am force-stop com.android.launcher3 || true
      sleep 2
    fi
  fi
}
# Helper: poll the UI hierarchy for a button with the given text
# pattern, screenshot, tap it. Prints "1" when tapped.
tap_permission_button() {
  local pattern="$1" shot="$2" found=""
  for i in 1 2 3 4 5 6 7 8; do
    dump_ui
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
      timeout 15 adb exec-out screencap -p > "screenshots/$shot" || true
      echo "Tapping permission button ($pattern) at $found"
      adb shell input tap $found || true
      echo "1"
      return
    fi
    sleep 1
  done
  echo "0"
}
setup_app() {
# Evidence screenshots land here; the dir is not in git (empty dirs
# cannot be tracked), so every screencap failed silently without this.
mkdir -p screenshots
APK="$(ls ci-apk/*universal*.apk | head -1)"
echo "Installing $APK"
adb install -r "$APK"
adb logcat -c

# Permission evidence (DECISIONS (t)): NEITHER permission is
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
chunk = b"".join(struct.pack("<h", int(8000 * math.sin(2 * math.pi * 440 * i / 44100))) for i in range(4410))
w.writeframes(chunk * 300); w.close()
PYEOF
adb push pulse-test.wav /sdcard/Music/pulse-test.wav || true
adb shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/Music/pulse-test.wav || true

# Wait for the system to settle after boot before launching the
# app: boot indexing load can make the launcher ANR, and its
# dialog then covers every later UI dump (permission dialogs and
# the test-track row become invisible — the "cannot verify
# playback without the test track" flake). Actively dismiss ANR
# dialogs while waiting; proceed anyway on timeout.
echo "== waiting for system settle =="
for i in 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16 17 18 19 20; do
  dismiss_anr
  if adb shell pidof com.google.android.apps.nexuslauncher > /dev/null 2>&1 && grep -q "<hierarchy" window_dump.xml 2>/dev/null && ! grep -q "isn't responding" window_dump.xml 2>/dev/null; then
    echo "System settled after $i checks"
    break
  fi
  sleep 2
done

START_OUT="$(adb shell am start -W -n dev.pulse.kmp/.MainActivity)"
echo "$START_OUT"
COLD_MS="$(echo "$START_OUT" | grep -o 'TotalTime: [0-9]*' | grep -o '[0-9]*' | head -1)"
echo "PERF COLD_START_TOTAL_MS=${COLD_MS:-unknown}"
echo "== audio permission dialog =="
AUDIO_DIALOG_OK="$(tap_permission_button 'Allow' 'permission-audio-dialog.png' | tail -1)"
echo "AUDIO DIALOG SEEN: $AUDIO_DIALOG_OK"
echo "== notification permission dialog =="
NOTIF_DIALOG_OK="$(tap_permission_button 'Allow' 'notification-permission-dialog.png' | tail -1)"
echo "NOTIFICATION DIALOG SEEN: $NOTIF_DIALOG_OK"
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
# --- Screenshots (best-effort evidence, never fail the job) ---
dismiss_anr
# Wait (up to ~40s) for the auto-scan to surface the test track:
# MediaStore indexing + the app's observer debounce take a few seconds.
for i in 1 2 3 4 5 6 7 8 9 10 11 12; do
  dump_ui
  if grep -q "pulse-test" window_dump.xml 2>/dev/null && ! grep -q "isn't responding" window_dump.xml 2>/dev/null; then
    echo "Test track visible in library after $i checks"
    break
  fi
  dismiss_anr
  sleep 2
done
adb exec-out screencap -p > screenshots/home.png || true
}
# find_track_xy: echo the tap coordinates of the pulse-test row in
# the current UI hierarchy (empty when not found).
find_track_xy() {
  dismiss_anr
  dump_ui
  python3 - <<'PYEOF' || true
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
}
