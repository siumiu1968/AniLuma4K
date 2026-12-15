"""Validate a finite screen-off trial. No panel or HDMI presentation is inferred."""
from pathlib import Path
import json,re,runpy

base=Path(__file__).resolve().parent
tools=runpy.run_path(str(base.parent/'report-v2.py'))
latest,metrics,fields=(tools[k] for k in ('latest','metrics','fields'))

def read(name, require_realtime=False):
    if not re.fullmatch('[a-z][a-z0-9_]+',name):raise ValueError('trial name')
    def data(suffix):
        return (base/(name+suffix)).read_text()
    def check(ok,message):
        if not ok:raise ValueError(name+' '+message)
    args=data('.args').strip()
    check(args.startswith('silent '),'wrong test type')
    opts=fields(args)
    seconds=int(args.split()[1])
    power=data('.power')
    wakes=re.findall(r'mLastWakeTime=(\d+)',power)
    check(re.findall(r'mWakefulness=(\w+)',power)==['Asleep']*2 and
          len(wakes)==2 and wakes[0]==wakes[1],'sleep continuity')
    log=data('.log')
    queue=latest(log,'privateQueue ')
    stats=latest(log,'privateStats ')
    n=stats.get('consumed',0)
    run=data('.run')
    check(n>48 and 'INSTRUMENTATION_CODE: -1' in run and
          'INSTRUMENTATION_RESULT: checked='+str(n) in run.splitlines(),'incomplete trial')
    check(queue.get('width')==3840 and queue.get('height')==2160 and
          all(r.get('interactive') is False for r in (queue,stats)) and 'interactive=true' not in log,'private queue')
    health=metrics(log,'health ')
    peak=max(h['thermal'] for h in health)
    check(peak<2 and not any(h['low'] for h in health),'resource guard')
    row=dict(seconds=seconds,options=opts,asleep_unchanged=True,peakThermalStatus=peak,
             rssMaxKiB=max(h['rssKiB'] for h in health),queue=queue,stats=stats)
    dec=latest(log,'privateDecoder ')
    if dec:
        remote=opts.get('lan')==1
        den=1001 if opts.get('clip') in (5,9) else 1000
        expected=(seconds*24000+den//2)//den
        tx=json.loads(data('-lan.json')) if remote else {}
        sdr=tx.get('mode')=='sdr-quality'
        colour=(3,1,2) if sdr else (6,6,2)
        check((dec['width'],dec['height'])==(3840,2160) and
              (dec['transfer'],dec['primaries'],dec['range'])==colour,'unexpected size or colour')
        check(stats['ptsMismatch']==stats['dataSpaceChanges']==0 and n==expected and
              stats['measured']==n-48,'decoded count or timing')
        row['decoder']=dec
        if remote:
            link=latest(log,'localLink ')
            relay=latest(log,'relay received=')
            tx.setdefault('mode','light')
            check(link.get('tls')==tx['protocol']=='TLSv1.3' and link['route']=='direct','local TLS')
            check(tx['frames']==n==relay['consumed']==relay['received'] and
                  stats['aacPackets']==relay['AAC']==relay['fed']==n*2*den//1024,'packet continuity')
            check(tx['seconds']==seconds and tx.get('clock_den',1000)==den,'stream clock')
            # A decoder can publish a zero-filled descriptor even on Rec.709.
            # Older trials recorded key presence only. Never infer HDR from it.
            if not sdr:check(dec['staticInfo'],'missing PQ descriptor')
            if 'nonzeroBytes' in dec:
                check((dec['nonzeroBytes']==0)==sdr and (sdr or dec['descriptorSize']==25),'static metadata')
            row.update(link=link,relay=relay,sender=tx)
    else:
        gpu=latest(log,'windowStats ')
        out=latest(log,'output ')
        check(gpu['submitted']==n and gpu['sourceMismatch']==0 and
              stats['measured']+stats['unknown']==n-48,'GPU input')
        check(queue.get('depth',1)==opts.get('depth',1),'queue depth')
        check(out['path']==opts['path'] and out['paced']==bool(opts.get('pace',1)),'program config')
        row.update(bits=out['bits'],sourceMismatch=0)
        pq=latest(log,'pqCheck ')
        if opts.get('checkpq'):
            check(pq['levels']>256 and pq['maxCodeError']<=1,'10-bit round trip')
            row['pq']=pq
        if require_realtime:
            check(out['paced'] and stats['unknown']==0,'missing GPU completion proof')
            check(abs(n-seconds*24)<=4,'GPU count')
    if require_realtime:
        check(stats['missedDeadline']==0 and abs(stats['completeFps']-(24000/1001 if opts.get('clip') in (5,9) else 24))<.1,
              'deadline or cadence')
        if row.get('relay'):check(row['relay']['dry']==0,'starved')
    return row

if __name__=='__main__':
    import argparse
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('--realtime',action='store_true')
    p.add_argument('runs',nargs='+')
    a=p.parse_args()
    for name in a.runs:
        r=read(name,a.realtime)
        s=r['stats']
        late=s['missedDeadline'] if r['options'].get('pace',1) else 'n/a'
        print(name,s['consumed'],'images',s['completeFps'],'fps',late,'late')
