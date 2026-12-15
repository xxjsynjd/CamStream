#!/usr/bin/env bash
# 在 Linux / Termux 上交叉编译 macOS 通用插件（arm64 + x86_64），不需要 Mac。
#
# 依赖：python3、cmake、git、curl、unzip
# 用到的外部件（脚本会自动下）：zig 0.13、obs-studio 33.0.3 头文件、simde 0.8.2、
# libjpeg-turbo 3.0.4、rcodesign 0.29（ad-hoc 签名）
#
# 关键点：
#   - zig 自带 Darwin libc 与 ld64 实现，能直接产出 Mach-O
#   - `-undefined dynamic_lookup` 让 obs_* 留到运行期由 OBS 进程解析，不需要 libobs 的 tbd/dylib
#   - Apple Silicon 要求签名，用 rcodesign 做 ad-hoc 签名（不依赖 codesign）
#   - 两条架构单独编，再用 macho-fat.py 拼成 universal（不依赖 lipo）
set -e
cd "$(dirname "$0")"
ROOT=$(cd ../.. && pwd)
WORK=${WORK:-$PWD/.work}
OUT=${OUT:-$ROOT/dist}
OBS_VER=${OBS_VER:-33.0.3}
mkdir -p "$WORK" "$OUT"

# ---------- 1. zig ----------
ZIG=${ZIG:-$WORK/zig/zig}
if [ ! -x "$ZIG" ]; then
  echo "== 取 zig"
  pip download ziglang==0.13.0 --no-deps -d "$WORK/zigpkg" >/dev/null
  mkdir -p "$WORK/zig" && unzip -qo "$WORK/zigpkg"/*.whl -d "$WORK/zig"
  ZIG="$WORK/zig/ziglang/zig"
fi
chmod +x "$ZIG"

# ---------- 2. OBS 头文件 ----------
if [ ! -d "$WORK/obs-src/libobs" ]; then
  git clone --depth 1 -b "$OBS_VER" https://github.com/obsproject/obs-studio.git "$WORK/obs-src"
fi
cat > "$WORK/obsconfig.h" <<'CFG'
#pragma once
#define OBS_DATA_PATH "share/obs"
#define OBS_PLUGIN_PATH "obs-plugins"
#define OBS_PLUGIN_DESTINATION "obs-plugins"
#define OBS_RELEASE_CANDIDATE 0
#define OBS_BETA 0
CFG

# ---------- 3. simde（obs 的 util/sse-intrin.h 无条件包含） ----------
if [ ! -d "$WORK/simde" ]; then
  curl -sSL -o "$WORK/simde.tgz" https://github.com/simd-everywhere/simde/archive/refs/tags/v0.8.2.tar.gz
  tar xzf "$WORK/simde.tgz" -C "$WORK" && mv "$WORK"/simde-0.8.2 "$WORK/simde"
fi

# ---------- 4. libjpeg-turbo（两个架构各一份静态库） ----------
if [ ! -f "$WORK/jpeg-arm64/libjpeg.a" ] || [ ! -f "$WORK/jpeg-x86/libjpeg.a" ]; then
  if [ ! -d "$WORK/libjpeg-turbo" ]; then
    curl -sSL -o "$WORK/jt.tgz" https://github.com/libjpeg-turbo/libjpeg-turbo/releases/download/3.0.4/libjpeg-turbo-3.0.4.tar.gz
    tar xzf "$WORK/jt.tgz" -C "$WORK" && mv "$WORK"/libjpeg-turbo-3.0.4 "$WORK/libjpeg-turbo"
  fi
  for A in arm64 x86; do
    T=$([ "$A" = arm64 ] && echo aarch64-macos || echo x86_64-macos)
    printf '#!/bin/sh\nexec "%s" cc -target %s "$@"\n' "$ZIG" "$T" > "$WORK/zigcc-$A"
    chmod +x "$WORK/zigcc-$A"
    cmake -S "$WORK/libjpeg-turbo" -B "$WORK/jpeg-$A" \
      -DCMAKE_SYSTEM_NAME=Darwin \
      -DCMAKE_SYSTEM_PROCESSOR=$([ "$A" = arm64 ] && echo aarch64 || echo x86_64) \
      -DCMAKE_SIZEOF_VOID_P=8 \
      -DCMAKE_C_COMPILER="$WORK/zigcc-$A" \
      -DCMAKE_TRY_COMPILE_TARGET_TYPE=STATIC_LIBRARY \
      -DWITH_SIMD=0 -DENABLE_SHARED=0 -DWITH_TURBOJPEG=0 -DWITH_JAVA=0 -DWITH_TOOLS=0 \
      -DCMAKE_BUILD_TYPE=Release -DCMAKE_C_FLAGS="-fvisibility=hidden" >/dev/null
    cmake --build "$WORK/jpeg-$A" -j"$(nproc)" >/dev/null
  done
fi

# ---------- 5. 编译插件 ----------
for A in arm64 x86; do
  T=$([ "$A" = arm64 ] && echo aarch64-macos || echo x86_64-macos)
  "$ZIG" cc -target "$T" -dynamiclib -undefined dynamic_lookup -O2 -fvisibility=hidden -DRC_NO_TLS \
    -Wl,-headerpad,0x1000 \
    -Wl,-install_name,@rpath/remote-camera.so \
    -I "$WORK/obs-src/libobs" -I "$WORK" -I "$WORK/simde" \
    -I "$WORK/libjpeg-turbo" -I "$WORK/jpeg-$A" \
    "$ROOT/obs-plugin/remote-camera.c" "$WORK/jpeg-$A/libjpeg.a" \
    -o "$WORK/rc-$A.so"
done

# ---------- 6. 合成 universal ----------
python3 macho-fat.py "$WORK/rc-arm64.so" "$WORK/rc-x86.so" "$OUT/remote-camera-macos-universal.so"

# ---------- 7. ad-hoc 签名 ----------
RC=${RC:-$WORK/rcodesign}
if [ ! -x "$RC" ]; then
  if ! command -v rcodesign >/dev/null; then
    echo "== 取 rcodesign"
    curl -sSL -o "$WORK/rc.tgz" "https://github.com/indygreg/apple-platform-rs/releases/download/apple-codesign%2F0.29.0/apple-codesign-0.29.0-x86_64-unknown-linux-musl.tar.gz"
    tar xzf "$WORK/rc.tgz" -C "$WORK" && RC="$WORK/apple-codesign-0.29.0-x86_64-unknown-linux-musl/rcodesign"
  else
    RC=rcodesign
  fi
fi
"$RC" sign "$OUT/remote-camera-macos-universal.so"

# ---------- 8. 打包 ----------
rm -rf "$WORK/pkg" && mkdir -p "$WORK/pkg/remote-camera/bin"
cp "$OUT/remote-camera-macos-universal.so" "$WORK/pkg/remote-camera/bin/remote-camera.so"
(cd "$WORK/pkg" && zip -qr "$OUT/remote-camera-macos-universal.zip" remote-camera)
echo "产出：$OUT/remote-camera-macos-universal.so"
echo "      $OUT/remote-camera-macos-universal.zip"