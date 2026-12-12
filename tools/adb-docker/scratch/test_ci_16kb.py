#!/usr/bin/env python3
"""Local test of scripts/ci_report.py misaligned_16kb on the cached (RN 0.76) CI APK: must report 9 bad libs."""
import glob
import importlib.util
import os

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "..", ".."))
spec = importlib.util.spec_from_file_location("ci_report", os.path.join(ROOT, "scripts", "ci_report.py"))
ci = importlib.util.module_from_spec(spec)
spec.loader.exec_module(ci)
apks = sorted(glob.glob(os.path.join(ROOT, "tools", "adb-docker", "logs", "apk-cache", "*.apk")))
for apk in apks:
    bad, total = ci.misaligned_16kb(apk)
    print(f"{os.path.basename(apk)[:7]}: {len(bad)}/{total} not ready; first: {bad[:2]}")
