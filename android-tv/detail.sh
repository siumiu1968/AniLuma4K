set -euo pipefail
cc -std=c11 -O3 detail.c -lm -o deps/detail
frames=12;raw=deps/true.yuv;source=(-f rawvideo -pix_fmt yuv420p -s 1920x1080 -framerate 24 -i deps/small.yuv)
if [ -n "${ART:-}" ]; then
  raw=deps/art-ref.yuv; frames=1; source=(-i assets/scene.mp4)
  ffmpeg -nostdin -v error -y -i deps/reel.png -vf "crop=3840:2160:0:0,scale=3840:2160:flags=bicubic:out_color_matrix=bt709:out_range=tv,format=yuv420p" -frames:v 1 -f rawvideo "$raw"
fi
for model in neighbor bilinear bicubic lanczos tv;do
 if [ "$model" = "tv" ];then
   files=(-framerate 24 -i 'deps/qa%d.jpg')
   if [ -n "${ART:-}" ];then files=(-i "$ART");fi
   filter="scale=3840:2160:flags=bicubic:in_color_matrix=bt601:out_color_matrix=bt709:in_range=full:out_range=tv,format=yuv420p"
 else
   files=("${source[@]}")
   filter="scale=3840:2160:flags=$model:in_color_matrix=bt709:out_color_matrix=bt709:out_range=tv,format=yuv420p"
 fi
 printf '%-10s' "$model"
 ffmpeg -hide_banner -loglevel error -nostdin "${files[@]}" -vf "$filter" -an -frames:v "$frames" -f rawvideo - |deps/detail "$raw" "$frames"
done
