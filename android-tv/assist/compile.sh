#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p deps
# Use the same 8-unit residual and texture kernel as the standalone TV version.
python3 - <<'PY'
from pathlib import Path
up=Path('assets/upsample.glsl').read_text().split('//MODEL')[1].split('vec3 column(')[0]
# HYBRID does not use the alternative Laplacian term.
up='\n'.join(line for line in up.splitlines() if 'float lap=' not in line)
src=Path('assets/model9.glsl').read_text()+up
src=src.replace('mat4','float4x4').replace('vec4','float4').replace('vec3','float3').replace('vec2','float2')
Path('deps/sr-student.h').write_text(src)
PY
xcrun -sdk macosx metal -c -I deps assist/PQ.metal -o deps/pq.air
xcrun -sdk macosx metal -c assist/Contour.metal -o deps/detail.air
xcrun -sdk macosx metallib deps/pq.air deps/detail.air -o deps/pq.metallib
xcrun clang -framework Foundation -framework AVFoundation -framework CoreVideo -framework CoreMedia -framework VideoToolbox -framework Metal -O3 -fobjc-arc -Wno-deprecated-declarations -I. assist/RenderPQ.m -o deps/RenderPQ
