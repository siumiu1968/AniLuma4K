#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
app="${1:-android-tv/deps/AniLuma4K.app}"
export MACOSX_DEPLOYMENT_TARGET=15.0
bash android-tv/assist/compile.sh
bin="$app/Contents/MacOS"
res="$app/Contents/Resources"
mkdir -p "$bin" "$res/assets" "$res/deps"
cp macos/Info.plist "$app/Contents/"
icons=$(mktemp -d "android-tv/deps/icons.XXXXXX")
trap 'rm -rf "$icons"' EXIT
mkdir "$icons/App.iconset"
for size in 16 32 128 256 512; do
    name="$icons/App.iconset/icon_${size}x${size}"
    sips -z "$size" "$size" macos/assets/AniLuma4K.png --out "$name.png" >/dev/null
    sips -z "$((size*2))" "$((size*2))" macos/assets/AniLuma4K.png --out "$name@2x.png" >/dev/null
done
iconutil -c icns "$icons/App.iconset" -o "$res/AniLuma4K.icns"
cp src/aiHdrAgcm.bin "$res/assets/"
cp android-tv/deps/pq.metallib "$res/deps/"
cp LICENSE NOTICE.md "$res/"
cp -R licenses "$res/"
cp android-tv/deps/RenderPQ "$bin/"
xcrun swiftc -O -target arm64-apple-macos15 macos/*.swift -o "$bin/AniLuma4K"
codesign --force --sign - "$bin/RenderPQ"
codesign --force --sign - "$app"
codesign --verify --strict --deep "$app"
