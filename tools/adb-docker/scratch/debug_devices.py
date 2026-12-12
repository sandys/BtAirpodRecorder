#!/usr/bin/env python3
"""Reproduce the harness `devices()` call in isolation and print what it collected."""
import os
import sys
import tempfile
import time

sys.path.insert(0, os.path.join(os.path.dirname(__file__), "..", "acceptance"))
import adbdriver as D  # noqa: E402
import parsers as P  # noqa: E402

adb = D.Adb("RZCY30KJ5HR", "adb-usb")
print("clock offset:", adb.calibrate_clock())
out = tempfile.mkdtemp()
uid = int(adb.shell("pm", "list", "packages", "-U", "com.robustbluetoothheadsetvoicenotes").split("uid:")[1].split()[0])
run = D.Run(adb, out, uid, "com.robustbluetoothheadsetvoicenotes", 1.0)
run.start()
time.sleep(2)
t0 = adb.now()
res = run.hook("devices")
print("hook RESULT:", res)
time.sleep(0.5)
evs = P.acceptance_events(list(run.lines))
print("lines collected:", len(run.lines), "acceptance events:", len(evs))
for e in evs[-6:]:
    print("  ", e.get("kind"), e.get("ts"), e.get("list"), e.get("kind"), str(e.get("stable"))[:20])
print("t0 (adb.now):", t0)
run.stop()
