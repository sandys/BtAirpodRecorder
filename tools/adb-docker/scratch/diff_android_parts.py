#!/usr/bin/env python3
"""Print only the Android/Gradle/package.json hunks of an rn-diff-purge diff."""
import re
import sys

text = open(sys.argv[1], errors="replace").read()
blocks = re.split(r"(?=^diff --git )", text, flags=re.M)
for b in blocks:
    first = b.splitlines()[0] if b else ""
    if re.search(r"android/|package\.json|\.gradle|gradle-wrapper", first) and "ios/" not in first:
        print(b.rstrip())
        print()
