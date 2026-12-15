"""Encode synthetic pans. Match the TV chart and motion compensation."""
import json,os,runpy,subprocess as sp,tempfile
from pathlib import Path
import numpy as np

root=Path(__file__).resolve().parent.parent
def test(axis,mbps):
    os.environ['INK_DIRECTION']=axis
    ink=runpy.run_path(str(root/'tests/ink.py'))
    ink['prepare']()
    # Some ffmpeg builds omit the VUI on the synthetic chart. Set it
    # explicitly, copying the compressed pictures without recompression.
    sp.run(['ffmpeg','-nostdin','-v','error','-y','-i','deps/ink.mp4','-c:v','copy',
            '-bsf:v','h264_metadata=colour_primaries=1:transfer_characteristics=1:matrix_coefficients=1',
            '-color_primaries','bt709','-color_trc','bt709','-colorspace','bt709','deps/sr709.mp4'],check=True)
    W,H=ink['W'],ink['H']
    rate=str(mbps)
    cmd=[str(root/'deps/RenderPQ'),'48','0',rate,'0','0','sdr-quality']
    clip=sp.check_output(cmd)
    cmd=['ffmpeg','-nostdin','-v','error','-f','hevc','-i','pipe:0','-an','-vf',
        "select='gte(n,8)',extractplanes=y,crop=896:512:1472:824",'-frames:v','24',
        '-pix_fmt','gray10le','-threads','2','-f','rawvideo','pipe:1']
    plane=sp.check_output(cmd,input=clip)
    y=np.frombuffer(plane,'<u2').reshape(ink['N'],H,W).astype('f4')*.25
    scores=ink['score'](y)
    if scores['psnr_db']<18:raise ValueError('frame alignment')
    return scores
if __name__=='__main__':
    out={'method':'Same charts as the Android tests. 48-frame 24 Hz 4K HEVC Main10 Rec.709, 40 Mbps target. Decode and align frames 8 through 31 before scoring. Edge metrics are limited-range, in 8-bit Y codes.','pans':{}}
    with tempfile.TemporaryDirectory(dir=root/'deps') as tmp:
        here=Path.cwd()
        try:
            os.chdir(tmp)
            Path('deps').mkdir()
            Path('deps/pq.metallib').symlink_to(root/'deps/pq.metallib')
            for axis in ['x','y','xy']:
                v=out['pans'][axis]=test(axis,40)
                print(axis,*v.values(),flush=True)
        finally:
            os.chdir(here)
    (root/'tests/assist-ink.json').write_text(json.dumps(out,indent=2)+'\n')
