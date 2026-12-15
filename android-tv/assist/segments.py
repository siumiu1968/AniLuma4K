"""Check that one-second fMP4/HLS boundaries are independently decodable.

Both timing fixtures reuse the same pictures. The second retimes the
presentation clock by 1001/1000 and uses the fractional test audio.
"""
from pathlib import Path
import json,subprocess as sp,tempfile
from fractions import Fraction

root=Path(__file__).resolve().parent.parent
count=30
def package(folder,den,length=count):
    directory=folder/str(den)
    directory.mkdir()
    step=50*den
    audio='episodeclock.m4a' if den==1000 else 'film2398.m4a'
    # Keep the exact PTS at the input to the HLS muxer. In the raw Annex B
    # fixture the video has no transport timestamps, and there are no B-frames.
    common=['ffmpeg','-nostdin','-v','error']
    elementary=common+['-framerate','24000/'+str(den),'-f','hevc','-i',str(folder/'test.hevc'),
        '-c:v','copy','-bsf:v',f'setts=ts=N*{step}:duration={step}:time_base=1/1200000','-tag:v','hvc1',
        '-movflags','+empty_moov+default_base_moof+frag_keyframe','-f','mp4','pipe:1']
    mux=common+['-i','pipe:0','-i',str(root/'deps'/audio),'-map','0:v','-map','1:a',
        '-t',str(length*den/1000),'-c','copy','-tag:v','hvc1','-f','hls','-hls_segment_type','fmp4',
        '-hls_flags','independent_segments','-hls_playlist_type','vod','-hls_time',str(den/1000),
        '-hls_segment_filename','part%d.m4s','test.m3u8']
    with sp.Popen(elementary,stdout=sp.PIPE) as p:
        try:sp.run(mux,stdin=p.stdout,cwd=directory,check=True)
        finally:p.stdout.close()
    if p.returncode:raise RuntimeError('HEVC timing')
    return directory

def check(ok,detail):
    if not ok:raise ValueError(detail)
def inspect(folder,den,count=count,sdr=False):
    transfer,primaries=('bt709','bt709') if sdr else ('smpte2084','bt2020')
    text=(folder/'test.m3u8').read_text().splitlines()
    check('#EXT-X-INDEPENDENT-SEGMENTS' in text and '#EXT-X-ENDLIST' in text,'playlist')
    check([x for x in text if x.endswith('.m4s')]==[f'part{i}.m4s' for i in range(count)],'segment numbering')
    init=(folder/'init.mp4').read_bytes()
    audioCount=videoCount=0
    peak=0
    skew=0
    for i in range(count):
        path=folder/'standalone.mp4'
        segment=(folder/f'part{i}.m4s').read_bytes()
        peak=max(peak,8*len(segment)*1000/den)
        path.write_bytes(init+segment)
        def probe(*args):
            return json.loads(sp.check_output(['ffprobe','-v','error',*args,'-of','json',str(path)]))
        data=probe('-show_packets','-show_streams','-show_entries',
            'packet=stream_index,pts,flags:stream=codec_name,profile,width,height,pix_fmt,color_transfer,color_primaries,time_base')
        v,a=data['streams']
        check((v['codec_name'],v['profile'],v['width'],v['height'],v['pix_fmt'],v['color_transfer'],v['color_primaries'])==
              ('hevc','Main 10',3840,2160,'yuv420p10le',transfer,primaries) and a['codec_name']=='aac','format')
        vp,ap=([x for x in data['packets'] if x['stream_index']==j] for j in (0,1))
        check(len(vp)==24 and 'K' in vp[0]['flags'] and len(ap) in (46,47,48),'GOP or audio')
        vt,at=Fraction(v['time_base']),Fraction(a['time_base'])
        skew=max(skew,abs(ap[0]['pts']*at-vp[0]['pts']*vt))
        for pkt in vp:
            check(pkt['pts']*vt==Fraction(videoCount*den,24000),'video timestamp')
            videoCount+=1
        for pkt in ap:
            check(pkt['pts']*at==Fraction(audioCount*1024,48000),'audio timestamp')
            audioCount+=1
        f=probe('-select_streams','v','-read_intervals','%+#3','-show_frames','-show_entries','frame=key_frame:frame_side_data=side_data_type')['frames'][0]
        side={x['side_data_type'] for x in f.get('side_data_list',[])}
        hdr={'Mastering display metadata','Content light level metadata'}
        check(f['key_frame']==1 and (not (hdr&side) if sdr else hdr<=side),'random access colour')
    check(skew<=Fraction(1024,48000),'audio offset')
    return dict(fps='24000/'+str(den),segments=count,video_pictures=videoCount,
                audio_packets=audioCount,missing_timestamps=0,max_first_packet_skew_ms=round(float(skew)*1000,3),
                peak_segment_mbps=round(peak/1.e6,3),
                **({'independent_SDR_starts':count} if sdr else {'independent_PQ_starts':count}))

if __name__=='__main__':
    report={'method':'Local HLS/fMP4 packaging only. Retimed test clock for 24000/1001. Check each fragment plus init in isolation, verify frames, both packet clocks, PQ primaries and HDR10 static metadata at random access. No HTTP delivery, panel, sound or Media3 testing is implied.','timings':[]}
    with tempfile.TemporaryDirectory(dir=root/'deps') as tmp:
        folder=Path(tmp)
        with (folder/'test.hevc').open('wb') as f:
            sp.run(['deps/RenderPQ',str(24*count),'0','40','0','0','quality'],stdout=f,cwd=root,check=True)
        for den in (1000,1001):
            entry=inspect(package(folder,den),den)
            report['timings'].append(entry)
            print(entry,flush=True)
    (root/'tests/assist-hls.json').write_text(json.dumps(report,indent=2)+'\n')
