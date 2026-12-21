#!/bin/bash
# Use the same Android user and Gradle environment as the original ALS build.
set -euo pipefail
if [[ $# -lt 1 || $# -gt 2 || (${2:-} != "" && ${2:-} != --install) ]]; then
    echo "usage: $0 qemu-android.tar.gz [--install]" >&2
    exit 2
fi
bundle=$(realpath "$1")
cd "$(dirname "$0")/.."
python3 scripts/stage-gzvm.py "$bundle"
install -m 644 docs/als-mapping.tsv app/src/main/assets/als-mapping.tsv
./gradlew :app:assembleDebug
apk=app/build/outputs/apk/debug/app-debug.apk
python3 scripts/stage-gzvm.py "$bundle" --apk "$apk"
if [[ ${2:-} == --install ]]; then
    tmp=$(mktemp -d)
    trap 'rm -f "$tmp/base.apk"; rmdir "$tmp"' EXIT
    path=$(adb shell pm path sui.k.als | tr -d '\r' | sed -n 's/^package:\(.*\/base.apk\)$/\1/p')
    [[ -n $path && $path != *$'\n'* ]]
    adb pull "$path" "$tmp/base.apk"
    cert() {
        apksigner verify --print-certs "$1" | sed -n 's/^.*Signer.* certificate SHA-256 digest: //p'
    }
    old=$(cert "$tmp/base.apk")
    new=$(cert "$apk")
    if [[ ! $old =~ ^[0-9a-fA-F]{64}$ || $old != "$new" ]]; then
        echo "ALS signing certificate mismatch. Installation stopped." >&2
        exit 1
    fi
    adb install -r "$apk"
fi
