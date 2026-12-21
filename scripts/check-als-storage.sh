#!/system/bin/sh
# Run as root on the test phone. Supply an Alpine hybrid ISO and a fresh test directory.
set -eu
als() { sh /data/user/0/sui.k.als/no_backup/gzvm/als "$@"; }
iso=$1
d=$2
case "$d" in /data/local/als/tmp/*) ;; *) exit 2;; esac
test -f "$iso"
mkdir "$d"
cd "$d"
reject() {
    if "$@" >reject.log 2>&1; then echo "Unexpected success: $*"; exit 1; fi
    cat reject.log
}
als disk create "$d/blank.qcow2" qcow2 64M
als disk check "$d/blank.qcow2"
reject als disk create "$d/wrong.img" qcow2 64M
reject als disk branch "$d/blank.qcow2" "$d/wrong.img"
reject als disk clone "$d/blank.qcow2" "$d/wrong.img"
reject als disk convert "$d/blank.qcow2" "$d/wrong.qcow2" raw
reject als disk flatten "$d/blank.qcow2" "$d/wrong.img"
test ! -e "$d/wrong.img"
test ! -e "$d/wrong.qcow2"
als disk convert "$iso" "$d/base.qcow2" qcow2
als disk branch "$d/base.qcow2" "$d/left.qcow2"
als disk branch "$d/base.qcow2" "$d/right.qcow2"
sha256sum base.qcow2 right.qcow2 >original.sha
als disk info "$d/left.qcow2" >chain.json
als disk map "$d/left.qcow2" >map.json
als disk clone "$d/left.qcow2" "$d/clone.qcow2"
als disk flatten "$d/left.qcow2" "$d/flat.qcow2"
reject als disk flatten "$d/left.qcow2" "$d/base.qcow2"
reject als disk merge "$d/left.qcow2" "$d/base.qcow2"
sha256sum -c original.sha
als export config | sed 's/"name":"Ubuntu"/"name":"Storage test"/;s/"cpuCores":8/"cpuCores":2/;s/"memMiB":3072/"memMiB":2048/;s/"network":true/"network":false/;s/"audioOutput":true/"audioOutput":false/;s/"audioInput":true/"audioInput":false/' >template.json
sed "s|\"diskPaths\":\\[[^]]*\\]|\"diskPaths\":[\"$d/blank.qcow2\",\"$d/left.qcow2\"]|" template.json >first.json
sed "s|\"diskPaths\":\\[[^]]*\\]|\"diskPaths\":[\"$d/left.qcow2\",\"$d/blank.qcow2\"]|" template.json >second.json
grep -q "$d/left.qcow2" first.json
grep -q "$d/left.qcow2" second.json
als create first.json >id
id=$(cat id)
als args "$id" >first.args
als update "$id" second.json
als args "$id" >second.args
als backup "$id" "$d/backup"
reject als restore "$d/backup" "$d/backup"
mv base.qcow2 offline.qcow2
als restore "$d/backup" "$d/restored" >rid
rid=$(cat rid)
als show "$rid"
als disk info "$d/restored/disk0.qcow2" >restored.json
als start "$rid"
sleep 3
als status "$rid"
reject als backup "$rid" "$d/busy"
reject als disk clone "$d/restored/disk0.qcow2" "$d/busy.qcow2"
als attach "$rid"
