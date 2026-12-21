#!/system/bin/sh
# Run as root with ALS open and an idle VM manager.
set -eu
als() { sh /data/user/0/sui.k.als/no_backup/gzvm/als "$@"; }
dir=$(mktemp -d /data/local/als/tmp/check-cli.XXXXXX)
first=
second=
cleanup() {
    if [ -n "$first" ]; then als delete "$first"; fi
    if [ -n "$second" ]; then als delete "$second"; fi
    rm -f "$dir"/{new,old,copy,changed,invalid}.json
    rmdir "$dir"
}
trap cleanup EXIT
echo '{"schemaVersion":2,"name":"CLI check","cpuCores":2,"memMiB":1024,"disk":false,"cdrom":true,"isoPath":"/data/local/als/iso/sample.iso","audio":false}' > "$dir/new.json"
first=$(als create "$dir/new.json")
als export "$first" > "$dir/old.json"
grep -q '"schemaVersion":7' "$dir/old.json"
grep -q 'sample.iso' "$dir/old.json"
second=$(als import "$dir/old.json")
test "$first" != "$second"
als show "$second" > "$dir/copy.json"
cmp "$dir/old.json" "$dir/copy.json"
sed 's/CLI check/CLI updated/' "$dir/copy.json" > "$dir/changed.json"
als update "$second" "$dir/changed.json"
als list | grep -q 'CLI updated'
echo '{"schemaVersion":8}' > "$dir/invalid.json"
if als update "$first" "$dir/invalid.json"; then exit 1; fi
als show "$first" > "$dir/copy.json"
cmp "$dir/old.json" "$dir/copy.json"
als args "$first" | grep -q sample.iso
grep -q '"cdromFirst":false' "$dir/old.json"
sed 's/"cdromFirst":false/"cdromFirst":true/' "$dir/old.json" > "$dir/changed.json"
als update "$first" "$dir/changed.json"
als export "$first" | grep -q '"cdromFirst":true'
als args "$first" | grep -q 'drive=cd0[^"]*bootindex=1'
als delete "$first"
first=
als delete "$second"
second=
echo "Profile round trip OK"
