set -eu
mkdir -p assets
for w in 1920 3840; do
 h=$((w*9/16))
 ffmpeg -v error -nostdin -y -f lavfi -i "color=0x182643:s=${w}x${h}:r=24,drawgrid=w=192:h=192:t=1:color=white@0.45,drawbox=x=40:y=40:w=iw-80:h=ih-80:t=2:color=0x009Fc5@0.75" -f lavfi -i "color=0x65d6ca:size=180x180:r=24" -filter_complex '[0:v][1:v]overlay=x=(W-w)*0.5*(1-cos(1.570796327*t)):y=(H-h)/2,format=yuv420p' -frames:v 96 -c:v libx265 -preset ultrafast -crf 16 -x265-params "pools=3:log-level=error:keyint=24:bframes=0:repeat-headers=1" -tag:v hvc1 -colorspace bt709 -color_primaries bt709 -color_trc bt709 "assets/ref$w.mp4"
 ffmpeg -v error -nostdin -y -i "assets/ref$w.mp4" -vf "select=not(mod(n\,8)),format=yuvj420p" -fps_mode vfr -c:v mjpeg -q:v 3 -huffman default -start_number 0 "assets/ref${w}-%02d.jpg"
done
du -sh assets
