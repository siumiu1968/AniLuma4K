from pathlib import Path
import numpy as np, json, re
D=Path('deps')
def read(f):return np.fromfile(D/f,'<f4')
reference=read('js.raw').reshape(12,-1)[:,6:].reshape(12,17,17,17,4)[:,:,:,:,:3]
full=read('js33.raw').reshape(12,-1)[:,6:].reshape(12,33,33,33,4)[:,:,:,:,:3]
calc=read('actual-arm.raw').reshape(12,2,17,17,17,4)[...,:3]
mac=read('mac-cal.raw').reshape(12,-1)[:,6:].reshape(12,17,17,17,4)[:,:,:,:,:3]
diff=np.abs(reference-calc[:,0]);tvdiff=np.abs(mac-calc[:,1])
assert np.all(np.isfinite(calc)) and diff.max()<0.0001 and tvdiff.max()<0.0003
def trilinear(data):
  for ax in (1,2,3):
    a=np.moveaxis(data,ax,0)
    b=np.empty((33,*a.shape[1:]),np.float32)
    b[::2]=a
    b[1::2]=(a[:-1]+a[1:])/2
    data=np.moveaxis(b,0,ax)
  return data
def err(e):
    return {'mae':float(e.mean()),'p95':float(np.percentile(e,95)),'p99':float(np.percentile(e,99)),'max':float(e.max())}
def nits(code):
    t=np.maximum(code.astype(np.float64),0)**(32./2523)
    return 10000*(np.maximum(0,t-3424./4096)/(2413./128-2392./128*t))**(16384./2610)
timing=Path('tests/arm-accuracy.log').read_text()
def millis(k):return np.array(json.loads(re.search(k+r'=([^\n]+)',timing)[1]))/1000.
l=np.arange(17)
dr=nits(calc[:,1,l,l,l,:])
assert (np.diff(dr,axis=1)>0).all()
res={'scenes':12,'lattice':17,'matching_lattice_raw_pq':err(diff),'matching_calibration_arm_vs_host':err(tvdiff),'raw_17_interpolated_vs_web_33_legal_10bit_code_error':err(abs(full-trilinear(calc[:,0]))*876),'neutral_17_step_monotone':True,'white_encoded_nits_range':[float(dr[:,-1].min()),float(dr[:,-1].max())],'black_nits_max':float(dr[:,0].max()),'calibrated_table_median_ms':float(np.median(millis('pq_us'))),'calibrated_table_max_ms':float(millis('pq_us').max()),'raw_table_median_ms':float(np.median(millis('raw_us')))}
print(json.dumps(res,indent=2))
Path('tests/agcm-accuracy.json').write_text(json.dumps(res,indent=2)+'\n')
