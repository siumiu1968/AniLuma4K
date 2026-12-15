#!/usr/bin/env python3
"""Derive timing and layer evidence from the TV's sampled trial journals."""
from pathlib import Path
import re,json,statistics as stats,sys
T=Path('tests')
def rows(s,marker):
    return [x for x in s.splitlines() if x.startswith(marker)]
def asvalue(v):
    if v in ('true','false'):return v=='true'
    if re.fullmatch('-?\\d+',v):return int(v)
    try:return float(v)
    except ValueError:return v
def fields(s):
    return {k:asvalue(v) for k,v in re.findall(r'([\w%]+)=([^ ]+)',s)}
def subset(d,*keys):return {k:d[k] for k in keys if k in d}
def metrics(s,prefix):return [fields(x) for x in rows(s,prefix)]
def latest(s,prefix):
    a=metrics(s,prefix);return a[-1] if a else {}
def value(d,k):
    return [x[k] for x in d if k in x]
def span(a):
    if not a:return {}
    return dict(first=a[0],min=min(a),median=stats.median(a),max=max(a),last=a[-1])
def read(p):return p.read_text() if p.exists() else ''
def summarize(name):
    s=read(T/f'{name}.log')
    if not s.strip():raise ValueError(name)
    samples=read(T/f'{name}.samples')
    layer=read(T/f'{name}.plane')
    opts=read(T/f'{name}.args').split()
    mode=opts[0];goal=int(opts[1])*1000
    cfg=fields(' '.join(opts[2:]))
    window=bool(rows(s,'windowStats ms='))
    total=latest(s,'windowStats ms=' if window else 'measure ms=')
    ms=total.get('ms',0)
    steady=latest(s,'steady=')
    timing=latest(s,'timing ')
    av=rows(s,'A/V ')
    link=latest(s,'relay received=')
    health=metrics(s,'health timeMs=')
    audio=latest(s,'audioSink ')
    blocks=metrics(s,'clock blockMs=')
    rate=latest(s,'policy ')
    errors=re.findall(r'^(?:failure |stop thermal|overload stop|exit cause=).*$',s,re.M)
    width=re.findall(r'post media-info: (\d+)/(\d+), rate=(\d+), hdr=(\d+/[\w+.-]+), transfer=(\d+)',layer)
    vsc=re.findall(r'vsc-update: in=0/0/(\d+)/(\d+), out=0/0/(\d+)/(\d+), hdr=(\d+)',layer)
    outcome='complete' if ms>=goal-50 and 'exit mode=' in s and not errors else 'incomplete'
    result={'mode':mode,'parameters':cfg,'target_s':goal//1000,'actual_s':ms/1000,'outcome':outcome,
            'route':rate,'trigger':errors,'total':total,'steady_after_two_seconds':steady,'intervals_ms':timing,
            'video_loops':len(rows(s,'video loopFrames=')),'audio_loops':len(rows(s,'audio loop=')),
            'audio_track_underflows':max(value(health,'underruns')+([audio['underflows']] if 'underflows' in audio else []),default=None),
            'max_positive_write_gap_us':audio.get('maxWriteGapUs'),
            'low_memory':any(value(health,'low')),
            'resident_MiB':span([round(a/1024,1) for a in value(health,'rssKiB') if a>=0]),
            'native_MiB':span([round(a/1024,1) for a in value(health,'nativeKiB') if a>=0]),
            'available_MiB':span(value(health,'availMiB')),
            'temperature_C':span([round(float(x),1) for x in re.findall(r'mValue=([\d.]+), mType=0, mName=rtk-thermal',samples) [1::2]]),
            'max_android_thermal_status':max(value(health,'thermal')+[int(v) for v in re.findall('Thermal Status: (\\d+)',samples)],default=None),
            'video_layer':{'post_info':width,'vsc':vsc,'sideband_samples_4k':len(re.findall(r'SIDEBAND.*?3840\s+2160',samples)),
                           'sample_count':len(re.findall(r'^\d{9,12}$',samples,re.M)),
                           'native_display_ui':re.findall(r'(?:Physical|Override) size: \d+x\d+',layer)}}
    # The first thermal reading in each pair is the service cache.
    # Keep the second entry from the live HAL section.
    soc=[float(x) for x in re.findall(r'mValue=([\d.]+), mType=0, mName=soc_max',samples)[1::2]]
    if soc:result['temperature_C']=span(soc)
    decoded=latest(s,'decoded width=')
    if decoded:result['decoder_output']=subset(decoded,'width','height','primaries','transfer','range','staticInfo')
    result['video_layer']['composition_3840x2160']=sorted(set(re.findall(r'\|\s*(DEVICE|CLIENT|SIDEBAND)\s*\|[^\n]+?\|\s*0\s+0\s+3840\s+2160\s*\|',layer)))
    if window:
        for comp in ('DEVICE','CLIENT'):
            result['video_layer'][comp.lower()+'_samples_4k']=len(re.findall(comp+r'.*?3840\s+2160',samples))
        result['steady_after_two_seconds']={'steady':total['measured'],'fps':total['presentFps'],'gaps':total['longGaps'],'maxGapMs':total['maxGapMs']}
        if 'sourceMismatch' in total:result['source_pts_mismatch']=total['sourceMismatch']
        if 'unconfirmed' in total:result['unconfirmed_presentations']=total['unconfirmed']
        work=latest(s,'work processCpuMs=')
        if work and work.get('wallMs',0)>0 and total.get('submitted',0)>0:
            work['process_cpu_ms_per_frame']=round(work['processCpuMs']/total['submitted'],3)
            work['process_cpu_per_one_core_pct']=round(100*work['processCpuMs']/work['wallMs'],2)
            if not work.get('completed'):work={k:v for k,v in work.items() if not k.startswith('margin')}
            if not work.get('swapSamples'):work={k:v for k,v in work.items() if not k.startswith('swapToReady')}
            result['work']=work
        budget=metrics(s,'budget frame=')
        if budget:result['load_adaptation']=budget
        lead=metrics(s,'lead minUs=')
        if lead:
            result['startup_min_lead_us']=lead[-1]['startMinUs']
            result['min_lead_us']=min(value(lead,'minUs'))
        sync=latest(s,'sync count=')
        if sync:result['timestamp_delta_ms']=sync
        if blocks:
            result['sync_block_mean_ms']=span(value(blocks,'blockMs'))
            result['sync_final_ms']=blocks[-1]['lastMs']
        result['clear_tiles']='tiles clear=true' in s
        win=latest(s,'window ')
        result['egl']=dict(win,**latest(s,'output width='))
        if win.get('pq'):
            first=latest(s,'AGCM firstMs=')
            applied=latest(s,'AGCM scheduled=')
            if first:result['color_lut']=dict(first,**applied)
            verified=latest(s,'pqCheck values=')
            if verified:result['pq_reference']=verified
            result['egl']['back_buffer']=latest(s,'buffer format=')
            result['egl']['pq_layer']='dataspace=BT2020_PQ' in layer
            result['egl']['opaque_pq_layer']=bool(re.search(r'isOpaque=true[^\n]*dataspace=BT2020_PQ',layer))
            result['egl']['source']=next(iter(re.findall(r'^source=([\w.]+)',s,re.M)),None)
        validation=read(T/f'{name}-present.json')
        if validation:result['separate_layer_timing']=json.loads(validation)
    if av and blocks:
        trace=value(blocks,'blockMs')
        m=fields(av[-1])
        section=4 if goal>180000 else 15
        k=min(max(1,len(trace)//2),section)
        times=[v['ms'] for v in metrics(s,'measure ms=')][-len(trace):]
        if len(times)==len(trace) and len(trace)>2:
            x0=stats.mean(times);y0=stats.mean(trace)
            den=sum((q-x0)**2 for q in times)
            slope=round(1e6*sum((x-x0)*(y-y0) for x,y in zip(times,trace))/den,3) if den else None
        else:slope=None
        result['timestamp_delta_ms']={'count':m['samples'],'p05_p50_p95':list(map(int,m['ms'].split(','))),
              'first_window':round(stats.mean(trace[:k]),3),'last_window':round(stats.mean(trace[-k:]),3),
              'delta':round(stats.mean(trace[-k:])-stats.mean(trace[:k]),3),'linear_fit_ppm':slope,
              'block_ms':span(trace),'callback_latency_median':m['callbackDelayMs']}
    elif av:
        raw=fields(av[-1])
        if raw.get('samples') and 'ms' in raw:
            result['timestamp_delta_ms']={'count':raw['samples'],'p05_p50_p95':list(map(int,raw['ms'].split(','))),
                                          'callback_latency_median':raw.get('callbackDelayMs')}
    elapsed=metrics(s,'elapsedUs=')
    if elapsed:
        result['clock_relative_to_monotonic_us']={k:span(value(elapsed,k)) for k in ('elapsedUs','videoRelativeUs','audioRelativeUs')}
    trim=metrics(s,'clockTrim ')
    tuned=[t for t in trim if t.get("locked") is True]
    if tuned:
        errs=[t['contentUs']-t['referenceUs'] for t in tuned]
        result['pcm_clock_trim']={
            'last':tuned[-1],'windows':len(tuned),'stopped':any(t['stopped'] for t in tuned),
            'measured_video_minus_pcm_clock_us':span(value(tuned,'rawUs')),
            'estimated_video_minus_audio_media_us':span(value(tuned,'contentUs')),
            'estimated_offset_from_reference_us':span(errs),
            'p95_absolute_offset_from_reference_us':sorted(map(abs,errs))[int(.95*(len(errs)-1))]}
    if link:result['host_assisted']=link
    if rows(s,'ready='):
        result['SR']={'producer':latest(s,'produced='),'gpu':latest(s,'source=') if 'meanMs AVC=' in s else {},
                      'queue':latest(s,'ready='),'prebuffer':latest(s,'buffered=')}
    return result
if __name__=='__main__':
    if len(sys.argv)>1:
        for n in sys.argv[1:]:
            r=summarize(n)
            a=r.get('timestamp_delta_ms',{})
            print(n,r['outcome'],r['actual_s'],r['steady_after_two_seconds'],r['temperature_C'],r['resident_MiB'],a.get('delta'),a.get('linear_fit_ppm'))
    else:
        data={'units':'duration measured after prefill, first 2s excluded from steady fps, timestamps include startup, AV = video PTS minus AudioTrack time. Thermal sensor sampled at intervals. No panel or speaker measurement.',
             'playback':{}}
        for file in sorted(T.glob('*.args')):
            args=file.read_text().split()
            if args[0] not in ('live','hevc','motion','smart','link','window'):continue
            if not read(file.with_suffix('.log')).strip():continue
            result=summarize(file.stem)
            target=read(file.with_suffix('.device')).strip()
            if target:result['device']=target
            data['playback'][file.stem]=result
        (T/'playback.json').write_text(json.dumps(data,indent=2)+'\n')
        for name,d in data['playback'].items():
            print(name,d['actual_s'],d['outcome'],d['steady_after_two_seconds'].get('fps'),d['steady_after_two_seconds'].get('ptsMiss'),d['max_android_thermal_status'])
