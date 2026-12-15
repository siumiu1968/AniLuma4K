#!/bin/bash
# Match the length of a 1024-frame 24000/1001 loop to 2002 whole AAC blocks.
set -euo pipefail
cd "$(dirname "$0")"
src=deps/sr709.mp4
ffmpeg -v error -nostdin -y -i "$src" -vf "settb=1/24000,setpts=N*1001" -r 24000/1001 -fps_mode cfr -frames:v 1024 -an -c:v libx264 -preset veryfast -crf 17 -threads 6 -x264-params keyint=48:min-keyint=48:scenecut=0:bframes=3:colorprim=bt709:transfer=bt709:colormatrix=bt709 -color_primaries bt709 -colorspace bt709 -color_trc bt709 -movflags faststart deps/film2398.mp4
ffmpeg -v error -nostdin -y -i deps/episodeclock.m4a -af "asetrate=47952,aresample=48000,apad,atrim=end_sample=2050048" -c:a aac -b:a 144k deps/aac2398.m4a
ffmpeg -v error -nostdin -y -ss 0.00001 -i deps/aac2398.m4a -c:a copy -frames:a 2002 -use_editlist 0 deps/film2398.m4a
python3 - <<'PY'
import subprocess as s,json,pathlib,hashlib
data=[]
for file,n in [('deps/film2398.mp4',1024),('deps/film2398.m4a',2002)]:
 j=json.loads(s.check_output(['ffprobe','-v','error','-select_streams','0','-show_entries','stream=duration,width,height,codec_name,profile,pix_fmt,nb_frames,color_transfer,color_range,color_primaries,r_frame_rate,time_base,sample_rate,channels,start_time','-of','json',file]))['streams'][0]
 j['sha256']=hashlib.sha256(pathlib.Path(file).read_bytes()).hexdigest()
 assert int(j['nb_frames'])==n and abs(float(j['duration'])-1024*1001/24000)<.00002 and float(j['start_time'])==0,j
 if n==1024:assert j['r_frame_rate']=='24000/1001' and j['color_transfer']=='bt709'
 data.append(j)
print(data)
pathlib.Path('tests/fractional-timing.json').write_text(json.dumps(data,indent=2)+'\n')
PY
