#!/usr/bin/env bash
# 生成自签证书（仓库里不带私钥）
set -e
cd "$(dirname "$0")"
if [ -f camstream.keystore ]; then
  echo "camstream.keystore 已存在，跳过"
  exit 0
fi
keytool -genkeypair -v \
  -keystore camstream.keystore -storepass camstream -keypass camstream \
  -alias camstream -keyalg RSA -keysize 2048 -validity 10000 \
  -dname "CN=CamStream, OU=Termux, O=xxjsynjd, L=Shanghai, C=CN"
echo "已生成 camstream.keystore（storepass/keypass/alias 均为 camstream）"
