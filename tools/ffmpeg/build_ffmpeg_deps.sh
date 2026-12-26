#!/bin/bash
# 内置 ffmpeg 全量版：ffmpeg 自带的全套编解码/滤镜/协议 + 静态交叉编译进来的第三方库。
# 第三方库统一装在 ../out-deps，靠 pkg-config 找到；库清单见 build_deps_android.sh。
#
# 已接入：
#   libx264       H.264 / AVC 编码（GPL）
#   libmp3lame    MP3 编码
#   libopus       Opus 编码
#   libvorbis     Vorbis 编码
#   libwebp       WebP 编解码
#   libsoxr       高质量重采样
#   libfreetype   字体渲染（drawtext 等）
#   libfribidi    双向文字（配合字幕）
#   libass        ASS/SSA 字幕渲染
#   mbedtls       TLS，https/rtmps 拉推流
#   libvpx        VP8/VP9（若已编译）
set -e
HERE="$(cd "$(dirname "$0")" && pwd)"
SRC="$HERE/ffmpeg-7.1"
DEPS="$HERE/out-deps"
X264="$HERE/out-x264"
NDK="${ANDROID_NDK:-$HOME/android-sdk/ndk/27.2.12479018}"
TC="$NDK/toolchains/llvm/prebuilt/linux-x86_64"
API=24
OUT="$HERE/out-deps-full"

test -f "$X264/lib/libx264.a" || { echo "缺少 x264：先跑 build_x264_android.sh"; exit 1; }

export PKG_CONFIG_PATH="$DEPS/lib/pkgconfig:$X264/lib/pkgconfig"
export PKG_CONFIG_LIBDIR="$PKG_CONFIG_PATH"

# 按实际编好的库决定开关，缺哪个就不开哪个，避免 configure 直接报错退出
OPT="--enable-libmp3lame --enable-libopus --enable-libvorbis --enable-libwebp --enable-libsoxr"
[ -f "$DEPS/lib/libfreetype.a" ] && OPT="$OPT --enable-libfreetype"
[ -f "$DEPS/lib/libfribidi.a" ]  && OPT="$OPT --enable-libfribidi"
[ -f "$DEPS/lib/libass.a" ]      && OPT="$OPT --enable-libass"
[ -f "$DEPS/lib/libmbedtls.a" ]  && OPT="$OPT --enable-mbedtls"
[ -f "$DEPS/lib/libvpx.a" ]      && OPT="$OPT --enable-libvpx"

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
  --pkg-config-flags="--static" \
  --disable-doc --disable-htmlpages --disable-manpages --disable-podpages --disable-txtpages \
  --disable-debug \
  --enable-static --disable-shared \
  --disable-autodetect \
  --disable-avdevice \
  --enable-gpl --enable-version3 \
  --enable-libx264 \
  $OPT \
  --extra-cflags="-I$X264/include -I$DEPS/include -O3" \
  --extra-ldflags="-L$X264/lib -L$DEPS/lib" \
  --extra-libs="-lm" \
  --enable-ffmpeg --enable-ffprobe --disable-ffplay

make -j"$(nproc)"
make install

"$TC/bin/llvm-strip" "$OUT/bin/ffmpeg" "$OUT/bin/ffprobe" || true
echo "==> 产物"
ls -lh "$OUT/bin/ffmpeg"
echo "==> 编码器抽查"
strings -a "$OUT/bin/ffmpeg" | grep -E "^libx264 H|^libmp3lame|^libopus|^libvorbis|^libvpx|^libwebp" | sort -u
