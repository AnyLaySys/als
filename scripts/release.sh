#!/usr/bin/env bash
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
tools=${ANDROID_HOME:-$HOME/Android/Sdk}/build-tools/37.0.0
keys=${ALS_SIGNING_DIR:-$HOME/.local/share/als-signing}

gradle_extra=()
if [[ "$(uname -m)" == "aarch64" && -x "$tools/aapt2" ]]; then
    gradle_extra+=("-Pandroid.aapt2FromMavenOverride=$tools/aapt2")
fi

# Never ship a stray lockfile inside assets/
rm -f app/src/main/assets/module.lock

if (( $# )); then
    fd=${ALS_GZVM_FD:-app/src/main/assets/edk2-aarch64-gzvm.fd}
    test -s "$fd" || { echo "Set ALS_GZVM_FD to the built ArmVirtGzvm firmware" >&2; exit 1; }
    ko=${ALS_GZVM_KO:-app/src/main/assets/gzvm.ko}
    if [[ "${ALS_SKIP_KO_SHA_CHECK:-0}" != 1 ]]; then
        echo "$(sed -n 's/^sha=//p' app/src/main/assets/module.sh)  $ko" | sha256sum -c -
    fi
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

./scripts/build-switch.sh --if-needed
./scripts/build-powerd.sh
./gradlew assembleRelease --no-daemon --max-workers=2 \
    "-Dorg.gradle.jvmargs=-Xmx2048m -XX:ActiveProcessorCount=2 -XX:+UseSerialGC -Dfile.encoding=UTF-8" \
    -Pkotlin.compiler.execution.strategy=in-process \
    "${gradle_extra[@]}"

out=app/build/outputs/apk/release
release=$out/als-release.apk
if [[ -s "$keys/release.p12" && -s "$keys/release.pass" ]]; then
    src_apk="$out/app-release-unsigned.apk"
    [[ -f "$src_apk" ]] || src_apk="$out/app-release.apk"
    "$tools/apksigner" sign --ks "$keys/release.p12" --ks-key-alias als \
        --ks-pass "file:$keys/release.pass" --out "$release" "$src_apk"
else
    # Gradle already signed app-release.apk with app/als-local.jks (or ALS_KEYSTORE_FILE)
    cp -f "$out/app-release.apk" "$release"
fi

"$tools/zipalign" -c -P 16 4 "$release"
"$tools/apksigner" verify "$release"
if (( $# )); then
    python3 scripts/stage-gzvm.py "$bundle" --apk "$release"
fi
echo "$release"
