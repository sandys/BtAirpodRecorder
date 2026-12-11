#!/usr/bin/env bash
# Run adb in Docker on WSL2 against a USB-attached Android phone, then verify.
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
IMAGE="voice-recorder-adb:1"
export ADB_CONTAINER="${ADB_CONTAINER:-adb-usb}"

die() { echo "ERROR: $*" >&2; exit "${2:-1}"; }

grep -qi microsoft /proc/version || die "This script targets WSL2."
command -v docker >/dev/null || die "docker not found in WSL."
docker info >/dev/null 2>&1 || die "docker daemon is not reachable."

# Checks for usbipd-win (offers install), then binds/attaches the phone.
# Pass --yes (or ASSUME_YES=1) to accept the install prompt non-interactively.
python3 "$HERE/usbipd.py" "$@" || die "USB attach step failed (see above)." 3

echo "== USB devices in WSL =="
lsusb

# A host-side adb server would compete for the interface.
if command -v adb >/dev/null; then
  timeout 10 adb kill-server >/dev/null 2>&1 || pkill -9 -x -u "$(id -u)" adb || true
fi

echo "== building image =="
docker build -q -t "$IMAGE" "$HERE"

docker rm -f "$ADB_CONTAINER" >/dev/null 2>&1 || true
docker run -d --name "$ADB_CONTAINER" --privileged \
  -v /dev/bus/usb:/dev/bus/usb -v adb-keys:/root/.android \
  "$IMAGE" >/dev/null
sleep 2
docker exec "$ADB_CONTAINER" adb version | head -1

echo "== verifying (unlock the phone and accept the RSA prompt if shown) =="
python3 "$HERE/verify.py"
