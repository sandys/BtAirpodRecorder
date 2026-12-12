#!/usr/bin/env python3
"""Print every check (status, name, detail) and metrics of a device-test results dir."""
import glob
import json
import os
import sys

d = sys.argv[1]
for f in sorted(glob.glob(os.path.join(d, "S*.json"))):
    r = json.load(open(f))
    print(f"\n== {os.path.basename(f)} {r['scenario']} {r['status']} {r.get('title', '')}")
    for c in r.get("checks", []):
        print(f"   {c['status']:<12} {c['name']}: {str(c.get('detail', ''))[:220]}")
    if r.get("metrics"):
        print("   metrics:", json.dumps(r["metrics"], default=str)[:600])
    if r.get("table"):
        for row in r["table"][:4]:
            print("   row:", json.dumps(row, default=str)[:400])
