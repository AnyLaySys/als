#!/bin/bash
set -euo pipefail
bundle=$(realpath "${1:?usage: build-gzvm.sh qemu-android.tar.gz}")
cd "$(dirname "$0")/.."
keys=${ALS_SIGNING_DIR:-$HOME/.local/share/als-signing}
tools=${ANDROID_HOME:-$HOME/Android/Sdk}/build-tools/37.0.0
test -s "$keys/release.p12" && test -s "$keys/release.pass" || { echo "Missing ALS signing files" >&2; exit 1; }
python3 scripts/stage-gzvm.py "$bundle"
./gradlew assembleDebug --max-workers=2 -Pkotlin.compiler.execution.strategy=in-process
./gradlew assembleRelease --max-workers=1 -Pkotlin.compiler.execution.strategy=in-process
out=app/build/outputs/apk
release=$out/release/als-release.apk
"$tools/apksigner" sign --ks "$keys/release.p12" --ks-key-alias als \
    --ks-pass "file:$keys/release.pass" --out "$release" "$out/release/app-release-unsigned.apk"
for apk in "$out/debug/app-debug.apk" "$release"; do
    "$tools/zipalign" -c -P 16 4 "$apk"
    "$tools/apksigner" verify --print-certs "$apk"
    python3 scripts/stage-gzvm.py "$bundle" --apk "$apk"
done
