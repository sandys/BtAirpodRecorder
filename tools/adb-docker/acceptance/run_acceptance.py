#!/usr/bin/env python3
"""On-device acceptance runner (live) and capture replay (offline). Python 3 stdlib only.

  run_acceptance.py replay [--session DIR ...] --target-uid 10338 --package com.sec.android.app.voicenote
  run_acceptance.py live --scenarios S1,S2,S3,S4,S5,S6,S7,S8,S9 [--serial RZCY30KJ5HR] [--container adb-usb]

Results: tools/adb-docker/logs/acceptance-<ts>/<scenario>.json|.txt (MAC addresses masked).
"""
import argparse
import json
import os
import sys
import time
from datetime import datetime
from typing import Dict, List

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import parsers as P  # noqa: E402
import replay  # noqa: E402
import scenarios as S  # noqa: E402

LOGS = replay.LOGS
DEFAULT_PACKAGE = "com.robustbluetoothheadsetvoicenotes"


# ----------------------------------------------------------------------------- reporting
def render(res: dict) -> str:
    out = [f"{res['scenario']} {res['status']}  {res['title']}"]
    for c in res["checks"]:
        out.append(f"  [{c['status']:<12}] {c['name']}: {c['detail']}")
    if res["metrics"].get("table"):
        out.append(res["metrics"]["table"])
    return "\n".join(out)


def write_results(out_dir: str, results: List[dict]) -> None:
    os.makedirs(out_dir, exist_ok=True)
    for r in results:
        base = os.path.join(out_dir, r.get("file", r["scenario"]))
        with open(base + ".json", "w") as fh:
            fh.write(P.mask(json.dumps(r, indent=2, default=str)))
        with open(base + ".txt", "w") as fh:
            fh.write(P.mask(render(r)) + "\n")
    with open(os.path.join(out_dir, "summary.txt"), "w") as fh:
        fh.write(P.mask("\n\n".join(render(r) for r in results)) + "\n")


def new_out_dir(prefix: str) -> str:
    return os.path.join(LOGS, f"{prefix}-{time.strftime('%Y%m%d-%H%M%S')}")


# ----------------------------------------------------------------------------- replay
def analyse_windows(ev: S.Evidence, a) -> List[dict]:
    results = []
    for i, win in enumerate(S.windows(ev)):
        tag = f"rec{i + 1}@{win.start.strftime('%H:%M:%S')}"
        for fn, name in ((lambda: S.s1_bt_happy_path(ev, win, a.max_bt_ms), "S1"),
                         (lambda: S.s2_startup(ev, win, a.max_silence_ms), "S2"),
                         (lambda: S.s3_route_loss(ev, win, a.max_pause_ms), "S3")):
            r = fn()
            r["window"] = tag
            r["file"] = f"{name}-{tag.replace(':', '')}"
            results.append(r)
    results.append(S.s6_cleanup(ev))
    return results


def cmd_replay(a) -> int:
    sessions = a.session or replay.default_sessions()
    ev = replay.load_session_dirs(sessions, a.target_uid, a.package, a.profile)
    results = analyse_windows(ev, a)
    for r in results:
        print(f"--- {r.get('window', '')}\n{render(r)}")
    if not a.no_write:
        out = new_out_dir("acceptance-replay")
        write_results(out, results)
        print("\nwritten:", out)
    return 0  # replay documents a baseline; it is not a pass/fail gate


# ----------------------------------------------------------------------------- live
def start_extras(a, stable, mode, engine=None) -> dict:
    return {"stable_id": stable or "none", "engine": engine or a.engine, "audio_mode": mode,
            "sample_rate": a.sample_rate}


def pick_bt_device(devs: List[dict]):
    for d in devs:
        if d.get("list") == "comm" and d.get("dev_kind", "").startswith(("BLUETOOTH_SCO", "BLE_HEADSET")):
            return d["stable"]
    return None


def live_run(a, name: str):
    import adbdriver as D
    adb = D.Adb(a.serial, a.container)
    if "device" not in adb.run(["get-state"], 15):
        raise SystemExit(f"phone {a.serial} not reachable via docker exec {a.container}")
    adb.calibrate_clock()
    for perm in ("RECORD_AUDIO", "BLUETOOTH_CONNECT", "POST_NOTIFICATIONS"):
        adb.shell("pm", "grant", a.package, f"android.permission.{perm}", timeout=15)
    adb.shell("input", "keyevent", "KEYCODE_WAKEUP", timeout=15)
    adb.shell("wm", "dismiss-keyguard", timeout=15)  # no-op on secure lock: operator must unlock
    run = D.Run(adb, os.path.join(a.out, name), a.uid, a.package, a.poll_interval)
    run.auto_detect = not getattr(a, "manual_steps", False)
    return adb, run


def bt_stable(run, a) -> str:
    devs = run.devices()
    stable = a.stable_id or pick_bt_device(devs)
    if not stable:
        raise SystemExit("no BT SCO/BLE communication device visible to the app; connect the earbuds first")
    return stable


def finish_window(run, a, profile=S.OURS):
    ev = run.evidence(profile)
    wins = S.windows(ev)
    return ev, (wins[-1] if wins else None)


def live_s1_s2(a) -> List[dict]:
    adb, run = live_run(a, "S1S2")
    run.start()
    try:
        run.prompt("earbuds_in_ears", "Earbuds connected and in your ears (screen on, unlocked).", a.yes)
        stable = bt_stable(run, a)
        run.hook("start", start_extras(a, stable, a.audio_mode))
        run.wait_phase("RECORDING", 20)
        run.prompt("speak", f"Start speaking now; recording {a.duration}s.", a.yes)
        time.sleep(a.duration)
        run.hook("stop")
        time.sleep(2)
    finally:
        run.stop()
    ev, win = finish_window(run, a)
    if win is None:
        return [S.result("S1", "BT recording happy path", [S.check("window", "FAIL", "no AudioFlinger track for uid")])]
    return [S.s1_bt_happy_path(ev, win, a.max_bt_ms), S.s2_startup(ev, win, a.max_silence_ms)]


def wait_recording_after(run, since, timeout_s: float):
    """First STATE phase=RECORDING logged after `since` (device-clock datetime), polling up to timeout_s."""
    deadline = time.time() + timeout_s
    while time.time() < deadline:
        for e in P.acceptance_events(list(run.lines)):
            if e["kind"] == "STATE" and e.get("phase") == "RECORDING" and e["ts"] >= since:
                return e
        time.sleep(0.25)
    return None


def live_s3_s4(a) -> List[dict]:
    adb, run = live_run(a, "S3S4")
    run.start()
    try:
        run.prompt("earbuds_in_ears", "Earbuds connected, in ears.", a.yes)
        stable = bt_stable(run, a)
        run.hook("start", start_extras(a, stable, a.audio_mode))
        run.wait_phase("RECORDING", 20)
        time.sleep(3)
        run.prompt("earbuds_into_case", "Put the earbuds in the case NOW and close it.", a.yes)
        lost = run.wait_phase("PAUSED_ROUTE_LOST", 20)
        early = run.hook("resume")  # must be refused while the device is gone
        mark = run.prompt("earbuds_out_of_case", "Take the earbuds out of the case and put them in your ears."
                          + ("" if a.manual_resume else " Do NOT touch the phone (the app must auto-resume)."), a.yes)
        if a.manual_resume:
            deadline = time.time() + 30
            while time.time() < deadline:
                if pick_bt_device(run.devices()) == stable:
                    break
                time.sleep(1.5)
            for _ in range(8):
                run.hook("resume")
                if run.wait_phase("RECORDING", 4):
                    break
        else:
            wait_recording_after(run, mark, a.max_resume_ms / 1000.0 + 5)
        time.sleep(3)
        run.hook("stop")
        time.sleep(2)
    finally:
        run.stop()
    ev, win = finish_window(run, a)
    out = [S.s4_reconnect(ev, manual_resume=a.manual_resume)]
    if win:
        out.insert(0, S.s3_route_loss(ev, win, a.max_pause_ms))
    return out


def live_s8(a) -> List[dict]:
    """Start on A (BT or phone mic), `switch` to the other, stop. Needs earbuds connected for both directions."""
    adb, run = live_run(a, "S8")
    run.start()
    try:
        run.prompt("earbuds_in_ears", "Earbuds connected and in your ears.", a.yes)
        bt = bt_stable(run, a)
        first, target = (bt, None) if a.s8_from == "bt" else (None, bt)
        run.files_before = run.list_recordings()
        run.hook("start", start_extras(a, first, a.audio_mode))
        run.wait_phase("RECORDING", 20)
        run.prompt("speak", "Keep speaking; the harness will switch the input mid-recording.", a.yes)
        time.sleep(4)
        run.hook("switch", {"stable_id": target or "none"}, wait_s=40)
        time.sleep(4)
        run.hook("stop")
        time.sleep(2)
        run.files_after = run.list_recordings()
    finally:
        run.stop()
    ev = run.evidence()
    r = S.s8_mid_switch(ev, target, a.max_wrong_ms)
    r["metrics"]["direction"] = f"{a.s8_from}->{'mic' if a.s8_from == 'bt' else 'bt'}"
    return [r]


def live_s9(a) -> List[dict]:
    """Earbuds into case then out; the app must auto-resume on its own (no harness resume call)."""
    adb, run = live_run(a, "S9")
    run.start()
    try:
        run.prompt("earbuds_in_ears", "Earbuds connected, in ears.", a.yes)
        stable = bt_stable(run, a)
        run.hook("start", start_extras(a, stable, a.audio_mode))
        run.wait_phase("RECORDING", 20)
        time.sleep(3)
        run.prompt("earbuds_into_case", "Put the earbuds in the case NOW and close it.", a.yes)
        run.wait_phase("PAUSED_ROUTE_LOST", 20)
        time.sleep(3)
        mark = run.prompt("earbuds_out_of_case",
                          "Take the earbuds out and put them in your ears. Do NOT touch the phone.", a.yes)
        wait_recording_after(run, mark, a.max_resume_ms / 1000.0 + 5)
        time.sleep(3)
        run.hook("stop")
        time.sleep(2)
    finally:
        run.stop()
    return [S.s9_auto_resume(run.evidence(), stable, a.max_resume_ms)]


def live_s5(a) -> List[dict]:
    adb, run = live_run(a, "S5")
    run.start()
    try:
        run.prompt("earbuds_in_case", "Earbuds IN the case (not connected).", a.yes)
        run.hook("start", start_extras(a, None, a.audio_mode))
        run.wait_phase("RECORDING", 20)
        time.sleep(3)
        run.prompt("earbuds_connect_midrec", "Take the earbuds out and put them in your ears NOW.", a.yes)
        time.sleep(15)
        run.hook("stop")
        time.sleep(2)
    finally:
        run.stop()
    ev, win = finish_window(run, a)
    if win is None:
        return [S.result("S5", "Built-in then BT", [S.check("window", "FAIL", "no AudioFlinger track for uid")])]
    return [S.s5_builtin_then_bt(ev, win, a.max_pause_ms)]


def live_s6(a) -> List[dict]:
    results = []
    for label, builtin in (("bt", False), ("builtin", True)):
        adb, run = live_run(a, f"S6-{label}")
        run.start()
        try:
            run.prompt("ready", "Earbuds connected and in ears." if not builtin else "Any state.", a.yes)
            stable = None if builtin else bt_stable(run, a)
            run.hook("start", start_extras(a, stable, a.audio_mode))
            run.wait_phase("RECORDING", 20)
            time.sleep(5)
            run.hook("stop")
            run.wait_phase("IDLE", 10)
            time.sleep(2)
        finally:
            run.stop()
        r = S.s6_cleanup(run.evidence())
        r["scenario"], r["file"] = "S6", f"S6-{label}"
        results.append(r)
    return results


def live_s7(a) -> List[dict]:
    rows = []
    for mode in ("NORMAL", "IN_COMMUNICATION"):
        adb, run = live_run(a, f"S7-{mode}")
        run.start()
        try:
            run.prompt("ready", "Earbuds connected and in ears.", a.yes)
            pre_calls = adb.shell("dumpsys", "telephony.registry", timeout=30)
            stable = bt_stable(run, a)
            run.hook("start", start_extras(a, stable, mode))
            run.wait_phase("RECORDING", 20)
            time.sleep(max(4, a.duration / 2))
            during = adb.shell("dumpsys", "telephony.registry", timeout=30)
            t_fetch = adb.now()
            time.sleep(max(2, a.duration / 2))
            run.hook("stop")
            time.sleep(2)
        finally:
            run.stop()
        ev = run.evidence()
        for s in ev.snaps:
            if s.ts >= t_fetch:
                s.calls = during
        wins = S.windows(ev)
        if wins:
            rows.append(S.s7_row(ev, wins[-1], mode, pre_calls))
    return [S.s7_compare(rows)] if rows else [S.result("S7", "A/B", [S.check("window", "FAIL", "no recordings captured")])]


LIVE = {"S1": live_s1_s2, "S2": live_s1_s2, "S3": live_s3_s4, "S4": live_s3_s4, "S5": live_s5, "S6": live_s6,
        "S7": live_s7, "S8": live_s8, "S9": live_s9}


def cmd_live(a) -> int:
    a.out = getattr(a, "out", None) or new_out_dir("acceptance")
    os.makedirs(a.out, exist_ok=True)
    wanted = [s.strip().upper() for s in a.scenarios.split(",")]
    fns = []
    for s in wanted:
        if s not in LIVE:
            raise SystemExit(f"unknown scenario {s}")
        if LIVE[s] not in fns:
            fns.append(LIVE[s])
    results: List[dict] = []
    for fn in fns:
        results += [r for r in fn(a) if r["scenario"] in wanted or fn in (live_s1_s2, live_s3_s4)]
    write_results(a.out, results)
    print("\n".join(render(r) for r in results))
    print("\nresults:", a.out)
    return 1 if any(r["status"] == "FAIL" for r in results) else 0


# ----------------------------------------------------------------------------- CLI
def build_parser() -> argparse.ArgumentParser:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = p.add_subparsers(dest="mode", required=True)
    for name in ("replay", "live"):
        s = sub.add_parser(name)
        s.add_argument("--max-bt-ms", type=int, default=3000, help="S1: max track-start -> BT input patch")
        s.add_argument("--max-pause-ms", type=int, default=500, help="S3/S5: max wrong-device window")
        s.add_argument("--max-silence-ms", type=int, default=500, help="S2: max leading digital silence")
        s.add_argument("--max-wrong-ms", type=int, default=500, help="S8: max wrong-device capture window")
        s.add_argument("--max-resume-ms", type=int, default=15000, help="S9/S4: max reconnect -> verified auto-resume")
        s.add_argument("--package", default=DEFAULT_PACKAGE if name == "live" else "com.sec.android.app.voicenote")
    r = sub.choices["replay"]
    r.add_argument("--session", action="append", help="capture dir (repeatable); default: the two Samsung sessions")
    r.add_argument("--target-uid", type=int, required=True)
    r.add_argument("--profile", default="samsung", choices=sorted(S.PROFILES))
    r.add_argument("--no-write", action="store_true")
    r.set_defaults(fn=cmd_replay)
    l = sub.choices["live"]
    l.add_argument("--scenarios", default="S1,S2,S3,S4,S5,S6,S7,S8,S9")
    l.add_argument("--out", help="results directory (default: tools/adb-docker/logs/acceptance-<ts>)")
    l.add_argument("--manual-steps", action="store_true",
                   help="press Enter after each physical step (default: detect it from the phone's Bluetooth log)")
    l.add_argument("--s8-from", default="bt", choices=["bt", "mic"], help="S8: start on BT (switch to mic) or on the mic")
    l.add_argument("--manual-resume", action="store_true",
                   help="S4: legacy flow, the harness calls `resume` repeatedly after reconnect (default: auto-resume)")
    l.add_argument("--serial", default="RZCY30KJ5HR")
    l.add_argument("--container", default="adb-usb")
    l.add_argument("--uid", type=int, help="app uid (default: looked up with `pm list packages -U`)")
    l.add_argument("--stable-id", help="override BT device stableId (default: first BT comm device)")
    l.add_argument("--engine", default="MEDIA_RECORDER", choices=["MEDIA_RECORDER", "AUDIO_RECORD"])
    l.add_argument("--audio-mode", default="IN_COMMUNICATION", choices=["NORMAL", "IN_COMMUNICATION"])
    l.add_argument("--sample-rate", type=int, default=48000)
    l.add_argument("--duration", type=int, default=10)
    l.add_argument("--poll-interval", type=float, default=1.0)
    l.add_argument("--yes", action="store_true", help="skip operator prompts (CI dry run; physical steps will not happen)")
    l.set_defaults(fn=cmd_live)
    return p


def main(argv=None) -> int:
    a = build_parser().parse_args(argv)
    if a.mode == "live" and not a.uid:
        import adbdriver as D
        out = D.Adb(a.serial, a.container).shell("pm", "list", "packages", "-U", a.package, timeout=30)
        import re
        m = re.search(rf"package:{re.escape(a.package)} uid:(\d+)", out)
        if not m:
            raise SystemExit(f"{a.package} is not installed on {a.serial}: install the debug APK first")
        a.uid = int(m.group(1))
    return a.fn(a)


if __name__ == "__main__":
    sys.exit(main())
