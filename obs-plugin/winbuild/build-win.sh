#!/usr/bin/env bash
# 在 Termux（llvm-mingw）里交叉编译 Windows x64 插件
#
# 前置：
#   pkg install llvm-mingw-w64 cmake ninja
#   Windows 版 libjpeg：下载 MSYS2 的 mingw-w64-x86_64-libjpeg-turbo 包，
#   tar --zstd -xf 解出到 $HOME/jpegt，头文件在 jpegt/mingw64/include
#   OBS 源码：git clone --depth 1 -b 33.0.3 https://github.com/obsproject/obs-studio
#   并在 obs-build 里跑过一次 cmake，拿到生成的 config/obsconfig.h
set -e
cd "$(dirname "$0")"

OBS_SRC=${OBS_SRC:-$HOME/obs-studio}
OBS_CFG=${OBS_CFG:-$HOME/obs-build/config}
JPEG=${JPEG:-$HOME/jpegt/mingw64}
MBEDTLS=${MBEDTLS:-$HOME/mbedtls-win}   # Windows 版 mbedTLS：include/ + libmbedtls_all.a
CC=x86_64-w64-mingw32-gcc
DLLTOOL=x86_64-w64-mingw32-dlltool
STRIP=x86_64-w64-mingw32-strip

$CC -c -O2 ../remote-camera.c -o rc.o \
    -I"$OBS_SRC/libobs" -I"$OBS_CFG" -I"$JPEG/include" -I"$MBEDTLS/include"

$DLLTOOL -m i386:x86-64 -d obs.def -l libobs.a -D obs.dll

$CC -shared -o remote-camera.dll rc.o libobs.a "$JPEG/lib/libjpeg.a" "$MBEDTLS/libmbedtls_all.a" \
    -static -lpthread -lws2_32 -lbcrypt \
    -Wl,--exclude-all-symbols module.def

$STRIP --strip-unneeded remote-camera.dll
echo "产出：$(pwd)/remote-camera.dll"
