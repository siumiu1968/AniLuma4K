"""Compare uniform still patches read from the test EGL target before swap."""
from pathlib import Path
import json,re,sys,numpy as np
prefix=sys.argv[1]
assert re.fullmatch('[a-z][a-z0-9_]+',prefix)
ids=[int(n) for n in sys.argv[2:]]
if 0 not in ids:raise ValueError("include bilinear mode 0")
def luma(n):
    rgba=np.fromfile('deps/%s%d.rgba'%(prefix,n),np.uint8).reshape(3,576,1024,4)
    rgb=rgba[:,::-1,:,:3].astype('f4')
    return np.sum(rgb*np.array([.2126,.7152,.0722],'f4'),axis=3)
def neighbors(a):
    return np.stack([a[:, :-2,1:-1],a[:,2:,1:-1],a[:,1:-1,:-2],a[:,1:-1,2:]])
def grad(y):
    return np.hypot(y[:,1:-1,2:]-y[:,1:-1,:-2],y[:,2:,1:-1]-y[:,:-2,1:-1])*.5
def center(y):
    return y[:,1:-1,1:-1]
base=luma(0);b=grad(base)
edges=(b>=12)&(b<100)
flat=(b<1)&(np.abs(neighbors(base)-center(base)).max(0)<2)
sharp=(b>=36)
labels=['face','lettering','small_figures']
def summarize(y):
    change=abs(center(y)-center(base))
    g=grad(y)
    out={}
    for i,k in enumerate(labels):
        mask=edges[i];plain=flat[i];ink=sharp[i]
        if not (mask.any() and plain.any() and ink.any()):continue
        out[k]=dict(edge_gain_pct=round(float(100*(g[i][mask].mean()/b[i][mask].mean()-1)),2),
                    high_contrast_gain_pct=round(float(100*(g[i][ink].mean()/b[i][ink].mean()-1)),2),
                    flat_change_mae_8bit=round(float(change[i][plain].mean()),3),
                    flat_change_99pct_8bit=round(float(np.quantile(change[i][plain],.99)),2),
                    mean_brightness_delta=round(float((y[i]-base[i]).mean()),4))
    return out
data={'comparison':'Three 1024 by 576 crops of frame zero. Edge mask uses the bilinear central difference, 12 to 100 on an 8-bit scale. Sharp mask starts at 36. Flat patches have derivative below 1 and axial differences below 2. A larger gradient is not proof of higher fidelity or panel resolution. Captures disable pacing.','modes':{}}
for n in ids:
    result=data['modes'][str(n)]=summarize(luma(n))
    print(n,[(k,v['edge_gain_pct'],v['flat_change_mae_8bit']) for k,v in result.items()])
Path('tests/'+prefix+'-edges.json').write_text(json.dumps(data,indent=2)+'\n')
