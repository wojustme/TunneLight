#!/usr/bin/env bash
# Use only the local Android debug identity for the installable, optimized test build.
set -euo pipefail
cd "$(dirname "$0")/.."
: "${ANDROID_HOME:?Set ANDROID_HOME to the Android SDK}"
tools="$ANDROID_HOME/build-tools/35.0.0"
key="${ANDROID_USER_HOME:-$HOME/.android}/debug.keystore"
version=$(sed -n 's/^androidVersionName=//p' gradle.properties)
apk="TunneLight-$version-arm64-test.apk"
unsigned=app/build/outputs/apk/release/app-release-unsigned.apk
test -f "$key" && test -f "$unsigned" || { echo "Run ./gradlew assembleDebug assembleRelease first" >&2; exit 1; }
mkdir -p dist
"$tools/apksigner" sign --ks "$key" --ks-key-alias androiddebugkey --ks-pass pass:android \
  --v4-signing-enabled false --out "dist/$apk" "$unsigned"
"$tools/apksigner" verify --verbose "dist/$apk"
"$tools/zipalign" -c -P 16 4 "dist/$apk"
cd dist
shasum -a 256 "$apk" | tee SHA256SUMS
wc -c "$apk"
