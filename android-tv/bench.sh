#!/bin/bash
# Headless HDR render only, outside a playback benchmark.
set -euo pipefail
cd "$(dirname "$0")"
: "${ANDROID_SERIAL:?Set your test device}"
tv(){ adb -s "$ANDROID_SERIAL" "$@"; }
pkg=org.aulama.lab.hdrprobe
name=$1;shift
[[ $name =~ ^[a-z][a-z0-9_]+$ && ! -e tests/$name.log ]] || exit 1
state=$(tv shell 'dumpsys media.resource_manager|grep -i "Name: .*video" |head -3;dumpsys power |grep "mWakefulness=" |head -1;dumpsys thermalservice|grep "Thermal Status";dumpsys activity activities |grep topResumedActivity |grep org.aulama.lab.hdrprobe || true')
if [[ "$state" == *Name:* ]];then
    . ./idle.sh
    launcher_only || { echo "another video client is active";exit 4; }
fi
if [[ "$state" == *"$pkg"* || "$state" != *mWakefulness=Awake* || "$state" != *"Thermal Status: 0"* ]];then echo "busy or not ready";exit 4;fi
args=()
for flag in "$@";do
  [[ $flag =~ ^(frames|cube|period|twotap|workers|qp|encode|save|quad|pattern|work|speed|precise|blend)=([0-9]+)$ ]] ||exit 1
  args+=(-e "${BASH_REMATCH[1]}" "${BASH_REMATCH[2]}")
done
echo "$*" >"tests/$name.args"
tv shell am instrument -w "${args[@]}" "$pkg/.RenderCases" | tee "tests/$name.run"
tv exec-out run-as "$pkg" cat files/render.txt >"tests/$name.log"
tail -10 "tests/$name.log"
if [[ " $* " == *' save=1 '* ]];then
   grep -q '^frames=' "tests/$name.log"
   tv exec-out run-as "$pkg" cat files/gpu10.yuv >"deps/$name.yuv"
   [[ $(wc -c <"deps/$name.yuv") -eq 24883200 ]]
fi
if [[ " $* " == *' encode=1 '* ]];then
   grep -q '^HEVC output count=' "tests/$name.log"
   tv exec-out run-as "$pkg" cat files/hdrscene.mp4 >"deps/$name.mp4"
   ffprobe -v error -read_intervals '%+#1' -show_entries frame=width,height,color_space,color_primaries,color_transfer,pix_fmt,side_data_list:stream=profile,codec_name,nb_frames,avg_frame_rate,extradata_size -show_frames -of json "deps/$name.mp4" >"tests/$name-info.json"
   ffmpeg -xerror -v error -nostdin -i "deps/$name.mp4" -f null -
fi
grep -q 'INSTRUMENTATION_CODE: -1' "tests/$name.run"
