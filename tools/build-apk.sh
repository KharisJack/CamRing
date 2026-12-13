#!/usr/bin/env bash
#
# ⚠️ 已废弃，默认拒绝执行。保留仅为记录踩过的坑。
#
# 这条 aapt2 → kotlinc → d8 --no-desugaring → zipalign 的链路产出过
# dist/CamRing-2.0-preview.apk，装到真机上「打开直接闪退」。两个原因：
#
#   1. --no-desugaring 让 Kotlin 的 invokedynamic（StringConcatFactory /
#      LambdaMetafactory）原样留在 dex 里。JVM 认，ART 不认 StringConcatFactory，
#      首帧拼字符串就抛异常。
#   2. 没有库 manifest 合并与资源合并：缺 androidx.startup.InitializationProvider，
#      缺 lifecycle-process / concurrent-futures / emoji2 等传递依赖，
#      库的 R.id 也不在 resources.arsc 里。
#
# 构建请用 Gradle：  gradle assembleDebug
# 回归测试：          gradle testDebugUnitTest --tests "com.camring.MainActivitySmokeTest"
#
if [ "${CAMRING_LEGACY_BUILD:-}" != "1" ]; then
  cat <<'MSG'
[废弃] 手搓构建链会产出真机必崩的包，已停用。

  为什么：d8 --no-desugaring 保留了 invokedynamic，ART 不支持 StringConcatFactory；
          且不合并库 manifest / 资源，缺 startup、lifecycle-process 等传递依赖。

  改用：  gradle assembleDebug
  测试：  gradle testDebugUnitTest --tests "com.camring.MainActivitySmokeTest"

  确实要复现历史产物：CAMRING_LEGACY_BUILD=1 bash tools/build-apk.sh
MSG
  exit 1
fi

set -euo pipefail

: "${ANDROID_JAR:?需要 ANDROID_JAR}"
: "${BUILD_TOOLS:?需要 BUILD_TOOLS}"
: "${COMPOSE_PLUGIN:?需要 COMPOSE_PLUGIN}"
: "${LIBS:?需要 LIBS}"

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
WORK="${WORK:-/tmp/camring-build}"
OUT="$ROOT/dist"
mkdir -p "$WORK/gen" "$WORK/jclasses" "$WORK/kclasses" "$WORK/rclasses" "$WORK/dex" "$OUT"

echo "== 1/6 资源"
"$BUILD_TOOLS/aapt2" compile --dir "$ROOT/app/src/main/res" -o "$WORK/res.zip"

# aapt2 要求 manifest 带 package；AGP 8 又禁止在源文件里写 package，
# 所以这里生成一份临时 manifest，不动源码。
python3 - "$ROOT" "$WORK" <<'PY'
import sys
root, work = sys.argv[1], sys.argv[2]
s = open(f"{root}/app/src/main/AndroidManifest.xml", encoding="utf-8").read()
s = s.replace('<manifest xmlns:android="http://schemas.android.com/apk/res/android">',
              '<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="com.camring">')
open(f"{work}/AndroidManifest.xml", "w", encoding="utf-8").write(s)
PY

"$BUILD_TOOLS/aapt2" link -o "$WORK/base.apk" -I "$ANDROID_JAR" \
  --manifest "$WORK/AndroidManifest.xml" "$WORK/res.zip" --java "$WORK/gen" \
  --min-sdk-version 26 --target-sdk-version 30 --version-code 2 --version-name 2.0

echo "== 2/6 Java + R"
javac -nowarn -source 17 -target 17 -encoding UTF-8 -classpath "$ANDROID_JAR" \
  -d "$WORK/jclasses" "$WORK/gen/com/camring/R.java" \
  $(find "$ROOT/app/src/main/java" -name '*.java')

echo "== 3/6 库的 R 类（不打包会在启动路径上 NoClassDefFoundError）"
if [ -d "${RGEN:-}" ]; then
  javac -nowarn -source 17 -target 17 -encoding UTF-8 -classpath "$ANDROID_JAR" \
    -d "$WORK/rclasses" $(find "$RGEN" -name 'R.java')
fi

echo "== 4/6 Kotlin (+ Compose 编译器插件)"
CP="$(ls "$LIBS"/*.jar | tr '\n' ':')$ANDROID_JAR"
/opt/kotlinc/kotlinc/bin/kotlinc "$ROOT/app/src/main/java" \
  -classpath "$CP:$WORK/jclasses" -jvm-target 17 -nowarn \
  -Xplugin="$COMPOSE_PLUGIN" -d "$WORK/kclasses"

echo "== 5/6 dex"
( cd "$WORK" && jar cf all.jar -C jclasses . -C kclasses . -C rclasses . )
args=(); for j in "$LIBS"/*.jar "$ANDROID_JAR"; do args+=(--lib "$j"); done
inputs=("$WORK/all.jar"); for j in "$LIBS"/*.jar; do inputs+=("$j"); done
"$BUILD_TOOLS/d8" --release --no-desugaring --min-api 26 "${args[@]}" \
  --output "$WORK/dex" "${inputs[@]}"

echo "== 6/6 打包 + 签名"
cp "$WORK/base.apk" "$WORK/unsigned.apk"
( cd "$WORK/dex" && zip -q "$WORK/unsigned.apk" classes*.dex )
"$BUILD_TOOLS/zipalign" -f 4 "$WORK/unsigned.apk" "$WORK/aligned.apk"
KS="$WORK/debug.keystore"
[ -f "$KS" ] || keytool -genkeypair -keystore "$KS" -storepass android -keypass android \
  -alias camring -keyalg RSA -keysize 2048 -validity 10000 \
  -dname "CN=CamRing, OU=Dev, O=CamRing, L=NA, S=NA, C=CN" >/dev/null 2>&1
"$BUILD_TOOLS/apksigner" sign --ks "$KS" --ks-pass pass:android --key-pass pass:android \
  --out "$OUT/CamRing-2.0-preview.apk" "$WORK/aligned.apk"

echo "完成：$OUT/CamRing-2.0-preview.apk"
ls -la "$OUT/CamRing-2.0-preview.apk"
