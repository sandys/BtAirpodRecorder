#!/usr/bin/env python3
"""Summarise GitHub Actions runs/jobs/steps/artifacts for the public repo (no auth).

Usage: gh_run.py [run_id|latest] [workflow_file]
"""
import json
import sys
import urllib.request
from datetime import datetime

REPO = "sandys/BtAirpodRecorder"
API = f"https://api.github.com/repos/{REPO}"


def get(url):
    req = urllib.request.Request(url, headers={"Accept": "application/vnd.github+json",
                                               "User-Agent": "kiro-ci-check"})
    with urllib.request.urlopen(req, timeout=30) as r:
        return json.load(r)


def secs(a, b):
    if not a or not b:
        return "-"
    f = "%Y-%m-%dT%H:%M:%SZ"
    return f"{(datetime.strptime(b, f) - datetime.strptime(a, f)).total_seconds():.0f}s"


arg = sys.argv[1] if len(sys.argv) > 1 else "latest"
wf = sys.argv[2] if len(sys.argv) > 2 else None
if arg == "latest":
    url = f"{API}/actions/workflows/{wf}/runs?per_page=5" if wf else f"{API}/actions/runs?per_page=5"
    runs = get(url)["workflow_runs"]
    for r in runs:
        print(f"run {r['id']} #{r['run_number']} {r['name']} sha={r['head_sha'][:7]} "
              f"{r['status']}/{r['conclusion']} {secs(r['run_started_at'], r['updated_at'])}")
    if not runs:
        sys.exit(0)
    run_id = runs[0]["id"]
else:
    run_id = int(arg)

for j in get(f"{API}/actions/runs/{run_id}/jobs")["jobs"]:
    print(f"\nJOB {j['name']} {j['status']}/{j['conclusion']} "
          f"{secs(j['started_at'], j['completed_at'])} runner={j.get('runner_name')} labels={j['labels']}")
    for s in j.get("steps", []):
        print(f"  {s['number']:>2} {s['conclusion'] or s['status']:<10} "
              f"{secs(s['started_at'], s['completed_at']):>6}  {s['name']}")
    # Job id == check-run id; annotations are public for public repos.
    anns = get(f"{API}/check-runs/{j['id']}/annotations")
    if anns:
        print("  ANNOTATIONS:")
        for a in anns:
            loc = f"{a['path']}:{a['start_line']} " if a.get("path") and a["path"] != ".github" else ""
            print(f"    [{a['annotation_level']}] {loc}{a.get('title') or ''}: {a['message'][:400]}")
arts = get(f"{API}/actions/runs/{run_id}/artifacts")["artifacts"]
print("\nARTIFACTS:")
for a in arts:
    print(f"  {a['name']} {a['size_in_bytes'] / 1e6:.1f} MB expired={a['expired']}")
