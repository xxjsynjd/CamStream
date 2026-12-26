#!/bin/bash
# 内置 ffmpeg（完整版）+ 外挂 libx264。
# 相对 build_ffmpeg_full.sh 只多三件事：
#   1. 打开 --enable-libx264（会自动带上 --enable-gpl，full 脚本本来就开着 gpl）
#   2. 让 configure 能用 pkg-config 找到刚编好的 arm64 静态 x264
#   3. 头文件和库路径显式塞进 --extra-cflags / --extra-ldflags，双保险
# 仍然是静态、arm64-v8a、单文件，产物直接顶替 APK 里的 lib/arm64-v8a/libffmpeg.so。
set -e
HERE="$(cd "$(dirname "$0")" && pwd)"
SRC="$HERE/ffmpeg-7.1"
X264="$HERE/out-x264"
NDK="${ANDROID_NDK:-$HOME/android-sdk/ndk/27.2.12479018}"
TC="$NDK/toolchains/llvm/prebuilt/linux-x86_64"
API=24
OUT="$HERE/out-x264-full"

test -f "$X264/lib/libx264.a" || { echo "缺少 $X264/lib/libx264.a，先跑 build_x264_android.sh"; exit 1; }
export PKG_CONFIG_PATH="$X264/lib/pkgconfig"
export PKG_CONFIG_LIBDIR="$X264/lib/pkgconfig"

cd "$SRC"
make distclean >/dev/null 2>&1 || true

./configure \
  --prefix="$OUT" \
  --target-os=android \
  --arch=aarch64 \
  --cpu=armv8-a \
  --enable-cross-compile \
  --cc="$TC/bin/aarch64-linux-android${API}-clang" \
  --cxx="$TC/bin/aarch64-linux-android${API}-clang++" \
  --ar="$TC/bin/llvm-ar" \
  --ranlib="$TC/bin/llvm-ranlib" \
  --nm="$TC/bin/llvm-nm" \
  --strip="$TC/bin/llvm-strip" \
  --sysroot="$TC/sysroot" \
  --pkg-config=/usr/bin/pkg-config \
  --disable-doc --disable-htmlpages --disable-manpages --disable-podpages --disable-txtpages \
  --disable-debug \
  --enable-static --disable-shared \
  --disable-autodetect \
  --disable-avdevice \
  --enable-gpl --enable-version3 \
  --enable-libx264 \
  --extra-cflags="-I$X264/include -O3" \
  --extra-ldflags="-L$X264/lib" \
  --extra-libs="-lm" \
  --enable-ffmpeg --enable-ffprobe --disable-ffplay

make -j"$(nproc)"
make install

"$TC/bin/llvm-strip" "$OUT/bin/ffmpeg" "$OUT/bin/ffprobe" || true
echo "==> 产物"
ls -lh "$OUT/bin/ffmpeg" "$OUT/bin/ffprobe"
"$OUT/bin/ffmpeg" -hide_banner -encoders 2>/dev/null | grep -i "264" || true
