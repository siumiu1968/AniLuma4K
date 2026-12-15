"""Offline experiment: 2x Rec.709 luma reconstruction trained on synthetic patterns.
No film, held-out chart, device capture or distribution data is read."""
import math,time
import numpy as np
from pathlib import Path
import torch as t
from torch import nn
import torch.nn.functional as F

def patterns(count,size,device):
    def rand(lo=0.,hi=1.):
        return t.rand(count,1,1,1,device=device)*(hi-lo)+lo
    grid=t.arange(size,device=device).float()-(size-1)*.5
    x,y=grid[None,None,None,:],grid[None,None,:,None]
    out=rand(.12,.88)+x*rand(-.003,.003)+y*rand(-.003,.003)
    for k in (3,7,13,25,45):
        val=t.randn(count,1,k,k,device=device)
        out=out+F.interpolate(val,size=(size,size),mode='bicubic',align_corners=False)*rand(0,.14)*(3./k)**.55
    for k in range(2):
        angle=rand(0,6.283)
        u=x*angle.cos()+y*angle.sin()
        ripple=(u*rand(.15,2.4)+rand(0,6)).sin()
        out=out+ripple*rand(.015,.09)*(rand()<.34)
    flat=rand()<.2
    out=t.where(flat,rand(.1,.92)+x*rand(-.002,.002),out)
    for k in range(10):
        angle=rand(0,6.283)
        u=x*angle.cos()+y*angle.sin()-rand(-.52*size,.52*size)
        v=y*angle.cos()-x*angle.sin()-rand(-.28*size,.28*size)
        d=t.where(rand()<.26,(u.square()+v.square()).sqrt()-rand(4,33),u+v.square()*rand(-.02,.02))
        aa=rand(.8,2.1)
        tone=rand(.04,.96)
        def cover(s,c):
            nonlocal out
            out=out+(c-out)*(.5-s/aa).clamp(0,1)
        cover(d+(rand()>.40)*1.e3,tone+v*rand(-.003,.003))
        cover(d.abs()-rand(-.8,1.5).exp(),t.where(rand()<.55,rand(.01,.18),tone))
    # Curved, parallel ink with varying pitch.
    angle=rand(0,6.283)
    u=x*angle.cos()+y*angle.sin()
    v=y*angle.cos()-x*angle.sin()
    pitch=rand(3.,12.)
    d=u+v.square()*rand(-.012,.012)+rand(-6,6)
    w=(d-pitch*(d/pitch).round()).abs()-rand(.55,1.75)
    cover(w+1e3*(rand()>.24),rand(.02,.96))
    soft=F.avg_pool2d(out,3,1,1)
    return (out+rand(-.03,.52)*(soft-out)).clamp(0,1)

def samples(n,device,phase=0):
    n0=64
    # Random subpixel offsets. Each pair describes the same scene.
    stores=[]
    x=(t.arange(-6,6,device=device)+.5)*.5
    l=t.sinc(x)*t.sinc(x/3)
    l/=l.sum()
    b=(x.abs()<.5).float()*.5
    filters=t.stack([t.outer(l,l),t.outer(b,b)]).view(2,1,12,12)
    for i in range(n//n0):
        h=patterns(n0,82,device)
        a,b=int(phase!=1),int(phase!=2)
        p=t.cat([h[:,:,:80,:80],h[:,:,a:80+a,b:80+b]]).contiguous()
        d=F.conv2d(p,filters,stride=2)
        blend=(t.rand(n0,1,1,1,device=device).repeat(2,1,1,1)**2)*.85-.09
        src=d[:,:1]+blend*(d[:,1:]-d[:,:1])
        sigma=(t.rand(n0,1,1,1,device=device).repeat(2,1,1,1)**2)*.008
        src=src+sigma*t.randn_like(src)
        clean=src.clamp(0,1).mul(219).round()/219
        h0=p[:,:,5:-5,5:-5]
        stores.append((clean.reshape(2,n0,1,35,35),h0.reshape(2,n0,1,70,70)))
    return [t.cat(parts,1) for parts in zip(*stores)]

class Upscale(nn.Module):
    def __init__(self,channels,depth):
        super().__init__()
        shape=[1]+[channels]*(depth-1)+[4]
        self.conv=nn.ModuleList([nn.Conv2d(i,o,3,padding=1) for i,o in zip(shape,shape[1:])])
        self.conv[-1].weight.data*=.2
        self.conv[-1].bias.data.zero_()
    def forward(self,x):
        z=x-.5
        for i,layer in enumerate(self.conv):
            z=layer(z)
            if i+1<len(self.conv):z=F.leaky_relu(z,.1)
        y=F.interpolate(x,scale_factor=2,mode='bilinear',align_corners=False)+F.pixel_shuffle(z,2)
        return y

def train(name,channels,depth,steps):
    device='mps' if t.backends.mps.is_available() else 'cpu'
    t.set_num_threads(4)
    t.manual_seed(641091)
    q=Upscale(channels,depth).to(device,memory_format=t.channels_last)
    opt=t.optim.Adam(q.parameters(),lr=.002,betas=(.9,.98))
    schedule=t.optim.lr_scheduler.CosineAnnealingLR(opt,steps,eta_min=.00013)
    tic=time.time()
    valid,gt=samples(128,device)
    print('Starting',name,device,len(q.conv),'stages',flush=True)
    for i in range(steps):
        if i%500==0:
            phase=i//500%3
            xl,yl=samples(2048,device,phase)
        idx=t.randint(0,xl.size(1),(32,),device=device)
        x=xl[:,idx].flatten(0,1).contiguous(memory_format=t.channels_last)
        y=yl[:,idx].flatten(0,1)
        opt.zero_grad(set_to_none=True)
        e=(q(x)-y)[:,:,10:-10,10:-10]
        # Weight small contrast errors, contours and inter-frame differences.
        a,b=int(phase!=1),int(phase!=2)
        motion=e[:32,:,a:,b:]-e[32:,:,:50-a,:50-b]
        dist=(e.square()+.00002).sqrt().mean()+2*e.square().mean()+.41*motion.abs().mean()+11*motion.square().mean()
        dist.backward()
        opt.step()
        schedule.step()
        if i==0 or (i+1)%500==0 or i+1==steps:
            with t.no_grad():
                delta=(q(valid[0])-gt[0])[:,:,10:-10,10:-10]
                score=-10*math.log10(delta.square().mean().item())
            print(i+1,'steps',round(score,4),'dB',round(time.time()-tic,1),'seconds',flush=True)
    return q

def export(q):
    p=q.cpu().state_dict()
    data=[]; offsets=[]
    for stage in range(5):
        w=p['conv.%d.weight'%stage].numpy()
        b=p['conv.%d.bias'%stage].numpy()
        assert np.isfinite(w).all() and np.isfinite(b).all()
        if stage==0:
            w=w[:,0,:,:].transpose(1,2,0)
        else:
            # Matrix columns hold four adjacent output channels per input.
            w=w.reshape(len(b)//4,4,4,4,3,3).transpose(4,5,2,0,3,1)
        params=np.concatenate([np.pad(b,(0,16-len(b))),w.flatten()])
        offsets.append(len(data)*2)
        data.extend(params.astype('<f2').view('<u2').tolist())
        data.extend([0]*((-len(data))%128))
    table='// Generated by train.py. FP16 bit patterns in Metal dispatch order.\n'
    table+='static const unsigned layerOffsets[5]={'+','.join(map(str,offsets))+'};\n'
    table+='static const uint16_t parameters[]={\n'
    for i in range(0,len(data),20):table+='    '+','.join(map(str,data[i:i+20]))+',\n'
    table+='};\n'
    Path('deps').mkdir(exist_ok=True)
    Path('deps/contour-data.h').write_text(table)

if __name__=='__main__':
    export(train('contours',16,5,18500))
