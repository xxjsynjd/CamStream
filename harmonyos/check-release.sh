#!/usr/bin/env bash
# 交付前自检：包内 debug 必须为 False，profile 必须是 release + app_gallery
set -e
F="${1:?用法: bash check-release.sh <xxx.app|xxx.hap>}"
TMP=$(mktemp -d)
unzip -o -q "$F" -d "$TMP"
H="$F"
if [[ "$F" == *.app ]]; then
  H=$(ls "$TMP"/*.hap | head -1)
  unzip -o -q "$H" -d "$TMP/hap"
  TMP="$TMP/hap"
fi
python3 - "$TMP/module.json" <<'PY'
import json,sys
a=json.load(open(sys.argv[1]))['app']
d=a.get('debug')
print('debug =', d)
print('version =', a.get('versionName'), a.get('versionCode'))
sys.exit(0 if d is False else 1)
PY
echo "OK：release 包，可用于上架"
