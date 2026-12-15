"""Compare a fixed reconstruction against bilinear on registered inputs."""
import json, sys
from pathlib import Path

def verify(mode, reference, charts):
    def compare(file):
        data=json.loads(file.read_text())
        return data,data['modes']['0'],data['modes'][str(mode)]
    _,base,test=compare(reference)
    def check(passed,what):
        if not passed:raise ValueError(f'{mode} {what}')
    check(test['psnr_db']>base['psnr_db'] and test['ssim_8x8']>base['ssim_8x8'],'scene detail')
    check(test['subpixel_rmse']<base['subpixel_rmse'],'subpixel error')
    if base.get('contours',{}).get('edge_rmse') is not None:
        b,t=base['contours'],test['contours']
        check(t['edge_rmse']<b['edge_rmse'],'scene edge error')
        check(abs(t['edge_strength_pct']-100)<abs(b['edge_strength_pct']-100),'scene edge strength')
        print(mode,'scene edge RMSE',b['edge_rmse'],t['edge_rmse'],'flat RMSE',b['flat_rmse'],t['flat_rmse'])
    seen=set()
    for file in charts:
        doc,base,test=compare(file)
        direction=tuple(doc['motion_px_per_frame'])
        seen.add(direction)
        check(test['edge_rmse']<base['edge_rmse'],f'{direction} line error')
        check(abs(test['edge_strength_pct']-100)<abs(base['edge_strength_pct']-100),f'{direction} line strength')
        check(test['edge_shimmer_rms']<=base['edge_shimmer_rms'],f'{direction} line shimmer')
        print(mode,direction,'edge RMSE',test['edge_rmse'],'edge shimmer',test['edge_shimmer_rms'],
              'halo p95 (bilinear, enhanced)',base['halo_p95'],test['halo_p95'])
    check(seen=={(1,0),(0,1),(1,1)},'missing motion direction')

if __name__=='__main__':
    if len(sys.argv)!=6:raise SystemExit('usage: python3 tests/check-quality.py mode scenes.json x.json y.json xy.json')
    verify(int(sys.argv[1]),Path(sys.argv[2]),list(map(Path,sys.argv[3:])))
