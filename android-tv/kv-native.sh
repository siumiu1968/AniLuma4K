#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")"
source env.sh
mkdir -p lib/armeabi-v7a
K=deps/kvazaar-2.3.2/src
test -s deps/kvobj/libkv.a || bash kv-prepare.sh
"$CC" --target="$TGT" --sysroot="$SYS" $FLAGS -fvisibility=hidden -std=gnu11 -DNDEBUG -DKVZ_BIT_DEPTH=10 -Ideps/kvobj -I"$K" -c kv10.c -o deps/kv10.o
LIBRT=$(find "$ND/lib" -name libclang_rt.builtins-arm-android.a |head -1)
"${LLD:-$BT/lld}" -flavor gnu -m armelf_linux_eabi -shared --gc-sections --no-undefined -soname libkvprobe.so -z max-page-size=16384 -o lib/armeabi-v7a/libkvprobe.so "$LIB/crtbegin_so.o" deps/kv10.o deps/kvobj/libkv.a "$LIBRT" -L"$LIB" -lc -lm -ldl -llog -landroid "$LIB/crtend_so.o"
