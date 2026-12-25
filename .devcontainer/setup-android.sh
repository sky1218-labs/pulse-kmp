#!/usr/bin/env bash
# Install the Android SDK pieces the Gradle build needs
# (platform 37.1 + build-tools 36.0.0 + platform-tools) into
# $ANDROID_HOME. Measured footprint ~0.5 GB, so it fits a small
# Codespaces disk alongside Gradle caches; the emulator/system
# image (~1.8 GB in CI cache) is deliberately NOT installed —
# emulator gates stay on GitHub Actions. Idempotent: re-running
# with the packages present is a no-op. With Codespaces prebuilds
# enabled for this repo, this runs during the prebuild and the
# codespace starts with the SDK ready (docs/DECISIONS.md (ah)).
set -euo pipefail
ANDROID_HOME="${ANDROID_HOME:-$HOME/android-sdk}"
export ANDROID_HOME
if [ -d "$ANDROID_HOME/platforms/android-37.1" ] && [ -d "$ANDROID_HOME/build-tools/36.0.0" ]; then
  echo "Android SDK already present at $ANDROID_HOME"
else
  mkdir -p "$ANDROID_HOME/cmdline-tools"
  tmp="$(mktemp -d)"
  curl -fL -o "$tmp/cmdtools.zip" \
    https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip
  unzip -qo "$tmp/cmdtools.zip" -d "$ANDROID_HOME/cmdline-tools"
  if [ -d "$ANDROID_HOME/cmdline-tools/cmdline-tools" ]; then
    mv "$ANDROID_HOME/cmdline-tools/cmdline-tools" "$ANDROID_HOME/cmdline-tools/latest"
  fi
  rm -rf "$tmp"
  SDKMANAGER="$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager"
  yes | "$SDKMANAGER" --licenses > /dev/null 2>&1 || true
  "$SDKMANAGER" "platforms;android-37.1" "build-tools;36.0.0" "platform-tools" || \
    "$SDKMANAGER" "platforms;android-37" "build-tools;36.0.0" "platform-tools"
fi
echo "sdk.dir=$ANDROID_HOME" > local.properties
java -version
echo "Android SDK ready: $ANDROID_HOME"
