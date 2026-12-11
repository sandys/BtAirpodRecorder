#!/usr/bin/env python3
"""Capture a Samsung Voice Recorder session over adb-in-docker.

Streams `logcat -b all` to a file and snapshots audio/BT system state every
INTERVAL seconds until DURATION elapses or a STOP file appears in the run dir.
Usage: capture.py [duration_s] [interval_s]
"""
import os
import subprocess
import sys
import time

DUR = int(sys.argv[1]) if len(sys.argv) > 1 else 900
INTERVAL = int(sys.argv[2]) if len(sys.argv) > 2 else 4
C = ["docker", "exec", "adb-usb", "adb", "-s", "RZCY30KJ5HR"]
ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "logs")
RUN = os.path.abspath(os.path.join(ROOT, time.strftime("session-%Y%m%d-%H%M%S")))
os.makedirs(os.path.join(RUN, "snap"), exist_ok=True)


def sh(args, timeout=60):
    try:
        return subprocess.run(C + args, capture_output=True, text=True, timeout=timeout).stdout
    except subprocess.TimeoutExpired:
        return "<timeout>\n"


def dump(name, args, timeout=60):
    with open(os.path.join(RUN, name), "w") as fh:
        fh.write(sh(args, timeout))


print("RUN", RUN, flush=True)
dump("pre_bluetooth_manager.txt", ["shell", "dumpsys", "bluetooth_manager"], 90)
dump("pre_audio.txt", ["shell", "dumpsys", "audio"], 90)
dump("pre_audio_policy.txt", ["shell", "dumpsys", "media.audio_policy"], 90)
dump("packages.txt", ["shell", "dumpsys", "package", "com.sec.android.app.voicenote"], 60)

log = open(os.path.join(RUN, "logcat_all.txt"), "w")
proc = subprocess.Popen(C + ["logcat", "-b", "all", "-v", "threadtime,year"],
                        stdout=log, stderr=subprocess.STDOUT)
start = time.time()
i = 0
try:
    while time.time() - start < DUR and not os.path.exists(os.path.join(RUN, "STOP")):
        t = time.strftime("%H%M%S")
        dump(f"snap/{i:04d}_{t}_audio.txt", ["shell", "dumpsys", "audio"], 30)
        dump(f"snap/{i:04d}_{t}_recs.txt",
             ["shell", "dumpsys", "media.audio_flinger"], 30)
        i += 1
        time.sleep(INTERVAL)
finally:
    proc.terminate()
    log.close()
    dump("post_bluetooth_manager.txt", ["shell", "dumpsys", "bluetooth_manager"], 90)
    dump("post_audio_policy.txt", ["shell", "dumpsys", "media.audio_policy"], 90)
    dump("post_audio.txt", ["shell", "dumpsys", "audio"], 90)
    print("DONE snapshots", i, flush=True)
