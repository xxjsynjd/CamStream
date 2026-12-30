#!/usr/bin/env bash
# 【已废弃】不再生成随包分发的固定证书。
#
# 旧做法：用本脚本生成 rawfile/server.key + server.crt 打进 HAP。
# 问题：所有安装包共用同一把私钥，任何人解包拿到它就能冒充服务端，
#      客户端按指纹 pinning 完全失去意义。
#
# 现状：证书在首次启动时由 App 本机生成（entry/src/main/ets/stream/CertGen.ets），
#      私钥只落应用私有目录 files/tls/srv.key，永不进安装包。
#      本脚本保留只为防止有人照着旧文档再跑一次，跑它不会有任何产出。
set -e
echo "【已废弃】鸿蒙端的自签证书改为 App 首次启动本机生成，无需预置。"
echo "  实现见 entry/src/main/ets/stream/CertGen.ets / Tls.ets"
echo "  私钥位置：应用私有目录 files/tls/srv.key（不会随包分发）"
exit 0
