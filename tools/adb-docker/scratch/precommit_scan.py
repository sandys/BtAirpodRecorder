#!/usr/bin/env python3
"""Pre-commit scan of what `git add -A` would stage (run after `git init`).

Reports: file count/size, the largest files, suspicious secret-like paths, build
or cache junk not covered by .gitignore, and files with unmasked MAC addresses
outside the decompiled evidence trees.
"""
import os
import re
import subprocess

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "..", ".."))
out = subprocess.run(["git", "add", "-A", "-n"], cwd=ROOT, capture_output=True, text=True)
paths = [l[len("add '"):-1] for l in out.stdout.splitlines() if l.startswith("add '")]

SECRET = re.compile(r"(^|/)(\.env[^/]*|.*\.pem|.*\.p12|.*\.jks|.*\.keystore|id_rsa.*|adbkey.*|"
                    r"credentials.*|.*secret.*|.*token.*|google-services\.json|.*\.key)$", re.I)
JUNK = re.compile(r"(^|/)(__pycache__|\.cxx|\.kotlin|\.gradle|build)(/|$)")
MAC = re.compile(r"\b(?:[0-9A-F]{2}:){5}[0-9A-F]{2}\b")
EVIDENCE = ("sources/", "smali/", "resources/")

total, sizes = 0, []
for p in paths:
    try:
        s = os.path.getsize(os.path.join(ROOT, p))
    except OSError:
        continue
    total += s
    sizes.append((s, p))
print(f"files to stage: {len(paths)}, total {total / 1e6:.1f} MB")
print("largest:")
for s, p in sorted(sizes, reverse=True)[:8]:
    print(f"  {s / 1e6:8.2f} MB  {p}")
print("secret-like paths:", [p for p in paths if SECRET.search(p)][:20])
print("junk paths:", sorted({JUNK.search(p).group(0) + ' in ' + p.split('/')[0]
                              for p in paths if JUNK.search(p)})[:20])
macs = []
for s, p in sizes:
    if p.startswith(EVIDENCE) or s > 2_000_000:
        continue
    try:
        with open(os.path.join(ROOT, p), errors="ignore") as fh:
            if MAC.search(fh.read()):
                macs.append(p)
    except OSError:
        pass
print("files with unmasked MACs (outside evidence trees):", macs[:20])
print("top-level dirs:", sorted({p.split('/')[0] for p in paths}))
