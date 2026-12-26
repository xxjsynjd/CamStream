#!/bin/bash
# 交叉编译 libx264（arm64-v8a，静态库 + 头文件 + pkg-config 描述）
# 产物装到 $OUT，供后面 ffmpeg 用 --enable-libx264 链接。
# 只编静态库，不编 x264 命令行（--disable-cli），跟内置 ffmpeg 单文件走的路线一致。
set -e
HERE="$(cd "$(dirname "$0")" && pwd)"
SRC="$HERE/x264"
NDK="${ANDROID_NDK:-$HOME/android-sdk/ndk/27.2.12479018}"
TC="$NDK/toolchains/llvm/prebuilt/linux-x86_64"
API=24
OUT="$HERE/out-x264"

cd "$SRC"
make distclean >/dev/null 2>&1 || true

# x264 的 configure 认 --host 推断交叉工具链；这里直接把编译器/工具点明，
# 免得它去猜 arm-linux-androideabi-gcc 那套老名字。
CC="$TC/bin/aarch64-linux-android${API}-clang" \
CXX="$TC/bin/aarch64-linux-android${API}-clang++" \
AR="$TC/bin/llvm-ar" \
RANLIB="$TC/bin/llvm-ranlib" \
STRIP="$TC/bin/llvm-strip" \
./configure \
  --host=aarch64-linux-android \
  --prefix="$OUT" \
  --enable-static \
  --enable-pic \
  --disable-cli \
  --disable-opencl \
  --extra-cflags="-fPIC -O3" \
  --cross-prefix="$TC/bin/llvm-"

make -j"$(nproc)"
make install

# x264 的 install 会生成 lib/pkgconfig/x264.pc；确认一下给 ffmpeg 用
ls -lh "$OUT/lib/libx264.a" "$OUT/include/x264.h"
cat "$OUT/lib/pkgconfig/x264.pc" 2>/dev/null || true
