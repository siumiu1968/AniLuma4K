#!/bin/bash
set -euo pipefail
: "${ANDROID_SERIAL:?Select your test TV}"
tv(){ adb -s "$ANDROID_SERIAL" "$@"; }
pkg=org.aulama.lab.hdrprobe
if [[ "${1:-}" == "upload" ]];then
    test "$(wc -c <deps/small.yuv |tr -d ' ')" = 37324800
    tv shell "run-as $pkg mkdir -p files"
    tv shell -T "run-as $pkg tee files/small.yuv >/dev/null" <deps/small.yuv
    test "$(shasum -a 256 deps/small.yuv|cut -d' ' -f1)" = "$(tv shell "run-as $pkg sha256sum files/small.yuv"|cut -d' ' -f1)"
    echo verified
    exit 0
fi
for val in "${MODEL:-9}" "${HYBRID:-1}" "${QUALITY:-90}" "${GAIN:-0}";do [[ "$val" =~ ^[0-9]+$ ]]||exit 2;done
out=$(tv shell am instrument -w -e model "${MODEL:-9}" -e hybrid "${HYBRID:-1}" -e q "${QUALITY:-90}" -e gain "${GAIN:-0}" "$pkg/.Fixtures")
printf '%s\n' "$out"
grep -q 'scored=12' <<<"$out"
bash collect.sh
bash detail.sh
