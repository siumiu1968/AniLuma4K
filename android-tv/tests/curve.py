import json,subprocess
from pathlib import Path
import numpy as np
D=Path('deps')
subprocess.run(['clang','-O3','-fno-math-errno','-I.','tests/agcm-sample.c','-o','deps/ag-point'],check=True)
scenes=np.fromfile('deps/scenecheck.rgba','uint8').reshape(12,64,112,4)
rng=np.random.default_rng(923051)
g=np.arange(256,dtype='f4')/255.
gray=np.stack([g]*3,axis=1)
random=rng.uniform(0,1,(2**13,3))
faint=rng.uniform(0,1,(2**13,3))*.075
pure=np.concatenate([gray*np.roll([1,0,0],p) for p in range(3)])
def infer(src,points):
    b=subprocess.check_output([str(D/'ag-point'),str(len(points))],input=src.tobytes()+points.astype('<f4').tobytes())
    return np.frombuffer(b,'<f4').reshape(-1,4)[:,:3]
def interp(cube,f):
    n=len(cube)
    v=f*(n-1)
    a=np.minimum(np.floor(v).astype('i4'),n-2)
    out=np.zeros_like(v)
    for mask in range(8):
        d=np.array([mask&1,(mask>>1)&1,(mask>>2)&1])
        i,j,k=(a+d).T
        out+=(1.-abs(v-a-d)).prod(axis=1)[:,None]*cube[i,j,k,:]
    return out
def grid(n,curve):
    if curve=='linear':domain=lambda x:x
    if curve=='root':domain=lambda x:x**2
    if curve=='gamma':domain=lambda x:x**1.6
    if curve=='log':domain=lambda x:(2**(x*4)-1)/15
    if curve=='toe':domain=lambda x:np.where(x<.1875,x/6,(x-.1875)*(.96875/.8125)+.03125)
    if curve=='mix':domain=lambda x:(x**2)/(1.65*x**2-1.65*x+1)
    q=domain(np.linspace(0,1,n))
    return np.stack(np.meshgrid(q,q,q,indexing='ij'),axis=-1).reshape(-1,3)
def mapc(x,name):
    if name=='linear':return x
    if name=='root':return np.sqrt(x)
    if name=='gamma':return x**.625
    if name=='log':return np.log2(1+15*x)*.25
    if name=='toe':return np.where(x<.03125,x*6,(x-.03125)*(.8125/.96875)+.1875)
    if name=='mix':return 2*x/(np.sqrt(4*x-3.8775*x*x)+1.65*x+1e-11)
def stats(diff):
    e=abs(diff)*876
    return {t:round(float(f),3) for t,f in [('mae',e.mean()),('p95',np.percentile(e,95)),('p99',np.percentile(e,99)),('max',e.max())]}
rows={}
for src in scenes:
    cases={'gray8bit':gray,'primaries':pure,'random':random,'dark':faint,'scene':src[:,:,:3].reshape(-1,3).astype(float)/255}
    x=np.concatenate(list(cases.values()))
    exact=infer(src,x)
    for n in (17,33):
        for curve in ('linear','root','toe','gamma','log','mix'):
            cube=infer(src,grid(n,curve)).reshape(n,n,n,3).astype('f2').astype('f4')
            approx=interp(cube,mapc(x,curve))
            m=rows.setdefault(str(n)+'_'+curve,{})
            pos=0
            for name,q in cases.items():
                m.setdefault(name,[]).append(approx[pos:pos+len(q)]-exact[pos:pos+len(q)])
                pos+=len(q)
            m.setdefault('gray_monotone',[]).append(bool((np.diff(approx[:256],axis=0)>0).all()))
output={}
for k,r in rows.items():
    info=output[k]={t:stats(np.concatenate(v)) for t,v in r.items() if t!='gray_monotone'}
    info['gray_monotone']=all(r['gray_monotone'])
    print(k,' '.join(str(info[t]['p95']) for t in cases.keys()),info['gray8bit']['max'])
Path('tests/curve.json').write_text(json.dumps({'scene_count':len(scenes),'unit':'10-bit legal PQ RGB codes vs exact calibrated model','results':output},indent=2)+'\n')
