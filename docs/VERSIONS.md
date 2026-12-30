# Versions — locked 2026-12-30

Every version is **exact-pinned** (no floating versions, no alpha/beta/rc
in the release path). Sources of truth: `gradle/libs.versions.toml`
(version catalog), `gradle/wrapper/gradle-wrapper.properties` (Gradle),
and the Gradle lockfiles (`gradle.lockfile`, generated with
`--write-locks` and committed). All versions below were verified as the
latest **stable** releases on 2026-12-30 against official sources
(Android Developers release pages, JetBrains/Kotlin compatibility docs,
Maven Central).

## Toolchain

| Component | Version | Notes |
|---|---|---|
| Kotlin / KMP plugin | 2.5.0 | Latest stable (2026-12-02). JetBrains compatibility table: KGP 2.5.0 tested with Gradle 8.14–9.8.1 and AGP 8.8.2–9.4.1 |
| Android Gradle Plugin | 9.4.1 | Newest AGP inside the KGP 2.5.0 tested range (≤9.4.1). AGP 9.5.3 exists but is outside JetBrains' tested range for Kotlin 2.5.0, so it is not adopted yet (DECISIONS (aw)). Max API 37, Build Tools 36.0.0, JDK 17 default |
| Gradle wrapper | 9.8.1 | Newest Gradle inside the KGP 2.5.0 tested range (≤9.8.1); Gradle 9.9.4 exists but is untested with KGP 2.5.0 |
| JDK | 17 (Temurin 17.0.21) | AGP 9 requires JDK 17+; 17 is the LTS line AGP is tested against. Do not run AGP on JDK 25 |
| compileSdk | 37.1 (37 + minor 1) | Required by Compose 1.13 |
| targetSdk | 37 | |
| minSdk | 24 | Nothing in the locked stable toolchain forces higher: Media3 1.11.1 stable requires API 23, Compose BOM 2026.12.00 + AGP 9.4.x are used with minSdk 24 in current projects, Haze supports API 23+. |
| Build Tools | 36.0.0 | AGP 9 minimum |

## Libraries (all stable, exact-pinned in the version catalog)

| Library | Version | Purpose / verification |
|---|---|---|
| Compose BOM | 2026.12.00 | Compose 1.13, Material 3 1.5.0. Requires Kotlin ≥ 2.2 + compileSdk 37.1 (both satisfied) |
| Media3 (exoplayer, session, common) | 1.11.1 | Latest stable (1.12.0 is rc — excluded). ExoPlayer + MediaSessionService foreground playback, Google's official architecture |
| kotlinx-coroutines | 1.11.0 | |
| kotlinx-serialization-json | 1.13.0 | `library.json` persistence |
| AndroidX lifecycle | 2.11.1 | runtime-ktx, runtime-compose, viewmodel-compose |
| activity-compose | 1.13.1 | |
| core-ktx | 1.20.0 | |
| material-icons-extended | BOM-managed (via BOM 2026.12.00) | 1.0.0: standalone pin removed. Official BOM mapping lists icons-extended → 1.7.8, identical to the old pin, so there was no mismatch; BOM management prevents future drift. |
| Haze + Haze Blur | 2.1.0 | Backdrop blur for the MiniPlayer glass pill — the only glass surface. Apache-2.0, actively maintained (2.1.0 released 2026-11-02, built with Kotlin 2.4.21 + Compose Multiplatform 1.12.2). Android API 23+. If blur is unavailable (Android < 12), Haze draws a translucent scrim and the pill keeps its glass-token fill — same fallback behaviour as the old CSS `@supports` rule |
| sh.calvin.reorderable | 3.1.0 | Playlist drag-to-reorder (long-press handle). Apache-2.0, KMP, Maven Central. Small single library; hand-rolled `dragAndDrop` has known first-item gesture bugs (docs/DECISIONS.md (p)) |
| JUnit | 4.13.2 | Android unit tests |
| kotlin-test / kotlin-test-junit | 2.5.0 | Shared-module tests (jvmTest) |

## Deliberately NOT used

- **Room / SQLDelight** — not used. The library stays a single
  `library.json` document; playback positions (the one high-frequency
  table) use framework SQLite via `SQLiteOpenHelper` (zero added
  dependencies — docs/DECISIONS.md (m)/(p)). SQLDelight 2.4.1 was
  evaluated and rejected for a single table on APK-size grounds.
- **Compose Multiplatform UI** — superseded by DECISIONS (be)
  (2026-12-31): iOS support is in progress via CMP shared UI. The
  old "iOS targets are structure only, no CMP" stance no longer
  applies; see "iOS target (in progress)" below. Until the skeleton
  lands and CI verifies it, the shipped app is still Android-only.
- **Navigation library / Coil** — the app uses its own back-stack state
  (6 screens) and a small MediaMetadataRetriever artwork cache; adding
  libraries here would be surface area without benefit.
- **Experimental APIs** — none in the release path. The one experimental
  feature evaluated (Haze `HazeInput.Backdrop` native window blur on
  Android 17+) is **not** enabled; the stable `HazeInput.Sources`
  path is used instead.

## iOS target (in progress, not yet landed)

Decided in DECISIONS (be); the skeleton is being built and none of
this is verified in CI yet. Do not treat these as adopted versions
until they are exact-pinned in the version catalog and the macOS CI
build is green.

| Component | Target | Notes |
|---|---|---|
| Compose Multiplatform | 1.13.0 | Stable (2026-12-01), aligns with Kotlin 2.5.0 / Compose 1.13; CMP material3 1.13.0 is based on Material3 1.5.0 |
| iOS deployment target | 16.0 | Project floor; CMP 1.13 itself supports iOS 14+ |
| Xcode | 27.x (`xcode-27` runner) | Kotlin 2.5.0 compatibility table lists Xcode 27.0; `macos-latest`/`macos-26` ship Xcode 26.6 and must not be used |
| iOS targets | iosArm64 + iosSimulatorArm64 | iosX64 removed (CMP ships no iosX64 artifact); static `Shared` framework |
| Haze / reorderable | 2.1.0 / 3.1.0 (unchanged) | Both support iOS; reorderable was built against CMP 1.7 and needs a CI compile check against CMP 1.13 |
| material-icons-extended | removed from commonMain | CMP build is frozen at 1.7.3/deprecated; the 34 icons in use become owned ImageVectors |

Swift export (Beta on Kotlin 2.5.0, needs iOS 18+) and SKIE (no
Kotlin 2.5.0 support) are deliberately not used; the ObjC framework
entry point is enough for a CMP shared UI.

## CI actions (SHA-pinned)

| Action | Pin |
|---|---|
| actions/checkout | `3d3c42e5aac5ba805825da76410c181273ba90b1` (v7.0.1) |
| actions/setup-java | `ad2b38190b15e4d6bdf0c97fb4fca8412226d287` (v5.3.0) |
| gradle/actions/setup-gradle | `8da46b539cd8fe6ab27ca75128919a18d757604c` (v6.4.1) |
| actions/cache | `55cc8345863c7cc4c66a329aec7e433d2d1c52a9` (v6.1.0) |
| actions/upload-artifact | `cf430e030ddbb5b0abf93d22962f4752f3646cd9` (v7.0.2) |
| softprops/action-gh-release | `b4309332981a82ec1c5618f44dd2e27cc8bfbfda` (v3.0.0) |

## Release build

`isMinifyEnabled=true`, `isShrinkResources=true` since 1.0.1, with
the full keep rules in `androidApp/proguard-rules.pro` and the CI
`launch-core`/`launch-ui` jobs launching the signed (minified) release APK on an
emulator before any release. History: 1.0.0 shipped with minify OFF
after a pre-release device launch crash (R8 with an empty
`proguard-rules.pro`, release build never launched in CI); 1.0.1
re-enabled minify only after the keep rules were complete and the
emulator launch verification passed on the minified APK. Never
change R8 settings without re-running the launch gates. See
`docs/MAINTENANCE.md` (pitfalls).

## Upgrade policy

Bump one axis at a time (Kotlin → AGP/Gradle → Compose → Media3),
re-run the full verification (tests + release build + APK inspection),
and update this table in the same commit. Never float a version.
