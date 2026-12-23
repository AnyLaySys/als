#!/bin/bash
set -euo pipefail
if (( $# > 1 )) || [[ ${1:-} == -* ]]; then
    echo "Usage: $0 [android-gzvm.tar.gz]" >&2
    exit 2
fi
if (( $# )); then
    bundle=$(realpath -e "$1")
    test -f "$bundle"
fi
cd "$(dirname "$0")/.."
keys=${ALS_SIGNING_DIR:-$HOME/.local/share/als-signing}
tools=${ANDROID_HOME:-$HOME/Android/Sdk}/build-tools/37.0.0
test -s "$keys/release.p12" && test -s "$keys/release.pass" || { echo "Missing ALS signing files" >&2; exit 1; }
if (( $# )); then
    fd=${ALS_GZVM_FD:-app/src/main/assets/edk2-aarch64-gzvm.fd}
    test -s "$fd" || { echo "Set ALS_GZVM_FD to the built ArmVirtGzvm firmware" >&2; exit 1; }
    ko=${ALS_GZVM_KO:-app/src/main/assets/gzvm.ko}
    echo "$(sed -n 's/^sha=//p' app/src/main/assets/module.sh)  $ko" | sha256sum -c -
    if [[ ! "$ko" -ef app/src/main/assets/gzvm.ko ]]; then install -m 644 "$ko" app/src/main/assets/gzvm.ko; fi
    if [[ ! "$fd" -ef app/src/main/assets/edk2-aarch64-gzvm.fd ]]; then install -m 644 "$fd" app/src/main/assets/edk2-aarch64-gzvm.fd; fi
    rom=$(mktemp)
    trap 'rm -f "$rom"' EXIT
    tar xOf "$bundle" qemu-gzvm/fw/efi-virtio.rom > "$rom"
    python3 scripts/stage-gzvm.py "$bundle"
    install -m 644 "$rom" app/src/main/assets/efi-virtio.rom
    python3 scripts/gzvm-capabilities.py "$bundle"
    install -m 644 docs/als-mapping.tsv app/src/main/assets/als-mapping.tsv
fi
./gradlew assembleRelease --no-daemon --max-workers=1 "-Dorg.gradle.jvmargs=-Xmx2048m -XX:ActiveProcessorCount=2 -XX:+UseSerialGC -Dfile.encoding=UTF-8" -Pkotlin.compiler.execution.strategy=in-process
out=app/build/outputs/apk
release=$out/release/als-release.apk
"$tools/apksigner" sign --ks "$keys/release.p12" --ks-key-alias als \
    --ks-pass "file:$keys/release.pass" --out "$release" "$out/release/app-release-unsigned.apk"
"$tools/zipalign" -c -P 16 4 "$release"
"$tools/apksigner" verify "$release"
if (( $# )); then
    python3 scripts/stage-gzvm.py "$bundle" --apk "$release"
fi
echo "$release"
