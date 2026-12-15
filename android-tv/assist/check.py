"""Smoke test the private debug stream. Use no network ports."""
from pathlib import Path
from struct import unpack
import sys, subprocess, json, hashlib
src=sys.stdin.buffer
def read(n):
    data=src.read(n)
    assert len(data)==n
    return data
def uint():return unpack('>I',read(4))[0]
tag=uint()
assert tag&~3==0x41344b50
den=1000+(tag&1)
sdr=bool(tag&2)
csd=read(uint());assert csd.startswith(b'\0\0\0\1')
video=Path('deps/stream.h265')
a=0;key=0;size=0;largest=0;count=int(sys.argv[1])
with video.open('wb') as dest:
    for i in range(count):
        assert uint()==i
        k=uint();assert k in (0,1)
        key+=k
        n=uint();assert 8<n<=2<<20
        largest=max(largest,n);size+=n
        sample=read(n)
        if k: assert sample.startswith(csd)
        dest.write(sample)
        while a<(i+1)*2*den//1024:
            b=uint();assert 0<b<=4096
            read(b);a+=1
assert src.read(1)==b''
info=json.loads(subprocess.check_output(['ffprobe','-v','error','-select_streams','0','-count_frames','-show_entries','stream=codec_name,profile,width,height,nb_read_frames,color_transfer,color_range,color_space,color_primaries,pix_fmt','-of','json',str(video)]))['streams'][0]
expected=('bt709',)*3 if sdr else ('smpte2084','bt2020nc','bt2020')
assert (info['color_transfer'],info['color_space'],info['color_primaries'])==expected
assert info['profile']=='Main 10' and info['pix_fmt']=='yuv420p10le' and info['color_range']=='tv'
assert info['width']==3840 and info['height']==2160 and int(info['nb_read_frames'])==count
info.update(dict(clock_den=den,keyframes=key,aac=a,largest_au=largest,total_video=size,config_sha256=hashlib.sha256(csd).hexdigest()))
print(json.dumps(info,indent=2))
