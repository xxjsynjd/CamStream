#!/bin/sh
# 主机自测：不依赖 Android / 模拟器。
#   QueueOpsTest —— 队列挪位/删除/拖动落点（纯算法）
#   DropAimTest  —— 拖动时落点白线摆在哪条边界上（纯算法）
#   MetaTest     —— 显示编辑器的 FFprobe 解析，对着本机真 ffmpeg 的输出验
set -e
HERE=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$HERE/.." && pwd)
[ -x "$JAVA_HOME/bin/javac" ] || JAVA_HOME="$HOME/jdk17"
export PATH="$JAVA_HOME/bin:$PATH"
OUT=$(mktemp -d)
SRC="$ROOT/android/app/src/com/xxjsynjd/remotecam"

javac -encoding UTF-8 -d "$OUT" "$SRC/QueueOps.java" "$HERE/QueueOpsTest.java"
echo "== QueueOps =="
java -cp "$OUT" QueueOpsTest

javac -encoding UTF-8 -d "$OUT" "$SRC/DropAim.java" "$HERE/DropAimTest.java"
echo "== DropAim =="
java -cp "$OUT" DropAimTest
javac -encoding UTF-8 -d "$OUT" -cp "$OUT" "$HERE/DragScrollTest.java"
echo "== DragScroll =="
java -cp "$OUT" DragScrollTest

javac -encoding UTF-8 -d "$OUT" "$SRC/Meta.java" "$HERE/MetaTest.java"
echo "== Meta =="
java -cp "$OUT" MetaTest

javac -encoding UTF-8 -d "$OUT" "$SRC/ApkCheck.java" "$HERE/ApkCheckTest.java"
echo "== ApkCheck =="
java -cp "$OUT" ApkCheckTest

rm -rf "$OUT"
