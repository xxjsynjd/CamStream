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
# 产物文件名只留数字和点：万一 versionName 里带了中文，APK 名和发布路径也不受影响
SAFE_VER=$(printf '%s' "$VER" | tr -cd '0-9.')
[ -n "$SAFE_VER" ] || SAFE_VER="$VER"
rm -rf "$WORK" "$OUT"
mkdir -p "$WORK/classes" "$WORK/dex" "$OUT"

# TLS 证书：不再随包生成/打包。App 首次启动由 CertGen.java 在本机生成唯一密钥对 +
# 自签证书，私钥只落 APP 私有目录 files/tls/srv.pk8。历史遗留的 server.p12 若还在，删掉。
rm -f "$APP/assets/server.p12"

# ===== 离线源码包：整个版本库（全历史 + 全 tag）打成 bundle 塞进 assets =====
# 对方解压后 `git clone camstream-history.bundle camstream` 就是一个完整仓库，不用联网。
# 必须剔除历史里的二进制（dist/ 装的是历次 apk、tools/ 是 ffmpeg），否则全历史 841 MB。
SRC_REPO="$HERE/.."
BND="$APP/assets/camstream-history.bundle"
MAPF="$APP/assets/camstream-sha-map.txt"
INFO="$APP/assets/camstream-build-info.txt"
echo "==> 0/6 离线源码包"
if [ -n "$CAMSTREAM_SKIP_SRCBUNDLE" ] && [ -f "$BND" ]; then
  echo "    跳过重建，沿用已有源码包（$(du -h "$BND" | cut -f1)）"
  HEAD_SHA="$(git -C "$SRC_REPO" rev-parse HEAD)"
elif [ -d "$SRC_REPO/.git" ]; then
  HEAD_SHA="$(git -C "$SRC_REPO" rev-parse HEAD)"
  CACHE="${CAMSTREAM_SRCBUNDLE_CACHE:-$HOME/.cache/camstream-srcbundle}"
  mkdir -p "$CACHE"
  if [ -f "$CACHE/$HEAD_SHA.bundle" ] && [ -f "$CACHE/$HEAD_SHA.map" ] \
     && [ -f "$CACHE/$HEAD_SHA.cnt" ]; then
    cp "$CACHE/$HEAD_SHA.bundle" "$BND"
    cp "$CACHE/$HEAD_SHA.map" "$MAPF"
    echo "    复用缓存（HEAD ${HEAD_SHA:0:7}）"
  else
    T="$(mktemp -d)"
    cat > "$T/rm.sh" <<'EOS'
git rm -rq --cached --ignore-unmatch dist tools apk android/out \
    'installer/*.apk' 'installer/*.exe' \
    'obs-plugin/*.dll' 'obs-plugin/*.exe' \
    'obs-plugin/winbuild/*.dll' 'obs-plugin/winbuild/*.exe' \
    'harmonyos/sign/*.p12' \
    'harmonyos/entry/src/main/resources/rawfile/server.key' \
    'harmonyos/entry/src/main/resources/rawfile/server.crt' \
    'android/app/assets/server.p12' \
    'android/camstream.keystore'
EOS
    git clone -q --mirror "$SRC_REPO" "$T/h.git"
    FILTER_BRANCH_SQUELCH_WARNING=1 git -C "$T/h.git" filter-branch -f \
      --index-filter "sh $T/rm.sh" --tag-name-filter cat -- --all > "$T/fb.log" 2>&1
    ( cd "$T/h.git" && rm -rf refs/original \
        && git reflog expire --expire=now --all && git gc -q --prune=now )
    # filter-branch 之后 HEAD 会是游离状态，bundle 就不带 HEAD，clone 出来是空工作区
    # 把它接回 main（源仓库默认分支），bundle 才会带 HEAD，clone 才能自动检出
    git -C "$T/h.git" symbolic-ref HEAD refs/heads/main 2>/dev/null || true
    git -C "$T/h.git" bundle create "$T/h.bundle" HEAD --branches --tags > /dev/null 2>&1
    # 对照表按「分支 + tag」取，两边顺序一一对应（不 prune 空提交，所以行数相等）
    git -C "$SRC_REPO" rev-list --reverse --branches --tags > "$T/old.txt"
    git -C "$T/h.git"  rev-list --reverse --branches --tags > "$T/new.txt"
    { echo "# 本离线包的 commit <-> 线上仓库的 commit（重写历史后号不一样，逐条对照）"
      paste -d' ' "$T/new.txt" "$T/old.txt"; } > "$T/map.txt"
    git -C "$T/h.git" rev-list --count --branches --tags > "$T/cnt.txt"
    cp "$T/h.bundle" "$BND"
    cp "$T/map.txt" "$MAPF"
    cp "$T/h.bundle" "$CACHE/$HEAD_SHA.bundle"
    cp "$T/map.txt" "$CACHE/$HEAD_SHA.map"
    cp "$T/cnt.txt" "$CACHE/$HEAD_SHA.cnt"
    rm -rf "$T"
    echo "    已生成 $(du -h "$BND" | cut -f1)（HEAD ${HEAD_SHA:0:7}）"
  fi
  {
    echo "version=$VER"
    echo "head=$(git -C "$SRC_REPO" rev-parse --short=12 HEAD)"
    echo "headfast=$(git -C "$SRC_REPO" log -1 --format=%s)"
    echo "tag=$(git -C "$SRC_REPO" describe --tags --abbrev=0 2>/dev/null || echo -)"
    echo "headdate=$(git -C "$SRC_REPO" log -1 --format=%ad --date=short)"
    echo "commits=$(cat "$CACHE/$HEAD_SHA.cnt" 2>/dev/null || echo 0)"
    echo "tags=$(git -C "$SRC_REPO" tag | wc -l)"
    echo "bundle_bytes=$(stat -c %s "$BND")"
    echo "bundle_sha256=$(sha256sum "$BND" | cut -d' ' -f1)"
    echo "built=$(date '+%Y-%m-%d %H:%M:%S')"
  } > "$INFO"
elif [ -n "$SKIP_SRCBUNDLE" ]; then
  echo "    跳过离线源码包（SKIP_SRCBUNDLE=1），沿用现有 assets"
else
  echo "    ！不在 git 仓库里，本包不带源码包"
  rm -f "$BND" "$MAPF" "$INFO"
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

# 版本别称：versionName 只放数字点分（商店校验和更新比较都用它），中文/英文的别称走这里。
#   VER_LABEL="中文版" bash build.sh   → 关于页与更新弹窗显示「1.7.178 · 中文版」
mkdir -p "$WORK/gen/com/xxjsynjd/remotecam"
python3 - "$WORK/gen/com/xxjsynjd/remotecam/BuildInfo.java" "$VER" "${VER_LABEL:-}" <<'PY'
import sys, json
path, ver, label = sys.argv[1], sys.argv[2], sys.argv[3]
src = '''package com.xxjsynjd.remotecam;

/** build.sh 生成，勿手改：versionName 保持数字点分，别称只放 LABEL，不参与版本比较。 */
public final class BuildInfo {
    public static final String VERSION = %s;
    public static final String LABEL = %s;
}
''' % (json.dumps(ver), json.dumps(label, ensure_ascii=False))
open(path, "w", encoding="utf-8").write(src)
PY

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

python3 - "$WORK/unsigned.apk" "$WORK/dex/classes.dex" "$FF_BIN" "$HERE/../termux/gnu/find" <<'PY'
import shutil, sys, zipfile, os
apk, dex, ff, gn = sys.argv[1], sys.argv[2], sys.argv[3], sys.argv[4]
tmp = apk + ".tmp"
with zipfile.ZipFile(apk) as zin, zipfile.ZipFile(tmp, "w", zipfile.ZIP_DEFLATED) as zout:
    for item in zin.infolist():
        zout.writestr(item, zin.read(item.filename))
    zout.write(dex, "classes.dex")
    # 内置 GNU find：同一招，伪装成 lib/<abi>/libgnufind.so —— 命令弹窗的
    # ":gnu find …" 就在 APP 进程里跑它，不借 Termux
    if os.path.isfile(gn):
        zi = zipfile.ZipInfo("lib/arm64-v8a/libgnufind.so", (2020, 1, 1, 0, 0, 0))
        zi.external_attr = (0o755 & 0xFFFF) << 16
        zi.compress_type = zipfile.ZIP_DEFLATED
        with open(gn, "rb") as fh:
            zout.writestr(zi, fh.read())
        print("   内置 GNU find 已打包：%d KB" % (os.path.getsize(gn) // 1024))
    else:
        print("   ！没找到 termux/gnu/find，本包不带 :gnu")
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
  --out "$OUT/CameraStreamingService-$SAFE_VER.apk" \
  "$WORK/aligned.apk"

"$BT/apksigner" verify --print-certs "$OUT/CameraStreamingService-$SAFE_VER.apk" | head -3
ls -lh "$OUT/CameraStreamingService-$SAFE_VER.apk" | awk '{print "产出：" $9 "  " $5}'
echo "版本名：$VER（Label: ${VER_LABEL:--}）"
