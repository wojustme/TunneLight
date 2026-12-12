#!/usr/bin/env bash
# Optimized test build. Never read the release certificate or signing secrets.
set -euo pipefail
cd "$(dirname "$0")/.."
: "${ANDROID_HOME:?Set ANDROID_HOME to the Android SDK}"
tools="$ANDROID_HOME/build-tools/35.0.0"
key="${ANDROID_USER_HOME:-$HOME/.android}/debug.keystore"
version=$(sed -n 's/^androidVersionName=//p' gradle.properties)
apk="TunneLight-$version-arm64-test.apk"
unsigned=app/build/outputs/apk/release/app-release-unsigned.apk
if [[ ! -s "$unsigned" ]]; then
  echo "Missing $unsigned. Run ./gradlew assembleRelease first." >&2
  exit 1
fi
if [[ "${GITHUB_ACTIONS:-}" == true ]]; then
  # The runner's Android preferences directory may differ from the shell's HOME.
  temp=$(mktemp -d)
  trap 'rm -f "$temp/debug.keystore"; rmdir "$temp"' EXIT
  key="$temp/debug.keystore"
  keytool -genkeypair -keystore "$key" -alias androiddebugkey \
    -storetype PKCS12 -keyalg RSA -keysize 2048 -validity 365 \
    -storepass android -keypass android -dname 'CN=Android Debug,O=Android,C=US'
elif [[ ! -s "$key" ]]; then
  echo "Missing debug keystore. Run ./gradlew assembleDebug first." >&2
  exit 1
fi
mkdir -p dist
"$tools/apksigner" sign --ks "$key" --ks-key-alias androiddebugkey --ks-pass pass:android \
  --v4-signing-enabled false --out "dist/$apk" "$unsigned"
"$tools/apksigner" verify --verbose "dist/$apk"
"$tools/zipalign" -c -P 16 4 "dist/$apk"
cd dist
shasum -a 256 "$apk" | tee SHA256SUMS
wc -c "$apk"
