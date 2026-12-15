#!/bin/bash
# Independent frame timing from the tested SurfaceView only. Keep just the
# relative timing summary, never any unrelated SurfaceFlinger layer contents.
set -euo pipefail
cd "$(dirname "$0")"
: "${ANDROID_SERIAL:?Select a test device}"
tv(){ adb -s "$ANDROID_SERIAL" "$@"; }
name=$1;sec=$2;shift 2
[[ "$name" =~ ^[a-z][a-z0-9_]+$ && "$sec" =~ ^[0-9]+$ && "$sec" -ge 8 && "$sec" -le 3900 && ! -e tests/$name.log ]]||exit 2
mkdir -p deps tests
base=deps/$name
mode=window;tunnel=0
for arg in "$@";do
    if [[ $arg == gles=1 ]];then mode=smart;tunnel=1;fi
done
bash measure.sh "$name" "$mode" "$sec" tunnel="$tunnel" clip=4 threads=2 model=9 "$@" >"$base-watch.log" 2>&1 &
monitor=$!
trap 'rm -f "$base-stamps.txt"' EXIT
: >"$base-stamps.txt"
layer=
start=$SECONDS
# During endurance tests collect a short independent timing sample.
# The EGL queue measures every frame for the entire test.
sample=$((sec+4));if ((sec>300));then sample=60;fi
while kill -0 "$monitor" 2>/dev/null && (( SECONDS-start < sample ));do
    sleep 1.4
    if [[ -z "$layer" ]];then
        layer=$(tv shell 'dumpsys SurfaceFlinger --list |grep -F "org.aulama.lab.hdrprobe" |grep -F "SurfaceView" |grep -v "Background"' |tr -d '\r' |
          awk '{if(!first)first=$0;if(/BLAST/ && !best)best=$0}END{if(best)print best;else if(first)print first}')||true
        [[ -n "$layer" && "$layer" != *"'"* ]]||{ layer=;continue; }
    fi
    tv shell "dumpsys SurfaceFlinger --latency '$layer'" 2>/dev/null |awk 'NF==3 && $2~/^[0-9]+$/ && $2>0 && $2<9e18 {print $2}' >>"$base-stamps.txt"||true
done
code=0;wait "$monitor"||code=$?
tail -10 "$base-watch.log"
python3 - "$base-stamps.txt" "$name" <<'PY'
from pathlib import Path
import json,sys
ts=sorted(set(map(int,Path(sys.argv[1]).read_text().split())))
if len(ts)<3:
    print('SurfaceFlinger latency unavailable')
else:
    steady=[v for v in ts if v>=ts[0]+2_000_000_000]
    if len(steady)>2:
        diff=sorted((b-a)/1e6 for a,b in zip(steady,steady[1:]))
        d={'actual_present_after_first_2s':len(steady),'observed_s':round((steady[-1]-steady[0])/1e9,3),
           'fps':round((len(steady)-1)*1e9/(steady[-1]-steady[0]),3),'largest_gap_ms':round(diff[-1],3),
           'p99_ms':round(diff[int((len(diff)-1)*.99)],3),'gaps_over_79ms':sum(x>79 for x in diff)}
        Path('tests/'+sys.argv[2]+'-present.json').write_text(json.dumps(d,indent=2)+'\n');print(d)
PY
exit "$code"
