# Pulse iOS host

Thin SwiftUI host for the shared Compose Multiplatform UI. All app
logic and screens live in `shared/`; this directory only hosts the
`Shared` framework's `MainViewController`.

- Bundle id, app name and team come from
  `Configuration/Config.xcconfig`. `TEAM_ID` stays empty until an
  Apple Developer account exists; unsigned simulator builds work
  without it, a signed device build does not.
- The "Compile Kotlin Framework" build phase runs
  `:shared:embedAndSignAppleFrameworkForXcode` before Compile
  Sources, so building this project also builds the Kotlin side.
- `MARKETING_VERSION` / `CURRENT_PROJECT_VERSION` in the Xcode
  project mirror `versionName` / `versionCode` in
  `gradle/libs.versions.toml`; bump both together per release.
- The app icon is a placeholder generated for the skeleton.
  Replace `app-icon-1024.png` with the final artwork before any
  TestFlight or App Store submission.

Unsigned simulator build:

```sh
xcodebuild build -project iosApp/iosApp.xcodeproj -scheme iosApp \
  -configuration Debug -destination 'generic/platform=iOS Simulator' \
  CODE_SIGNING_ALLOWED=NO
```
