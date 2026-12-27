#!/usr/bin/env bash
set -euo pipefail
bundle=$(realpath "${1:?usage: build-gzvm.sh qemu-android.tar.gz}")
cd "$(dirname "$0")/.."
tools=${ANDROID_HOME:-$HOME/Android/Sdk}/build-tools/37.0.0
fd=${ALS_GZVM_FD:-app/src/main/assets/edk2-aarch64-gzvm.fd}
ko=${ALS_GZVM_KO:-app/src/main/assets/gzvm.ko}

gradle_extra=()
if [[ "$(uname -m)" == "aarch64" && -x "$tools/aapt2" ]]; then
    gradle_extra+=("-Pandroid.aapt2FromMavenOverride=$tools/aapt2")
fi

./scripts/release.sh "$bundle"
./gradlew assembleDebug --no-daemon --max-workers=2 \
    -Pkotlin.compiler.execution.strategy=in-process \
    "${gradle_extra[@]}"

out=app/build/outputs/apk
debug=$out/debug/app-debug.apk
release=$out/release/als-release.apk
for apk in "$debug" "$release"; do
    unzip -p "$apk" assets/efi-virtio.rom | cmp - app/src/main/assets/efi-virtio.rom
    unzip -p "$apk" assets/gzvm.ko | cmp - "$ko"
    unzip -p "$apk" assets/module.sh | cmp - app/src/main/assets/module.sh
    unzip -p "$apk" assets/edk2-aarch64-gzvm.fd | cmp - "$fd"
    "$tools/zipalign" -c -P 16 4 "$apk"
    "$tools/apksigner" verify --print-certs "$apk"
    python3 scripts/stage-gzvm.py "$bundle" --apk "$apk"
done
