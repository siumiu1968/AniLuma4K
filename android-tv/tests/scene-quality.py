"""Score actual hardware-decoded EGL captures against the pre-downscale 4K frame."""
from pathlib import Path
import json,math,sys,re,subprocess
import numpy as np
truth=np.memmap('deps/true.yuv',dtype=np.uint8,mode='r',shape=(12,3240,3840))
ref=np.stack([t[120+(i*433)%1424:552+(i*433)%1424,216+(i*791)%2560:984+(i*791)%2560] for i,t in enumerate(truth)]).astype('f4')
def capture(n):
    data=np.fromfile('deps/%s%d.rgba'%(prefix,n),np.uint8).reshape(12,432,768,4)
    return 16+np.sum(data[:,::-1,:,:3]*np.array([.2126,.7152,.0722],'f4'),axis=3)*(219/255)
def cpu_reference(kernel):
    # Same re-encoded 24 Hz input as the TV, not the earlier dense.mp4.
    cmd=['ffmpeg','-nostdin','-v','error','-i','deps/sr709.mp4','-an','-vf',
         "select='eq(mod(n,61),16)',setpts=N/(24*TB),scale=3840:2160:flags="+kernel+
         ":in_range=tv:out_range=tv:in_color_matrix=bt709:out_color_matrix=bt709",
         '-frames:v','12','-pix_fmt','yuv420p','-c:v','rawvideo','-threads','2','-f','rawvideo','pipe:1']
    data=[]
    with subprocess.Popen(cmd,stdout=subprocess.PIPE) as proc:
        for i in range(12):
            frame=proc.stdout.read(3240*3840)
            y=np.frombuffer(frame,dtype='u1').reshape(3240,3840)
            a,b=120+(i*433)%1424,216+(i*791)%2560
            data.append(y[a:a+432,b:b+768].copy())
    if proc.returncode:raise RuntimeError('reference resample')
    return np.array(data,dtype='f4')
def blocks(a):return a.reshape(12,54,8,96,8).mean((2,4),dtype=np.float64)
def field(a):return a.reshape(12,216,2,384,2)
def strength(y):
    dy,dx=np.gradient(y,axis=(1,2))
    return np.hypot(dy,dx)
def local_bound(a,op):
    for axis in (1,2):
        pads=[(0,0)]*3
        pads[axis]=(3,3)
        span=np.lib.stride_tricks.sliding_window_view(np.pad(a,pads,mode='edge'),7,axis=axis)
        a=op.reduce(span,axis=-1)
    return a
def regions():
    gradient=strength(ref)
    lo=local_bound(ref,np.minimum)
    hi=local_bound(ref,np.maximum)
    edge=gradient>22
    smooth=(hi-lo)<4
    near=(gradient<1)&((hi-lo)>56)
    return gradient,lo,hi,edge,smooth,near
grad,lo,hi,edge,smooth,near=regions()
def contours(a):
    # Identical, preselected masks for every filter. Natural scenes include
    # genuine texture, so evaluate them separately from ideal flat ink.
    err=a-ref
    def rmse(mask):
        if not mask.any():return None
        return round(float(np.mean(err[mask]**2,dtype=np.float64)**.5),4)
    g=strength(a)
    gain=round(float(100*g[edge].mean()/grad[edge].mean()),3) if edge.any() else None
    halo=np.maximum(0.,np.maximum(lo[near]-a[near],a[near]-hi[near]))
    p95=round(float(np.percentile(halo,95)),4) if halo.size else None
    return dict(edge_rmse=rmse(edge),edge_strength_pct=gain,flat_rmse=rmse(smooth),
                flat_near_edge_rmse=rmse(near),halo_p95=p95)
def stats(a):
    delta=a-ref
    err=field(delta)
    high=err-err.mean((2,4),keepdims=True)
    # Single-scale SSIM with non-overlapping 8x8 windows, full code scale.
    ma,mb=blocks(a),blocks(ref)
    vx=blocks(a*a)-ma**2
    vy=blocks(ref*ref)-mb**2
    cov=blocks(a*ref)-ma*mb
    c1,c2=2.55**2,7.65**2
    ss=(2*ma*mb+c1)*(2*cov+c2)/((ma**2+mb**2+c1)*(vx+vy+c2))
    mse=(delta**2).mean(dtype=np.float64)
    return dict(psnr_db=round(10*math.log10(255**2/mse),4),ssim_8x8=round(float(ss.mean()),6),
        ssim_per_frame=[round(float(x),6) for x in ss.mean((1,2))],
        contours=contours(a),subpixel_rmse=round(math.sqrt((high**2).mean(dtype=np.float64)),5),mean_luma_error=round(float(delta.mean()),5))
if __name__=="__main__":
    prefix=sys.argv[1]
    assert re.fullmatch('[a-z][a-z0-9_]+',prefix)
    ids=[int(n) for n in sys.argv[2:]]
    if 0 not in ids:raise ValueError('use a bilinear reference')
    out={'method':'EGL RGB back buffer, 709 luma mapped to studio range against 12 crops of the 4K source at frames 16 + 61i. One 768x432 crop per frame. Full code scale 255, nonoverlapping 8x8 population SSIM. Subpixel RMSE subtracts the mean error in each 2x2 cell. Separate runs from timing.','modes':{}}
    out['region_method']='4K reference luma gradient above 22 for edges. A 7x7 range below 4 selects smooth pixels. A gradient below 1 and 7x7 range above 56 select near-edge plateaux. Halo p95 measures luma outside the local 7x7 reference range on those plateaux. Strength is a percentage of the reference gradient on edges.'
    out['pixels']={k:int(v.sum()) for k,v in [('edge',edge),('smooth',smooth),('plateau',near)]}
    for n in ids:
        r=out['modes'][str(n)]=stats(capture(n))
        print(n,r['psnr_db'],r['ssim_8x8'],r['subpixel_rmse'],r['mean_luma_error'])
    if out['modes']['0']['ssim_8x8']<.8:raise ValueError("Check orientation and frame alignment")
    if Path('deps/sr709.mp4').is_file():
        out['reference_method']='FFmpeg software luma resampling of the same input. Differences include decoder rounding and RGB conversion. Only the numbered entries are GPU outputs.'
        out['software']={}
        for kernel in ('bilinear','bicubic','lanczos'):
            r=out['software'][kernel]=stats(cpu_reference(kernel))
            print(kernel,r['psnr_db'],r['ssim_8x8'],r['subpixel_rmse'])
    Path('tests/'+prefix+'-quality.json').write_text(json.dumps(out,indent=2)+'\n')
