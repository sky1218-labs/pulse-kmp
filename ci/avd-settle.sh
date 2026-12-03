#!/usr/bin/env bash
# Runs inside the snapshot-generation emulator session (CI
# launch-test job, cache-miss path only): wait until first-boot
# work (dexopt, media scan, GMS init) has drained, so the
# quickboot snapshot captures a quiet system. A snapshot taken
# seconds after first boot resumes under load and the launcher
# ANRs repeatedly (observed in run 47224944749: snapshot boot
# ~12s, then 8+ ANR dialogs).
set -u
adb wait-for-device
for i in $(seq 1 30); do
  if [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = "1" ]; then
    break
  fi
  sleep 2
done
# Let first-boot indexing/dexopt drain before the runner stops
# the emulator and the snapshot is saved.
sleep 45
adb shell pidof com.google.android.apps.nexuslauncher || true
echo "AVD snapshot settle done"
