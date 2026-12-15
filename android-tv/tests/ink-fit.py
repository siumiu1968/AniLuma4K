"""Three-sample polyphase fit for a 2x separable reconstruction.
Analytic input edges only. Two opposite source alignments share a target.
A consistency loss penalizes differences seen when panning by a UHD pixel."""
import numpy as np
def inputs(n,seed):
    rng=np.random.default_rng(seed)
    def draw(low,high):
        return rng.uniform(low,high,(n,1)).astype('f4')
    x=np.arange(-8,9,dtype='f4')[None,:]*.5
    edge=draw(-1.7,1.25)
    span=np.exp(draw(-1.1,1.75))
    width=draw(.4,1.65)
    def step(t):
        a=np.clip(.5+t/width,0,1)
        return a*a*(3-2*a)
    low=draw(.02,.97)
    signal=low+(draw(.02,.97)-low)*step(x-edge)*step(edge+span-x)
    signal+=np.sin(x*draw(.15,3)+draw(-3,3))*draw(.017,.23)*(draw(0,1)<.31)
    signal=np.clip(signal,0,1)
    # Vary the low-pass filter and quantization on both views.
    blend=draw(-.12,.085)
    noise=draw(.00001,.008)
    def samples(p):
        base=.5*(p[:,1:-2:2]+p[:,2:-1:2])
        s=base[:,1:-1]+blend*(base[:,2:]+base[:,:-2]-2*base[:,1:-1])
        return np.round(219*np.clip(s+noise*rng.standard_normal(s.shape,dtype='f4'),0,1))/219.
    return samples(signal),samples(signal[:,::-1]),signal[:,8]

def taps(s,ratio,wide):
    u,l,c,p,q=s.T
    b=.75*c+.25*p
    d=2*b-l-.5*(p+q)
    w=abs(l-.5*(p+q))
    room=np.maximum(0,w-abs(d))
    # The two neighbouring fragments share one input centre. The
    # derivatives recover two more taps without extra texture reads.
    h=.5*(q+u-p-l)
    j=p-l+.5*(u-q)
    k=np.clip(d,-ratio*room,ratio*room)
    columns=[d,h,j,k]
    if wide:
        opposite=d-j
        other=np.maximum(0,abs(p-.5*(l+u))-abs(opposite))
        columns.extend([k-np.clip(opposite,-other,other),.25*(p-l),np.clip(h,-room,room)])
    return b,np.stack(columns,axis=1)

def paired(s):
    u,l,c,p,q=s.T
    m=c+.25*(p-c)
    n=p+.2*(q-p)
    j=n-(l+.2*(u-l))
    k=m-n+.5*j
    transition=k+.055*j
    room=np.maximum(0,.45*abs(j)-abs(transition))
    return m,np.stack([k,j,.25*(p-l),np.clip(transition,-room,room)],axis=1)

def gated(s):
    m,x=taps(s.astype('f8'),1.,True)
    basis=x[:,[0,2,3,5]]
    return m,basis*np.minimum(1.,.15+26*abs(basis[:,3:]))

def fit(consistency,flat,with_far,n=80000,wide=False,pair=False,gate=False):
    right,left,target=inputs(n,381224)
    features=gated if gate else paired if pair else lambda s:taps(s,1.,wide)
    a,x=features(right)
    b,y=features(left)
    if not with_far:x,y=x[:,[0,2,3]],y[:,[0,2,3]]
    w=np.where((abs(target-a)+abs(target-b))<.022,flat,1.)
    X=np.concatenate((x,y,(x-y)*np.sqrt(consistency)))
    R=np.concatenate((target-a,target-b,(b-a)*np.sqrt(consistency)))
    W=np.tile(w,3)
    weights=np.linalg.solve((X.T*W)@X,(X.T*W)@R)
    # Raise only the component bounded by the distance to the edge.
    if gate:weights[2]*=1.07
    return weights
if __name__=='__main__':
    for mode,params,expected in [(15,(.25,9.,True),[.07094,.03627,.03035,.21382]),
                                  (16,(.65,6.,False),[.05341,.04325,.22852]),
                                  (23,(1.,6.,False),[.04213,.04612,.23163]),
                                  (26,(1.07,3.,False),[.04876,.05130,.24444]),
                                  (27,(.83,3.,False),[.05680,.04973,.24191]),
                                  (28,(1.25,3.,True,80000,False,True),[.09665,-.28564,1.18928,.61499]),
                                  (30,(1.39,2.,True,80000,False,False,True),[.04912,.10521,.23905,-.17834]),
                                  (29,(1.39,2.,False),[.04214,.05459,.25146]),
                                  (17,(.49,8.,True,84000,True),[.07229,-.00823,.04694,.09880,.12055,-.09645,.14771])]:
        result=fit(*params)
        print(mode,' '.join('%.5f'%q for q in result))
        if np.max(abs(result-expected))>5.1e-6:raise ValueError('coefficient mismatch')
