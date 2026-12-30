#!/system/bin/sh
# Run from a fresh extraction of qemu-gzvm/ under ALS with no running VM.
set -eu
test "$(cat /sys/module/gzvm/refcnt)" = 0
# Some MT6991 builds load libgui dependencies outside the default namespace.
export LD_LIBRARY_PATH="$PWD/lib:/system_ext/lib64:/apex/com.android.i18n/lib64"
mkdir raw
mkdir raw/device raw/object raw/img raw/format raw/io
sha256sum qemu-* lib/* >raw/runtime.sha256
cp gzvm-devices.mak raw/
q() { ./qemu-system-aarch64 "$@"; }
q -version >raw/version-version.txt
q -help >raw/help-help.txt
for k in machine accel cpu device object display audio smp blockdev trace; do
    q "-$k" help >raw/$k-help.txt
done
q -machine virt,help >raw/machine-virt,help.txt
for k in chardev netdev nic; do
    q -machine virt -accel gzvm "-$k" help >raw/$k-help.txt
    grep -q Available raw/$k-help.txt
done
sed -n 's/^name "\([^"]*\)".*/\1/p' raw/device-help.txt | while read -r k; do
    q -device "$k,help" >"raw/device/$k.txt"
done
sed -n 's/^  *//p' raw/object-help.txt | while read -r k; do
    q -object "$k,help" >"raw/object/$k.txt"
done
./qemu-img --help >raw/img.txt
sed -n 's/^  \([a-z0-9_-]*\) - .*/\1/p' raw/img.txt | while read -r k; do
    ./qemu-img "$k" --help >"raw/img/$k.txt"
done
./qemu-io --help >raw/io-help.txt
./qemu-io -c help >raw/io.txt
awk '/ -- / {print $1}' raw/io.txt | while read -r k; do
    ./qemu-io -c "help $k" >"raw/io/$k.txt"
done
tail -n +2 raw/blockdev-help.txt | while read -r k; do
    ./qemu-img create -f "$k" -o help >"raw/format/$k.txt" 2>&1 || grep -q 'qemu-img:' "raw/format/$k.txt"
done
# Only ordinary file-backed formats. Never open a host block device.
for k in bochs cloop dmg parallels qcow qcow2 qed raw vdi vhdx vmdk vpc; do
    out=raw/format/test-$k.txt
    if ! ./qemu-img create -f "$k" "disk-$k" 16M >"$out" 2>&1; then
        grep -q 'does not support image creation' "$out"
        continue
    fi
    ./qemu-img info -f "$k" "disk-$k" >>"$out"
    ./qemu-io -f "$k" -c 'write -P 0xa5 1048576 65536' -c flush "disk-$k" >>"$out"
    ./qemu-img convert -f "$k" -O raw "disk-$k" "copy-$k" >>"$out"
    ./qemu-io -f raw -c 'read -P 0xa5 1048576 65536' "copy-$k" >>"$out"
    ./qemu-img compare -f "$k" -F raw "disk-$k" "copy-$k" >>"$out"
    rm "disk-$k" "copy-$k"
done
tar czf ../probe.tgz raw
