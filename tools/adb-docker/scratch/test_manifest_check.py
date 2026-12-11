#!/usr/bin/env python3
"""Local test of scripts/ci_report.py manifest-check on synthetic AGP intermediates."""
import os
import subprocess
import sys
import tempfile

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "..", ".."))
REPORT = os.path.join(ROOT, "scripts", "ci_report.py")
HOOK = '<activity android:name="com.robustbluetoothheadsetvoicenotes.debug.AcceptanceActivity"/>'


def tree(debug_has, release_has):
    d = tempfile.mkdtemp()
    for v, has in (("debug", debug_has), ("release", release_has)):
        p = os.path.join(d, "merged_manifest", v, f"process{v.title()}MainManifest")
        os.makedirs(p)
        with open(os.path.join(p, "AndroidManifest.xml"), "w") as fh:
            fh.write(f"<manifest><application>{HOOK if has else ''}</application></manifest>")
    return d


for case, (dbg, rel, want) in {"ok": (True, False, 0), "leak": (True, True, 1),
                               "no-control": (False, False, 1)}.items():
    r = subprocess.run([sys.executable, REPORT, "manifest-check", tree(dbg, rel)],
                       capture_output=True, text=True)
    status = "PASS" if r.returncode == want else "FAIL"
    print(f"{status} {case}: rc={r.returncode} {r.stdout.strip()}")
