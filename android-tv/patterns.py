"""Generate legal-range BT.2020 test ramps. All frames generated locally."""
import sys, subprocess, json
from pathlib import Path
import numpy as np

def pq(l):
    a=np.maximum(0,l/10000.)**(2610./16384.)
    return ((3424./4096.+2413./128.*a)/(1+2392./128.*a))**(2523./32.)
def hlg(l):
    scene=(np.maximum(l,0)/1000.)**(1/1.2)
    return np.where(scene<=1/12,np.sqrt(3*scene),.17883277*np.log(np.maximum(12*scene-.28466892,1.e-10))+.55991073)
def ramp(transfer):
    y,x=np.ogrid[:2160,:3840]
    i=np.minimum(x//320,11)
    steps=np.array([0,0.005,0.02,0.1,.5,1,4,10,40,80,160,400])
    targets=np.where(y<192,steps[i],3+35*(x/3839.)**2)
    fun=pq if transfer=='pq' else hlg
    y10=np.rint(fun(targets)*876+64).astype('<u2')
    uv10=np.full((1080,1920),512,dtype='<u2')
    # Uncoloured patches allow conversion between full- and limited-range without matrix artefacts.
    ff=['ffmpeg','-nostdin','-hide_banner','-loglevel','error','-y','-f','rawvideo','-pix_fmt','yuv420p10le','-s','3840x2160','-r','24','-i','-','-an','-c:v','libx265','-preset','ultrafast','-tag:v','hvc1','-x265-params']
    params='log-level=error:pools=4:frame-threads=2:keyint=24:bframes=0:scenecut=0:crf=12:range=limited:repeat-headers=1:colorprim=bt2020:colormatrix=bt2020nc'
    if transfer=='pq':
        params+=':transfer=smpte2084:hdr10=1:master-display=G(8500,39850)B(6550,2300)R(35400,14600)WP(15635,16450)L(4000000,50):max-cll=400,30'
    else:params+=':transfer=arib-std-b67'
    fn='assets/'+transfer+'.mp4'
    enc=subprocess.Popen(ff+[params,'-color_primaries','bt2020','-color_trc','smpte2084' if transfer=='pq' else 'arib-std-b67','-colorspace','bt2020nc','-movflags','faststart',fn],stdin=subprocess.PIPE)
    uv=uv10.tobytes()*2
    for n in range(96):
        left=round(1600+1460*np.sin(n*np.pi/48))
        frame=y10.copy()
        for displacement,peak in enumerate([80,160,240,400]):
            frame[418+displacement*332:602+displacement*332,left:left+360]=round(fun(peak)*876+64)
        enc.stdin.write(frame.tobytes())
        enc.stdin.write(uv)
        if n%8==0:
            yy=np.rint((frame.astype(float)-64.)*255/876).clip(0,255).astype('uint8')
            data=yy.tobytes()+bytes((128,))*(2*1920*1080)
            subprocess.run(['ffmpeg','-nostdin','-v','error','-y','-f','rawvideo','-pix_fmt','yuvj420p','-s','3840x2160','-i','-','-an','-frames:v','1','-c:v','mjpeg','-q:v','2','-huffman','default','assets/%s-%02d.jpg'%(transfer,n//8)],input=data,check=True)
    enc.stdin.close()
    assert enc.wait()==0
    measured=subprocess.check_output(['ffmpeg','-v','error','-nostdin','-i',fn,'-frames:v','1','-pix_fmt','yuv420p10le','-f','rawvideo','-'])
    check=np.frombuffer(measured,dtype='<u2')[:3840*2160].reshape(2160,3840)
    ref=y10[68,160::320].astype(int)
    actual=check[68,160::320].astype(int)
    assert np.max(abs(ref-actual))<=3
    return dict(nits=steps.tolist(),expected=ref.tolist(),decoded=actual.tolist(),max_diff=int(np.max(abs(ref-actual))))
if __name__=='__main__':
    result={tr:ramp(tr) for tr in ('pq','hlg')}
    Path('tests/hdr-patches.json').write_text(json.dumps(result,indent=2)+'\n')
    print(result)
