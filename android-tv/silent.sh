#!/bin/bash
# Offscreen decode and render. No activity, display wake, sound or CEC commands.
set -euo pipefail
cd "$(dirname "$0")"
: "${ANDROID_SERIAL:?Set your test device}"
tv(){ adb -s "$ANDROID_SERIAL" "$@"; }
pkg=org.aulama.lab.hdrprobe
name=$1;seconds=$2;shift 2
mkdir -p tests
[[ $name =~ ^[a-z][a-z0-9_]+$ && $seconds =~ ^[0-9]+$ && $seconds -ge 2 && $seconds -le 4000 && ! -e tests/$name.log ]] || exit 2
flags=(-e seconds "$seconds" -e clip 4)
for pair in "$@"; do
    [[ $pair =~ ^(clip|path|pace|capture|clear|hdr|checkpq|ahead|lan|depth)=([0-9]+)$ ]] || exit 3
    flags+=(-e "${BASH_REMATCH[1]}" "${BASH_REMATCH[2]}")
done
state(){ tv shell 'dumpsys power | grep -E "mWakefulness=|mLastWakeTime=";dumpsys thermalservice | grep "Thermal Status";dumpsys media.resource_manager|grep -i "Name: .*video" || true' |tr -d '\r'; }
before=$(state)
[[ "$before" == *mWakefulness=Asleep* && "$before" == *"Thermal Status: 0"* && "$before" != *Name:* ]] || { echo 'Requires screen off and idle video decoder';exit 4; }
printf '%s\n' "$before" >"tests/$name.power"
printf 'silent %s %s\n' "$seconds" "$*" >"tests/$name.args"
tv shell getprop ro.product.model |tr -d '\r' >"tests/$name.device"
tv shell am instrument -w "${flags[@]}" "$pkg/.SilentCases" | tee "tests/$name.run"
tv exec-out run-as "$pkg" cat files/silent.txt >"tests/$name.log"
after=$(state)
printf '%s\n' "$after" >>"tests/$name.power"
tail -4 "tests/$name.log"
[[ "$after" == *mWakefulness=Asleep* && "$(grep -oE 'mLastWakeTime=[0-9]+' <<<"$before")" = "$(grep -oE 'mLastWakeTime=[0-9]+' <<<"$after")" ]] || exit 5
grep -q '^INSTRUMENTATION_CODE: -1' "tests/$name.run"
grep -q '^privateStats ' "tests/$name.log"
