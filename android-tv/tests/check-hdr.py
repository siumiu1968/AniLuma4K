"""Validate tunneled HEVC and its decoded format, not the HDMI sink."""
import runpy, sys
from pathlib import Path

read=runpy.run_path(str(Path(__file__).resolve().parent.parent/'report-v2.py'))['summarize']
def verify(name, signal):
    if not name.isidentifier():raise ValueError('name')
    transfer={'HDR10':6,'HLG':7}[signal]
    r=read(name)
    f=r['steady_after_two_seconds']
    src=r['route']
    out=r.get('decoder_output',{})
    def check(ok,message):
        if not ok:raise ValueError(name+' '+message)
    check(r['outcome']=='complete' and r['parameters'].get('tunnel')==1,'incomplete tunnel')
    check(src.get('route')==signal and src.get('input')=='video/hevc','route')
    check(src.get('color')==6 and src.get('transfer')==transfer,'input primaries or transfer')
    check(out.get('primaries')==6 and out.get('transfer')==transfer and out.get('range')==2,'decoded format')
    check(out.get('width')==3840 and out.get('height')==2160,'decoded resolution')
    check('SIDEBAND' in r['video_layer']['composition_3840x2160'],'no UHD sideband layer')
    check(f['gaps']==f['ptsMiss']==f['reorder']==0 and abs(f['fps']-src['rate'])<.08,'cadence')
    check(abs(r['total']['rendered']-src['rate']*r['target_s'])<src['rate'],'frame count')
    check(r['max_android_thermal_status']==0,'thermal warning')
    if r['parameters'].get('aac'):
        check(r['audio_track_underflows']==0,'audio underrun')
        drift=r['timestamp_delta_ms']['delta']
        check(abs(drift)<1000/src['rate'],'A/V drift')
    print(name,signal,f['steady'],f['fps'],'passed')

if __name__=='__main__':
    if len(sys.argv)<2:raise SystemExit('usage: python3 tests/check-hdr.py name=HDR10 name=HLG')
    for arg in sys.argv[1:]:verify(*arg.split('='))
