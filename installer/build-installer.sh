#!/usr/bin/env bash
# 在 Termux 里打 Windows 安装包（NSIS 交叉出 exe，不需要 Windows 机器）
#
# Termux 的 nsis 包只带 makensis 本体，缺 Contrib / Include / Plugins，
# 而 MUI2 界面和简体中文语言包都在里面。从 Debian 的 nsis-common 里扒出来塞进去即可：
#
#   curl -O http://ftp.debian.org/debian/pool/main/n/nsis/nsis-common_3.11-1_all.deb
#   dpkg-deb -x nsis-common_3.11-1_all.deb x
#   cp -r x/usr/share/nsis/{Contrib,Include,Plugins} $PREFIX/opt/nsis/
#
# 或者干脆在 GitHub Actions 的 ubuntu 跑（apt install nsis，数据齐全），CI 里已加 windows-installer 作业。
set -e
cd "$(dirname "$0")"
VER=${VER:-1.6.39}
makensis -DVER="$VER" \
  -DDLL=../dist/remote-camera-windows-x64.dll \
  -DHTMLPAGE=../dist/camstream-browser.html \
  -DLICENSEFILE=../LICENSE \
  -DOUTFILE="CamStream-OBS-plugin-${VER}-win64-setup.exe" \
  remote-camera.nsi
echo "产出：$(pwd)/CamStream-OBS-plugin-${VER}-win64-setup.exe"
