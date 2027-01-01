#!/system/bin/sh
# Run as root from the application's private directory.
set -eu
cd "$(dirname "$0")"
umask 077
exec 9>module.lock
flock 9 9>&9
sys=/sys/module/gzvm
stock=/system_dlkm/lib/modules/gzvm.ko
release=6.6.89-android15-8-g7e1f3c083cc6-abogki467167594-4k
stock_sha=0afb560c88e8434e1534d0632c803a41067f28ac3f7df89a5420b48df832a157
sha=add5c9ae0810de230eb1d48cab11bdc475877ea407c624d373878b90771c8b93
stock_id=f263191362c70bd77be3ddaafc4e73dc8ae2fba4
prev_id=d85e3454fc493b663dbbbf7ae4e9bc33477251cc
# Both MT6991 perf builds can survive an APK update. Packaging rewrites id.
local_perf_id=44351684b7c0eb013036c65cce5e62a419e09f1c
ci_perf_id=19f668ab21e865f7506b5b66780dd1b6b59d1c54
id=44351684b7c0eb013036c65cce5e62a419e09f1c
digest() { sha256sum < "$1" | cut -d ' ' -f1; }
build() { od -An -tx1 "$sys/notes/.note.gnu.build-id" 2>/dev/null | tr -d ' \n' | tail -c 40; }
save() { echo "$2" > "$1.tmp" && mv -f "$1.tmp" "$1"; }
readval() { if [ -f "$1" ]; then cat "$1"; else echo "$2"; fi; }
ready() {
    for i in 1 2 3 4 5 6 7 8 9 10; do
        if [ -c /dev/gzvm ] && (exec 8<>/dev/gzvm); then return 0; fi
        sleep 0.05
    done
    return 1
}
fail() { echo "$*" >&2; exit 1; }
mode=$(readval policy auto)
current=$(build)
source=unknown
case "$current" in
    "$stock_id") source=system;;
    "$prev_id") source=builtin_prev;;
    "$id") source=$(readval origin builtin);;
    "$local_perf_id"|"$ci_perf_id") source=builtin_prev;;
esac
status() { echo "policy=$mode source=$source build=$current refs=$(readval "$sys/refcnt" missing) blocked=$(readval blocked no)"; }
cmd=${1:-status}
case "$cmd" in
    status) status; exit;;
    import|apply|auto|system|builtin|imported) ;;
    *) fail "usage: status|import FILE|auto|system|builtin|imported|apply";;
esac
if [ "$(uname -r)" != "$release" ] || [ "$(digest "$stock")" != "$stock_sha" ]; then
    if [ "$cmd" = apply ] && ready; then echo "no match; retaining active driver"; exit 0; fi
    fail "unsupported kernel or system module"
fi
if [ "$cmd" = import ]; then
    [ -f "$2" ] && [ "$(stat -c %s "$2")" = 1272048 ] || fail "invalid module"
    trap 'rm -f import.tmp' EXIT
    cp -- "$2" import.tmp
    [ "$(digest import.tmp)" = "$sha" ] || fail "unapproved module digest"
    mv -f import.tmp imported.ko
    echo "imported $sha"
    exit 0
fi
target=$mode
if [ "$cmd" != apply ]; then target=$cmd; fi
if [ "$cmd" = apply ] && [ -e blocked ]; then target=system; fi
case "$target" in
    auto|builtin) file=gzvm.ko; wanted=$id; target=builtin;;
    imported) file=imported.ko; wanted=$id;;
    system) file=$stock; wanted=$stock_id;;
    *) fail "invalid policy";;
esac
if [ "$target" != system ] && [ "$(digest "$file")" != "$sha" ]; then
    if [ "$cmd" != apply ]; then fail "missing or invalid module"; fi
    echo "invalid candidate; using system"
    target=system; file=$stock; wanted=$stock_id
fi
# Auto may reuse the other verified build without unloading a live module.
# Explicit choices and recovery from a blocked load still select the target.
if [ "$cmd" = apply ] && [ "$mode" = auto ] && [ "$target" = builtin ]; then
    case "$current:$wanted" in
        "$local_perf_id:$ci_perf_id"|"$ci_perf_id:$local_perf_id")
            ready || fail "device unavailable"
            status
            exit 0;;
    esac
fi
if [ "$current" != "$wanted" ] || [ "$source" != "$target" ]; then
    if [ -d "$sys" ]; then
        [ "$source" != unknown ] || fail "unknown loaded module"
        [ "$(cat "$sys/refcnt")" = 0 ] || fail "module in use"
    fi
    save blocked "$target"
    if [ -d "$sys" ]; then rmmod gzvm || fail "unload failed"; fi
    if insmod "$file" && [ "$(build)" = "$wanted" ] && ready; then
        save origin "$target"
        rm -f blocked
    else
        echo "load failed; restoring system" >&2
        if [ -d "$sys" ]; then
            [ "$(build)" = "$wanted" ] && rmmod gzvm || fail "cannot remove failed module"
        fi
        insmod "$stock" && [ "$(build)" = "$stock_id" ] && ready || fail "system recovery failed"
        save origin system
        echo "system restored"
        [ "$cmd" = apply ] || exit 1
        exit 0
    fi
else
    ready || fail "device unavailable"
fi
if [ "$cmd" != apply ]; then
    save policy "$cmd"
    rm -f blocked
    mode=$cmd
fi
source=$target
current=$wanted
status
