#!/bin/bash
# Single finite Mac → Android TV relay benchmark. Both audio and video travel through
# the same private ADB pipe. No receiver ports or globally reachable service.
set -euo pipefail
cd "$(dirname "$0")/.."
: "${ANDROID_SERIAL:?Set your test TV}"
name=$1
seconds=$2
rate=${3:-20}
[[ $name =~ ^[a-z][a-z0-9_]+$ && $seconds =~ ^[0-9]+$ && $seconds -ge 15 && $seconds -le 440 && $rate =~ ^[0-9]+$ && $rate -ge 5 && $rate -le 48 ]] ||exit 3
base="tests/$name"
[[ ! -f "$base.log" && -x deps/RenderPQ ]] ||exit 2
if [[ ! -f deps/assist.aac || deps/episodeclock.m4a -nt deps/assist.aac ]]; then
    ffmpeg -nostdin -v error -y -i deps/episodeclock.m4a -c:a copy -map 0:a:0 -f adts deps/assist.aac
fi
runas() { adb -s "$ANDROID_SERIAL" shell -T "run-as org.aulama.lab.hdrprobe $1"; }
if runas 'test -p files/live.hevc.fifo' >/dev/null 2>&1;then echo 'A pending FIFO already exists';exit 9;fi
bash measure.sh "$name" link "$seconds" tunnel=1 peek=0 start=2 aac=1 lead=660 >"deps/$name-monitor.log" 2>&1 &
watcher=$!
for ((i=0;i<80;i++));do
   if ! kill -0 "$watcher" 2>/dev/null;then cat "deps/$name-monitor.log"; exit 2;fi
   if runas 'test -p files/live.hevc.fifo' >/dev/null 2>&1;then break;fi
   sleep .12
done
if (( i>=80 ));then echo "pipe unavailable";wait "$watcher";exit 3;fi
# Count includes packets already queued by the HEVC decoder. There is 1.6s
# of lookahead in the relay, plus at most 660ms in the decoder. Leave just
# enough for a last complete frame. No material is retained by the receiver.
n=$((seconds*24+32))
echo "TV interval $seconds s, bitrate $rate Mbps, input frames $n"
set +e
deps/RenderPQ "$n" 1 "$rate" 1 2>"$base-sender.log" | adb -s "$ANDROID_SERIAL" shell -T 'run-as org.aulama.lab.hdrprobe sh -c "test -p files/live.hevc.fifo && cat > files/live.hevc.fifo"'
producer=$?
wait "$watcher"
consumer=$?
set -e
tail -8 "$base-sender.log"
tail -10 "deps/$name-monitor.log"
[[ "$producer" == 0 && "$consumer" == 0 ]]
grep -q "^sent=$n " "$base-sender.log"
grep -q '^relay received=' "$base.log"
if ! grep -q 'hdr=1/HDR10' "$base.plane";then
    grep -Eq 'SIDEBAND.*3840 +2160' "$base.plane"
    grep -Eq '^decoded width=3840 height=2160 primaries=6 transfer=6 ' "$base.log"
fi
awk -v target="$seconds" '/^measure ms=/{split($2,a,"="); ms=a[2]} END{if(ms < target*1000-50)exit 8}' "$base.log"
