#!/bin/bash
# 改应用显示名并重打包（华为/小米等渠道要求 APK 内 label 与后台「应用名称」完全一致）
# 用法：./android/set-app-name.sh "Camera Streaming Service"
set -e
HERE="$(cd "$(dirname "$0")" && pwd)"
NAME="${1:?用法: set-app-name.sh \"应用名称\"}"
S="$HERE/app/res/values/strings.xml"
python3 - "$S" "$NAME" <<'PY'
import sys,re
p,name=sys.argv[1],sys.argv[2]
s=open(p,encoding="utf-8").read()
s=re.sub(r'<string name="app_name">.*?</string>',
         '<string name="app_name">%s</string>'%name.replace("&","&amp;").replace("<","&lt;"), s, flags=re.S)
open(p,"w",encoding="utf-8").write(s)
print("app_name →", name)
PY
bash "$HERE/build.sh"
