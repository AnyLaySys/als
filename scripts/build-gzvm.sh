#!/bin/bash
set -euo pipefail
bundle=$(realpath "${1:?usage: build-gzvm.sh qemu-android.tar.gz}")
cd "$(dirname "$0")/.."
keys=${ALS_SIGNING_DIR:-$HOME/.local/share/als-signing}
tools=${ANDROID_HOME:-$HOME/Android/Sdk}/build-tools/37.0.0
test -s "$keys/release.p12" && test -s "$keys/release.pass" || { echo "Missing ALS signing files" >&2; exit 1; }
fd=${ALS_GZVM_FD:-app/src/main/assets/edk2-aarch64-gzvm.fd}
ko=${ALS_GZVM_KO:-app/src/main/assets/gzvm.ko}
./scripts/release.sh "$bundle"
./gradlew assembleDebug --max-workers=2 -Pkotlin.compiler.execution.strategy=in-process
out=app/build/outputs/apk
release=$out/release/als-release.apk
for apk in "$out/debug/app-debug.apk" "$release"; do
    unzip -p "$apk" assets/efi-virtio.rom | cmp - app/src/main/assets/efi-virtio.rom
    unzip -p "$apk" assets/gzvm.ko | cmp - "$ko"
    unzip -p "$apk" assets/module.sh | cmp - app/src/main/assets/module.sh
    unzip -p "$apk" assets/edk2-aarch64-gzvm.fd | cmp - "$fd"
    "$tools/zipalign" -c -P 16 4 "$apk"
    "$tools/apksigner" verify --print-certs "$apk"
    python3 scripts/stage-gzvm.py "$bundle" --apk "$apk"
done
