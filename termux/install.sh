#!/data/data/com.termux/files/usr/bin/sh
# 在 Termux 里编译并安装到系统目录（$PREFIX/bin）
set -e
cd "$(dirname "$0")"

echo "==> 编译 camctl.c"
gcc -std=gnu11 -O2 -pthread -o camctl camctl.c

echo "==> 安装到 $PREFIX/bin/camctl"
install -m755 camctl "$PREFIX/bin/camctl"

echo "==> 自检"
command -v camctl
camctl help | head -1
echo "完成。"
