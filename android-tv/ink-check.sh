#!/bin/bash
# Compare registered frames of the test chart, never benchmark its readback.
set -euo pipefail
cd "$(dirname "$0")"
: "${ANDROID_SERIAL:?Select a test device}"
prefix=$1;shift
[[ "$prefix" =~ ^[a-z][a-z0-9_]+$ && $# -gt 0 ]]||exit 2
python3 tests/ink.py build
bash install-media.sh ink.mp4
for path in "$@";do
    [[ "$path" =~ ^[0-9]+$ ]]||exit 2
    name="${prefix}${path}"
    bash measure.sh "$name" window 8 clip=10 av=0 tunnel=0 path="$path" hdr=0 pace=0 capture=3 >"deps/$name-watch.log" 2>&1 ||{ tail -5 "deps/$name-watch.log";exit 5; }
    grep -q '^sample index=23 ' "tests/$name.log"
    adb -s "$ANDROID_SERIAL" exec-out run-as org.aulama.lab.hdrprobe gzip -1 -c files/crops.rgba | gzip -dc >"deps/$name.rgba"
    [[ $(wc -c <"deps/$name.rgba") -eq $((896*512*4*24)) ]]
    echo "Captured 24 frames for mode $path"
    sleep .6
done
python3 tests/ink.py "$prefix" "$@"
