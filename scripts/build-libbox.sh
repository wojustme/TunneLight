#!/usr/bin/env bash
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
version=1.14.9
sha=0ab5b568826632ee4e38354b269bf30d6737ac20639c48da03d4bc8c191beef3
: "${ANDROID_HOME:?Set ANDROID_HOME to the Android SDK}"
export ANDROID_NDK_HOME="${ANDROID_NDK_HOME:-$ANDROID_HOME/ndk/27.2.12479018}"
test -f "$ANDROID_NDK_HOME/source.properties" || { echo "Missing NDK in $ANDROID_NDK_HOME" >&2; exit 1; }
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
mkdir -p "$root/app/libs"
cd "$work"
curl -fSL --retry 3 "https://codeload.github.com/SagerNet/sing-box/tar.gz/refs/tags/v$version" -o box.tar.gz
printf '%s  box.tar.gz\n' "$sha" | shasum -a 256 -c -
tar -xzf box.tar.gz
cd "sing-box-$version"
cp "$root/scripts/libbox/include/registry.go" include/registry.go
cp "$root/scripts/libbox/memory_android.go" experimental/libbox/tunnelight_memory_android.go
# The Android UI keeps 60 closed connections. Bound the native history too.
python3 - <<'PY'
from pathlib import Path
manager = Path("common/trafficcontrol/manager.go")
text = manager.read_text()
setting = "const closedConnectionsLimit = 1000"
if text.count(setting) != 1:
    raise SystemExit("Review libbox connection retention before upgrading")
manager.write_text(text.replace(setting, "const closedConnectionsLimit = 60"))
PY
export GOWORK=off GOBIN="$work/bin"
export PATH="$GOBIN:$PATH"
go install github.com/sagernet/gomobile/cmd/{gomobile,gobind}
gomobile bind -o libbox.aar -target android/arm64 -androidapi 29 \
  -javapkg=io.nekohasekai -libname=box -trimpath -buildvcs=false \
  -ldflags "-X github.com/sagernet/sing-box/constant.Version=$version -checklinkname=0 -extldflags=-Wl,-z,max-page-size=16384,--pack-dyn-relocs=android+relr,--use-android-relr-tags -s -w -buildid=" \
  -tags with_gvisor,with_utls,badlinkname,tfogo_checklinkname0 ./experimental/libbox
cp libbox.aar "$root/app/libs/libbox.aar"
