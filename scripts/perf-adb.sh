#!/usr/bin/env bash
# Pulse performance measurement on a real device via ADB
# (docs/PERFORMANCE.md, DECISIONS (at)). No UI automation: cold
# start via `am start -W`, frame/memory stats via dumpsys.
#
# Usage: scripts/perf-adb.sh [path-to-apk]
# With an APK argument it installs with `adb install -r` (keeps
# app data) before measuring. Without a connected device it exits
# and says so; numbers are only valid for the device printed.
set -u

PKG=dev.pulse.kmp
ACTIVITY="$PKG/.MainActivity"
SAMPLES="${PERF_SAMPLES:-10}"

if ! command -v adb >/dev/null 2>&1; then
  echo "adb not found in PATH; install Android platform-tools first." >&2
  exit 1
fi

STATE="$(adb get-state 2>/dev/null || true)"
if [ "$STATE" != "device" ]; then
  echo "No ADB device connected (state: ${STATE:-none})." >&2
  echo "Connect a real device with USB debugging, then re-run." >&2
  adb devices >&2 || true
  exit 1
fi

MODEL="$(adb shell getprop ro.product.model | tr -d '\r')"
ANDROID="$(adb shell getprop ro.build.version.release | tr -d '\r')"
SDK="$(adb shell getprop ro.build.version.sdk | tr -d '\r')"
echo "device: $MODEL (Android $ANDROID, API $SDK)"

if [ "${1:-}" != "" ]; then
  APK="$1"
  echo "apk: $APK ($(stat -c%s "$APK" 2>/dev/null || stat -f%z "$APK") bytes)"
  echo "installing (adb install -r, data kept)..."
  adb install -r "$APK" || exit 1
fi

if ! adb shell pm path "$PKG" >/dev/null 2>&1; then
  echo "$PKG is not installed on this device." >&2
  exit 1
fi

echo "== cold start x$SAMPLES (am start -W TotalTime) =="
VALUES=""
for i in $(seq 1 "$SAMPLES"); do
  adb shell am force-stop "$PKG" >/dev/null 2>&1
  sleep 1
  OUT="$(adb shell am start -W -n "$ACTIVITY" 2>/dev/null)"
  MS="$(echo "$OUT" | grep -o 'TotalTime: [0-9]*' | grep -o '[0-9]*' | head -1)"
  echo "run $i: ${MS:-unknown} ms"
  [ -n "${MS:-}" ] && VALUES="$VALUES $MS"
done
if [ -n "$VALUES" ]; then
  MEDIAN="$(echo $VALUES | tr ' ' '\n' | sort -n | awk '{a[NR]=$1} END {print (NR%2)? a[(NR+1)/2] : int((a[NR/2]+a[NR/2+1])/2)}')"
  echo "PERF cold_start_median_ms=$MEDIAN samples_ms=$(echo $VALUES | tr ' ' ',')"
fi

echo "== gfxinfo =="
adb shell dumpsys gfxinfo "$PKG" 2>/dev/null | grep -E 'Total frames rendered|Janky frames|50th percentile|90th percentile|95th percentile|99th percentile' || echo "(no gfxinfo yet; use the app, then re-run)"
echo "== meminfo (after cold start; re-run while playing / scrolling) =="
adb shell dumpsys meminfo "$PKG" 2>/dev/null | grep -E 'TOTAL PSS|TOTAL RSS' | head -2 || echo "(no meminfo)"
echo "== playback state =="
adb shell dumpsys media_session 2>/dev/null | grep -E 'state=PlaybackState|position=' | head -4 || true
