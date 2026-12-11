#!/usr/bin/env python3
"""Check the public GitHub repo: top-level tree of main, branches, and old-SHA reachability."""
import json
import urllib.error
import urllib.request

API = "https://api.github.com/repos/sandys/BtAirpodRecorder"
OLD = ["9a177f98", "e2908ce6"]


def get(url):
    req = urllib.request.Request(url, headers={"User-Agent": "kiro-ci-check",
                                               "Accept": "application/vnd.github+json"})
    with urllib.request.urlopen(req, timeout=30) as r:
        return json.load(r)


tree = get(f"{API}/git/trees/main")
names = [t["path"] for t in tree["tree"]]
print("main top-level:", names)
print("banned present:", [n for n in names if n in ("sources", "smali", "resources")])
print("branches:", [b["name"] for b in get(f"{API}/branches")])
for sha in OLD:
    try:
        c = get(f"{API}/commits/{sha}")
        print(f"old commit {sha}: STILL SERVED by SHA (files listed: {len(c.get('files', []))})")
    except urllib.error.HTTPError as e:
        print(f"old commit {sha}: HTTP {e.code}")
