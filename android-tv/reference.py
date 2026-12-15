from pathlib import Path
from hashlib import sha256
raw=Path('deps/Anime4K_Upscale_CNN_x2_S.glsl').read_bytes()
assert sha256(raw).hexdigest()=='4c53ec2e287908f7ee7bcb266b0170421626d663576468b7d7dafc62962649a4'
license,*blocks=raw.decode().split('//!DESC ')
assert len(blocks)==5 and 'i0.y * 2 + i0.x' in blocks[4]
Path('assets/notices/Anime4K.txt').write_text(license.rstrip()+'\n')
for i,block in enumerate(blocks[:4]):
    source='''#version 310 es
precision mediump float;
precision highp int;
layout(local_size_x=16,local_size_y=8) in;
layout(rgba16f,binding=0) writeonly uniform highp image2D resultImage;
uniform sampler2D inputTexture;
#define READ(dx,dy) texelFetch(inputTexture,clamp(ivec2(gl_GlobalInvocationID.xy)+ivec2(dx,dy),ivec2(0),ivec2(1919,1079)),0)
'''
    if i==0:
        source+='#define go_0(dx,dy) READ(dx,dy)\n'
    else:
        source+='#define go_0(dx,dy) max(READ(dx,dy),0.)\n#define go_1(dx,dy) max(-READ(dx,dy),0.)\n'
    core=block[block.index('vec4 hook()'):].strip()
    assert core.count('mat4(')==(9 if i==0 else 18)
    source+=core+'\nvoid main(){imageStore(resultImage,ivec2(gl_GlobalInvocationID.xy),hook());}\n'
    Path('assets/cnn'+str(i)+'.glsl').write_text(source[:16]+license+source[16:])
