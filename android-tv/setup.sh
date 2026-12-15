#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")"
export SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$HOME/Library/Android/sdk}}"
export BT="${BT:-$SDK/build-tools/36.0.0}" JAR="${JAR:-$SDK/platforms/android-36/android.jar}"
if [[ -n "${ANDROID_NDK_HOME:-}" && -z "${ANDROID_NDK_LLVM:-}" ]];then
    export ANDROID_NDK_LLVM="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/darwin-x86_64"
fi
if [[ ! -d "${ANDROID_NDK_LLVM:-deps/ndk}/sysroot" ]];then
    echo 'Set ANDROID_NDK_HOME to an Android NDK r27d installation.' >&2
    exit 1
fi
fetch_source() {
  if [[ ! -s "$1" ]];then
     curl -fsSL --retry 2 --max-time 180 --max-filesize 30000000 "$2" -o "$1.partial"
     printf '%s  %s\n' "$3" "$1.partial" |shasum -a 256 -c -
     mv "$1.partial" "$1"
  fi
  printf '%s  %s\n' "$3" "$1" |shasum -a 256 -c -
  if [[ ! -d "deps/$4" ]]; then tar xf "$1" -C deps; fi
}
mkdir -p deps
# Package the same verified weights as the browser player.
printf '%s  %s\n' 30d6a6f8cd8e0234627956255d5f983a8a83aa812dc46b7008537ee284e9f6df ../src/aiHdrAgcm.bin | shasum -a 256 -c -
cp ../src/aiHdrAgcm.bin assets/aiHdrAgcm.bin
fetch_source deps/turbo.tgz https://github.com/libjpeg-turbo/libjpeg-turbo/releases/download/3.2.0/libjpeg-turbo-3.2.0.tar.gz 6f30092cef9fb839779646608f4ee14ae3cbac989c47fa05e841b0841f09878e libjpeg-turbo-3.2.0
fetch_source deps/avsrc.tar.xz https://ffmpeg.org/releases/ffmpeg-9.1.tar.xz 1a4d394ae63d190a526cd052eb4415c156b5c5e2df37efab41a7de0b8fde2433 ffmpeg-9.1
bash turbo.sh
bash av.sh
USE_AV=1 bash native.sh
bash kv-prepare.sh
bash kv-native.sh
bash clips.sh
bash scene.sh
python3 patterns.py
bash build.sh
