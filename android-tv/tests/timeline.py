"""Confirm each test file has the advertised sample order and exact nominal cadence."""
import subprocess as sp,json,hashlib,statistics
from pathlib import Path
from fractions import Fraction as F
D=Path('deps')
def check(path):
    return json.loads(sp.check_output(['ffprobe','-v','error','-show_entries',
          'stream=index,codec_name,codec_type,profile,color_transfer,color_primaries,color_space,color_range,nb_frames,pix_fmt,width,height,time_base,avg_frame_rate,sample_rate,channels:packet=pts,dts,duration,flags,size',
           '-of','json',str(D/path)]))
def source(video,audio,rate):
    v=check(video);a=check(audio)
    assert len(v['streams'])==1 and len(a['streams'])==1
    vf=v['streams'][0];af=a['streams'][0]
    assert af['codec_name']=='aac' and af['channels']==2 and int(af['sample_rate'])==48000
    assert vf['codec_type']=='video'
    dur=F(1)/rate
    n=len(v['packets'])
    assert n==int(vf['nb_frames'])
    ts=F(vf['time_base']); tac=F(af['time_base'])
    ft=[q['pts'] for q in v['packets']]
    order=sorted(ft)
    assert ft[0]==order[0] and 'K' in v['packets'][0]['flags']
    assert len(set(order))==len(order)
    worst=max(abs((t-order[0])*ts-i*dur) for i,t in enumerate(order))
    assert worst<=F(1,1000000)
    high=max(q['pts'] for q in a['packets'])
    assert high==a['packets'][-1]['pts']
    m=len(a['packets'])
    pts_error=[int(q['pts']*tac*48000)-1024*i for i,q in enumerate(a['packets'])]
    # MP4 may round a boundary by one PCM sample. Verify that the start
    # is zero, the final boundary is exact and the difference never grows.
    assert pts_error[0]==pts_error[-1]==0 and max(map(abs,pts_error))<=1
    samples=dur*n*48000
    assert samples.denominator==1
    assert 0<=1024*m-samples<1024
    frames=sp.check_output(['ffprobe','-loglevel','error','-read_intervals','%+#1','-show_frames','-of','json',str(D/video)])
    meta=[i['side_data_type'] for i in json.loads(frames)['frames'][0].get('side_data_list',[]) if 'side_data_type' in i]
    keyframes=sum('K' in q['flags'] for q in v['packets'])
    return dict(video=video,audio=audio,source=vf,metadata=meta,cadence=str(rate),video_samples=n,
          requires_reorder=ft!=order,max_frame_pts_error_us=round(float(worst)*1e6,4),
          max_packet=max(int(q['size']) for q in v['packets']),keyframes=keyframes,
          aac_packets=m,samples_per_iteration=int(samples),extra_audio_samples=int(1024*m-samples),
          original_first_pts_us=int(round(order[0]*ts*1e6)),duration=float(n*dur),
          audio_boundary_deviations=sum(d!=0 for d in pts_error),
          maximum_audio_timestamp_error_samples=max(map(abs,pts_error)),
          error_at_whole_loop_boundaries_ns=max(abs((int(samples)*i*1000000000)//48000-int(n*i*dur*1000000000)) for i in range(1,1+int(10800/(n*dur)))))
info=[source('sr709.mp4','episodeclock.m4a',F(24)),source('film2398.mp4','film2398.m4a',F(24000,1001))]
for name in ('hdrfilm.mp4','hdr1080.mp4'):
    if (D/name).is_file():info.append(source(name,'hdrfilm.m4a',F(24000,1001)))
for t in info:print(t['video'],t['video_samples'],t['aac_packets'],t['extra_audio_samples'],t['metadata'][:3])
Path('tests/timelines.json').write_text(json.dumps(info,indent=2)+'\n')
