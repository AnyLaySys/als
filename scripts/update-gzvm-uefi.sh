#!/system/bin/sh
set -eu
d=/data/local/tmp/als/qemu-gzvm
f=$d/edk2-aarch64-gzvm.fd
old=0e611fd5a3b390ca78ef4afd4962346fc8e18c419b11358bd73a4f33a66ea533
new=aa0d0e0843a70d8cf02d18135122fc1aeb51fb95108b2d10bfe3db52591e65ee
check() { echo "$1  $2" | sha256sum -c -; }
dumpsys window|grep mCurrentFocus|grep sui.k.als
test "$(cat /sys/module/gzvm/refcnt)" = 0
if pidof sui.k.als:qemu;then exit 1;fi
if check "$new" "$f" >/dev/null 2>&1;then exit 0;fi
check "$old" "$f"
check "$new" /data/local/tmp/edtlb-ci.fd
test ! -e "$f.bak-0e611fd5"
cp -p "$f" "$f.bak-0e611fd5"
check "$old" "$f.bak-0e611fd5"
tmp=$(mktemp "$d/.uefi.XXXXXX")
trap 'rm -f "$tmp"' EXIT
cat /data/local/tmp/edtlb-ci.fd > "$tmp"
chmod 644 "$tmp"
check "$new" "$tmp"
mv -f "$tmp" "$f"
check "$new" "$f"
