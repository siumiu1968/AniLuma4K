#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")"
# The controlled SDR fixture uses BT.709 limited-range by design. Ensure
# that the H.264 VUI as well as the MP4 track declares that. Do not use this
# step on unknown files or on native HDR.
ffmpeg -nostdin -v error -y -i deps/episode.mp4 -an -map 0:v:0 -c copy -bsf:v h264_metadata=video_full_range_flag=0:colour_primaries=1:transfer_characteristics=1:matrix_coefficients=1 -color_primaries bt709 -colorspace bt709 -color_trc bt709 -movflags +faststart+write_colr deps/sr709.mp4
ffprobe -v error -show_entries stream=color_range,pix_fmt,color_space,color_primaries,color_transfer,duration,nb_frames -of compact deps/sr709.mp4
