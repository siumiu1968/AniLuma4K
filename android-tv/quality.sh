set -eu
for f in "$@"; do
  if [ "$f" = "bilinear" ] || [ "$f" = "bicubic" ] || [ "$f" = "lanczos" ]; then
     i=assets/scene.mp4; filter="[1:v]trim=end_frame=1,scale=3840:2160:flags=$f:in_color_matrix=bt709:out_color_matrix=bt709:out_range=tv,format=yuv420p[d]"
  else
     i="$f"; filter="[1:v]trim=end_frame=1,scale=3840:2160:flags=bicubic:in_color_matrix=bt601:out_color_matrix=bt709:in_range=full:out_range=tv,format=yuv420p[d]"
  fi
  echo "$f"
  ffmpeg -hide_banner -loglevel info -nostdin -i deps/reel.png -i "$i" -filter_complex "[0:v]trim=end_frame=1,crop=3840:2160:0:0,scale=3840:2160:flags=bicubic:out_color_matrix=bt709:out_range=tv,format=yuv420p[r];$filter;[r]split[rs][rp];[d]split[ds][dp];[ds][rs]ssim[s];[dp][rp]psnr[p]" -map '[s]' -map '[p]' -frames:v:0 1 -frames:v:1 1 -f null - 2>&1|grep -E 'SSIM Y|PSNR y'|tail -2
done
