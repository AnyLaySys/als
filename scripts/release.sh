#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
keys=${ALS_SIGNING_DIR:-$HOME/.local/share/als-signing}
tools=${ANDROID_HOME:-$HOME/Android/Sdk}/build-tools/37.0.0
test -s "$keys/release.p12" && test -s "$keys/release.pass" || { echo "Missing ALS signing files" >&2; exit 1; }
if [[ $# == 1 && $1 == --gzvm ]]; then
    ../qemu-gzvm/build-android-bundle.sh
    exec ./scripts/build-gzvm.sh ../qemu-gzvm/build/android-gzvm.tar.gz
elif (( $# )); then
    echo "Usage: $0 [--gzvm]" >&2
    exit 2
fi
./gradlew assembleRelease --no-daemon --max-workers=1 "-Dorg.gradle.jvmargs=-Xmx2048m -XX:ActiveProcessorCount=2 -XX:+UseSerialGC -Dfile.encoding=UTF-8" -Pkotlin.compiler.execution.strategy=in-process
out=app/build/outputs/apk
release=$out/release/als-release.apk
"$tools/apksigner" sign --ks "$keys/release.p12" --ks-key-alias als \
    --ks-pass "file:$keys/release.pass" --out "$release" "$out/release/app-release-unsigned.apk"
"$tools/zipalign" -c -P 16 4 "$release"
"$tools/apksigner" verify "$release"
echo "$release"
