set -eu
select="select='eq(mod(n,61),16)'"
ffmpeg -v error -nostdin -y -ss 9 -i deps/part.mp4 -vf "fps=24,$select,setpts=N/(24*TB)" -frames:v 12 -pix_fmt yuv420p -c:v rawvideo -threads 2 -an -f rawvideo deps/true.yuv
ffmpeg -v error -nostdin -y -i deps/dense.mp4 -vf "$select,setpts=N/(24*TB)" -frames:v 12 -pix_fmt yuv420p -c:v rawvideo -threads 2 -an -f rawvideo deps/small.yuv
wc -c deps/{true,small}.yuv
