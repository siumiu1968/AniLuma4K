set -euo pipefail
# Supply a 4096 x 2160 still to repeat the synthetic pan with your own material.
mkdir -p deps assets
if [[ -n "${TEST_STILL:-}" ]];then
    test "$(ffprobe -v error -select_streams v:0 -show_entries stream=width,height -of csv=p=0 "$TEST_STILL")" = '4096,2160'
    ffmpeg -v error -y -i "$TEST_STILL" -frames:v 1 deps/reel.png
else
    ffmpeg -v error -y -f lavfi -i 'testsrc2=s=4096x2160:rate=24' -frames:v 1 deps/reel.png
fi
ffmpeg -loglevel error -y -loop 1 -framerate 24 -i deps/reel.png -vf "crop=3840:2160:'128-128*cos(n*PI/72)':0,scale=1920:1080:flags=lanczos:out_color_matrix=bt709,format=yuv420p" -color_primaries bt709 -colorspace bt709 -color_trc bt709 -c:v libx264 -preset veryfast -crf 16 -threads 5 -frames:v 144 -g 24 -bf 0 assets/scene.mp4
ffmpeg -v error -y -i assets/scene.mp4 -frames:v 1 -vf 'scale=3840:2160:flags=bicubic,format=yuvj420p' -c:v mjpeg -q:v 2 assets/bench.jpg
