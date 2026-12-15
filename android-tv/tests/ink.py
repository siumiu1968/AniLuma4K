"""Deterministic 4K ink chart. The source pans by one 4K pixel each frame.
Re-align 24 views to distinguish detail from motion-dependent shimmer."""
import json, os, re, subprocess, sys
from pathlib import Path
import numpy as np

axis=os.environ.get('INK_DIRECTION','x')
if axis not in ('x','y','xy'):raise ValueError('use x, y or xy')
dx,dy=int('x' in axis),int('y' in axis)
W,H=896,512
LEFT,TOP=(3840-W)//2,(2160-H)//2
START=8
N=24
D=Path('deps')
def art():
    y,x=np.mgrid[:H+48,:W+48].astype('f4')+.5
    z=.86-.00028*y+np.cos(x*.015)*.039
    def stroke(d,width,ink):
        z[:]+=np.clip(width+.5-abs(d),0,1)*(ink-z)
    # Hairline curves, slanted boundaries and multiple line widths.
    for k in range(14):
        dx=x-12-21*k-.00098*(y-260)**2-.183*y
        stroke(dx,.56+.161*k,.07 if k%3 else .28)
    for k in range(8):
        dist=np.hypot((x-297)*.87,y-138)-92-k*3.3
        stroke(dist,.71 if k<6 else 1.34,.13)
    z[x>462]=np.where(y[x>462]<276,.17,.78)
    z[(x>462)&(y>414)]=.35
    for k in range(9):
        stroke(np.maximum(abs(y-22-28*k-(x-507)*(.017+.022*(k%3))),abs(x-680)-180),.54+k*.24,.94)
    for k in range(7):
        # Contrasting strokes and counters with flat interiors.
        dx=x-523-55*k
        box=np.maximum(abs(dx)-17,abs(y-366)-34)
        stroke(box,3.95,.09)
        stroke(np.maximum(abs(dx)-16,abs(y-366)),2.34,.09)
        stroke(np.maximum(abs(dx),abs(y-366)-35),2.2,.09)
        stroke(np.maximum(abs(dx)-18,abs(y-455)),3.3,.98)
    return np.round(16+219*np.clip(z,0,1)).astype('u1')
def prepare():
    D.mkdir(exist_ok=True)
    cmd=['ffmpeg','-loglevel','error','-y','-f','rawvideo','-s',f'{W}x{H}','-pix_fmt','yuv420p',
         '-framerate','24','-i','pipe:0','-vf',f'pad=3840:2160:{LEFT}:{TOP}:color=gray,scale=1920:1080:flags=lanczos:in_range=tv:out_range=tv',
         '-color_primaries','bt709','-colorspace','bt709','-color_trc','bt709','-color_range','tv','-c:v','libx264',
         '-preset','fast','-threads','4','-bf','0','-g','24','-crf','15','-an',str(D/'ink.mp4')]
    base=art()
    with subprocess.Popen(cmd,stdin=subprocess.PIPE) as proc:
        for i in range(48):
            proc.stdin.write(base[i*dy:i*dy+H,i*dx:i*dx+W].tobytes())
            proc.stdin.write(bytes([128])*(W*H//2))
    if proc.returncode:raise RuntimeError('encode chart')
def score(y):
    # Test the same 768 x 432 world-space region in every frame.
    ref=art()[40:472,64:832].astype('f4')
    z=np.stack([v[40-i*dy:472-i*dy,64-i*dx:832-i*dx] for i,v in enumerate(y,START)])
    d=z-ref[None]
    gy,gx=np.gradient(ref)
    grad=np.hypot(gy,gx)
    edge=grad>22
    yp,xp=np.gradient(z,axis=(1,2))
    # False high-frequency energy on clean plateaux near lines.
    p=np.pad(ref,3,mode='edge')
    block=np.lib.stride_tricks.sliding_window_view(p,(7,7))
    flat=(grad<1)&(np.ptp(block,axis=(2,3))>56)
    lo=block.min(axis=(2,3));hi=block.max(axis=(2,3))
    overshoot=np.maximum(0.,np.maximum(lo-z,z-hi))
    def rms(v):return float(np.mean(v*v,dtype='f8')**.5)
    return {k:round(float(v),5) for k,v in dict(psnr_db=20*np.log10(255/rms(d)),
        edge_rmse=rms(d[:,edge]),edge_strength_pct=100*np.hypot(yp,xp)[:,edge].mean()/grad[edge].mean(),
        flat_near_edge_mae=np.abs(d[:,flat]).mean(),halo_p95=np.percentile(overshoot[:,flat],95),
        shimmer_rms=rms(z-z.mean(0)),edge_shimmer_rms=rms((z-z.mean(0))[:,edge])).items()}
if __name__=='__main__':
    if sys.argv[1]=='build':prepare();sys.exit()
    prefix=sys.argv[1];assert re.fullmatch('[a-z][a-z0-9_]+',prefix)
    report={'motion_px_per_frame':[dx,dy],'method':'H.264 1080p 24 fps pan made from a 4K monochrome chart. 24 registered 768x432 crops. Edge strength relative to ground truth (100% ideal), other errors in 8-bit limited range luma. Halo p95 measures out-of-range luma beyond the local reference on flats near edges. Shimmer is motion-compensated temporal RMS.','modes':{}}
    for mode in map(int,sys.argv[2:]):
        data=np.fromfile(D/f'{prefix}{mode}.rgba',np.uint8).reshape(N,H,W,4)
        y=16+data[:,::-1,:,1].astype('f4')*(219./255.)
        report['modes'][str(mode)]=values=score(y)
        if values['psnr_db']<19:raise ValueError('check frame alignment')
        print(mode,*values.values())
    Path('tests',prefix+'-ink.json').write_text(json.dumps(report,indent=2)+'\n')
