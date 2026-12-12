#!/usr/bin/env bash
# Re-runnable on-device test run: attach phone, install latest CI APK, smoke-test, run scenarios.
# See tools/adb-docker/device_test.py --help.
set -euo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
export PYTHONDONTWRITEBYTECODE=1
exec python3 "$HERE/device_test.py" "$@"
