"""Train a tiny luma residual model offline from synthetic edges and the public
Anime4K x2 S weights. No benchmark frame is read or used for training."""
import numpy as np, re, time
from pathlib import Path
rng=np.random.default_rng(312415)
F=np.float32
clip=lambda x:np.clip(x,0.,1.)
def weights(i):
    raw=Path(f'assets/cnn{i}.glsl').read_text()
    allmat=np.array([np.fromstring(a,sep=',',dtype=F) for a in re.findall(r'mat4\(([^)]+)\)',raw)])
    m=allmat.reshape(-1,3,3,4,4).transpose(2,1,0,3,4)
    b=np.fromstring(re.findall(r'result \+= vec4\(([^)]+)\)',raw)[0],sep=',',dtype=F)
    if i==0:m=m[:,:,:,:3,:].sum((2,3))[:,:,None,:]
    return m.reshape(-1,4),b
wt=[weights(k) for k in range(4)]
def teach(z):
    for k,(w,b) in enumerate(wt):
        if k>0:z=np.maximum(np.concatenate((z,-z),2),0.)
        n=z.shape[0]-2
        v=np.lib.stride_tricks.sliding_window_view(z,(3,3),axis=(0,1)).transpose(0,1,3,4,2).reshape(n*n,-1)
        z=(v@w+b).reshape(n,n,4)
    return z.reshape(-1,4)
def make(examples):
    # A procedurally sampled scene. Data is numeric luma. Random curved outlines,
    # overlapping colour fields and antialiasing vary the position of the edge.
    data=[]
    for k in range(examples):
        n=144
        y,x=np.mgrid[:n*2,:n*2].astype(F)*.5
        u=rng.uniform
        base=u(.03,.96)+np.sin((x+y)*u(.01,.13))*F(.05)
        base=base.astype(F)
        for j in range(17):
            a=u(0,2*np.pi)
            px,py=u(-10,n+10,2)
            t=(x-px)*F(np.cos(a))+(y-py)*F(np.sin(a))
            d=(x-px)*F(np.sin(a))-(y-py)*F(np.cos(a))
            d+=F(u(-.025,.025))*t*t
            width=F(u(.27,2.85) if u()<.65 else u(3,45))
            edge=clip(((width-np.abs(d))/F(u(.22,1.20)))+.5)
            edge*=clip((F(u(16,115))-np.abs(t))*1.3+.5)
            base+=edge*(F(u(.015,.985))-base)
        base=clip(base)
        lr=base.reshape(n,2,n,2).mean((1,3))
        alt=lr*.5+(np.roll(lr,1,0)+np.roll(lr,-1,0)+np.roll(lr,1,1)+np.roll(lr,-1,1))*.125
        lr=clip(lr+F(u(-.38,.52))*(alt-lr)+rng.normal(0.,u(.0001,.010),lr.shape).astype(F))
        lr=np.round(lr*219.)/219.
        hr=base.reshape(n,2,n,2).transpose(0,2,1,3)[4:-4,4:-4].reshape(-1,4)
        patches=np.lib.stride_tricks.sliding_window_view(lr,(3,3))[3:-3,3:-3].reshape(-1,9)
        center=patches[:,4:5]
        diff=np.delete(patches,4,1)-center
        bilinear=center+.1875*(diff[:,[1,1,6,6]]+diff[:,[3,4,3,4]])+.0625*diff[:,[0,2,5,7]]
        t=clip(bilinear+teach(lr[:,:,None]))
        target=.8*t+.2*hr
        span=np.ptp(patches,1,keepdims=True)+F(.075)
        valid=((span[:,0]>.106)|(rng.random(len(span))<.06))
        data.append(np.concatenate((diff/span,(target-bilinear)/span,span),1)[valid])
    return np.concatenate(data).astype(F)
def literals(a):
    return ('mat4' if a.size==16 else 'vec4')+'('+','.join(format(float(v),'.7f') for v in a.T.ravel())+')'
def convert(w,o):
    b=w[-1]; p=w[:-1].T
    lines=['// Tiny student trained using synthetic contours and Anime4K x2 S. See notices/Anime4K.txt.',
           'vec4 predict(vec4 a,vec4 b,float span){',
           f'    vec4 diff = -{literals(np.maximum(b,0.)@o)} * span;']
    for i in range(0,len(b),4):
        q=slice(i,i+4)
        lines+=[f'    vec4 z{i} = max(vec4(0.), {literals(p[q,:4])} * a + {literals(p[q,4:])} * b + {literals(b[q])} * span);',
                f'    diff += {literals(o[q].T)} * z{i};']
    return '\n'.join(lines+['    return diff;','}'])+'\n'
def train(data,units,key,steps=5200):
    # Train a homogeneous ReLU model whose DC response is exactly zero.
    w=rng.normal(0.,.32,(9,units)).astype(F);w[-1]=rng.uniform(-.2,.32,units)
    o=rng.normal(0.,.15,(units,4)).astype(F)
    mom=[np.zeros_like(p) for p in (w,o)];var=[m.copy() for m in mom]
    norm=np.concatenate((data[:,:8],np.ones((len(data),1),dtype=F)),1)
    def infer(x):
        z=x@w; a=np.maximum(z,0)-np.maximum(w[-1],0)
        return a@o,a,z
    split=len(data)-18000
    for t in range(steps):
        idx=rng.integers(0,split,1536)
        x=norm[idx];y=data[idx,8:12]
        out,a,z=infer(x)
        d=out-y
        grad=d*((data[idx,12:]+.07)/np.sqrt(d*d+.0006)+.25)/len(idx)
        g=grad@o.T; dw=x.T@(g*(z>0));dw[-1]-=g.sum(0)*(w[-1]>0)
        do=a.T@grad
        rate=.00475*(1+np.cos(np.pi*t/steps))+.00018
        for i,(p,dp) in enumerate(((w,dw),(o,do))):
            mom[i]*=.9;mom[i]+=.1*dp
            var[i]*=.999;var[i]+=.001*dp*dp
            p-=F(rate*np.sqrt(1-.999**(t+1))/(1-.9**(t+1)))*mom[i]/(np.sqrt(var[i])+1e-8)
    target=data[split:,8:12];scale=data[split:,12:];pred=infer(norm[split:])[0]
    rmse=lambda z:float(255*np.sqrt(np.mean(((z-target)*scale)**2)))
    print(key,units,'validation residual error',rmse(pred),'bilinear',rmse(0),flush=True)
    Path(f'assets/model{key}.glsl').write_text(convert(w,o))
if __name__=='__main__':
    data=make(45)
    print('synthetic patches',data.shape,flush=True)
    train(data,8,9);train(data,12,12);train(data,16,17)
