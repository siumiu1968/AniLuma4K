"""Measure additional Main10 loss against matched Metal output, excluding tone mapping."""
import json,os,runpy,subprocess as sp,sys,tempfile
from pathlib import Path
import numpy as np

os.chdir(Path(__file__).resolve().parent.parent)
enhanced='--quality' in sys.argv
if enhanced:sys.argv.remove('--quality')
sdr=sys.argv[1:]==['--sdr']
if sys.argv[1:] and not sdr:raise SystemExit('usage: python3 assist/encode_quality.py [--sdr] [--quality]')
sample_count=12 if sdr else 24
phase=16 if sdr else 13
frames=sample_count*61
references=Path('deps/assist-reference.y16')
if references.exists():raise FileExistsError('Previous reference file still present')
def capture(movie):
    args=['ffmpeg','-nostdin','-v','error','-i',str(movie),'-an','-vf',
          f"select='eq(mod(n,61),{phase})',extractplanes=y,setpts=N/(24*TB)",
          '-frames:v',str(sample_count),'-pix_fmt','gray10le','-threads','2','-f','rawvideo','pipe:1']
    samples=[]
    with sp.Popen(args,stdout=sp.PIPE) as proc:
        for i in range(sample_count):
            plane=np.frombuffer(proc.stdout.read(3840*2160*2),'<u2').reshape(2160,3840)
            x=216+791*i%2560
            y=120+433*i%1424 if sdr else 360+433*i%996
            samples.append(plane[y:y+432,x:x+768].copy())
    if proc.returncode:raise RuntimeError('failed decoding Main10')
    return np.array(samples,'f4')
def measure(reference,actual):
    error=actual-reference
    def gradient(x):return np.hypot(*np.gradient(x,axis=(1,2)))
    detail=gradient(reference)
    mask=detail>45
    def rmse(x):return float(np.sqrt(np.mean(x*x,dtype='f8')))
    return dict(psnr_pq_dB=round(float(20*np.log10(1023/rmse(error))),3),
                luma_rmse=round(rmse(error),3),p99_abs=int(np.quantile(abs(error),.99)),
                edge_pixels=int(mask.sum()),edge_rmse=round(rmse(error[mask]),3),
                retained_edge_gradient_pct=round(float(100*gradient(actual)[mask].mean()/detail[mask].mean()),3))
res={'method':'24 matching 768x432 luma crops, frames 13+61i. Apple GPU output before encoding vs decoded HEVC. Limited range 10-bit PQ, peak code 1023. Edges have reference gradient above 45 codes. Optical output and initial source reconstruction are outside this metric.','profiles':{}}
if sdr:
    score=runpy.run_path('tests/scene-quality.py')['stats']
    res={'method':'Rec.709, linear mapping from 10-bit Y code to 8-bit Y code, TV range, 12 matching 768x432 crops at frames 16+61i. Compare both sides of hardware HEVC encoding to the original UHD reference. See streamer-scenes.json for region definitions and matching Android crops. Differences include RGB conversion, clipping and decoder rounding.','profiles':{}}
baseline=None
with tempfile.TemporaryDirectory(dir='deps') as tmp:
    for rate in ((10,20,30,40,60) if sdr else (10,20,30,40)):
        clip=Path(tmp,'encoded.hevc')
        try:
            with clip.open('wb') as f:
                sp.run(['deps/RenderPQ',str(frames),'0',str(rate),'0','2']+([('sdr-' if sdr else '')+'quality'] if enhanced else ['sdr'] if sdr else []),stdout=f,check=True)
            ref=np.fromfile(references,'<u2').reshape(sample_count,432,768).astype('f4')
        finally:references.unlink(missing_ok=True)
        if baseline is None:baseline=ref
        if not np.array_equal(baseline,ref):raise RuntimeError('unmatched Metal input')
        info=sp.check_output(['ffprobe','-v','error','-show_entries','stream=profile,width,height,color_transfer,color_primaries,pix_fmt','-of','json',str(clip)])
        meta=json.loads(info)['streams'][0]
        if (meta.get('width'),meta.get('height'),meta.get('profile'),meta.get('pix_fmt'))!=(3840,2160,'Main 10','yuv420p10le'):
            raise ValueError('unexpected video layout')
        if (meta.get('color_transfer'),meta.get('color_primaries'))!=(('bt709','bt709') if sdr else ('smpte2084','bt2020')):
            raise ValueError('wrong transfer or color primaries')
        actual=capture(clip)
        if sdr:
            if 'before_encoding' not in res:res['before_encoding']=score(ref*.25)
            results=score(actual*.25)
        else:results=measure(ref,actual)
        results['encoded_mbps']=round(clip.stat().st_size*8e-6*24/frames,3)
        res['profiles'][str(rate)]=results
        print(rate,results,flush=True)
Path('tests/assist-'+('quality-' if enhanced else '')+('sdr' if sdr else 'compression')+'.json').write_text(json.dumps(res,indent=2)+'\n')
