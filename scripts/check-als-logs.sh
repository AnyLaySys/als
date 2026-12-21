#!/system/bin/sh
# Read a completed run and verify export without modifying its history.
set -eu
als() { sh /data/user/0/sui.k.als/no_backup/gzvm/als "$@"; }
vm=${1:?profile ID}
run=${2:?run ID}
case "$vm$run" in *[!a-z0-9-]*) exit 2;; esac
base=/data/user/0/sui.k.als/files/logs/$vm/$run
test -s "$base/run.json"
grep -q '"ended":' "$base/run.json"
als logs list "$vm" | grep -Fq "\"run\":\"$run\""
tmp=$(mktemp -d /data/local/als/tmp/check-logs.XXXXXX)
cleanup() {
    rm -f "$tmp/start" "$tmp/share"
    rmdir "$tmp"
}
trap cleanup EXIT
als logs save "$run" "$tmp/start" startup.log
grep -q '^--- startup.log ---' "$tmp/start"
grep -q 'I/Manager:' "$tmp/start"
if grep -qE '^--- (network|storage|display|qemu|audio).log' "$tmp/start"; then exit 1; fi
als logs export "$run" "$tmp/share"
grep -qx 'process started' "$tmp/share"
if grep -qE '/|@|[0-9]{5}' "$tmp/share"; then exit 1; fi
echo "PASS $run"
