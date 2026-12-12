#!/usr/bin/env python3
"""Sample the live VPN process. Start with the connected app in the foreground."""
import argparse
import csv
import os
import re
import subprocess
import sys
import time
from pathlib import Path

PACKAGE = "app.tunnelight"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", default=os.environ.get("ANDROID_SERIAL"))
    parser.add_argument("--local-probe", action="store_true",
                        help="After 60 s, verify the emulator's local-check.py fixture")
    args = parser.parse_args()
    if not args.serial:
        parser.error("Set ANDROID_SERIAL or specify --serial")
    if args.local_probe and not re.fullmatch(r"emulator-\d+", args.serial):
        parser.error("--local-probe is only for a dedicated test emulator")

    def adb(*cmd):
        return subprocess.check_output(["adb", "-s", args.serial, "shell", *cmd], text=True)

    package = adb("dumpsys", "package", PACKAGE)
    installed = re.search(r"versionName=(\S+)", package)
    if not installed:
        raise SystemExit("Install TunneLight on the selected device first")
    version = installed.group(1)
    try:
        pid = adb("pidof", PACKAGE + ":vpn").strip()
    except subprocess.CalledProcessError:
        raise SystemExit("Start TunneLight and connect first") from None
    if not pid.isdigit():
        raise SystemExit("Start TunneLight and connect first")
    rows = csv.writer(sys.stdout)
    rows.writerow(["version", "pid", "stage", "pss_kib", "private_dirty_kib",
                   "private_clean_kib", "so_pss_kib", "so_private_dirty_kib"])

    def sample(stage):
        info = adb("dumpsys", "meminfo", PACKAGE + ":vpn")
        if f"in pid {pid} [" not in info:
            raise SystemExit("VPN process changed during the sample")
        total = re.search(r"^\s*TOTAL\s+(\d+)\s+(\d+)\s+(\d+)", info, re.M)
        native = re.search(r"^\s*\.so mmap\s+(\d+)\s+(\d+)", info, re.M)
        if not total or not native:
            raise SystemExit("Unknown dumpsys meminfo layout")
        rows.writerow([version, pid, stage, *total.groups(), *native.groups()])
        sys.stdout.flush()

    sample("foreground")
    adb("input", "keyevent", "KEYCODE_HOME")
    start = time.monotonic()
    for seconds in (5, 15, 60):
        time.sleep(max(0.0, start + seconds - time.monotonic()))
        sample(f"background-{seconds}s")
    if args.local_probe:
        probe = Path(__file__).with_name("local-check.py")
        subprocess.run([sys.executable, str(probe), "probe", "--serial", args.serial],
                       stdout=sys.stderr, check=True)
        time.sleep(2)
        sample("after-request")


if __name__ == "__main__":
    main()
