#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")"
source env.sh
mkdir -p deps/kvobj
file=deps/kv.tgz
if [[ ! -s $file ]];then
    curl -fsSL --retry 2 --max-time 120 --max-filesize 14500000 'https://codeload.github.com/ultravideo/kvazaar/tar.gz/refs/tags/v2.3.2' -o "$file"
fi
echo "ddd0038696631ca5368d8e40efee36d2bbb805854b9b1dda8b12ea9b397ea951  $file" |shasum -a256 -c -
test -d deps/kvazaar-2.3.2 || tar xf "$file" -C deps
K=deps/kvazaar-2.3.2/src
sed 's/@PROJECT_VERSION@/2.3.2/' "$K/version.h.in" >deps/kvobj/version.h
diff -Bq "$K/../LICENSE" assets/notices/Kvazaar.txt
export TGT SYS FLAGS CC K
find "$K" -maxdepth 1 -type f -name '*.c' ! -name 'encmain.c' ! -name 'cli.c' ! -name 'yuv_io.c' >deps/kvobj/paths
find "$K"/strategies -name '*.c' >>deps/kvobj/paths
echo "$K"/extras/libmd5.c >>deps/kvobj/paths
xargs -P 5 -n1 bash -c '
   set -e
   f=$1
   tag=${f#"$K/"}
   obj="deps/kvobj/${tag//\//_}.o"
   if [[ ! -f "$obj" || "$f" -nt "$obj" ]];then
      "$CC" --target="$TGT" --sysroot="$SYS" $FLAGS -fvisibility=hidden -std=gnu11 -fno-strict-aliasing -DNDEBUG -DKVZ_BIT_DEPTH=10 -DKVZ_DLL_EXPORTS -DPIC -Ideps/kvobj -I"$K" -I"$K"/extras -Wno-deprecated-declarations -c "$f" -o "$obj"
   fi
' kvcompile <deps/kvobj/paths
llvm-ar rcs deps/kvobj/libkv.a deps/kvobj/*.o
