#!/usr/bin/env python3
"""Verify that adb inside the container really talks to the physical phone.

Evidence produced (each is a hard failure if it does not hold):
  1. `adb devices` lists exactly one device in state `device` (not unauthorized/offline).
  2. That adb serial equals the iSerial the Linux kernel reports in /sys/bus/usb/devices.
  3. A random nonce written on the phone via `log` is read back from `logcat -d`.
  4. A full `logcat -d` dump is saved and is non-empty.
"""
import glob
import os
import subprocess
import sys
import time
import uuid

CONTAINER = os.environ.get("ADB_CONTAINER", "adb-usb")
WANT_SERIAL = os.environ.get("ADB_SERIAL", "")
OUT_DIR = os.path.join(os.path.dirname(os.path.abspath(__file__)), "logs")


def fail(code, msg):
    print(f"FAIL[{code}]: {msg}", file=sys.stderr)
    sys.exit(code)


def adb(*args, timeout=60):
    cmd = ["docker", "exec", CONTAINER, "adb", *args]
    return subprocess.run(cmd, capture_output=True, text=True, timeout=timeout)


def parse_devices():
    out = adb("devices", "-l").stdout.splitlines()[1:]
    rows = []
    for line in out:
        parts = line.split()
        if len(parts) >= 2:
            rows.append((parts[0], parts[1], " ".join(parts[2:])))
    return rows


def reattach():
    """usbip attachments drop when the phone re-enumerates; reattach via usbipd.py."""
    here = os.path.dirname(os.path.abspath(__file__))
    subprocess.run([sys.executable, os.path.join(here, "usbipd.py"), "--yes"], timeout=180)


def wait_for_device(seconds=180):
    """Wait for authorization; resend the RSA key and reattach USB while waiting."""
    deadline = time.time() + seconds
    last_kick = time.time()
    rows = []
    while time.time() < deadline:
        rows = parse_devices()
        if any(r[1] == "device" for r in rows):
            return rows
        if not rows and not kernel_serials():
            print("phone not on the WSL USB bus; reattaching...", flush=True)
            reattach()
            last_kick = time.time()
        elif time.time() - last_kick > 20:
            # Re-sends the public key, which re-raises the phone's prompt.
            print("resending RSA key: unlock the phone and tap Allow...", flush=True)
            adb("reconnect", timeout=30)
            last_kick = time.time()
        elif any(r[1] == "unauthorized" for r in rows):
            print("waiting: accept the 'Allow USB debugging?' prompt on the phone...", flush=True)
        time.sleep(3)
    return rows


def kernel_serials():
    serials = set()
    for path in glob.glob("/sys/bus/usb/devices/*/serial"):
        try:
            serials.add(open(path).read().strip())
        except OSError:
            pass
    return serials


def main():
    rows = wait_for_device()
    print("adb devices:", rows)
    if not rows:
        fail(10, "adb sees no device. Phone not attached to WSL, or USB debugging is off.")
    for serial, state, _ in rows:
        if state == "unauthorized":
            fail(11, f"{serial} is unauthorized: unlock the phone and accept the RSA prompt.")
        if state == "offline":
            fail(12, f"{serial} is offline: replug the cable / toggle USB debugging.")
    ready = [r for r in rows if r[1] == "device"]
    if WANT_SERIAL:
        ready = [r for r in ready if r[0] == WANT_SERIAL]
    if len(ready) != 1:
        fail(13, f"expected exactly 1 ready device, got {len(ready)}; set ADB_SERIAL.")
    serial = ready[0][0]

    if serial not in kernel_serials():
        fail(14, f"adb serial {serial} is not a USB serial known to the WSL kernel "
                 f"({sorted(kernel_serials())}); not a physical USB path.")
    print(f"OK serial {serial} matches kernel USB device")

    for prop in ("ro.product.model", "ro.build.fingerprint", "ro.build.version.sdk"):
        print(prop, "=", adb("-s", serial, "shell", "getprop", prop).stdout.strip())

    nonce = "ADBSETUP-" + uuid.uuid4().hex
    adb("-s", serial, "shell", "log", "-t", "ADBSETUP", nonce)
    time.sleep(1)
    back = adb("-s", serial, "logcat", "-d", "-s", "ADBSETUP:I").stdout
    if nonce not in back:
        fail(15, "nonce written on the phone was not read back from logcat.")
    print(f"OK nonce round trip {nonce}")

    os.makedirs(OUT_DIR, exist_ok=True)
    path = os.path.join(OUT_DIR, time.strftime("logcat-%Y%m%d-%H%M%S.txt"))
    dump = adb("-s", serial, "logcat", "-d", "-v", "threadtime", timeout=120).stdout
    if not dump.strip():
        fail(16, "logcat dump is empty.")
    with open(path, "w") as fh:
        fh.write(dump)
    print(f"OK saved {len(dump.splitlines())} lines to {path}")
    print("VERIFIED")


if __name__ == "__main__":
    main()
