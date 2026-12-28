#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
classes=app/build/intermediates/built_in_kotlinc/debug/compileDebugKotlin/classes
cache=${GRADLE_USER_HOME:-$HOME/.gradle}
sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}
if [[ ! -f "$classes/sui/k/als/ResourcesKt.class" ]]; then
    echo "Run ./gradlew :app:assembleDebug first" >&2
    exit 1
fi
shopt -s nullglob
jars=("$cache"/wrapper/dists/gradle-9.7*/*/gradle-*/lib/kotlin-stdlib-*.jar
      "$cache"/caches/9.7*/transforms/*/transformed/runtime-runtime.jar
      "$cache"/caches/modules-2/files-2.1/org.jetbrains.kotlinx/kotlinx-coroutines-core-jvm/*/*/*.jar)
classpath="$classes:$sdk/platforms/android-37.1/android.jar"
for jar in "${jars[@]}"; do classpath+=":$jar"; done
"${JAVA_HOME:+$JAVA_HOME/bin/}java" -Xmx160m -cp "$classpath" scripts/checks/VmWindowMatrix.java
exec "${JAVA_HOME:+$JAVA_HOME/bin/}java" -Xmx160m -cp "$classpath" scripts/checks/PerformanceMatrix.java
