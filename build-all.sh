#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-2.0-or-later
# All-in-one build pipeline for ALS + GZVM + virtio-kbase.
# Produces both Debug and Release APKs under dist/ (and optionally guest Mesa packages).
#
# Usage:
#   ./build-all.sh                  # Full pipeline (auto-detects sibling repos or uses existing assets)
#   ./build-all.sh --apk-only       # Only build Debug + Release APKs from already-staged assets/jniLibs
#   ./build-all.sh --bundle FILE     # Stage a QEMU archive, build and verify both APKs
#   ./build-all.sh --with-qemu      # Build virtio-kbase + qemu-gzvm and stage into ALS
#   ./build-all.sh --with-edk2      # Build edk2-aarch64-gzvm.fd and stage into ALS
#   ./build-all.sh --with-ko        # Build gzvm.ko (perf mode) and stage into ALS
#   ./build-all.sh --with-guest     # Build mesa-virtio Guest Additions (.deb / Arch / tarball / Alpine)
#   ./build-all.sh --all            # Build every component above + both Debug & Release APKs
#   ./build-all.sh --out DIR        # Output directory (default: ./dist)
#   ./build-all.sh -j N             # Parallel jobs
set -euo pipefail

ALS_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd -P)"
WORKSPACE_DIR="$(dirname "$ALS_DIR")"
QEMU_DIR="${QEMU_GZVM_DIR:-$WORKSPACE_DIR/qemu-gzvm}"
VKBASE_DIR="${VKBASE_SRC:-$WORKSPACE_DIR/virtio-kbase}"
EDK2_DIR="${EDK2_GZVM_DIR:-$WORKSPACE_DIR/edk2-aarch64-gzvm}"
MESA_DIR="${MESA_VIRTIO_DIR:-$WORKSPACE_DIR/mesa-virtio}"
KERNEL_SRC="${GZVM_KERNEL_SRC:-$HOME/android_kernel_oneplus_mt6991}"
KERNEL_OBJ="${GZVM_KERNEL_OBJ:-$HOME/gzvm-build/base}"
OUT_DIR="$ALS_DIR/dist"
JOBS="${JOBS:-$(nproc 2>/dev/null || echo 4)}"

DO_QEMU=0
DO_EDK2=0
DO_KO=0
DO_GUEST=0
APK_ONLY=0
IMPORT_BUNDLE=
EXPLICIT=0

while (($#)); do
  case "$1" in
    --bundle)     IMPORT_BUNDLE=$(realpath -e "${2:?missing QEMU bundle}"); shift; EXPLICIT=1 ;;
    --apk-only)   APK_ONLY=1; EXPLICIT=1 ;;
    --with-qemu)  DO_QEMU=1; EXPLICIT=1 ;;
    --with-edk2)  DO_EDK2=1; EXPLICIT=1 ;;
    --with-ko)    DO_KO=1; EXPLICIT=1 ;;
    --with-guest) DO_GUEST=1; EXPLICIT=1 ;;
    --all)        DO_QEMU=1; DO_EDK2=1; DO_KO=1; DO_GUEST=1; EXPLICIT=1 ;;
    --out)        OUT_DIR="${2:?missing path}"; shift ;;
    -j|--jobs)    JOBS="${2:?missing count}"; shift ;;
    -j[0-9]*)     JOBS="${1#-j}" ;;
    -h|--help)
      sed -n '2,16p' "$0" | sed 's/^# \{0,1\}//'
      exit 0
      ;;
    *) echo "Unknown option: $1" >&2; exit 2 ;;
  esac
  shift
done

if [[ -n "$IMPORT_BUNDLE" && "$DO_QEMU" == 1 ]]; then
  echo "Choose --bundle or --with-qemu" >&2
  exit 2
fi

if [[ "$EXPLICIT" == 0 ]]; then
  # Default: build any component whose staged output is missing, then build both APKs.
  [[ -s "$ALS_DIR/app/src/main/jniLibs/arm64-v8a/libqemu-gzvm.so" ]] || DO_QEMU=1
  [[ -s "$ALS_DIR/app/src/main/assets/edk2-aarch64-gzvm.fd" ]] || DO_EDK2=1
  [[ -s "$ALS_DIR/app/src/main/assets/gzvm.ko" ]] || DO_KO=1
fi

mkdir -p "$OUT_DIR"
TOOLS="${ANDROID_HOME:-$HOME/Android/Sdk}/build-tools/37.0.0"

clone_if_missing() {
  local dir="$1" url="$2" extra="${3:-}"
  if [[ ! -d "$dir" ]]; then
    echo "Cloning $url -> $dir"
    if [[ "$extra" == "submodules" ]]; then
      git clone --depth 1 --recurse-submodules --shallow-submodules "$url" "$dir"
    else
      git clone --depth 1 "$url" "$dir"
    fi
  fi
}

update_module_sh_hashes() {
  local ko="$1"
  local sha id size
  sha="$(sha256sum "$ko" | awk '{print $1}')"
  id="$(readelf -n "$ko" | awk '/Build ID:/ {print $3; exit}')"
  size="$(stat -c %s "$ko")"
  python3 - "$ALS_DIR/app/src/main/assets/module.sh" "$sha" "$id" "$size" <<'PY'
import pathlib, re, sys
p = pathlib.Path(sys.argv[1])
sha, bid, size = sys.argv[2], sys.argv[3], sys.argv[4]
text = p.read_text()
text = re.sub(r'^sha=[0-9a-f]+$', f'sha={sha}', text, flags=re.M)
text = re.sub(r'^id=[0-9a-f]+$', f'id={bid}', text, flags=re.M)
text = re.sub(r'stat -c %s "\$2"\)" = [0-9]+', f'stat -c %s "$2")" = {size}', text)
p.write_text(text)
PY
  echo "Updated module.sh: sha=$sha id=$id size=$size"
}

if [[ "$APK_ONLY" == 0 ]]; then
  # 1. EDK2 firmware
  if [[ "$DO_EDK2" == 1 ]]; then
    clone_if_missing "$EDK2_DIR" "https://github.com/AnyLaySys/edk2-aarch64-gzvm.git" submodules
    echo "=== [1/4] Building EDK2 ArmVirtGzvm ==="
    (cd "$EDK2_DIR" && bash ./make.sh RELEASE)
    FD="$EDK2_DIR/Build/ArmVirtGzvm-AArch64/RELEASE_GCC5/FV/edk2-aarch64-gzvm.fd"
    install -m 644 "$FD" "$ALS_DIR/app/src/main/assets/edk2-aarch64-gzvm.fd"
    cp -f "$FD" "$OUT_DIR/edk2-aarch64-gzvm.fd"
  fi

  # 2. gzvm.ko kernel module (perf mode)
  if [[ "$DO_KO" == 1 ]]; then
    clone_if_missing "$QEMU_DIR" "https://github.com/AnyLaySys/qemu-gzvm.git"
    clone_if_missing "$KERNEL_SRC" "https://github.com/Alhkxsj/android_kernel_oneplus_mt6991.git"
    echo "=== [2/4] Building gzvm.ko (perf) ==="
    KCFG="${GZVM_KERNEL_CONFIG:-$QEMU_DIR/scripts/gzvm-module/mt6991-6.6.89.config.gz}"
    if [[ ! -f "$KERNEL_OBJ/include/generated/utsrelease.h" ]]; then
      rm -rf "$KERNEL_OBJ"
      JOBS="$JOBS" bash "$QEMU_DIR/scripts/gzvm-module/prepare.sh" "$KERNEL_SRC" "$KERNEL_OBJ" "$KCFG"
    fi
    KOUT="$ALS_DIR/build/gzvm-ko-out"
    rm -rf "$KOUT"
    KTARGET="${GZVM_KO_TARGET:-reference}"
    JOBS="$JOBS" bash "$QEMU_DIR/scripts/gzvm-module/build.sh" \
      "$KERNEL_SRC" "$KERNEL_OBJ" "$KOUT" "${GZVM_KO_MODE:-perf}" "$KTARGET"
    KO_FILE="$KOUT/gzvm.ko"
    [[ -f "$KO_FILE" ]] || KO_FILE="$KOUT/gzvm.ko.reference"
    install -m 644 "$KO_FILE" "$ALS_DIR/app/src/main/assets/gzvm.ko"
    cp -f "$KO_FILE" "$OUT_DIR/gzvm.ko"
    if [[ "${ALS_UPDATE_MODULE_SH:-1}" == 1 ]]; then
      update_module_sh_hashes "$ALS_DIR/app/src/main/assets/gzvm.ko"
    fi
  fi

  # 3. virtio-kbase + qemu-gzvm
  if [[ "$DO_QEMU" == 1 ]]; then
    clone_if_missing "$VKBASE_DIR" "https://github.com/Alhkxsj/virtio-kbase.git"
    clone_if_missing "$QEMU_DIR" "https://github.com/AnyLaySys/qemu-gzvm.git"
    echo "=== [3/4] Building virtio-kbase + qemu-gzvm ==="
    (cd "$QEMU_DIR" && JOBS="$JOBS" VKBASE_SRC="$VKBASE_DIR" bash ./build.sh)
    BUNDLE="${GZVM_BUILD_DIR:-$QEMU_DIR/build}/android-gzvm.tar.gz"
    IMPORT_BUNDLE="$BUNDLE"
    cp -f "$BUNDLE" "$OUT_DIR/android-gzvm.tar.gz"
  fi

  # 4. mesa-virtio Guest Additions (optional multi-distro packages)
  if [[ "$DO_GUEST" == 1 ]]; then
    clone_if_missing "$MESA_DIR" "https://github.com/Alhkxsj/mesa-virtio.git"
    echo "=== [4/4] Building mesa-virtio Guest Additions ==="
    (cd "$MESA_DIR" && JOBS="$JOBS" bash ./build-guest.sh --all --out "$OUT_DIR/guest-drivers")
  fi
fi

# 5. Build both Debug and Release APKs
echo "=== Building ALS Debug + Release APKs ==="
cd "$ALS_DIR"
if [[ -n "$IMPORT_BUNDLE" ]]; then
  BUNDLE="$IMPORT_BUNDLE"
  ROM_TMP=$(mktemp)
  trap 'rm -f "$ROM_TMP"' EXIT
  tar xOf "$BUNDLE" qemu-gzvm/fw/efi-virtio.rom > "$ROM_TMP"
  test -s "$ROM_TMP"
  python3 scripts/stage-gzvm.py "$BUNDLE"
  install -m 644 "$ROM_TMP" app/src/main/assets/efi-virtio.rom
  python3 scripts/gzvm-capabilities.py "$BUNDLE"
fi
install -m 644 docs/als-mapping.tsv app/src/main/assets/als-mapping.tsv
rm -f app/src/main/assets/module.lock

GRADLE_EXTRA=()
if [[ "$(uname -m)" == "aarch64" && -x "$TOOLS/aapt2" ]]; then
  GRADLE_EXTRA+=("-Pandroid.aapt2FromMavenOverride=$TOOLS/aapt2")
fi

./scripts/build-switch.sh --if-needed
./scripts/build-powerd.sh
./gradlew assembleDebug assembleRelease --no-daemon --max-workers=2 \
  "-Dorg.gradle.jvmargs=-Xmx2048m -XX:ActiveProcessorCount=2 -XX:+UseSerialGC -Dfile.encoding=UTF-8" \
  -Pkotlin.compiler.execution.strategy=in-process \
  "${GRADLE_EXTRA[@]}"

DEBUG_SRC="$ALS_DIR/app/build/outputs/apk/debug/app-debug.apk"
REL_SRC="$ALS_DIR/app/build/outputs/apk/release/app-release.apk"
DEBUG_OUT="$OUT_DIR/als-debug.apk"
REL_OUT="$OUT_DIR/als-release.apk"

cp -f "$DEBUG_SRC" "$DEBUG_OUT"
# The SDK launcher uses java on PATH while Gradle prefers JAVA_HOME.
if [[ -n "${JAVA_HOME:-}" ]]; then export PATH="$JAVA_HOME/bin:$PATH"; fi
# Allow the Android SDK signer to load its bundled Conscrypt provider on JDK 24+.
# apksigner turns the -J prefix into a single dash for the JVM.
APK_SIGNER=("$TOOLS/apksigner" -J-enable-native-access=ALL-UNNAMED)
KEYS="${ALS_SIGNING_DIR:-$HOME/.local/share/als-signing}"
if [[ -s "$KEYS/release.p12" && -s "$KEYS/release.pass" ]]; then
  UNSIGNED="$ALS_DIR/app/build/outputs/apk/release/app-release-unsigned.apk"
  [[ -f "$UNSIGNED" ]] || UNSIGNED="$REL_SRC"
  "${APK_SIGNER[@]}" sign --ks "$KEYS/release.p12" --ks-key-alias als \
    --ks-pass "file:$KEYS/release.pass" --out "$REL_OUT" "$UNSIGNED"
else
  cp -f "$REL_SRC" "$REL_OUT"
fi

for apk in "$DEBUG_OUT" "$REL_OUT"; do
  unzip -p "$apk" assets/als-mapping.tsv | cmp - docs/als-mapping.tsv
  if [[ -n "${BUNDLE:-}" ]]; then
    python3 scripts/stage-gzvm.py "$BUNDLE" --apk "$apk"
    unzip -p "$apk" assets/efi-virtio.rom | cmp - app/src/main/assets/efi-virtio.rom
  fi
done

if [[ -x "$TOOLS/zipalign" && -x "$TOOLS/apksigner" ]]; then
  for apk in "$DEBUG_OUT" "$REL_OUT"; do
    "$TOOLS/zipalign" -c -P 16 4 "$apk"
    "${APK_SIGNER[@]}" verify --print-certs "$apk" | head -n 4
  done
fi

(cd "$OUT_DIR" && sha256sum als-debug.apk als-release.apk > SHA256SUMS)
echo "=== Build complete ==="
ls -lh "$DEBUG_OUT" "$REL_OUT"
