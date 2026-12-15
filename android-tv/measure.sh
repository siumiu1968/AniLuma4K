#!/bin/bash
# One finite run. Exit if the test device is busy. No display-setting changes.
set -euo pipefail
cd "$(dirname "$0")"
: "${ANDROID_SERIAL:?Set your test device}"
tv(){ adb -s "$ANDROID_SERIAL" "$@"; }
package=org.aulama.lab.hdrprobe
name=$1; mode=$2; duration=$3
shift 3
# The image comparison scripts can target the private queue. Never fall
# through to an activity when a screen-off test was requested.
if [[ ${OFFSCREEN:-0} != 0 ]];then
    [[ $OFFSCREEN == 1 && $mode == window ]] || exit 2
    filtered=()
    for param in "$@";do
        case "$param" in av=0|tunnel=0) continue;; esac
        filtered+=("$param")
    done
    exec bash silent.sh "$name" "$duration" "${filtered[@]}"
fi
[[ $name =~ ^[a-z][a-z0-9_]*$ && $duration =~ ^[0-9]+$ && $mode =~ ^[a-z]+$ && $duration -le 10800 && $duration -ge 3 ]] ||exit 2
mkdir -p tests
base=tests/$name
[[ ! -f $base.log ]] || { echo 'unique run name required';exit 1; }
args=(--es test "$mode" --ei seconds "$duration" --ei fixed 0)
for opt in "$@"; do
    [[ $opt =~ ^([A-Za-z0-9_]+)=(-?[0-9]+)$ ]] || exit 3
    args+=(--ei "${BASH_REMATCH[1]}" "${BASH_REMATCH[2]}")
done
flags=$(tv shell 'dumpsys media.resource_manager|grep -i "Name: .*video" |head -3;dumpsys power |grep "mWakefulness=" |head -1;dumpsys thermalservice|grep "Thermal Status"')
printf '%s\n' "$flags"
if [[ "$flags" == *Name:* ]];then
    . ./idle.sh
    launcher_only || { echo "another video client is active";exit 4; }
fi
if [[ "$flags" != *mWakefulness=Awake* || "$flags" != *"Thermal Status: 0"* ]];then echo "busy or not ready";exit 4;fi
if tv shell 'dumpsys activity activities|grep topResumedActivity' |grep -q "$package";then echo 'probe already active';exit 5;fi
since=$(tv shell date '+%m-%d\ %H:%M:%S.000'|tr -d '\r')
[[ $since =~ ^[0-9][0-9]-[0-9][0-9]\ [0-9][0-9]:[0-9][0-9]:[0-9][0-9]\.000$ ]]||{ echo "clock: $since";exit 6; }
printf '%s\n' "$mode $duration $*" >"$base.args"
tv shell 'getprop ro.product.model' | tr -d '\r' | head -1 >"$base.device"
tv shell am start -S -n "$package/.Probe" "${args[@]}"
read_trial(){
    tv exec-out run-as "$package" cat files/trial.txt >"$base.partial"
    if grep -q "^begin mode=$mode .*run=$duration " "$base.partial";then mv "$base.partial" "$base.log";else echo "not this trial" >&2;exit 5;fi
}
get_layer(){
    {
    tv shell "logcat -d -T '$since' -s C2Sideband:I SidebandComposer:D VideoScalerTvService:D VideoClient:I | grep -Ei 'vsc-update:|update region: .*in=|post media-info: |Configure tunneled mode: |input region|tv-region.*hdr=|set hdr|hdr mode|hdr type' |head -20" |sed -E 's/, sync-id=.*$//;s/ layerId=.*$//;s/, vscPort=.*$//'
    tv shell 'wm size; dumpsys SurfaceFlinger |grep -Ei "rel .* (SIDEBAND|DEVICE|CLIENT) |displayFrame=\[0 0 3840 2160\].*sourceCrop=.*3840|dataspace=(BT2020|BT2100)|HDR.*layer count|hdr metadata types=[[:digit:]]*[1-9]|HDR output" |sed -n "1,19p" |cut -c1-206; dumpsys thermalservice|grep -E "Thermal Status|Temperature\{.*rtk-thermal"|head -4'
    if [[ $mode == window || $mode == smart ]];then
        tv shell 'dumpsys display |grep -E "mHdrConversionMode=|mHdrLayerInfo=|mUserDisabledHdrTypes=|mIsHdrLayerPresent="|cut -c1-162'
        tv shell 'dumpsys SurfaceFlinger |grep -Ei "rel .*(SIDEBAND|DEVICE|CLIENT).*3840|dataspace=.*(2084|2020|2100|HLG)|[[:space:]]hdr metadata types=[1-9]|HdrLayerInfo|HDR output|displaySpace=ProjectionSpace" |sed -n "1,15p" |cut -c1-160'
        tv shell 'dumpsys SurfaceFlinger |grep -E "displayFrame=\[0 0 3840 2160\]|forceClientComposition=|composition type=|dataspace=(BT2020|BT2100)|hdr metadata types=[1-9]|HdrLayerInfo|HDR output|mode=ColorMode|colorMode=|layerStackSpace=|framebufferSpace=|orientedDisplaySpace=|^GLES:"|head -23|cut -c1-195'
    fi
    if [[ $mode == direct ]];then
        tv shell 'dumpsys SurfaceFlinger |grep -Ei "AniHDR|HdrLayerInfo|dataspace.*(st2084|hlg|BT2020|BT2100)|hdr metadata types=[[:digit:]]*[1-9]|wideColor|default dataspaces|color mode|colorMode=NATIVE|composition.*(device|client)|displayFrame=.*sourceCrop=.*3840" |sed -n "1,30p" |cut -c1-260'
        tv shell "logcat -d -T '$since' -s SurfaceFlinger:W gralloc4:W gralloc:W |grep -Ei 'dataspace|buffer|format|[hH][dD][rR]' |head -8 |cut -c1-240"
    fi
    } >"$base.plane"
}

if [[ $mode == link ]];then sleep 8;elif [[ $duration -gt 10 ]];then sleep 5;else sleep 3;fi
read_trial
if [[ $mode != caps ]] && ! grep -q '^exit mode=' "$base.log";then get_layer;fi
if [[ $duration -gt 100 ]];then exec bash observe.sh "$name";fi
deadline=$((SECONDS+duration+25))
while ! grep -q '^exit mode=' "$base.log" && [[ $SECONDS -lt $deadline ]];do
    sleep 2
    read_trial
    if ! tv shell pidof "$package" >/dev/null;then break;fi
done
tail -9 "$base.log"
grep -q '^exit mode=' "$base.log"
if grep -E '^failure |^stop thermal|^overload stop' "$base.log";then exit 7;fi
if [[ "$mode" == smart || "$mode" == live || "$mode" == hevc || "$mode" == motion ]];then
   awk -v target="$duration" '/^(measure|windowStats) ms=/{split($2,a,"="); ms=a[2]} END{if(ms < target*1000-50){print "ended early", ms, "ms";exit 8}}' "$base.log"
fi
