#!/usr/bin/env python3
"""Assert no commit reachable from a ref contains the decompiled evidence trees.

Usage: check_history_clean.py [ref]   (default: main)
"""
import subprocess
import sys

REF = sys.argv[1] if len(sys.argv) > 1 else "main"
BANNED = ("sources/", "smali/", "resources/")


def git(*args):
    return subprocess.run(["git", *args], capture_output=True, text=True, check=True).stdout


bad = 0
commits = git("rev-list", REF).split()
for c in commits:
    paths = git("ls-tree", "-r", "--name-only", c).splitlines()
    hits = [p for p in paths if p.startswith(BANNED)]
    print(f"{c[:8]} files={len(paths)} banned={len(hits)}")
    bad += len(hits)
print(f"{REF}: {len(commits)} commits checked, banned paths total: {bad}")
sys.exit(1 if bad else 0)
