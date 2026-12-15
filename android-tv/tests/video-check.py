"""Validate 4K PQ code values vs an independent float reference at stratified sample sites."""
from pathlib import Path
import numpy as np
import sys, subprocess, json, re
D=Path('deps')
np.seterr(invalid='raise')
def err(e):
    x=np.abs(e)
    return dict(mae=round(float(x.mean()),4),p95=round(float(np.percentile(x,95)),3),
                p99=round(float(np.percentile(x,99)),3),worst=round(float(x.max()),3))
def s_curve(value):
    t=np.clip(value,0,1)
    return t*t*(3-2*t)
def values(inside):
    return np.array([float(n) for n in inside.split(',')],np.float32)
def model(a,b,r):
    shader=Path('assets/model9.glsl').read_text()
    weights=[values(s).reshape(4,4) for s in re.findall(r'mat4\((.*?)\)',shader)]
    biases=[values(s) for s in re.findall(r'vec4\(([-0-9., ]+)\) \* span',shader)]
    assert len(weights)==6 and len(biases)==3
    r=r+.075
    diff=-biases[0]*r
    for i in (0,1):
        u,v,w=weights[i*3:i*3+3]
        hidden=np.maximum(0,a@u+b@v+r*biases[i+1])
        diff+=hidden@w
    return diff
def fine(y,x):
    def at(dx,dy):
        return (Y[np.clip(y+dy,0,1079),np.clip(x+dx,0,1919)].astype(np.float32)-16.)/219.
    def pixels(i):
        return np.stack([at(*p) for p in i],axis=1)-c
    c=at(0,0)[:,None]
    a=pixels([(-1,-1),(0,-1),(1,-1),(-1,0)])
    b=pixels([(1,0),(-1,1),(0,1),(1,1)])
    low=np.minimum(0,np.minimum(a,b).min(axis=1,keepdims=True))
    hi=np.maximum(0,np.maximum(a,b).max(axis=1,keepdims=True))
    r=hi-low
    hv=np.column_stack([a[:,1],a[:,1],b[:,2],b[:,2]])+np.column_stack([a[:,3],b[:,0],a[:,3],b[:,0]])
    d=np.column_stack((a[:,0],a[:,2],b[:,1],b[:,3]))
    base=hv*.1875+d*.0625
    band=hv*.215928-hv[:,::-1]*.119466+d*.001512+d[:,::-1]*.052192-(d[:,[1,0,3,2]]+d[:,[2,3,0,1]])*.035779
    gx=np.abs(2*(b[:,0]-a[:,3])+d[:,1]+d[:,3]-d[:,0]-d[:,2])
    gy=np.abs(2*(b[:,2]-a[:,1])+d[:,2]+d[:,3]-d[:,0]-d[:,1])
    w=s_curve((r-.14)/.34)*(.27+.73*s_curve((np.maximum(gx,gy)[:,None]-.7*r-.001)/(2.55*r+.003)))
    return c+np.clip(band+w*(base+model(a,b,r)-band),low,hi)
def interpolate_chroma(plane,y,x):
    # Match GL_LINEAR at the centre of each source luma pixel.
    s=x/2-.25;t=y/2-.25
    j=np.floor(t).astype(int);i=np.floor(s).astype(int)
    out=0.
    for dx in range(2):
        for dy in range(2):
            out+=plane[np.clip(j+dy,0,539),np.clip(i+dx,0,959)]*(1-abs(s-i-dx))*(1-abs(t-j-dy))
    return (out-128.)/224.
def sample_cube(cube,rgb):
    n=len(cube)
    f=np.sqrt(np.clip(rgb,0,1))*(n-1)
    a=np.minimum(np.floor(f).astype(int),n-2)
    out=np.zeros_like(f)
    for i in range(8):
        dr=np.array([i&1,i>>1&1,i>>2&1])
        r,g,b=(a+dr).T
        out+=(1-np.abs(f-a-dr)).prod(axis=1)[:,None]*cube[b,g,r,:3]
    return out
def stats10(x):
    return {'min':int(x.min()),'max':int(x.max()),'distinct':int(np.unique(x).size),
            'not_divisible_by_four_pct':round(float(np.mean(x%4!=0)*100),3)}
def pq_to_nits(code):
    t=np.clip((code.astype(np.float64)-64.)/876.,0.,1.)**(32./2523)
    return 10000*(np.maximum(0,t-3424./4096)/(2413./128-2392./128*t))**(16384./2610)
def unpack(raw,dtype,h,w):
    src=np.frombuffer(raw,dtype)
    assert len(src)==w*h*3//2
    return src[:h*w].reshape(h,w),*src[h*w:].reshape(2,h//2,w//2)
def first(src,ten=False):
    return unpack(subprocess.check_output(['ffmpeg','-nostdin','-loglevel','error','-i',str(src),'-an','-frames:v','1','-pix_fmt','yuv420p10le' if ten else 'yuv420p','-f','rawvideo','-']),'<u2' if ten else 'u1',2160 if ten else 1080,3840 if ten else 1920)
Y,U,V=first(D/'sr709.mp4')
# Independent 4-tap RGB input to the AGCM C reference.
y,x=np.mgrid[:64,:112]
y=(2*y+1)*1080//128;x=(2*x+1)*1920//224
def down(plane,sh):
    return np.stack([plane[(y+dy)>>sh,(x+dx)>>sh] for dy in (-4,4) for dx in (-4,4)]).astype(np.float32).mean(axis=0)
l=(down(Y,0)-16)/219;u=(down(U,1)-128)/224;v=(down(V,1)-128)/224
small=np.stack((l+1.5748*v,l-.187324*u-.468124*v,l+1.8556*u,np.ones_like(l)),axis=-1)
small=np.clip(small*255+.5,0,255).astype('uint8')
def getcube(n):
    val=subprocess.check_output([str(D/'ag-check'),str(n),'2'],input=small.tobytes())
    return np.frombuffer(val,'<f4')[6:].reshape(n,n,n,4)
rng=np.random.default_rng(20421)
y,x=np.mgrid[:180,:320]
y=(6*y+rng.integers(0,6,size=y.shape)).ravel()
x=(6*x+rng.integers(0,6,size=x.shape)).ravel()
u=interpolate_chroma(U,y,x);v=interpolate_chroma(V,y,x)
rgb=fine(y,x)[:,:,None]+np.stack((1.5748*v,-.187324*u-.468124*v,1.8556*u),axis=1)[:,None,:]
def ref(n):
    pq=sample_cube(getcube(n),rgb.reshape(-1,3)).reshape(-1,4,3)
    yy=pq @ np.array([.2627,.678,.0593])
    return np.round(64+876*yy),np.round(512+896*((pq[...,2]-yy)/1.8814).mean(axis=1)),np.round(512+896*((pq[...,0]-yy)/1.4746).mean(axis=1))
def take(planes):
    L,B,R=planes
    return np.stack([L[2*y+dy,2*x+dx] for dy in range(2) for dx in range(2)],axis=1),B[y,x],R[y,x]
def errs(a,b):
    return {tag:err(q.astype('f4')-z) for tag,q,z in zip(('Y','Cb','Cr'),a,b)}
if __name__=='__main__':
    label=sys.argv[1]
    assert re.fullmatch('[a-z][a-z0-9_]+',label)
    options=dict(f.split('=') for f in Path(f'tests/{label}.args').read_text().split())
    n=int(options.get('cube','17'))
    tens=unpack((D/f'{label}.yuv').read_bytes(),'<u2',2160,3840)
    levels={k:stats10(q) for k,q in zip(('Y','Cb','Cr'),tens)}
    assert levels['Y']['distinct']>280 and all(a['max']<=1023 for a in levels.values()),levels
    assert tens[0].min()>=64 and tens[0].max()<=940 and all(q.min()>=64 and q.max()<=960 for q in tens[1:])
    field=take(tens)
    value={'n_source_blocks':len(y),'lattice':n,'curve':'square-root','code_values':levels,'error_codes_vs_float32':errs(field,ref(n)),
        'error_codes_vs_33':errs(field,ref(33)),'highest_Y_pq_code_as_neutral_nits':round(float(pq_to_nits(tens[0].max())),2)}
    mp4=D/f'{label}.mp4'
    if mp4.is_file():value['loss_first_frame_after_encoding']=errs(take(first(mp4,True)),field)
    print(json.dumps(value,indent=2))
    Path(f'tests/{label}-pixels.json').write_text(json.dumps(value,indent=2)+'\n')
    assert value['error_codes_vs_float32']['Y']['p95']<6.0
    assert max(value['error_codes_vs_float32'][x]['p95'] for x in ('Cb','Cr'))<6.0
