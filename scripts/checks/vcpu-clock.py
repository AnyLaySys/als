"""Observe GZVM thread placement and host CPUFreq policies without changing either."""
import argparse
import csv
from pathlib import Path
import re
import sys
import time


def khz(path):
    try:
        value = int(path.read_text())
    except (OSError, ValueError):
        return None
    return value if value > 0 else None


def sample(thread, cpus):
    try:
        # /proc stat field 2 includes spaces. Field 39 is the last CPU,
        # not necessarily the CPU executing this thread at read time.
        stat = (thread / "stat").read_text()
        match = re.match(r"\d+ \(CPU (\d+)/GZVM\) ", stat)
        if not match:
            return None
        cpu = int(stat[match.end():].split()[39 - 3])
        status = (thread / "status").read_text()
    except (OSError, IndexError, ValueError):
        return None
    allowed = re.search(r"^Cpus_allowed_list:\s*(\S+)", status, re.M)
    policy = cpus / f"cpu{cpu}/cpufreq"
    return (int(match[1]), cpu, allowed[1] if allowed else None,
            khz(policy / "scaling_cur_freq"), khz(policy / "cpuinfo_max_freq"))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("pid", type=int)
    parser.add_argument("--seconds", type=int, default=120)
    args = parser.parse_args()
    if args.pid <= 0 or args.seconds <= 0:
        parser.error("pid and seconds must be positive")
    root = Path(f"/proc/{args.pid}/task")
    cpus = Path("/sys/devices/system/cpu")
    writer = csv.writer(sys.stdout)
    writer.writerow(("elapsed_s", "vcpu", "last_cpu", "allowed", "policy_khz", "hardware_max_khz"))
    start = time.monotonic()
    threads = {}
    while (elapsed := time.monotonic() - start) < args.seconds:
        if not root.exists():
            break
        # Refresh during startup to find all vCPUs. Keep the TID and
        # recheck its name rather than following new processes on exit.
        if elapsed < 15 and (not threads or int(elapsed) % 3 == 0):
            try:
                for entry in root.iterdir():
                    row = sample(entry, cpus)
                    if row:
                        threads.setdefault(row[0], entry)
            except FileNotFoundError:
                break
        live = 0
        for index, entry in sorted(threads.items()):
            row = sample(entry, cpus)
            if row and row[0] == index:
                writer.writerow((round(elapsed, 3), *row))
                live += 1
        if not live and (threads or elapsed >= 15):
            break
        sys.stdout.flush()
        time.sleep(1)
    if not threads:
        sys.exit("No readable GZVM vCPU threads")


if __name__ == "__main__":
    main()
