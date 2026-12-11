#!/usr/bin/env python3
"""Summarise Gradle JUnit XML test results and lint XML from an unpacked CI artifact.

Usage: ci_reports.py <artifact_dir>
Falls back to the HTML index summary if no XML results were uploaded.
"""
import glob
import os
import re
import sys
import xml.etree.ElementTree as ET

root = sys.argv[1]
xmls = glob.glob(os.path.join(root, "**", "test-results", "**", "TEST-*.xml"), recursive=True)
if xmls:
    for x in sorted(xmls):
        s = ET.parse(x).getroot()
        print(f"{os.path.relpath(x, root)}: tests={s.get('tests')} failures={s.get('failures')} "
              f"errors={s.get('errors')} skipped={s.get('skipped')}")
for idx in sorted(glob.glob(os.path.join(root, "**", "reports", "tests", "*", "index.html"), recursive=True)):
    html = open(idx, errors="ignore").read()
    nums = re.findall(r'<div class="counter">(\d+)</div>\s*<p>(\w+)</p>', html)
    classes = sorted(set(re.findall(r'classes/([\w.]+)\.html', html)))
    print(f"\n{os.path.relpath(idx, root)}: {nums}")
    for c in classes:
        print("   ", c)
for lx in sorted(glob.glob(os.path.join(root, "**", "reports", "lint-results*.xml"), recursive=True)):
    issues = ET.parse(lx).getroot().findall("issue")
    sev = {}
    for i in issues:
        sev[i.get("severity")] = sev.get(i.get("severity"), 0) + 1
    print(f"\n{os.path.relpath(lx, root)}: {len(issues)} issues {sev}")
    for i in issues[:12]:
        loc = i.find("location")
        where = f"{loc.get('file', '?').split('/src/')[-1]}:{loc.get('line', '?')}" if loc is not None else "?"
        print(f"    [{i.get('severity')}] {i.get('id')}: {where}")
