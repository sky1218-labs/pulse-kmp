#!/usr/bin/env bash
# Final verification only (DECISIONS (at)/(av)): manual dispatch,
# never per-commit. Installs the throwaway-signed release APK on a
# Pixel 6 emulator, launches the app, plays a generated test track,
# and checks process/media-session/notification/logcat evidence.
set -u
mkdir -p screenshots
APK="$(ls androidApp/build/outputs/apk/release/*universal*.apk | head -1)"
echo "Installing $APK ($(stat -c%s "$APK") bytes)"
adb install -r "$APK" || exit 1
echo "INSTALL OK"
adb shell pm grant dev.pulse.kmp android.permission.READ_MEDIA_AUDIO || true
adb shell pm grant dev.pulse.kmp android.permission.POST_NOTIFICATIONS || true

python3 - <<'PYEOF'
import math, struct, wave
w = wave.open("pulse-test.wav", "wb")
w.setnchannels(1); w.setsampwidth(2); w.setframerate(44100)
chunk = b"".join(struct.pack("<h", int(8000 * math.sin(2 * math.pi * 440 * i / 44100))) for i in range(4410))
w.writeframes(chunk * 300); w.close()
PYEOF
adb push pulse-test.wav /sdcard/Music/pulse-test.wav
adb shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/Music/pulse-test.wav || true
adb logcat -c
START_OUT="$(adb shell am start -W -n dev.pulse.kmp/.MainActivity)"
echo "$START_OUT"
sleep 5
adb shell pidof dev.pulse.kmp || { echo "APP PROCESS NOT RUNNING"; adb logcat -d | tail -n 100; exit 1; }
echo "LAUNCH OK process alive"

# Dismiss emulator system ANR dialogs (Pixel Launcher) if present:
# they overlay the app and hide the track row from UI dumps.
dismiss_anr() {
  if grep -q "isn't responding" window_dump.xml 2>/dev/null; then
    echo "dismissing ANR dialog"
    adb shell am force-stop com.google.android.apps.nexuslauncher || true
    sleep 2
  fi
}

# Tap the test track row when it appears in the library.
TAP=""
for i in $(seq 1 15); do
  timeout 20 adb exec-out uiautomator dump /dev/tty 2>/dev/null | sed -n '/<?xml/,$p' > window_dump.xml || true
  dismiss_anr
  TAP="$(python3 - <<'PYEOF'
import re
try:
    xml = open("window_dump.xml").read()
    for m in re.finditer(r'text="([^"]*pulse-test[^"]*)"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml):
        print(f"{(int(m.group(2))+int(m.group(4)))//2} {(int(m.group(3))+int(m.group(5)))//2}")
        break
except Exception:
    pass
PYEOF
)"
  [ -n "$TAP" ] && break
  sleep 2
done
adb exec-out screencap -p > screenshots/home.png || true
if [ -z "$TAP" ]; then echo "FAIL: pulse-test track not visible"; exit 1; fi
echo "tapping pulse-test at $TAP"
adb shell input tap $TAP
sleep 4
adb exec-out screencap -p > screenshots/player.png || true

echo "== media session =="
adb shell dumpsys media_session | grep -E 'dev.pulse.kmp|state=PlaybackState|position=' | head -10
POS1="$(adb shell dumpsys media_session | grep -o 'position=[0-9]*' | grep -o '[0-9]*' | sort -n | tail -1)"
sleep 3
POS2="$(adb shell dumpsys media_session | grep -o 'position=[0-9]*' | grep -o '[0-9]*' | sort -n | tail -1)"
echo "position samples: $POS1 -> $POS2"
echo "== notification =="
adb shell dumpsys notification --noredact | grep -c 'dev.pulse.kmp' || true
echo "== fatal check =="
if adb logcat -d | grep -E "FATAL EXCEPTION|AndroidRuntime.*dev.pulse.kmp"; then
  echo "CRASH DETECTED"; exit 1
fi
echo "NO FATAL"
if [ -z "${POS2:-}" ] || [ "$POS2" -le "${POS1:-0}" ]; then
  echo "FAIL: playback position did not advance ($POS1 -> $POS2)"
  exit 1
fi
echo "FINAL VERIFY OK: install, launch, playback advancing $POS1 -> $POS2 ms"
