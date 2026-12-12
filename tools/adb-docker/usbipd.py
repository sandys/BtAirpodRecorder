#!/usr/bin/env python3
"""Ensure usbipd-win exists (offer install), then bind+attach the Android phone to WSL.

Usage: usbipd.py [--yes]      env: USBIPD_BUSID=<id> to pick a device explicitly.
Elevation (install, bind) goes through a Windows UAC prompt the user must accept.
"""
import glob
import json
import os
import re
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


def wsl_has_usb_device(vid, pid):
    """True if the WSL kernel enumerates a USB device with this VID:PID (root hubs don't count)."""
    for d in glob.glob("/sys/bus/usb/devices/*"):
        try:
            v = open(os.path.join(d, "idVendor")).read().strip().lower()
            p = open(os.path.join(d, "idProduct")).read().strip().lower()
        except OSError:
            continue
        if (v, p) == (vid, pid):
            return True
    return False


def vid_pid(dev):
    """('04e8', '6860') from InstanceId 'USB\\VID_04E8&PID_6860\\SERIAL'."""
    m = re.search(r"VID_([0-9A-Fa-f]{4})&PID_([0-9A-Fa-f]{4})", dev.get("InstanceId", ""))
    return (m.group(1).lower(), m.group(2).lower()) if m else (None, None)


def main():
    ensure_installed()
    dev = pick(devices())
    bus = dev["BusId"]
    vid, pid = vid_pid(dev)
    print(f"phone candidate: {bus} {dev.get('Description')} ({vid}:{pid})")
    if not dev.get("PersistedGuid"):
        print("binding (UAC prompt)...")
        elevated(WIN_EXE, f"bind --busid {bus}")
    dev = next((d for d in devices() if d.get("BusId") == bus), None)
    if not dev or not dev.get("PersistedGuid"):
        die(26, f"bind of {bus} not confirmed in usbipd state.")
    last = ""
    for attempt in range(1, 4):
        if wsl_has_usb_device(vid, pid):
            print(f"attached; {vid}:{pid} is enumerated by the WSL kernel")
            return
        dev = next((d for d in devices() if d.get("BusId") == bus), {})
        if not dev.get("ClientIPAddress"):
            att = run([EXE, "attach", "--wsl", "--busid", bus])
            last = (att.stderr.strip() or att.stdout.strip())
            print(f"attach attempt {attempt}: rc={att.returncode} {last.splitlines()[-1] if last else ''}")
        for _ in range(20):
            if wsl_has_usb_device(vid, pid):
                print(f"attached; {vid}:{pid} is enumerated by the WSL kernel")
                return
            time.sleep(1)
        # A stale attachment (usbipd thinks it is attached, WSL does not see it): detach and retry.
        run([EXE, "detach", "--busid", bus])
        time.sleep(2)
    die(28, f"phone {vid}:{pid} never appeared on the WSL USB bus after 3 attach attempts ({last}). "
            "Replug the cable, unlock the phone, and check USB mode is 'File transfer'.")


if __name__ == "__main__":
    main()
