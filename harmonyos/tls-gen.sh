#!/usr/bin/env bash
# 生成服务端 TLS 自签证书（RSA2048 / 10 年），落到 entry/src/main/resources/rawfile/
# 证书只用于「客户端按指纹 pinning」，自签即可；指纹在运行时算，跟安卓 Tls.fingerprint 一致
set -e
D="$(cd "$(dirname "$0")" && pwd)/entry/src/main/resources/rawfile"
mkdir -p "$D"
if [ -f "$D/server.crt" ] && [ -f "$D/server.key" ]; then
  echo "已存在：$D/server.crt"
  exit 0
fi
openssl req -x509 -newkey rsa:2048 -nodes -days 3650 \
  -keyout "$D/server.key" -out "$D/server.crt" \
  -subj "/C=CN/O=xxjsynjd/OU=CamStream/CN=CamStream" \
  -addext "basicConstraints=critical,CA:FALSE" \
  -addext "keyUsage=critical,digitalSignature,keyEncipherment" \
  -addext "extendedKeyUsage=serverAuth" 2>/dev/null
echo "已生成：$D/server.crt / server.key"
openssl x509 -in "$D/server.crt" -noout -fingerprint -sha256 | sed 's/^/指纹 /'
