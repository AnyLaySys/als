#!/system/bin/sh
# Run on the device from adb shell with ALS already open on the desired page.
# Also detects multiple pages in a single task, which Recents alone misses.
set -eu
current_page() {
    dumpsys activity sui.k.als | awk '
        /^TASK .*sui[.]k[.]als / { tasks++; task=$3 }
        /^  ACTIVITY sui[.]k[.]als\// { pages++; id=$3 }
        /mResumed=true/ { active=id }
        END {
            if (tasks != 1 || !pages || !active) exit 1
            print task, pages, active
        }'
}
before=$(current_page) || { echo "Open ALS in one task first" >&2; exit 1; }
for attempt in 1 2 3; do
    cmd activity start-activity -W -f 0x10200000 -a android.intent.action.MAIN \
        -c android.intent.category.LAUNCHER -n sui.k.als/.MainActivity >/dev/null
    sleep 1
    after=$(current_page)
    if [ "$before" != "$after" ]; then
        echo "Launcher changed activity stack ($before -> $after)" >&2
        exit 1
    fi
done
echo "Launcher preserved task, page count and foreground page ($before)"
