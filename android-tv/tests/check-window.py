"""Verify source-cadence playback of a specific quality level from the lab journal."""
import runpy, sys
from pathlib import Path

read=runpy.run_path(str(Path(__file__).resolve().parent.parent/'report-v2.py'))['summarize']
def verify(name,path):
    if not name.isidentifier():raise ValueError('name')
    result=read(name)
    total=result['total']
    rate=result['route'].get('rate',24.0)
    def check(state,desc):
        if not state:raise ValueError(name+' '+desc)
    check(result['outcome']=='complete','incomplete')
    check(result.get('egl',{}).get('paced') and not result['parameters'].get('stress'),'requires timed playback')
    check(total.get('activePath')==path and total.get('switches')==0,'changed profile')
    check(result['audio_track_underflows']==0,'missing audio clock or underflow')
    check(result['video_layer']['composition_3840x2160']==['DEVICE'],'no UHD hardware layer')
    check(result['video_layer'].get('client_samples_4k')==0,'client composition')
    check(result['max_android_thermal_status']==0,'thermal warning')
    check(total['measured']==total['submitted']-48 and total['measured']>0,'incomplete frame accounting')
    check(total['sourceMismatch']==total['unconfirmed']==total['longGaps']==0,'frame loss or gap')
    check(abs(total['presentFps']-rate)<.05 and abs(total['submitted']-result['target_s']*rate)<5,'cadence')
    timing=result.get('intervals_ms',{})
    if 'over1p4' in timing:
        check(timing['count']==total['measured']-1,'incomplete presentation intervals')
        check(timing['p99']<=1400/rate,'irregular presentation cadence')
    av=result['timestamp_delta_ms']
    check(max(abs(av['p05ms']),abs(av['p95ms']))<1000/rate,'timestamp spread')
    means=result['sync_block_mean_ms']
    check(max(abs(means['min']),abs(means['max']),abs(result['sync_final_ms']))<1000/rate,'clock drift')
    check(av['count']>=total['measured']/4,'insufficient A/V samples')
    work=result.get('work',{})
    if work.get('completed'):
        check(work['completed']==total['measured'] and work['marginP05ms']>0,'incomplete or late render fences')
    print(name,path,total['measured'],total['presentFps'],'passed')

if __name__=='__main__':
    if len(sys.argv)<2:raise SystemExit('usage: python3 tests/check-window.py name=path ...')
    for arg in sys.argv[1:]:
        name,path=arg.split('=')
        verify(name,int(path))
