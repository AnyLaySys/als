#!/bin/bash
set -euo pipefail
bundle=$(realpath "${1:?usage: build-gzvm.sh qemu-android.tar.gz}")
cd "$(dirname "$0")/.."
keys=${ALS_SIGNING_DIR:-$HOME/.local/share/als-signing}
tools=${ANDROID_HOME:-$HOME/Android/Sdk}/build-tools/37.0.0
test -s "$keys/release.p12" && test -s "$keys/release.pass" || { echo "Missing ALS signing files" >&2; exit 1; }
fwdir=../edk2-aarch64-gzvm/Build/ArmVirtGzvm-AArch64/RELEASE_GCC5/FV
fd=${ALS_GZVM_FD:-$fwdir/edk2-aarch64-gzvm.fd}
if [[ -z ${ALS_GZVM_FD:-} && ! -s "$fd" ]]; then fd="$fwdir/EDK2-AARCH64-GZVM.fd"; fi
test -s "$fd" || { echo "Set ALS_GZVM_FD to the built ArmVirtGzvm firmware" >&2; exit 1; }
ko=${ALS_GZVM_KO:-app/src/main/assets/gzvm.ko}
echo "$(sed -n 's/^sha=//p' app/src/main/assets/module.sh)  $ko" | sha256sum -c -
if [[ ! "$ko" -ef app/src/main/assets/gzvm.ko ]]; then install -m 644 "$ko" app/src/main/assets/gzvm.ko; fi
install -m 644 "$fd" app/src/main/assets/edk2-aarch64-gzvm.fd
tar xOf "$bundle" qemu-gzvm/fw/efi-virtio.rom > app/src/main/assets/efi-virtio.rom
python3 scripts/stage-gzvm.py "$bundle"
python3 scripts/gzvm-capabilities.py "$bundle"
install -m 644 docs/als-mapping.tsv app/src/main/assets/als-mapping.tsv
./gradlew assembleDebug --max-workers=2 -Pkotlin.compiler.execution.strategy=in-process
./gradlew assembleRelease --max-workers=1 -Pkotlin.compiler.execution.strategy=in-process
out=app/build/outputs/apk
release=$out/release/als-release.apk
"$tools/apksigner" sign --ks "$keys/release.p12" --ks-key-alias als \
    --ks-pass "file:$keys/release.pass" --out "$release" "$out/release/app-release-unsigned.apk"
for apk in "$out/debug/app-debug.apk" "$release"; do
    unzip -p "$apk" assets/efi-virtio.rom | cmp - app/src/main/assets/efi-virtio.rom
    unzip -p "$apk" assets/gzvm.ko | cmp - "$ko"
    unzip -p "$apk" assets/module.sh | cmp - app/src/main/assets/module.sh
    unzip -p "$apk" assets/edk2-aarch64-gzvm.fd | cmp - "$fd"
    "$tools/zipalign" -c -P 16 4 "$apk"
    "$tools/apksigner" verify --print-certs "$apk"
    python3 scripts/stage-gzvm.py "$bundle" --apk "$apk"
done
