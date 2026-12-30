#!/usr/bin/env bash
# Native Linux/macOS build. Pass a cache directory for a fully offline build.
set -euo pipefail
src=$(cd "$(dirname "$0")" && pwd)
work=${1:-"${TMPDIR:-/tmp}/FMusic-browser-$UID"}
mkdir -p "$work"
work=$(cd "$work" && pwd)
version=45.8.2
case "$(uname -m)" in
    x86_64|amd64) arch=x64 ;;
    arm64|aarch64) arch=arm64 ;;
    *) echo "Unsupported CPU" >&2; exit 1 ;;
esac
case "$(uname -s)" in
    Linux) platform=linux; link=(-shared); hash=(sha256sum) ;;
    Darwin) platform=darwin; link=(-bundle -undefined dynamic_lookup); hash=(shasum -a 256) ;;
    *) echo "Use build.ps1 on Windows" >&2; exit 1 ;;
esac
case "$platform-$arch" in
    darwin-arm64) digest=4b70082b29acbb746d1a0d4f20290ca7f988f2c07a29a2082b2b3b88bac79b1e ;;
    darwin-x64) digest=5f24b6b10fdc4c40ca1ff4927cc4f7f29a3743f63230a4970d10c282f5b8ab2f ;;
    linux-arm64) digest=95495383472fad0dd0ad369db46ec53b59ec74b47ce44efc3f67011b8b31eecc ;;
    linux-x64) digest=fac4e412c83c71d4fe78c098aba46486db84e76e7511bce28dfe914ee2c737a3 ;;
esac
stage=$(mktemp -d "$work/stage.XXXXXXXX")
runtime="$stage/electron-$arch"
mkdir "$runtime"
fetch() {
    local name=$1 url=$2 sha=$3 file="$work/$1"
    if [[ ! -f "$file" ]]; then
        curl --fail --location --retry 2 -o "$stage/$name" "$url"
        echo "$sha  $stage/$name" | "${hash[@]}" -c -
        mv "$stage/$name" "$file"
    fi
    echo "$sha  $file" | "${hash[@]}" -c -
}
archive="electron-v$version-$platform-$arch.zip"
fetch "$archive" "https://github.com/electron/electron/releases/download/v$version/$archive" "$digest"
headers=node-api-headers-1.9.0.tgz
fetch "$headers" "https://registry.npmjs.org/node-api-headers/-/$headers" 6cbfac49542194ae2c8f1dee5fa2dc00d66bec9cbf3b59e3a4e5f16d14eb0d19
tar -xzf "$work/$headers" -C "$stage"
if [[ $platform == darwin ]]; then
    # Keep Electron.app and its signed resources intact.
    ditto -x -k "$work/$archive" "$runtime"
    app="$runtime/app"
else
    unzip -q "$work/$archive" -x resources/default_app.asar -d "$runtime"
    app="$runtime/resources/app"
fi
mkdir -p "$app"
"${CXX:-c++}" -std=c++17 -O2 -Wall -Wextra -fPIC -fvisibility=hidden -DNAPI_VERSION=8 \
    -I"$stage/package/include" "${link[@]}" "$src/frame_posix.cpp" -o "$app/frame.node"
cp "$src/main.js" "$src/gpu.js" "$src/features.js" "$src/package.json" "$app/"
cp "$stage/package/LICENSE" "$runtime/LICENSE.node-api-headers.txt"
out=${2:-"$src/../../../build/browser"}
mkdir -p "$out"
name="FancyBrowser-Electron-$platform-$arch.tar.gz"
COPYFILE_DISABLE=1 tar -czf "$out/$name" -C "$stage" "electron-$arch"
(cd "$out" && "${hash[@]}" "$name" > "$name.sha256")
echo "Runtime: $runtime"
