#!/bin/bash
# Diagnostic stills from this app's bundled pan only. Keep them out of git.
set -euo pipefail
cd "$(dirname "$0")"
: "${ANDROID_SERIAL:?Select a test device}"
prefix=$1;shift
[[ "$prefix" =~ ^[a-z][a-z0-9_]+$ && $# -gt 0 ]]||exit 2
for path in "$@";do
    [[ "$path" =~ ^[0-9]+$ ]]||exit 2
    name="${prefix}${path}"
    bash measure.sh "$name" window 4 clip=0 av=0 tunnel=0 path="$path" hdr=0 pace=0 capture=1 >"deps/$name-watch.log" 2>&1 ||{ tail -5 "deps/$name-watch.log";exit 5; }
    grep -q '^capture regions=3 pts=1000000$' "tests/$name.log"
    adb -s "$ANDROID_SERIAL" exec-out run-as org.aulama.lab.hdrprobe cat files/patches.rgba >"deps/$name.rgba"
    [[ $(wc -c <"deps/$name.rgba") -eq 7077888 ]]
    echo "Captured mode $path"
    sleep .6
done
python3 tests/window-quality.py "$prefix" "$@"
