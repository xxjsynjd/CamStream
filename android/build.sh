#!/bin/bash
# 不依赖 gradle 的纯命令行打包：aapt2 → javac → d8 → zipalign → apksigner
set -e
set -o pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
SDK="${ANDROID_HOME:-$HOME/android-sdk}"
BT="$SDK/build-tools/34.0.0"
PLATFORM="$SDK/platforms/android-34/android.jar"
[ -x "$JAVA_HOME/bin/javac" ] || export JAVA_HOME="$HOME/jdk17"
export PATH="$JAVA_HOME/bin:$PATH"

APP="$HERE/app"
OUT="$HERE/out"
WORK="$HERE/build"
KS="$HERE/camstream.keystore"
LIB="$HERE/libs"        # Shizuku api/provider jar（纯命令行构建，不走 gradle）

VER=$(grep -o 'android:versionName="[^"]*"' "$APP/AndroidManifest.xml" | head -1 | sed 's/.*="\(.*\)"/\1/')
rm -rf "$WORK" "$OUT"
mkdir -p "$WORK/classes" "$WORK/dex" "$OUT"

# TLS 自签证书：不进仓库，构建时按需生成（指纹会随构建变化，配对时会下发给客户端）
if [ ! -f "$APP/assets/server.p12" ]; then
  mkdir -p "$APP/assets"
  openssl req -x509 -newkey rsa:2048 -nodes -sha256 -days 3650 \
    -keyout "$WORK/server.key" -out "$WORK/server.crt" \
    -subj "/CN=CamStream Lan Server/O=xxjsynjd" >/dev/null 2>&1
  openssl pkcs12 -export -inkey "$WORK/server.key" -in "$WORK/server.crt" \
    -out "$APP/assets/server.p12" -passout pass:camstream >/dev/null 2>&1
  echo "    已生成自签证书 assets/server.p12"
fi

echo "==> 1/6 资源编译"
RES_ARG=""
if [ -d "$APP/res" ]; then
  "$BT/aapt2" compile --dir "$APP/res" -o "$WORK/res.zip"
  RES_ARG="$WORK/res.zip"
fi

echo "==> 2/6 链接资源与清单"
"$BT/aapt2" link \
  -o "$WORK/unsigned.apk" \
  -I "$PLATFORM" \
  --manifest "$APP/AndroidManifest.xml" \
  -A "$APP/assets" \
  --java "$WORK/gen" \
  --min-sdk-version 21 \
  --target-sdk-version 30 \
  --auto-add-overlay \
  $RES_ARG

echo "==> 3/6 编译 Java"
find "$APP/src" "$WORK/gen" "$HERE/ext/src" -name "*.java" > "$WORK/sources.txt"
"$JAVA_HOME/bin/javac" -encoding UTF-8 -source 8 -target 8 -nowarn \
  -bootclasspath "$PLATFORM" \
  -cp "$LIB/*" \
  -d "$WORK/classes" \
  @"$WORK/sources.txt" > "$WORK/javac.log" 2>&1
grep -v "bootstrap class path" "$WORK/javac.log" | head -20 || true

echo "==> 4/6 dex"
find "$WORK/classes" -name "*.class" > "$WORK/classes.txt"
"$BT/d8" --lib "$PLATFORM" --min-api 21 --output "$WORK/dex" @"$WORK/classes.txt" $(ls "$LIB"/*.jar 2>/dev/null)

echo "==> 5/6 塞 dex 和内置 ffmpeg 并对齐"
FF_BIN="$HERE/../tools/ffmpeg/out-deps-full/bin/ffmpeg"   # 全量第三方库版
[ -f "$FF_BIN" ] || FF_BIN="$HERE/../tools/ffmpeg/out-x264-full/bin/ffmpeg"   # 只带 libx264
[ -f "$FF_BIN" ] || FF_BIN="$HERE/../tools/ffmpeg/out-full/bin/ffmpeg"
[ -f "$FF_BIN" ] || FF_BIN="$HERE/../tools/ffmpeg/out/bin/ffmpeg"

python3 - "$WORK/unsigned.apk" "$WORK/dex/classes.dex" "$FF_BIN" <<'PY'
import shutil, sys, zipfile, os
apk, dex, ff = sys.argv[1], sys.argv[2], sys.argv[3]
tmp = apk + ".tmp"
with zipfile.ZipFile(apk) as zin, zipfile.ZipFile(tmp, "w", zipfile.ZIP_DEFLATED) as zout:
    for item in zin.infolist():
        zout.writestr(item, zin.read(item.filename))
    zout.write(dex, "classes.dex")
    # 内置 ffmpeg：伪装成 lib/<abi>/libffmpeg.so，安装后落在 nativeLibraryDir，
    # 那里只读可执行（targetSdk 34 不能从可写目录 exec）
    if os.path.isfile(ff):
        zi = zipfile.ZipInfo("lib/arm64-v8a/libffmpeg.so", (2020, 1, 1, 0, 0, 0))
        zi.external_attr = (0o755 & 0xFFFF) << 16
        zi.compress_type = zipfile.ZIP_DEFLATED
        with open(ff, "rb") as fh:
            zout.writestr(zi, fh.read())
        print("   内置 ffmpeg 已打包：%.1f MB" % (os.path.getsize(ff) / 1048576.0))
    else:
        print("   ！没找到内置 ffmpeg 二进制，本包不带")
shutil.move(tmp, apk)
PY

"$BT/zipalign" -f 4 "$WORK/unsigned.apk" "$WORK/aligned.apk"

echo "==> 6/6 签名"
if [ ! -f "$KS" ]; then
  "$JAVA_HOME/bin/keytool" -genkeypair -v \
    -keystore "$KS" -alias camstream \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass camstream -keypass camstream \
    -dname "CN=CamStream, OU=Termux, O=xxjsynjd, L=Shanghai, C=CN" >/dev/null 2>&1
  echo "   已生成签名密钥 $KS"
fi

"$BT/apksigner" sign \
  --ks "$KS" --ks-pass pass:camstream --key-pass pass:camstream \
  --ks-key-alias camstream \
  --out "$OUT/CameraStreamingService-$VER.apk" \
  "$WORK/aligned.apk"

"$BT/apksigner" verify --print-certs "$OUT/CameraStreamingService-$VER.apk" | head -3
ls -lh "$OUT/CameraStreamingService-$VER.apk" | awk '{print "产出：" $9 "  " $5}'