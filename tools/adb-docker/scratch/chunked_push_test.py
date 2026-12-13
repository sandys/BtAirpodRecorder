#!/usr/bin/env python3
"""Measure a chunked exec-in transfer (append per chunk, retry stalled chunks) over usbip."""
import hashlib
import subprocess
import sys
import time

SERIAL, CONT = "RZCY30KJ5HR", "adb-usb"
src = sys.argv[1]
chunk = int(sys.argv[2]) if len(sys.argv) > 2 else 512 * 1024
remote = "/data/local/tmp/chunk-test.apk"
data = open(src, "rb").read()


def adb_shell(cmd, timeout=30):
    return subprocess.run(["docker", "exec", CONT, "adb", "-s", SERIAL, "shell", cmd],
                          capture_output=True, text=True, timeout=timeout).stdout.strip()


adb_shell(f"rm -f {remote}")
t0 = time.time()
retries = 0
for off in range(0, len(data), chunk):
    piece = data[off:off + chunk]
    for attempt in range(5):
        # dd with seek writes the chunk at its offset, so a retried chunk overwrites a partial one.
        cmd = f"dd of={remote} bs={chunk} seek={off // chunk} conv=notrunc 2>/dev/null"
        try:
            subprocess.run(["docker", "exec", "-i", CONT, "adb", "-s", SERIAL, "exec-in", cmd],
                           input=piece, capture_output=True, timeout=15)
            if int(adb_shell(f"stat -c %s {remote}") or 0) >= off + len(piece):
                break
        except subprocess.TimeoutExpired:
            pass
        retries += 1
        print(f"  retry chunk {off // chunk} (attempt {attempt + 1})", flush=True)
    else:
        sys.exit(f"chunk at {off} failed 5 times")
dt = time.time() - t0
remote_sum = adb_shell(f"sha256sum {remote}").split()[0]
print(f"{len(data) / 1e6:.1f} MB in {dt:.1f}s ({len(data) / 1e6 / dt:.2f} MB/s), {retries} retries, "
      f"sha256 match={remote_sum == hashlib.sha256(data).hexdigest()}")
