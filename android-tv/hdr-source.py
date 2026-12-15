"""Prepare only the official clear Apple streaming *test* renditions locally.
No media is distributed with the lab. Verify media, clocks and colour before use.
"""
import re,subprocess,json,hashlib,tempfile,sys
from pathlib import Path
from urllib.parse import urljoin,urlsplit
D=Path('deps')
D.mkdir(exist_ok=True)
ROOT='https://devstreaming-cdn.apple.com/videos/streaming/examples/adv_dv_atmos/'
import concurrent.futures, time
def read(url, limit):
    assert url.startswith(ROOT) and '..' not in url and not urlsplit(url).query
    def part(off,until):
        for retry in range(4):
            with tempfile.TemporaryDirectory(dir=D) as tmp:
                hd=Path(tmp)/'response'
                body=Path(tmp)/'body'
                cmd=['curl','-fsS','--connect-timeout','8','--max-time','42','--max-filesize',str(limit),'-D',str(hd),'-o',str(body)]
                if until is not None: cmd+=['-r',str(off)+'-'+str(until)]
                stat=subprocess.run(cmd+[url],stderr=subprocess.PIPE)
                if stat.returncode==0 and body.exists():
                    h=hd.read_text('latin-1')
                    b=body.read_bytes()
                    if not b or len(b)>limit: raise ValueError('size exceeds bounds')
                    cr=re.search(r'(?i)Content-Range: bytes (\d+)-(\d+)/(\d+)',h)
                    if cr:
                        begin,last,total=map(int,cr.groups())
                        if begin==off and last==min(until,total-1) and len(b)==last-off+1 and total<=limit:
                            return b,total
                    elif off==0 and (' 200 ' in h or ' 200\n' in h):
                        sz=re.findall(r'(?i)Content-Length: (\d+)',h)
                        if (sz and int(sz[-1])==len(b)) or (not sz and b.startswith(b'#EXTM3U')):return b,len(b)
                time.sleep(1+retry)
        raise IOError('incomplete test fragment at '+str(off))
    chunk=512*1024
    first,size=part(0,chunk-1 if url.endswith('.m4s') else None)
    if len(first)==size:return first
    if size>limit:raise ValueError('size')
    chunks=range(len(first),size,chunk)
    with concurrent.futures.ThreadPoolExecutor(max_workers=3) as pool:
        parts=pool.map(lambda start:part(start,min(size-1,start+chunk-1))[0],chunks)
        b=first+b''.join(parts)
    assert len(b)==size
    return b
def playlist(url):
    data=read(url,2000000).decode('utf-8')
    if not data.startswith('#EXTM3U') or '#EXT-X-KEY' in data or '#EXT-X-SESSION-KEY' in data: raise ValueError('expected clear reference media')
    return data
def fetch(path,tag):
    url=urljoin(ROOT,path)
    document=playlist(url)
    init=re.search(r'#EXT-X-MAP:URI="([^"]+)"',document)[1]
    parts=[init]+[v.strip() for v in document.splitlines() if v.strip() and not v.startswith('#')]
    assert 1<len(parts)<=34 and '#EXT-X-ENDLIST' in document
    dest=D/('test-'+tag+'.mp4')
    with dest.open('wb') as f:
        for n,p in enumerate(parts):
            # Reuse complete parts only after validated HTTP range responses.
            path=D/('part-'+tag+'-'+str(n)+'-'+hashlib.sha256(url.encode()).hexdigest()[:12])
            if not path.exists():
                b=read(urljoin(url,p),30000000)
                path.with_suffix('.partial').write_bytes(b)
                path.with_suffix('.partial').replace(path)
            b=path.read_bytes()
            if f.tell()+len(b)>300000000: raise ValueError('test sample larger than expected')
            f.write(b)
            print(tag,n,len(parts),f.tell(),flush=True)
    return dest
def probe(file):
    return json.loads(subprocess.check_output(['ffprobe','-v','error','-show_streams','-show_packets','-show_entries','packet=pts_time,dts_time,duration_time,size,flags:stream=codec_name,profile,width,height,color_space,color_transfer,color_primaries,pix_fmt,r_frame_rate,nb_frames,duration,channels,sample_rate','-of','json',str(file)]))
def ff(*args):
    subprocess.run(['ffmpeg','-nostdin','-v','error','-y',*map(str,args)],check=True)
m=playlist(ROOT+'main.m3u8')
v=re.findall(r'#EXT-X-STREAM-INF:.*VIDEO-RANGE=PQ,CODECS="hvc1.*RESOLUTION=3840.*AUDIO="aaclc-48-160".*\n([^\n]+)',m)
a=re.findall(r'#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aaclc-48-160".*?URI="(.*?)"',m)
if '--1080p' in sys.argv:
    # Same clear test material and exact cadence with an HD HDR10 base layer.
    h=re.findall(r'#EXT-X-STREAM-INF:.*VIDEO-RANGE=PQ,CODECS="hvc1.*RESOLUTION=1920x1080.*AUDIO="aaclc-48-160".*\n([^\n]+)',m)
    hd=fetch(h[-1].strip(),'hdr1080')
    out=D/'hdr1080.mp4'
    ff('-i',hd,'-an','-map','0:v:0','-c:v','copy','-tag:v','hvc1','-movflags','faststart',out)
    hi=probe(out)
    hstream=hi['streams'][0]
    assert len(hi['packets'])==2360 and hstream['width']==1920 and hstream['height']==1080 and hstream['color_transfer']=='smpte2084' and hstream['pix_fmt']=='yuv420p10le'
    meta={'origin':'https://developer.apple.com/streaming/examples/advanced-stream-dv-atmos.html','video':hstream,'sha256':hashlib.sha256(out.read_bytes()).hexdigest()}
    base=probe(D/'hdrfilm.mp4')
    times=lambda d: sorted(float(p['pts_time']) for p in d['packets'])
    assert len(base['packets'])==len(hi['packets']) and max(abs(v-w) for v,w in zip(times(base),times(hi)))<.0001
    Path('tests/hdr1080.json').write_text(json.dumps(meta,indent=2)+'\n')
    sys.exit(0)
video=fetch(v[-1].strip(),'video')
audio=fetch(a[0],'audio')
vp=D/'hdrfilm.mp4'
ap=D/'hdrfilm.m4a'
ff('-i',video,'-an','-map','0:v:0','-c:v','copy','-tag:v','hvc1','-movflags','faststart',vp)
v=probe(vp)
s=v['streams'][0]
assert (s['width'],s['height'],s['profile'],s['pix_fmt'],s['color_transfer'],s['color_primaries'],s['color_space'])==(3840,2160,'Main 10','yuv420p10le','smpte2084','bt2020','bt2020nc'),s
assert s['r_frame_rate']=='24000/1001' and int(s['nb_frames'])==len(v['packets'])
times=sorted(float(p['pts_time']) for p in v['packets'])
assert max(abs(t-times[0]-i*1001/24000) for i,t in enumerate(times))<.0001
# The Apple HLS packager writes a data track with an earlier start PTS.
# Compare only video and audio and preserve their original relative offsets.
def startime(file,stream):
    return float(subprocess.check_output(['ffprobe','-v','error','-select_streams',stream,'-show_entries','stream=start_time','-of','csv=p=0',str(file)]))
offset=round((startime(video,'v:0')-startime(audio,'a:0'))*48000)
assert 0<=offset<48000

n=len(times)*2002
aac=(n+1023)//1024
ff('-i',audio,'-map','0:a:0','-vn','-af',f'atrim=start_sample={offset},asetpts=N/SR/TB,apad=whole_len={n},atrim=end_sample={n}', '-ac','2','-ar','48000','-c:a','aac','-b:a','160k',D/'aac-full.m4a')
ff('-ss','0.00001','-i',D/'aac-full.m4a','-map','0:a:0','-vn','-c:a','copy','-frames:a',aac,'-use_editlist','0','-movflags','faststart',ap)
au=probe(ap)
assert len(au['packets'])==aac and au['streams'][0]['sample_rate']=='48000' and au['streams'][0]['channels']==2
report={'origin':'https://developer.apple.com/streaming/examples/advanced-stream-dv-atmos.html','video':s,'audio':au['streams'][0], 'audio_offset_samples':offset,'samples_per_loop':n,'aac_packets_per_loop':aac,'trim_end_samples':aac*1024-n,'frame_max':max(int(p['size']) for p in v['packets']),'first_dts':v['packets'][0]['dts_time'],'sha256':{f.name:hashlib.sha256(f.read_bytes()).hexdigest() for f in (vp,ap)}}
Path('tests').mkdir(exist_ok=True)
Path('tests/hdr-timing.json').write_text(json.dumps(report,indent=2)+'\n')
print(report)
