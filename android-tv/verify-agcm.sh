#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")"
export PATH="$PWD/deps/tools/bin:$PATH"
mkdir -p tests deps
if [[ ! -s deps/scenecheck.rgba ]];then
   ffmpeg -nostdin -hide_banner -loglevel error -threads 4 -i deps/episode.mp4 -vf 'fps=1/8,scale=112:64:flags=area,format=rgba' -frames:v 12 -f rawvideo -y deps/scenecheck.rgba
fi
if [[ ${1:-} == "device" ]];then
  : "${ANDROID_SERIAL:?Set your test TV}"
  if adb -s "$ANDROID_SERIAL" shell 'dumpsys media.resource_manager|grep -i "Name: .*video"' |grep -q 'Name:';then echo "TV busy";exit 1;fi
  bash install-media.sh scenecheck.rgba
  adb -s "$ANDROID_SERIAL" shell am instrument -w org.aulama.lab.hdrprobe/.ColorCases |tee tests/arm-accuracy.log
  grep -q 'INSTRUMENTATION_CODE: -1' tests/arm-accuracy.log
  adb -s "$ANDROID_SERIAL" exec-out run-as org.aulama.lab.hdrprobe cat files/colorcheck.raw >deps/actual-arm.raw
fi
clang -O3 -fno-math-errno -I. tests/agcm-check.c -o deps/ag-check
node tests/model-oracle.mjs 17 <deps/scenecheck.rgba >deps/js.raw
node tests/model-oracle.mjs 33 <deps/scenecheck.rgba >deps/js33.raw
deps/ag-check 17 1 <deps/scenecheck.rgba >deps/mac-cal.raw
python3 tests/agcm-eval.py
