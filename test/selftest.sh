#!/bin/sh
# 主机自测：不依赖 Android / 模拟器，纯 JVM 跑队列算法断言
set -e
HERE=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$HERE/.." && pwd)
[ -x "$JAVA_HOME/bin/javac" ] || JAVA_HOME="$HOME/jdk17"
export PATH="$JAVA_HOME/bin:$PATH"
OUT=$(mktemp -d)
javac -encoding UTF-8 -d "$OUT" \
  "$ROOT/android/app/src/com/xxjsynjd/remotecam/QueueOps.java" \
  "$HERE/QueueOpsTest.java"
java -cp "$OUT" QueueOpsTest
rm -rf "$OUT"
