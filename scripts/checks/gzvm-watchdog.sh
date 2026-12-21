#!/system/bin/sh
# Run in an ALS scratch directory containing qemu-gzvm/, alpine.iso and firmware.fd.
set -eu
test "$(cat /sys/module/gzvm/refcnt)" = 0
export LD_LIBRARY_PATH="$PWD/qemu-gzvm/lib"
long=${2:-1}
hz=${1:?Pass the measured host CNTFRQ_EL0 in Hz}
for action in pause reset shutdown poweroff debug none; do
    seconds=1
    if [ "$action" = pause ]; then seconds=$long; fi
    offset=$((hz * seconds / 2))
    dumpsys window | grep mCurrentFocus | grep -q sui.k.als
    socket="$PWD/$action.sock"
    {
        sleep 2
        echo "writel 0x90d1008 $offset"
        date +%s%3N >"$action.start"
        echo 'writel 0x90d1000 1'
        echo 'readl 0x90d1000'
        sleep $((seconds + 1))
        echo 'readl 0x90d1000'
        sleep 2
    } | timeout $((seconds + 10)) ./qemu-gzvm/qemu-system-aarch64 -M virt -accel gzvm -cpu host \
        -smp 2 -m 2048 -bios firmware.fd -nic none -display none \
        -drive file=alpine.iso,format=raw,media=cdrom,readonly=on,if=none,id=cd0 \
        -device virtio-blk-pci,drive=cd0,bootindex=1 -device sbsa-gwdt \
        -watchdog-action "$action" -qtest stdio -qmp "unix:$socket,server=on,wait=off" \
        >"$action.out" 2>"$action.err" &
    job=$!
    sleep 1
    {
        echo '{"execute":"qmp_capabilities"}'
        sleep $((seconds + 4))
        echo '{"execute":"query-status"}'
        echo '{"execute":"quit"}'
    } | nc -U "$socket" >"$action.events" || test "$action" = poweroff
    wait "$job" || test "$action" = poweroff
    grep -F '"event": "WATCHDOG"' "$action.events" | grep -F "\"action\": \"$action\""
    stamp=$(sed -n 's/.*"seconds": \([0-9]*\), "microseconds": \([0-9]*\).*"event": "WATCHDOG".*/\1 \2/p' "$action.events")
    set -- $stamp
    elapsed=$(($1 * 1000 + $2 / 1000 - $(cat "$action.start")))
    delta=$((elapsed - seconds * 1000))
    echo "$action: ${elapsed} ms" | tee "$action.time"
    test "$delta" -ge -50 && test "$delta" -lt 300 || exit 1
    case $action in
        pause) grep -q '"status": "watchdog"' pause.events && grep -q '00000007' pause.out || exit 1 ;;
        reset) grep -q '"event": "RESET"' reset.events ;;
        shutdown) grep -q '"event": "POWERDOWN"' shutdown.events ;;
        debug) grep -q 'timer fired' debug.err ;;
        none) grep -q '"running": true' none.events ;;
    esac
done
test "$(cat /sys/module/gzvm/refcnt)" = 0
