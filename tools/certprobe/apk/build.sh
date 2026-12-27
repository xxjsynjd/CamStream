#!/bin/bash
# CamStream 证书注入自测 APK：不依赖 gradle 的纯命令行打包（aapt2 → javac → d8 → zipalign → apksigner）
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
KS="$HERE/certprobe.keystore"

VER=$(grep -o 'android:versionName="[^"]*"' "$APP/AndroidManifest.xml" | head -1 | sed 's/.*="\(.*\)"/\1/')
rm -rf "$WORK" "$OUT"
mkdir -p "$WORK/classes" "$WORK/dex" "$OUT"

echo "==> 1/5 资源编译"
RES_ARG=""
if [ -d "$APP/res" ]; then
  "$BT/aapt2" compile --dir "$APP/res" -o "$WORK/res.zip"
  RES_ARG="$WORK/res.zip"
fi

echo "==> 2/5 链接资源与清单"
"$BT/aapt2" link \
  -o "$WORK/unsigned.apk" \
  -I "$PLATFORM" \
  --manifest "$APP/AndroidManifest.xml" \
  --java "$WORK/gen" \
  --min-sdk-version 21 \
  --target-sdk-version 30 \
  --auto-add-overlay \
  -A "$APP/assets" \
  $RES_ARG

echo "==> 3/5 编译 Java"
find "$APP/src" "$WORK/gen" -name "*.java" > "$WORK/sources.txt"
"$JAVA_HOME/bin/javac" -encoding UTF-8 -source 8 -target 8 -nowarn \
  -bootclasspath "$PLATFORM" \
  -d "$WORK/classes" \
  @"$WORK/sources.txt" > "$WORK/javac.log" 2>&1
grep -v "bootstrap class path" "$WORK/javac.log" | head -20 || true

echo "==> 4/5 dex"
find "$WORK/classes" -name "*.class" > "$WORK/classes.txt"
"$BT/d8" --lib "$PLATFORM" --min-api 21 --output "$WORK/dex" @"$WORK/classes.txt"

python3 - "$WORK/unsigned.apk" "$WORK/dex/classes.dex" <<'PY'
import shutil, sys, zipfile
apk, dex = sys.argv[1], sys.argv[2]
tmp = apk + ".tmp"
with zipfile.ZipFile(apk) as zin, zipfile.ZipFile(tmp, "w", zipfile.ZIP_DEFLATED) as zout:
    for item in zin.infolist():
        zout.writestr(item, zin.read(item.filename))
    zout.write(dex, "classes.dex")
shutil.move(tmp, apk)
PY

"$BT/zipalign" -f 4 "$WORK/unsigned.apk" "$WORK/aligned.apk"

echo "==> 5/5 签名"
if [ ! -f "$KS" ]; then
  "$JAVA_HOME/bin/keytool" -genkeypair -v \
    -keystore "$KS" -alias secprobe \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass secprobe -keypass secprobe \
    -dname "CN=CamStream CertProbe, OU=Termux, O=xxjsynjd, L=Shanghai, C=CN" >/dev/null 2>&1
  echo "   已生成签名密钥 $KS"
fi

"$BT/apksigner" sign \
  --ks "$KS" --ks-pass pass:secprobe --key-pass pass:secprobe \
  --ks-key-alias secprobe \
  --out "$OUT/CamStream-CertProbe-$VER.apk" \
  "$WORK/aligned.apk"

"$BT/apksigner" verify --print-certs "$OUT/CamStream-CertProbe-$VER.apk" | head -3
ls -lh "$OUT/CamStream-CertProbe-$VER.apk" | awk '{print "产出：" $9 "  " $5}'
