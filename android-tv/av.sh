source env.sh
export TOOL_DIR="$PWD/deps" SYS LIB REAL_CC="$CC" TGT FLAGS ND
export BUILTINS=$(find "$ND/lib" -name libclang_rt.builtins-arm-android.a|head -1)
mkdir -p deps/avbuild
cat > deps/av-cc <<'WRAP'
#!/bin/bash
set -eu
# Keep the paths used by FFmpeg assertions consistent across make versions.
args=()
for arg in "$@"; do
    case "$arg" in
        src/*) arg="./$arg" ;;
        -Isrc/) arg="-I./src/" ;;
    esac
    args+=("$arg")
done
set -- "${args[@]}"
case " $* " in
  *" -c "*|*" -S "*|*" -M "*|*" -E "*|*" -MM "*|*" --version "*|*" -dumpversion "*)
    exec "$REAL_CC" --target="$TGT" --sysroot="$SYS" $FLAGS "$@"
  ;;
esac
exec "$REAL_CC" --target="$TGT" --sysroot="$SYS" $FLAGS -fuse-ld="$ND/bin/ld.lld" -nostdlib "$LIB/crtbegin_dynamic.o" "$@" "$BUILTINS" -L"$LIB" -lm -lc -ldl "$LIB/crtend_android.o"
WRAP
chmod +x deps/av-cc
cd deps/avbuild
../ffmpeg-9.1/configure --cc="$TOOL_DIR/av-cc" --as="$TOOL_DIR/av-cc" --ar="$ND/bin/llvm-ar" --nm="$ND/bin/llvm-nm" --ranlib="$ND/bin/llvm-ranlib" --enable-cross-compile --arch=arm --cpu=armv7-a --target-os=android --disable-everything --disable-network --disable-autodetect --disable-programs --disable-doc --disable-avdevice --disable-avformat --disable-avfilter --disable-swscale --disable-swresample --disable-stripping --disable-hwaccels --disable-debug --disable-shared --enable-static --enable-pic --enable-pthreads --enable-neon --enable-asm --enable-decoder=h264 --extra-cflags='-O3 -fvisibility=hidden -fno-math-errno' --disable-symver
make -j 6 libavcodec/libavcodec.a libavutil/libavutil.a
