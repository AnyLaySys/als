#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
rev=d6d7c825312654f54acae1097b72c8d2281b3d82
src=${MESA_VIRTIO_DIR:-../mesa-virtio}
ndk=${ANDROID_NDK_ROOT:-${ANDROID_HOME:-$HOME/Android/Sdk}/ndk/30.0.15729638}
dst="$PWD/app/src/main/jniLibs/arm64-v8a"
mkdir -p build "$dst"
dir=$(mktemp -d "$PWD/build/powerd.XXXXXX")
trap 'rm -r "$dir"' EXIT
for name in panvk_kbase_power_proto.h panvk_kbase_powerd.c; do
    file="src/panfrost/vulkan/$name"
    if git -C "$src" cat-file -e "$rev:$file" 2>/dev/null; then
        git -C "$src" show "$rev:$file" > "$dir/$name"
    else
        curl -fsSL --retry 2 "https://raw.githubusercontent.com/Alhkxsj/mesa-virtio/$rev/$file" -o "$dir/$name"
    fi
done
cd "$dir"
sha256sum -c <<'SUMS'
f4dc882fa23d3fcdaa45ff9909fd91392f72d8ea803f8f3f2817eb0c9772a9df  panvk_kbase_power_proto.h
1b1796530f195204a05bca9e68ef472f9384cae9042d5cb8ee4c2e361b2f1c19  panvk_kbase_powerd.c
SUMS
"$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android35-clang" \
    -O2 -fPIE -pie -Wl,-z,max-page-size=16384 -Wl,-z,relro,-z,now -s \
    panvk_kbase_powerd.c -lm -o libalspower.so
install -m755 libalspower.so "$dst/"
