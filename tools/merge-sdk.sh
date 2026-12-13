#!/usr/bin/env bash
# 把 sdk/src 下的原厂 SDK 类合并进 app 的源码目录。
#
# 为什么要单独放：这些类是原厂（ADSE）的代码，不适合长期混在自己的业务代码里，
# 放独立目录便于替换、也便于看清楚边界。
#
# 用法：bash tools/merge-sdk.sh

set -e

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SDK="$ROOT/sdk/src"
DST="$ROOT/app/src/main/java"

if [ ! -d "$SDK" ]; then
    echo "找不到 $SDK" >&2
    exit 1
fi

count=$(find "$SDK" -name '*.java' | wc -l | tr -d ' ')
echo "准备合并 $count 个 SDK 类到 app/src/main/java/"

cp -rv "$SDK"/. "$DST"/

echo
echo "完成。注意："
echo "  1. 包名/类名/字段名一个字都不能改（JNI 按名字绑定）"
echo "  2. 不要删除 proguard-rules.pro 里的 keep 规则"
echo "  3. 下一步：./gradlew assembleDebug"
