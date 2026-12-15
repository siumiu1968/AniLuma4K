set -euo pipefail
mkdir -p deps
# Media from Blender Foundation. Only local QA, no input videos in the build.
if [ ! -s deps/spring.mp4 ];then
    curl -fLsS --max-time 180 --retry 1 --max-filesize 111000000 https://video.blender.org/object-storage/web_videos/3d95fb3d-c866-42c8-9db1-fe82f48ccb95-804.mp4 -o deps/spring.mp4
fi
ffmpeg -v error -nostdin -y -ss 195 -i deps/spring.mp4 -t 75 -vf 'pad=1920:1080:0:138:color=black,setsar=1,format=yuv420p' -c:v libx264 -threads 5 -crf 15 -preset veryfast -bf 0 -g 48 -an -color_primaries bt709 -colorspace bt709 -color_trc bt709 -movflags faststart deps/active.mp4
ffmpeg -v error -y -nostdin -ss 195 -i deps/spring.mp4 -map 0:a:0 -ar 48000 -ac 2 -t 75 -c:a aac -b:a 160k deps/real.m4a
if [ ! -s deps/part.mp4 ];then
    curl -fsSL --max-time 180 --retry 1 --max-filesize 55000000 -r 0-50331647 https://distribution.bbb3d.renderfarming.net/video/mp4/bbb_sunflower_2160p_30fps_normal.mp4 -o deps/part.mp4
fi
ffmpeg -hide_banner -v error -nostdin -y -ss 9 -i deps/part.mp4 -vf "fps=24,scale=1920:1080:flags=lanczos,format=yuv420p" -c:v libx264 -preset fast -crf 17 -x264-params keyint=48:min-keyint=48:scenecut=0:bframes=3 -threads 6 -frames:v 768 -an -color_primaries bt709 -color_trc bt709 -colorspace bt709 -movflags faststart deps/dense.mp4
ffmpeg -nostdin -v error -y -ss 9 -i deps/part.mp4 -map 0:a:0 -t 32 -ac 2 -ar 48000 -c:a aac -b:a 160k deps/dense.m4a
