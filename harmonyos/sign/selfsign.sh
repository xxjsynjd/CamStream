#!/usr/bin/env bash
# 自签链：RSA2048 根 CA → 应用证书（复用 camstream.p12 的 ECC 应用密钥）→ Profile 证书
set -euo pipefail
J=/home/user/jdk17/bin/java
T=/home/user/Doubao/chats/38460890066185218/harmonyos/command-line-tools/sdk/default/openharmony/toolchains/lib/hap-sign-tool.jar
PW=camstream
RUN="$J -jar $T"
CA_SUB="C=CN,O=xxjsynjd,OU=CamStream,CN=CamStream Root CA"
BUNDLE="com.xxjsynjd.camstream.madeby.doubao.designedby.shenshichun.by.termuxssh"

rm -f ca2.p12 profile.p12 root2.cer app.cer app-chain.cer profile-chain.cer profile.json

$RUN generate-keypair -keyAlias ca2 -keyAlg RSA -keySize 2048 \
  -keystoreFile "$PWD/ca2.p12" -keyPwd "$PW" -keystorePwd "$PW" 2>&1 | tail -1
$RUN generate-ca -keyAlias ca2 -keyAlg RSA -keySize 2048 -keyPwd "$PW" -subject "$CA_SUB" \
  -signAlg SHA256withRSA -keystoreFile "$PWD/ca2.p12" -keystorePwd "$PW" \
  -outFile "$PWD/root2.cer" 2>&1 | tail -1

$RUN generate-app-cert -keyAlias camstream-key-v1 -keyPwd "$PW" -issuer "$CA_SUB" \
  -issuerKeyAlias ca2 -issuerKeyPwd "$PW" \
  -issuerKeystoreFile "$PWD/ca2.p12" -issuerKeystorePwd "$PW" \
  -subject "C=CN,O=xxjsynjd,OU=CamStream,CN=CamStream Release" -validity 3650 \
  -signAlg SHA256withECDSA -keystoreFile "$PWD/camstream.p12" -keystorePwd "$PW" \
  -outForm cert -outFile "$PWD/app.cer" 2>&1 | tail -1
$RUN generate-app-cert -keyAlias camstream-key-v1 -keyPwd "$PW" -issuer "$CA_SUB" \
  -issuerKeyAlias ca2 -issuerKeyPwd "$PW" \
  -issuerKeystoreFile "$PWD/ca2.p12" -issuerKeystorePwd "$PW" \
  -subject "C=CN,O=xxjsynjd,OU=CamStream,CN=CamStream Release" -validity 3650 \
  -signAlg SHA256withECDSA -keystoreFile "$PWD/camstream.p12" -keystorePwd "$PW" \
  -outForm certChain -rootCaCertFile "$PWD/root2.cer" -subCaCertFile "$PWD/root2.cer" \
  -outFile "$PWD/app-chain.cer" 2>&1 | tail -1

$RUN generate-keypair -keyAlias profile-key -keyAlg ECC -keySize NIST-P-256 \
  -keystoreFile "$PWD/profile.p12" -keyPwd "$PW" -keystorePwd "$PW" 2>&1 | tail -1
$RUN generate-profile-cert -keyAlias profile-key -keyPwd "$PW" -issuer "$CA_SUB" \
  -issuerKeyAlias ca2 -issuerKeyPwd "$PW" \
  -issuerKeystoreFile "$PWD/ca2.p12" -issuerKeystorePwd "$PW" \
  -subject "C=CN,O=xxjsynjd,OU=CamStream,CN=CamStream Profile Release" -validity 3650 \
  -signAlg SHA256withECDSA -keystoreFile "$PWD/profile.p12" -keystorePwd "$PW" \
  -outForm certChain -rootCaCertFile "$PWD/root2.cer" -subCaCertFile "$PWD/root2.cer" \
  -outFile "$PWD/profile-chain.cer" 2>&1 | tail -1

python3 - "$BUNDLE" <<'PY'
import json, sys, time, uuid
tpl = json.load(open('/home/user/Doubao/chats/38460890066185218/harmonyos/command-line-tools/sdk/default/openharmony/toolchains/lib/UnsgnedReleasedProfileTemplate.json'))
cert = open('app.cer').read()
now = int(time.time())
tpl['uuid'] = str(uuid.uuid4())
tpl['validity'] = {'not-before': now - 86400, 'not-after': now + 3650*86400}
tpl['bundle-info']['bundle-name'] = sys.argv[1]
tpl['bundle-info']['distribution-certificate'] = cert
tpl['bundle-info']['developer-id'] = 'xxjsynjd'
tpl['app-distribution-type'] = 'os_integration'
json.dump(tpl, open('profile.json','w'), indent=2, ensure_ascii=False)
print('profile.json 就绪')
PY

$RUN sign-profile -mode localSign -keyAlias profile-key -keyPwd "$PW" \
  -profileCertFile "$PWD/profile-chain.cer" -inFile "$PWD/profile.json" \
  -keystoreFile "$PWD/profile.p12" -keystorePwd "$PW" -signAlg SHA256withECDSA \
  -outFile "$PWD/camstream-self.p7b" 2>&1 | tail -2

echo "=== 签名 HAP ==="
$RUN sign-app -mode localSign -keyAlias camstream-key-v1 -keyPwd "$PW" -keystorePwd "$PW" \
  -appCertFile "$PWD/app-chain.cer" -profileFile "$PWD/camstream-self.p7b" \
  -inFile /home/user/Doubao/chats/38460890066185218/CamStream/dist/CamStream-0.1.0-harmonyos-unsigned.hap \
  -keystoreFile "$PWD/camstream.p12" \
  -outFile /home/user/Doubao/chats/38460890066185218/CamStream/dist/CamStream-0.1.0-harmonyos-selfsigned.hap \
  -signAlg SHA256withECDSA 2>&1 | tail -3
