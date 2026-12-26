#!/bin/bash
# 交叉编译一个精简的静态 ffmpeg（只留音频解码 + 少量滤镜），给 CamStream 内置用。
# 思路照 termux-packages/packages/ffmpeg/build.sh，但改成静态链接、只编 arm64-v8a、
# 并大量 --disable-everything 把体积压到几 MB（Termux 那份是动态链接装了 50+ 个依赖库）。
set -e
HERE="$(cd "$(dirname "$0")" && pwd)"
SRC="$HERE/ffmpeg-7.1"
NDK="${ANDROID_NDK:-$HOME/android-sdk/ndk/27.2.12479018}"
TC="$NDK/toolchains/llvm/prebuilt/linux-x86_64"
API=24
OUT="$HERE/out"

cd "$SRC"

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
  --disable-autodetect --disable-network \
  --disable-everything \
  --enable-ffmpeg --disable-ffplay --disable-ffprobe \
  --enable-swresample --enable-avfilter \
  --enable-protocol=file --enable-protocol=pipe \
  --enable-demuxer=mov --enable-demuxer=mp3 --enable-demuxer=flac \
  --enable-demuxer=ogg --enable-demuxer=wav --enable-demuxer=aac \
  --enable-demuxer=matroska --enable-demuxer=avi --enable-demuxer=mpegts \
  --enable-demuxer=asf --enable-demuxer=amr --enable-demuxer=aiff \
  --enable-decoder=aac --enable-decoder=mp3 --enable-decoder=flac \
  --enable-decoder=vorbis --enable-decoder=opus --enable-decoder=alac \
  --enable-decoder=ac3 --enable-decoder=eac3 --enable-decoder=mp2 \
  --enable-decoder=wmav1 --enable-decoder=wmav2 \
  --enable-decoder=amrnb --enable-decoder=amrwb \
  --enable-decoder=pcm_s16le --enable-decoder=pcm_s16be --enable-decoder=pcm_u8 \
  --enable-decoder=pcm_s24le --enable-decoder=pcm_f32le \
  --enable-parser=aac --enable-parser=mpegaudio --enable-parser=flac \
  --enable-parser=vorbis --enable-parser=opus --enable-parser=ac3 \
  --enable-parser=h264 --enable-parser=hevc --enable-parser=av1 --enable-parser=vp9 \
  --enable-encoder=pcm_s16le \
  --enable-muxer=s16le --enable-muxer=wav --enable-muxer=null \
  --enable-filter=aresample --enable-filter=anull --enable-filter=volume \
  --enable-filter=atrim --enable-filter=asetpts --enable-filter=atempo \
  --enable-filter=equalizer --enable-filter=highpass --enable-filter=lowpass \
  --enable-filter=acompressor --enable-filter=alimiter --enable-filter=pan \
  --enable-filter=format --enable-filter=aeval

make -j"$(nproc)"
make install

echo "==> 产物"
ls -lh "$OUT/bin/ffmpeg"
"$TC/bin/llvm-strip" "$OUT/bin/ffmpeg" || true
ls -lh "$OUT/bin/ffmpeg"
file "$OUT/bin/ffmpeg" 2>/dev/null || true
