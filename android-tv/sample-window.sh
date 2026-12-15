#!/bin/bash
# Read 12 held-out crops at the same PTS as refs.sh. Do not use these
# timings for playback speed because the test reads pixels from the GPU.
set -euo pipefail
cd "$(dirname "$0")"
: "${ANDROID_SERIAL:?Select a test device}"
prefix=$1;shift
[[ "$prefix" =~ ^[a-z][a-z0-9_]+$ && $# -gt 0 && -s deps/true.yuv ]]||exit 2
for path in "$@";do
    [[ "$path" =~ ^[0-9]+$ ]]||exit 2
    name="${prefix}${path}"
    bash measure.sh "$name" window 40 clip=4 av=0 tunnel=0 path="$path" hdr=0 pace=0 capture=2 >"deps/$name-watch.log" 2>&1 ||{ tail -5 "deps/$name-watch.log";exit 5; }
    grep -q '^sample index=11 ' "tests/$name.log"
    adb -s "$ANDROID_SERIAL" exec-out run-as org.aulama.lab.hdrprobe cat files/crops.rgba >"deps/$name.rgba"
    [[ $(wc -c <"deps/$name.rgba") -eq 15925248 ]]
    echo "Captured held-out mode $path"
    sleep .6
done
python3 tests/scene-quality.py "$prefix" "$@"
