#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
rev=329fab1a5c36e85900c5648d9970b252a38cca67
src=${GVSWITCH_SRC:-../gvisor-vswitch}
dst="$PWD/app/src/main/jniLibs/arm64-v8a"
if [[ ${1:-} == --if-needed && -s "$dst/libalswitch.so" ]]; then
    current=true
    for input in scripts/{build-switch.sh,als-switch.go,network_android.go,switch-network.patch}; do
        [[ "$dst/libalswitch.so" -nt "$input" ]] || current=false
    done
    if [[ $current == true ]]; then exit 0; fi
fi
mkdir -p build "$dst"
if [[ ! -d "$src" && -d build/gvisor-vswitch ]]; then src=build/gvisor-vswitch; fi
if ! git -C "$src" cat-file -e "$rev^{commit}" 2>/dev/null; then
    src=build/gvisor-vswitch
    git init -q "$src"
    git -C "$src" fetch --depth=1 https://github.com/AnyLaySys/gvisor-vswitch.git "$rev"
fi
dir=$(mktemp -d "$PWD/build/switch.XXXXXX")
trap 'rm -r "$dir"' EXIT
git -C "$src" archive "$rev" | tar -x -C "$dir"
cp scripts/als-switch.go "$dir/"
cp scripts/network_android.go "$dir/third_party/slirpnetstack/pkg/slirpnetstack/"
patch -s -d "$dir" -p1 < scripts/switch-network.patch
cd "$dir"
# Include the configured link MTU in DHCP option 26 as well as virtio-net.
sed -i '/dhcpv4.WithOption(dhcpv4.OptRouter(v4.Address)),/a\        dhcpv4.WithOption(dhcpv4.OptGeneric(dhcpv4.OptionInterfaceMTU, []byte{byte(s.gw.cfg.MTU >> 8), byte(s.gw.cfg.MTU)})),' internal/gateway/dhcp4.go
ndk=${ANDROID_NDK_ROOT:-${ANDROID_HOME:-$HOME/Android/Sdk}/ndk/30.0.15729638}
host=linux-x86_64
if [[ $(uname -m) == aarch64 && -d "$ndk/toolchains/llvm/prebuilt/linux-arm64" ]]; then host=linux-arm64; fi
export CC="$ndk/toolchains/llvm/prebuilt/$host/bin/aarch64-linux-android35-clang"
CGO_ENABLED=1 GOOS=android GOARCH=arm64 go build -mod=readonly -trimpath -ldflags="-s -w" -o "$dst/libalswitch.so" ./als-switch.go
