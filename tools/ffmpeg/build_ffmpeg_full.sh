#!/bin/bash
# 完整版内置 ffmpeg：不做 --disable-everything 裁剪，ffmpeg 自带的
# 全部解封装/封装/解码/编码/滤镜/协议/解析器全部编进来（GPL + version3）。
# 仍然静态、arm64-v8a、不带任何第三方外部库（x264/lame/openssl 那些需要先
# 单独交叉编译，不在这一步）。
set -e
HERE="$(cd "$(dirname "$0")" && pwd)"
SRC="$HERE/ffmpeg-7.1"
NDK="${ANDROID_NDK:-$HOME/android-sdk/ndk/27.2.12479018}"
TC="$NDK/toolchains/llvm/prebuilt/linux-x86_64"
API=24
OUT="$HERE/out-full"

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
  --pkg-config=/usr/bin/false \
  --disable-doc --disable-htmlpages --disable-manpages --disable-podpages --disable-txtpages \
  --disable-debug \
  --enable-static --disable-shared \
  --disable-autodetect \
  --disable-avdevice \
  --enable-gpl --enable-version3 \
  --enable-ffmpeg --enable-ffprobe --disable-ffplay

make -j"$(nproc)"
make install

"$TC/bin/llvm-strip" "$OUT/bin/ffmpeg" "$OUT/bin/ffprobe" || true
echo "==> 产物"
ls -lh "$OUT/bin/ffmpeg" "$OUT/bin/ffprobe"
file "$OUT/bin/ffmpeg" 2>/dev/null || true
