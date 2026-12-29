# Performance measurement

Standing rule (sky 2026-12-30, DECISIONS (at)): no emulator or
UI-touch tests in CI, but performance measurement stays and matters.
Measure with benchmarks and ADB on a real device; never claim a
number that was not measured on the named device/runner.

## Metrics and where each is measured

| Metric | Method | Where |
|---|---|---|
| APK size (arm64) | size gate vs `ci/apk-size-baseline.txt`, fail over baseline + max(2%, 200KB) | CI `release-apk` job, PERF summary + `perf-apk` artifact |
| Scan merge (3,000 tracks) | `PerfTimingTest.scanMerge3000`, median of 5 | CI JVM (`:shared:jvmTest`), PERF lines in test log |
| Search/sort index build + query + each sort key (3,000 tracks) | `PerfTimingTest.trackIndexBuildAndQuery3000` | CI JVM, PERF lines |
| Cold start | `scripts/perf-adb.sh`: `am start -W` TotalTime, 10 samples, median | Real device via ADB |
| Frame stats | `dumpsys gfxinfo dev.pulse.kmp framestats` summary | Real device via ADB |
| Memory | `dumpsys meminfo dev.pulse.kmp` TOTAL PSS | Real device via ADB |
| library.json parse | startup parse cache (DECISIONS (au)); cold-start number covers it end-to-end | Real device via ADB |
| Cover decode | bounded decode + Semaphore(3) (DECISIONS (au)); watch gfxinfo/meminfo while scrolling a large library | Real device, manual |
| Position-save writes | unchanged-write skip (DECISIONS (au)); logcat `persistProgress` frequency while paused | Real device, manual |

Benchmarks are warn-only trend records. The only hard performance
gate is the APK size gate; a flaky timing must never block a release.

## Official Android approach (sources checked 2026-12-30)

- Macrobenchmark (`androidx.benchmark:benchmark-macro-junit4`,
  `MacrobenchmarkRule.measureRepeated`, `StartupMode.COLD`,
  `StartupTimingMetric`) measures startup/scrolling against the
  release app and must run on a physical device (API 29+), not an
  emulator:
  https://android.googlesource.com/platform/frameworks/support/+/870f4590b5d3749d6275497c30a1520998372e42/benchmark/docs/macrobenchmark.md
- Baseline Profiles are generated with the Macrobenchmark library
  and `BaselineProfileRule` in a separate `com.android.test` module
  (Baseline Profile Gradle plugin, AGP 8.2+ template), so the
  benchmark code never ships in the release APK; only the generated
  profile and `androidx.profileinstaller` do:
  https://developer.android.com/topic/performance/baselineprofiles/create-baselineprofile

Adoption decision: start with the lightest scheme that produces
real numbers — CI JVM timings + APK size gate + the ADB script
below. Add a Macrobenchmark/baseline-profile module only after a
real-device ADB baseline shows startup is worth optimizing, and
record the release-APK size delta of `profileinstaller` then
(benchmark module itself must add zero bytes to the release APK).

## ADB script

`scripts/perf-adb.sh [apk-path]` checks for a connected device,
optionally installs the APK (`adb install -r`, keeps data), then
prints a table: device model/Android version, cold-start samples
and median, gfxinfo summary, meminfo TOTAL PSS, APK size.
Without a device it exits with an explanation; numbers are only
valid for the device named in the output.

## Recorded numbers

Fill in per release; never copy numbers between devices/runners.

| Date | Version | Source | Cold start median | arm64 APK | Notes |
|---|---|---|---|---|---|
| 2026-12-30 | 1.0.17 | GitHub Release asset | — (not measured) | 11,474,905 B | size baseline for 1.0.18 gate |
