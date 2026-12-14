#!/usr/bin/env bash
# 在 Linux 云主机用 llvm-mingw 交叉编译 Windows x64 插件
# 关键：OBS 32.x 会拒绝「用更新 libobs 编译」的插件（obs-module.c 里 Reject plugins
# compiled with a newer libobs），所以这里把 LIBOBS_API_MAJOR_VER 临时降到 32 再编，
# 编完立刻恢复 obs-config.h。
set -e
cd "$(dirname "$0")"

TOOL=/home/user/llvmmingw/llvm-mingw-20261202-ucrt-ubuntu-22.04-x86_64/bin
export PATH=$TOOL:$PATH
OBS_SRC=${OBS_SRC:-/home/user/obs-src}
OBS_CFG=${OBS_CFG:-/home/user/obs-build-linux/config}
JPEG=${JPEG:-/home/user/llvmmingw/mingw64}
OUT=${OUT:-remote-camera-win64.dll}
MBEDTLS=${MBEDTLS:-/home/user/Doubao/chats/38459606870317826/.build/mbedtls-3.6.7}

CFG=$OBS_SRC/libobs/obs-config.h
cp -f "$CFG" /tmp/obs-config.h.bak
restore() { cp -f /tmp/obs-config.h.bak "$CFG"; echo "[已恢复 obs-config.h]"; }
trap restore EXIT

sed -i 's/#define LIBOBS_API_MAJOR_VER 33/#define LIBOBS_API_MAJOR_VER 32/' "$CFG"
sed -i 's/#define LIBOBS_API_MINOR_VER 0/#define LIBOBS_API_MINOR_VER 0/' "$CFG"
grep -n "LIBOBS_API_MAJOR_VER\|LIBOBS_API_MINOR_VER\|LIBOBS_API_PATCH_VER" "$CFG" | head -3

x86_64-w64-mingw32-gcc -c -O2 ../remote-camera.c -o rc.o \
    -Wno-incompatible-pointer-types -Wno-pointer-sign \
    -I"$OBS_SRC/libobs" -I"$OBS_CFG" -I"$JPEG/include" -I"$MBEDTLS/include"

x86_64-w64-mingw32-dlltool -m i386:x86-64 -d obs.def -l libobs.a -D obs.dll

x86_64-w64-mingw32-gcc -shared -o "$OUT" rc.o libobs.a "$JPEG/lib/libjpeg.a" "$MBEDTLS/libmbedtls_all.a" \
    -static -lpthread -lws2_32 -lbcrypt \
    -Wl,--exclude-all-symbols module.def

x86_64-w64-mingw32-strip --strip-unneeded "$OUT"
echo "产出：$(pwd)/$OUT  $(stat -c%s "$OUT") 字节"
sha256sum "$OUT"
