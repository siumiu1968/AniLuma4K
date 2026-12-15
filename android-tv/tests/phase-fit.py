"""Fit direct 2x filters to frequencies only. No video or stills enter the fit."""
import numpy as np
x,y=np.mgrid[-.5:.5:77j,-.5:.5:77j]
a,b=np.exp(-2j*np.pi*x),np.exp(-2j*np.pi*y)
w=(x*x+y*y+.000004)**(-.7)
w[np.maximum(np.abs(x),np.abs(y))>.475]*=.65**2
target=np.exp(-.5j*np.pi*(x+y))
for taps in (3,5):
    best=None
    for t in np.linspace(.10,.30,401):
        m,n=1+t*(a-1),1+t*(b-1)
        center=m*n
        s=2*center-(m*b.conj()+n*a.conj())
        r=2*center-(m*b**2+n*a**2)
        # Enforce unity DC and an exact quarter-pixel response on linear ramps.
        offset=(.25-t)/(1+t)
        if taps==3:
            short=offset
            far=0.
        else:
            factor=(2-t)/(1+t)
            h=r+s*factor
            far=np.real(np.sum(w*h.conj()*(target-center-s*offset)))/np.sum(w*(h.real**2+h.imag**2))
            short=offset+factor*far
        if short<0 or far<0:continue
        cost=np.mean(w*np.abs(target-center-short*s-far*r)**2)
        item=(float(cost),float(t),float(short),float(far))
        if best is None or best[0]>item[0]:best=item
    print('taps=%d weighted_error=%.7f t=%.7f near=%.7f far=%.7f'%(taps,*best))
# Constrain the locations to be interpolable by the vertex shader. These
# are center + four symmetric taps before bilinear hardware reconstruction.
def at(t,f):
    i=int(np.floor(t))
    return f**i*(1+(t-i)*(f-1))
u,v=at(.25,a),at(.25,b)
best=None
for d in np.arange(.8,1.8001,.0025):
    basis=4*u*v-(at(.25-d,a)+at(.25+d,a))*v-(at(.25-d,b)+at(.25+d,b))*u
    k=np.real(np.sum(w*basis.conj()*(target-u*v)))/np.sum(w*abs(basis)**2)
    cost=np.mean(w*abs(target-u*v-k*basis)**2)
    item=tuple(map(float,(cost,d,k)))
    if best is None or best[0]>item[0]:best=item
print('fixed weighted_error=%.7f offset=%.7f weight=%.7f'%best)
# For a separable reconstruction the 2-D response is a quadratic in k.
# Minimize 2-D squared error over positive k for each candidate spacing.
best=None
for d in np.arange(.8,1.8001,.0025):
    dx=2*u-at(.25-d,a)-at(.25+d,a)
    dy=2*v-at(.25-d,b)-at(.25+d,b)
    residual=u*v-target
    lin=dx*v+dy*u
    quad=dx*dy
    def product(v1,v2):return np.mean(w*(v1*v2.conj()).real)
    for k in np.roots([2*product(quad,quad),3*product(lin,quad),
                       product(lin,lin)+2*product(residual,quad),product(lin,residual)]):
        if abs(k.imag)>1e-6 or k.real<=0 or k.real>.25:continue
        item=tuple(map(float,(np.mean(w*abs(residual+lin*k.real+quad*k.real**2)**2),d,k.real)))
        if best is None or best[0]>item[0]:best=item
print('separable weighted_error=%.7f offset=%.7f weight=%.7f'%best)
