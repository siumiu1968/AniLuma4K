#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")"
test -s deps/spring.mp4 && test -s deps/dense.mp4 && test -s deps/dense.m4a
# 32 s of dense moving foliage, 416 s of animation. 448 s = 10752 frames
# = 21000 AAC packets at 48 kHz, so both clocks wrap at the same boundary.
ffmpeg -nostdin -v error -y -i deps/dense.mp4 -ss 14 -i deps/spring.mp4 -filter_complex "[0:v]trim=end_frame=768,settb=1/24,setpts=N,setsar=1[a];[1:v]trim=end_frame=9984,settb=1/24,setpts=N,pad=1920:1080:0:138:color=black,setsar=1[b];[a][b]concat=n=2:v=1:a=0,fps=24,format=yuv420p[v]" -map '[v]' -an -frames:v 10752 -c:v libx264 -preset veryfast -threads 6 -crf 17 -x264-params keyint=48:min-keyint=48:scenecut=0:bframes=3 -color_primaries bt709 -colorspace bt709 -color_trc bt709 -movflags faststart deps/episode.mp4
ffmpeg -nostdin -v error -y -i deps/dense.m4a -ss 14 -i deps/spring.mp4 -filter_complex "[0:a]aresample=48000,aformat=channel_layouts=stereo,atrim=end_sample=1536000,asetpts=N/SR/TB[a];[1:a]aresample=48000,aformat=channel_layouts=stereo,atrim=end_sample=19968000,asetpts=N/SR/TB[b];[a][b]concat=n=2:v=0:a=1[o]" -map '[o]' -vn -ar 48000 -ac 2 -c:a aac -b:a 160k -t 448 -movflags faststart deps/episode.m4a
# Drop the single AAC encoder priming packet from this repeating clock fixture.
ffmpeg -nostdin -v error -y -ss 0.00001 -i deps/episode.m4a -map 0:a -c:a copy -use_editlist 0 -frames:a 21000 -movflags faststart deps/episodeclock.m4a
test "$(ffprobe -v error -show_entries stream=nb_frames -of csv=p=0 deps/episodeclock.m4a)" = 21000
for f in deps/episode.mp4 deps/episodeclock.m4a; do ffprobe -v error -show_entries stream=codec_type,width,height,avg_frame_rate,sample_rate,duration,color_transfer,color_space,pix_fmt,nb_frames,channels -of compact "$f";done
