set -euo pipefail
: "${ANDROID_SERIAL:?Set ANDROID_SERIAL to the TV being tested}"
for i in {0..11};do
    adb -s "$ANDROID_SERIAL" exec-out run-as org.aulama.lab.hdrprobe cat "files/qa$i.jpg" >"deps/qa$i.jpg"
    test "$(ffprobe -v error -select_streams v:0 -show_entries stream=width,height -of csv=p=0 "deps/qa$i.jpg")" = '3840,2160'
done
bash score.sh tv
