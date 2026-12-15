set -euo pipefail
export ND="${ANDROID_NDK_LLVM:-$PWD/deps/ndk}"
export PATH="$PWD/deps/tools/bin:$ND/bin:$PATH"
TGT=armv7a-linux-androideabi31
SYS="$ND/sysroot"
LIB="$SYS/usr/lib/arm-linux-androideabi/31"
CC="${CC:-$(xcrun -f clang)}"
FLAGS="-march=armv7-a -mfloat-abi=softfp -mfpu=neon -fPIC -O3 -ffunction-sections -fdata-sections -isystem $SYS/usr/include/arm-linux-androideabi"
