#!/bin/bash
# 把内置 ffmpeg 需要的第三方库全部静态交叉编译成 arm64-v8a，装到同一个前缀，
# 后面 build_ffmpeg_deps.sh 用 pkg-config 一次性全链进去。
#
# 用法: bash build_deps_android.sh [库名...]   不传参数=全部
#       单库失败不影响其它库，最后打印成功/失败清单。
set -u
HERE="$(cd "$(dirname "$0")" && pwd)"
SRC="$HERE/deps"
NDK="${ANDROID_NDK:-$HOME/android-sdk/ndk/27.2.12479018}"
TC="$NDK/toolchains/llvm/prebuilt/linux-x86_64"
API=24
PREFIX="$HERE/out-deps"
TCFILE="$NDK/build/cmake/android.toolchain.cmake"
mkdir -p "$PREFIX"

CC="$TC/bin/aarch64-linux-android${API}-clang"
CXX="$TC/bin/aarch64-linux-android${API}-clang++"
export CC CXX
export AR="$TC/bin/llvm-ar" RANLIB="$TC/bin/llvm-ranlib" STRIP="$TC/bin/llvm-strip" NM="$TC/bin/llvm-nm"
export CFLAGS="-O3 -fPIC -I$PREFIX/include"
export CXXFLAGS="$CFLAGS"
export LDFLAGS="-L$PREFIX/lib"
export PKG_CONFIG_PATH="$PREFIX/lib/pkgconfig"
export PKG_CONFIG_LIBDIR="$PREFIX/lib/pkgconfig"
export ANDROID_NDK_ROOT="$NDK"

cm() {  # cm 源目录 额外参数...
  local d="$1"; shift
  cmake -S "$d" -B "$d/build" \
    -DCMAKE_TOOLCHAIN_FILE="$TCFILE" \
    -DANDROID_ABI=arm64-v8a \
    -DANDROID_PLATFORM=android-$API \
    -DCMAKE_INSTALL_PREFIX="$PREFIX" \
    -DCMAKE_BUILD_TYPE=Release \
    -DBUILD_SHARED_LIBS=OFF \
    -DCMAKE_PREFIX_PATH="$PREFIX" \
    -DCMAKE_FIND_ROOT_PATH="$PREFIX" \
    "$@" > "$d/build.log" 2>&1 || return 1
  cmake --build "$d/build" -j"$(nproc)" >> "$d/build.log" 2>&1 || return 1
  cmake --install "$d/build" >> "$d/build.log" 2>&1 || return 1
}

auto() {  # auto 源目录 参数...  （autotools）
  local d="$1"; shift
  ( cd "$d" \
    && ( [ -x ./autogen.sh ] && NOCONFIGURE=1 ./autogen.sh > autogen.log 2>&1 || true ) \
    && ./configure --host=aarch64-linux-android --build="$(uname -m)-pc-linux-gnu" \
         --prefix="$PREFIX" --disable-shared --enable-static \
         --disable-dependency-tracking "$@" > conf.log 2>&1 \
    && make -j"$(nproc)" > make.log 2>&1 && make install >> make.log 2>&1 )
}

build_one() {
  case "$1" in
  ogg)
    auto "$SRC/ogg" ;;
  vorbis)
    auto "$SRC/vorbis" --with-ogg="$PREFIX" ;;
  lame)
    auto "$SRC/lame" --disable-frontend ;;
  opus)
    auto "$SRC/opus" --disable-doc --disable-extra-programs ;;
  webp)
    cm "$SRC/webp" -DWEBP_BUILD_CWEBP=OFF -DWEBP_BUILD_DWEBP=OFF -DWEBP_BUILD_GIF2WEBP=OFF \
      -DWEBP_BUILD_IMG2WEBP=OFF -DWEBP_BUILD_VWEBP=OFF -DWEBP_BUILD_WEBPINFO=OFF \
      -DWEBP_BUILD_WEBPMUX=OFF -DWEBP_BUILD_EXTRAS=OFF -DWEBP_BUILD_ANIM_UTILS=OFF ;;
  soxr)
    cm "$SRC/soxr" -DWITH_OPENMP=OFF -DBUILD_TESTS=OFF -DBUILD_EXAMPLES=OFF -DWITH_FFTW3=OFF -DWITH_LSR_BINDINGS=OFF ;;
  freetype)
    cm "$SRC/freetype" -DFT_DISABLE_HARFBUZZ=TRUE -DFT_DISABLE_BROTLI=TRUE \
      -DFT_DISABLE_BZIP2=TRUE -DFT_DISABLE_PNG=TRUE -DFT_DISABLE_ZLIB=TRUE ;;
  fribidi)
    # fribidi 只有 autotools/meson；doc 子目录要 c2man 生成 man page，交叉编译环境没有，
    # 所以只编 lib 子目录（库本体），跳过 doc/bin
    ( cd "$SRC/fribidi" \
      && ( [ -x ./autogen.sh ] && NOCONFIGURE=1 ./autogen.sh > autogen.log 2>&1 || true ) \
      && ./configure --host=aarch64-linux-android --build="$(uname -m)-pc-linux-gnu" \
           --prefix="$PREFIX" --disable-shared --enable-static --disable-dependency-tracking \
           > conf.log 2>&1 \
      && make -C lib -j"$(nproc)" > make.log 2>&1 \
      && ( make -C lib install >> make.log 2>&1 || true ) \
      && mkdir -p "$PREFIX/lib/pkgconfig" "$PREFIX/include/fribidi" \
      && { cp lib/fribidi*.h "$PREFIX/include/fribidi/" 2>/dev/null || true; } \
      && cp fribidi.pc "$PREFIX/lib/pkgconfig/" ) ;;
  harfbuzz)
    cm "$SRC/harfbuzz" -DHB_HAVE_FREETYPE=ON -DHB_BUILD_UTILS=OFF -DHB_BUILD_TESTS=OFF \
      -DHB_BUILD_SUBSET=OFF -DHB_BUILD_GPU_TESTS=OFF -DHB_HAVE_GLIB=OFF -DHB_HAVE_ICU=OFF \
      -DHB_HAVE_CAIRO=OFF ;;
  libass)
    auto "$SRC/libass" --disable-fontconfig --disable-require-system-font-provider ;;
  mbedtls)
    cm "$SRC/mbedtls" -DENABLE_TESTING=OFF -DENABLE_PROGRAMS=OFF \
      -DMBEDTLS_FATAL_WARNINGS=OFF -DUSE_SHARED_MBEDTLS_LIBRARY=OFF \
      -DUSE_STATIC_MBEDTLS_LIBRARY=ON -DCMAKE_C_FLAGS="-O3 -fPIC" ;;
  openssl)
    ( cd "$SRC/openssl" \
      && perl ./Configure android-arm64 no-shared no-tests \
           --prefix="$PREFIX" --openssldir="$PREFIX/ssl" > conf.log 2>&1 \
      && make -j"$(nproc)" > make.log 2>&1 && make install_sw >> make.log 2>&1 )
    ;;
  libvpx)
    ( cd "$SRC/libvpx" \
      && ANDROID_NDK_PATH="$NDK" ./configure --target=arm64-android-gcc \
           --prefix="$PREFIX" --disable-examples --disable-tools --disable-docs \
           --disable-unit-tests --disable-webm-io --disable-vp8 \
           > conf.log 2>&1 \
      && make -j"$(nproc)" > make.log 2>&1 && make install >> make.log 2>&1 )
    ;;
  *)
    echo "未知库 $1"; return 2 ;;
  esac
}

ALL="ogg vorbis lame opus webp soxr freetype fribidi harfbuzz libass mbedtls libvpx"
LIST="${*:-$ALL}"
OK=""; FAIL=""
for n in $LIST; do
  echo "================ $n ================"
  if build_one "$n"; then OK="$OK $n"; echo "$n OK"; else FAIL="$FAIL $n"; echo "$n FAIL"; fi
done
echo
echo "成功:$OK"
echo "失败:$FAIL"
echo "前缀: $PREFIX"
ls "$PREFIX/lib"/*.a 2>/dev/null | sed 's|.*/||' | tr '\n' ' '
echo
