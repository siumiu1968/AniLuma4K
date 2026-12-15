set -euo pipefail
test -n "${1:-}" || set -- bilinear bicubic lanczos tv
for model in "$@";do
 if [ "$model" = "tv" ];then
   files=(-framerate 24 -i 'deps/qa%d.jpg')
   filter="scale=3840:2160:flags=bicubic:in_color_matrix=bt601:out_color_matrix=bt709:in_range=full:out_range=tv,format=yuv420p"
 else
   files=(-f rawvideo -pix_fmt yuv420p -s 1920x1080 -framerate 24 -i deps/small.yuv)
   filter="scale=3840:2160:flags=$model:in_color_matrix=bt709:out_color_matrix=bt709:out_range=tv,format=yuv420p"
 fi
 echo "$model"
 ffmpeg -hide_banner -loglevel info -nostdin -y -f rawvideo -pix_fmt yuv420p -s 3840x2160 -framerate 24 -i deps/true.yuv "${files[@]}" -filter_complex "[0:v]split[rs][rp];[1:v]$filter,split[ds][dp];[ds][rs]ssim=stats_file=deps/$model.ssim[s];[dp][rp]psnr=stats_file=deps/$model.psnr[p]" -map '[s]' -map '[p]' -f null - 2>&1|grep -E 'SSIM Y|PSNR y'
 test "$(wc -l <deps/$model.ssim)" -eq 12
done
