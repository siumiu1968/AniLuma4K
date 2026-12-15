#!/bin/bash
# Only copy generated media into this lab application's private files directory.
set -euo pipefail
cd "$(dirname "$0")"
: "${ANDROID_SERIAL:?Choose a test TV}"
tv(){ adb -s "$ANDROID_SERIAL" "$@"; }
pkg=org.aulama.lab.hdrprobe
tv shell "run-as $pkg mkdir -p files"
for item in "$@";do
    [[ $item =~ ^[a-z0-9_-]+\.(mp4|m4a|yuv|rgba|h265|ivf)$ && -s deps/$item ]] ||exit 2
    expected=$(shasum -a256 "deps/$item"|cut -d' ' -f1)
    tv shell -T "run-as $pkg tee files/$item.part >/dev/null" < "deps/$item"
    test "$expected" = "$(tv shell "run-as $pkg sha256sum files/$item.part"|cut -d' ' -f1)"
    tv shell "run-as $pkg mv files/$item.part files/$item"
    printf 'verified %s %s\n' "$item" "$expected"
done
