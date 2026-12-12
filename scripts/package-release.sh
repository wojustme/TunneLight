#!/usr/bin/env bash
# Sign an optimized, unsigned APK with the project's persistent certificate.
set -euo pipefail
cd "$(dirname "$0")/.."
: "${ANDROID_HOME:?Set ANDROID_HOME}"
: "${ANDROID_KEYSTORE_PATH:?Specify the release keystore outside the repository}"
: "${ANDROID_KEYSTORE_PASSWORD:?Provide the keystore password in the environment}"

version=$(sed -n 's/^androidVersionName=//p' gradle.properties)
code=$(sed -n 's/^androidVersionCode=//p' gradle.properties)
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ && "$code" =~ ^[1-9][0-9]*$ ]]
if [[ -n "${GITHUB_REF_NAME:-}" && "$GITHUB_REF_NAME" != "v$version" ]]; then
  echo "Release tag must match v$version" >&2
  exit 1
fi
tools="$ANDROID_HOME/build-tools/35.0.0"
input="${1:-app/build/outputs/apk/release/app-release-unsigned.apk}"
metadata=$("$tools/aapt" dump badging "$input")
grep -Fq "package: name='app.tunnelight' versionCode='$code' versionName='$version'" <<<"$metadata"
grep -Fq "native-code: 'arm64-v8a'" <<<"$metadata"
if grep -q '^application-debuggable' <<<"$metadata"; then
  echo 'Refusing a debuggable release' >&2
  exit 1
fi

out=dist/release
mkdir -p "$out"
apk="TunneLight-$version-arm64-v8a.apk"
"$tools/apksigner" sign --ks "$ANDROID_KEYSTORE_PATH" --ks-type PKCS12 --ks-key-alias tunnelight \
  --ks-pass env:ANDROID_KEYSTORE_PASSWORD --v4-signing-enabled false --out "$out/$apk" "$input"
unset ANDROID_KEYSTORE_PASSWORD
"$tools/zipalign" -c -P 16 4 "$out/$apk"
report=$("$tools/apksigner" verify --verbose --print-certs "$out/$apk")
printf '%s\n' "$report"
expected=7b2d16a5ae450fa8ca4d1493713ca9cd876285536063ef74e3f2679102b90641
grep -Fxq "Signer #1 certificate SHA-256 digest: $expected" <<<"$report"
grep -Fxq 'Number of signers: 1' <<<"$report"
cd "$out"
size=$(wc -c <"$apk")
echo "APK size $size bytes"
if ((size > 22000000)); then
  echo 'APK exceeds the 22 MB project budget' >&2
  exit 1
fi
shasum -a 256 "$apk" >SHA256SUMS
shasum -a 256 -c SHA256SUMS
