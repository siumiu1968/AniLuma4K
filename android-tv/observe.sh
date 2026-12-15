#!/bin/bash
# Resume collection for a running experiment. Observing the private journal
# must never restart the player or touch the settings on this or any other TV.
set -euo pipefail
cd "$(dirname "$0")"
: "${ANDROID_SERIAL:?select a test TV}"
tv(){ adb -s "$ANDROID_SERIAL" "$@"; }
name=$1
[[ $name =~ ^[a-z][a-z0-9_]+$ ]]||exit 4
base="tests/$name";pkg=org.aulama.lab.hdrprobe
target=$(awk 'NR==1{print $2}' "$base.args")
[[ $target =~ ^[0-9]+$ && $target -le 10800 ]]||exit 4
last=$(awk '/^(measure|windowStats) ms=/{split($2,a,"=");x=int(a[2]/1000)}END{print x+0}' "$base.log")
end=$((SECONDS + target - last + 105))
errors=0
while [[ $SECONDS -le $end ]];do
  if tv exec-out run-as "$pkg" cat files/trial.txt >"$base.partial" 2>/dev/null && grep -q "^begin mode=.*run=$target " "$base.partial";then
    if [[ $(wc -c <"$base.partial") -ge $(wc -c <"$base.log") ]];then
      mv "$base.partial" "$base.log"
    fi
    if grep -q '^exit mode=' "$base.log";then break;fi
    last=$(awk '/^(measure|windowStats) ms=/{split($2,a,"=");x=int(a[2]/1000)}END{print x+0}' "$base.log")
    if [[ $((target-last)) -gt 32 ]];then
      if tv shell 'date +%s;dumpsys thermalservice|grep -E "Thermal Status|Temperature.*(rtk-thermal|soc_max)"|head -3;dumpsys SurfaceFlinger |grep -E "rel .* (SIDEBAND|DEVICE|CLIENT) .*3840 +2160" |head -1 | cut -c1-110' >"$base.tpart" 2>/dev/null;then
        if grep -q '^Thermal Status: ' "$base.tpart";then cat "$base.tpart" >>"$base.samples";fi
        rm -f "$base.tpart"
      fi
      sleep 30
    else sleep 2;fi
    errors=0
  else
    errors=$((errors+1))
    printf 'journal access retry %d\n' "$errors"
    if [[ $errors -gt 12 ]];then exit 9;fi
    if [[ "$ANDROID_SERIAL" == *:* ]];then adb connect "$ANDROID_SERIAL" >/dev/null 2>&1||true;fi
    sleep 4
  fi
done
tail -8 "$base.log"
grep -q '^exit mode=' "$base.log"
if grep -E '^failure |^stop thermal|^overload stop|^exit cause=' "$base.log";then exit 7;fi
awk -v target="$target" '/^(measure|windowStats) ms=/{split($2,a,"="); ms=a[2]} END{if(ms < target*1000-50){print "ended early", ms, "ms";exit 8}}' "$base.log"
