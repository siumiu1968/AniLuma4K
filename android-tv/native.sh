source env.sh
mkdir -p lib/armeabi-v7a
EXTRA_INC=""
EXTRA_LIB=""
if [[ "${USE_AV:-0}" == 1 ]];then
  EXTRA_INC="-DPROBE_AV=1 -Ideps/avbuild -Ideps/ffmpeg-9.1"
  EXTRA_LIB="deps/avbuild/libavcodec/libavcodec.a deps/avbuild/libavutil/libavutil.a"
fi
LIBRT=$(find "$ND/lib" -name libclang_rt.builtins-arm-android.a |head -1)
"$CC" --target="$TGT" --sysroot="$SYS" $FLAGS -fvisibility=hidden -Ideps/libjpeg-turbo-3.2.0/src -Ideps/tbuild $EXTRA_INC -c encode.c -o deps/encode.o
# Older NDK headers can have a 32-bit UL shift for FRONT_BUFFER on armv7.
# Use a disposable include copy. The installed NDK is never modified.
mkdir -p deps/compat/android
sed 's/USAGE_FRONT_BUFFER = 1UL << 32/USAGE_FRONT_BUFFER = 1ULL << 32/' "$SYS/usr/include/android/hardware_buffer.h" >deps/compat/android/hardware_buffer.h
"$CC" --target="$TGT" --sysroot="$SYS" $FLAGS -Ideps/compat -fvisibility=hidden -std=c++17 -fno-exceptions -fno-rtti -nostdinc++ -c direct.cpp -o deps/direct.o
"${LLD:-$BT/lld}" -flavor gnu -m armelf_linux_eabi -shared --gc-sections --no-undefined -soname libframe.so -z max-page-size=16384 -o lib/armeabi-v7a/libframe.so "$LIB/crtbegin_so.o" deps/encode.o deps/direct.o deps/tbuild/libjpeg.a $EXTRA_LIB "$LIBRT" -L"$LIB" -lc -lm -ldl -llog -lGLESv3 -lEGL -landroid -lnativewindow "$LIB/crtend_so.o"
