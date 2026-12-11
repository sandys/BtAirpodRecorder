#!/usr/bin/env python3
"""Ensure usbipd-win exists (offer install), then bind+attach the Android phone to WSL.

Usage: usbipd.py [--yes]      env: USBIPD_BUSID=<id> to pick a device explicitly.
Elevation (install, bind) goes through a Windows UAC prompt the user must accept.
"""
import json
import os
import subprocess
import sys
import time

EXE = "/mnt/c/Program Files/usbipd-win/usbipd.exe"
WIN_EXE = r"C:\Program Files\usbipd-win\usbipd.exe"  # for Windows-side Start-Process
PS = "powershell.exe"
YES = "--yes" in sys.argv or os.environ.get("ASSUME_YES") == "1"
# Vendors commonly used by Android phones; description keywords are also checked.
ANDROID_VIDS = {"18d1", "04e8", "22b8", "2a70", "05c6", "12d1", "2717", "0bb4", "1004", "0fce", "22d9"}
KEYWORDS = ("adb", "android", "mtp", "pixel", "galaxy")


def die(code, msg):
    print(f"ERROR[{code}]: {msg}", file=sys.stderr)
    sys.exit(code)


def run(cmd, timeout=120):
    return subprocess.run(cmd, capture_output=True, text=True, timeout=timeout)


def elevated(exe, args):
    """Run exe with args elevated (UAC) and wait; returns the process exit code."""
    ps = (f"$p = Start-Process -FilePath '{exe}' -ArgumentList '{args}' "
          f"-Verb RunAs -Wait -PassThru; exit $p.ExitCode")
    return run([PS, "-NoProfile", "-Command", ps], timeout=900).returncode


def ensure_installed():
    if os.path.exists(EXE):
        print("usbipd-win found:", run([EXE, "--version"]).stdout.strip())
        return
    print("usbipd-win is NOT installed on Windows.")
    if not YES:
        if not sys.stdin.isatty():
            die(20, "not installed; rerun with --yes to install via winget.")
        if input("Install it now with winget (UAC prompt)? [y/N] ").strip().lower() != "y":
            die(21, "usbipd-win required; declined.")
    print("Installing via winget; accept the UAC prompt on Windows...")
    rc = elevated("winget", "install --exact --id dorssel.usbipd-win "
                  "--accept-source-agreements --accept-package-agreements --silent")
    if not os.path.exists(EXE):
        die(22, f"install did not produce {EXE} (winget exit {rc}).")
    print("installed:", run([EXE, "--version"]).stdout.strip())


def devices():
    out = run([EXE, "state"])
    if out.returncode != 0:
        die(23, f"usbipd state failed: {out.stderr.strip()}")
    return json.loads(out.stdout).get("Devices", [])


def is_android(dev):
    vid = (dev.get("InstanceId", "").split("\\")[1:2] or [""])[0][4:8].lower()
    desc = (dev.get("Description") or "").lower()
    return vid in ANDROID_VIDS or any(k in desc for k in KEYWORDS)


def pick(devs):
    want = os.environ.get("USBIPD_BUSID")
    cands = [d for d in devs if d.get("BusId") and (d["BusId"] == want if want else is_android(d))]
    if len(cands) != 1:
        for d in devs:
            print(f"  {d.get('BusId')}  {d.get('InstanceId')}  {d.get('Description')}")
        die(24, f"expected exactly 1 phone candidate, got {len(cands)}; set USBIPD_BUSID.")
    return cands[0]


def main():
    ensure_installed()
    dev = pick(devices())
    bus = dev["BusId"]
    print(f"phone candidate: {bus} {dev.get('Description')}")
    if not dev.get("PersistedGuid"):
        print("binding (UAC prompt)...")
        elevated(WIN_EXE, f"bind --busid {bus}")
    dev = next((d for d in devices() if d.get("BusId") == bus), None)
    if not dev or not dev.get("PersistedGuid"):
        die(26, f"bind of {bus} not confirmed in usbipd state.")
    if not dev.get("ClientIPAddress"):
        att = run([EXE, "attach", "--wsl", "--busid", bus])
        if att.returncode != 0:
            die(27, f"attach failed: {att.stderr.strip() or att.stdout.strip()}")
    for _ in range(15):
        if os.path.isdir("/dev/bus/usb") and os.listdir("/dev/bus/usb"):
            print("attached; /dev/bus/usb is visible in WSL")
            return
        time.sleep(1)
    die(28, "attach reported success but /dev/bus/usb never appeared in WSL.")


if __name__ == "__main__":
    main()
