"""Scenario analysis (pure functions over an Evidence object). Same code serves live runs and replays.

Result shape: {"scenario", "title", "status", "checks": [{"name","status","detail","value"}], "metrics": {}}
status in PASS | FAIL | INCONCLUSIVE | SKIP. SKIP = needs evidence the target profile cannot provide.
"""
from dataclasses import dataclass, field
from datetime import datetime
from functools import cached_property
from typing import Dict, List, Optional, Tuple

import parsers as P

BT_IN = {"IN_BLUETOOTH_SCO_HEADSET", "IN_BLE_HEADSET"}
BUILTIN_IN = "IN_BUILTIN_MIC"


@dataclass(frozen=True)
class Profile:
    name: str
    pause_re: str  # matched against "<tag>: <msg>" of logcat lines
    has_app_state: bool  # does the app emit BtRecAcceptance STATE lines?


OURS = Profile("ours", r"^BtRecAcceptance: STATE .*phase=PAUSED_ROUTE_LOST", True)
SAMSUNG = Profile("samsung", r"^VR#EngineOperationHelper: pauseRecord", False)
PROFILES = {"ours": OURS, "samsung": SAMSUNG}


@dataclass(eq=False)
class Snap:
    ts: datetime
    name: str
    audio: str = ""
    flinger: str = ""
    calls: Optional[str] = None  # dumpsys telephony.registry text (optional)
    year: int = 2026

    @cached_property
    def threads(self) -> List[P.InputThread]:
        return P.parse_flinger(self.flinger, self.year) if self.flinger else []

    @cached_property
    def audio_dump(self) -> P.AudioDump:
        return P.parse_audio_dump(self.audio)


@dataclass(eq=False)
class Evidence:
    uid: int
    package: str
    year: int
    profile: Profile
    logcat: List[P.LogLine] = field(default_factory=list)
    snaps: List[Snap] = field(default_factory=list)
    marks: List[Tuple[datetime, str]] = field(default_factory=list)
    pre_audio: Optional[str] = None
    post_audio: Optional[str] = None
    files_before: Optional[List[str]] = None  # rec_*.m4a names in the app files dir before / after the run
    files_after: Optional[List[str]] = None

    def app_events(self) -> List[dict]:
        return P.acceptance_events(self.logcat)


@dataclass
class RecWindow:
    start: datetime
    end: Optional[datetime]
    thread: str
    events: List[P.PatchEvent]
    pid: int = 0


# ----------------------------------------------------------------------------- helpers
def ms(delta) -> int:
    return round(delta.total_seconds() * 1000)


def check(name: str, status: str, detail: str = "", value=None) -> dict:
    return {"name": name, "status": status, "detail": detail, "value": value}


def result(scenario: str, title: str, checks: List[dict], metrics: Optional[dict] = None) -> dict:
    statuses = [c["status"] for c in checks if c["status"] != "INFO"]
    if any(s == "FAIL" for s in statuses):
        status = "FAIL"
    elif any(s == "INCONCLUSIVE" for s in statuses):
        status = "INCONCLUSIVE"
    elif any(s == "PASS" for s in statuses):
        status = "PASS"
    else:
        status = "SKIP"
    return {"scenario": scenario, "title": title, "status": status, "checks": checks, "metrics": metrics or {}}


def patch_events(ev: Evidence) -> List[P.PatchEvent]:
    seen, out = set(), []
    for snap in ev.snaps:
        for t in snap.threads:
            for p in t.patches:
                key = (p.ts, p.kind, p.old, p.new, p.thread)
                if key not in seen:
                    seen.add(key)
                    out.append(p)
    return sorted(out, key=lambda p: p.ts)


def windows(ev: Evidence) -> List[RecWindow]:
    """One window per AudioFlinger track creation (AT::add) by the target uid."""
    patches = patch_events(ev)
    seen, adds = set(), []
    for snap in ev.snaps:
        for t in snap.threads:
            for ts, uid, pid in t.adds:
                if uid == ev.uid and (ts, t.name) not in seen:
                    seen.add((ts, t.name))
                    adds.append((ts, t.name, pid))
    adds.sort()
    last_snap = max((s.ts for s in ev.snaps), default=None)
    out = []
    for ts, thread, pid in adds:
        mine = [p for p in patches if p.thread == thread and p.ts >= ts]
        end = next((p.ts for p in mine if p.kind == "RELEASE"), None)
        evs = [p for p in mine if end is None or p.ts <= end]
        out.append(RecWindow(ts, end or last_snap, thread, evs, pid))
    return out


def first_bt_patch(win: RecWindow) -> Optional[P.PatchEvent]:
    return next((p for p in win.events if p.kind == "CREATE" and p.new in BT_IN), None)


def input_device_for_uid(snap: Snap, uid: int) -> Optional[dict]:
    for t in P.uid_threads(snap.threads, uid):
        return {"thread": t.name, "device": t.input_device, "source": t.source, "source_id": t.source_id,
                "sample_rate": t.sample_rate, "channels": t.channels, "input_flags": t.input_flags,
                "effect_chains": t.effect_chains, "snapshot": snap.name}
    return None


def snaps_in(ev: Evidence, win: RecWindow) -> List[Snap]:
    end = win.end or datetime.max
    return [s for s in ev.snaps if win.start <= s.ts <= end]


def codec_near(ev: Evidence, ts: datetime, before=3.0, after=3.0) -> dict:
    lo, hi = ts.timestamp() - before, ts.timestamp() + after
    return P.parse_codec(l for l in ev.logcat if lo <= l.ts.timestamp() <= hi and "g_bt_sco_codec_type" in l.msg)


def _state_events(ev: Evidence) -> List[dict]:
    return [e for e in ev.app_events() if e["kind"] == "STATE"]


# ----------------------------------------------------------------------------- S1
def s1_bt_happy_path(ev: Evidence, win: RecWindow, max_ms: int = 3000) -> dict:
    checks, metrics = [], {"window_start": win.start.isoformat()}
    bt = first_bt_patch(win)
    if bt is None:
        checks.append(check("bt_input_patch", "FAIL", "no AudioFlinger input patch to BT SCO/BLE in recording window"))
    else:
        d = ms(bt.ts - win.start)
        metrics.update(start_to_bt_ms=d, bt_device=bt.new)
        checks.append(check("bt_input_within_ms", "PASS" if d <= max_ms else "FAIL",
                            f"{bt.new} {d} ms after track creation (limit {max_ms} ms)", d))
    dev = None
    for snap in snaps_in(ev, win):
        dev = input_device_for_uid(snap, ev.uid)
        if dev and dev["device"] and dev["device"].replace("AUDIO_DEVICE_", "") in BT_IN:
            break
    if dev:
        metrics["input_snapshot"] = dev
        ok = (dev["device"] or "").replace("AUDIO_DEVICE_", "") in BT_IN
        checks.append(check("snapshot_input_device_is_bt", "PASS" if ok else "FAIL",
                            f"{dev['device']} source={dev['source']} rate={dev['sample_rate']} in {dev['snapshot']}"))
    else:
        checks.append(check("snapshot_input_device_is_bt", "INCONCLUSIVE", "no snapshot with an active track for uid"))
    if ev.profile.has_app_state:
        st = [e for e in _state_events(ev) if win.start.timestamp() - 30 <= e["ts"].timestamp()
              <= (win.end or datetime.max).timestamp() + 1]
        rec = [e for e in st if e.get("phase") == "RECORDING"]
        bad = [e for e in rec if e.get("verified") != "true"]
        ok = bool(rec) and not bad
        checks.append(check("route_status_verified", "PASS" if ok else "FAIL",
                            f"{len(rec)} RECORDING states, {len(bad)} unverified"))
    else:
        checks.append(check("route_status_verified", "SKIP", "target app emits no RouteStatus evidence"))
    codec = codec_near(ev, bt.ts if bt else win.start)
    if codec:
        metrics["sco"] = {k: v for k, v in codec.items() if k != "codec_ts"}
    checks.append(check("sco_codec_recorded", "INFO" if codec else "INCONCLUSIVE",
                        f"codec={codec.get('codec')} sco_rate={codec.get('sco_sample_rate')} "
                        f"wbs={codec.get('wbs')} lc3_swb={codec.get('lc3_swb')}" if codec else "no codec log lines",
                        codec.get("codec")))
    return result("S1", "BT recording happy path", checks, metrics)


# ----------------------------------------------------------------------------- S2
def power_samples(ev: Evidence, thread: str) -> List[Tuple[datetime, float]]:
    merged: Dict[datetime, float] = {}
    for snap in ev.snaps:
        for t in snap.threads:
            if t.name == thread:
                merged.update(dict(t.power50))
    return sorted(merged.items())


def leading_silence_ms(samples, from_ts: datetime, to_ts: Optional[datetime], threshold_db: float = -85.0) -> Optional[int]:
    """Duration of the run of <= threshold samples beginning at the first sample at/after `from_ts`."""
    window = [s for s in samples if s[0] >= from_ts and (to_ts is None or s[0] <= to_ts)]
    if not window:
        return None
    n = 0
    for _, db in window:
        if db > threshold_db:
            break
        n += 1
    return n * 50


def s2_startup(ev: Evidence, win: RecWindow, max_silence_ms: int = 500, silence_db: float = -85.0) -> dict:
    checks, metrics = [], {}
    bt = first_bt_patch(win)
    before = [p for p in win.events if p.kind == "CREATE" and p.new == BUILTIN_IN and (bt is None or p.ts < bt.ts)]
    if bt is None:
        checks.append(check("bt_patch_present", "FAIL", "no BT patch in window"))
    else:
        metrics["start_to_bt_ms"] = ms(bt.ts - win.start)
        if before:
            race = ms(bt.ts - before[0].ts)
            metrics.update(builtin_first_ms=race, builtin_patch_after_start_ms=ms(before[0].ts - win.start))
            checks.append(check("no_builtin_patch_before_bt", "FAIL",
                                f"BUILTIN_MIC patched {metrics['builtin_patch_after_start_ms']} ms after start, BT {race} ms later",
                                race))
        else:
            checks.append(check("no_builtin_patch_before_bt", "PASS", "first input patch was BT"))
        samples = power_samples(ev, win.thread)
        sil = leading_silence_ms(samples, bt.ts, win.end, silence_db)
        if sil is None:
            checks.append(check("leading_digital_silence", "INCONCLUSIVE", "no AudioFlinger signal-power history"))
        else:
            metrics["leading_digital_silence_ms"] = sil
            checks.append(check("leading_digital_silence", "PASS" if sil <= max_silence_ms else "FAIL",
                                f"{sil} ms of <= {silence_db} dB after BT patch (limit {max_silence_ms} ms). "
                                "Digital zero can also be a silent speaker - operator confirms speech started.", sil))
    return result("S2", "Startup race / initial silence", checks, metrics)


# ----------------------------------------------------------------------------- S3
def s3_route_loss(ev: Evidence, win: RecWindow, max_pause_ms: int = 500) -> dict:
    import re
    checks, metrics = [], {}
    loss = next((p for p in win.events if p.old in BT_IN and p.new not in BT_IN and p.new != "NONE"), None)
    if loss is None:
        return result("S3", "Route loss", [check("loss_detected", "INCONCLUSIVE",
                                                 "no BT->other-input re-patch in window (BT->NONE is a normal stop)")])
    metrics.update(loss_ts=loss.ts.isoformat(), loss_to=loss.new)
    checks.append(check("loss_detected", "PASS", f"{loss.old}->{loss.new} at {loss.ts.time()}"))
    rx = re.compile(ev.profile.pause_re)
    pause = next((l for l in ev.logcat if loss.ts <= l.ts and (l.ts - loss.ts).total_seconds() <= 30
                  and rx.search(l.text)), None)
    if pause is None:
        checks.append(check("paused_route_lost", "FAIL", "no pause evidence after loss"))
    else:
        lat = ms(pause.ts - loss.ts)
        wrong = lat if loss.new == BUILTIN_IN else 0
        metrics.update(pause_ts=pause.ts.isoformat(), loss_to_pause_ms=lat, wrong_device_window_ms=wrong)
        checks.append(check("paused_route_lost", "PASS", f"pause logged {lat} ms after patch"))
        checks.append(check("wrong_device_window_ms", "PASS" if wrong <= max_pause_ms else "FAIL",
                            f"{wrong} ms capture on {loss.new} (limit {max_pause_ms} ms)", wrong))
    return result("S3", "Route loss (earbuds into case)", checks, metrics)


# ----------------------------------------------------------------------------- S4
def s4_reconnect(ev: Evidence, reconnect_label: str = "earbuds_out_of_case", manual_resume: bool = False) -> dict:
    """Auto-resume is the default: after the reconnect mark the harness must NOT call `resume`.
    manual_resume=True keeps the legacy flow (harness retries `resume` after reconnect)."""
    if not ev.profile.has_app_state:
        return result("S4", "Reconnect", [check("app_state", "SKIP", "needs BtRecAcceptance STATE evidence")])
    events = ev.app_events()
    mark = next((t for t, l in ev.marks if l == reconnect_label), None)
    st = [e for e in events if e["kind"] == "STATE"]
    lost = next((e for e in st if e.get("phase") == "PAUSED_ROUTE_LOST"), None)
    checks = []
    if lost is None:
        return result("S4", "Reconnect", [check("paused_route_lost_first", "FAIL", "never reached PAUSED_ROUTE_LOST")])
    after = [e for e in st if e["ts"] > lost["ts"] and e.get("phase") == "RECORDING"]
    if mark is not None:
        early = [e for e in events if e["kind"] == "RESULT" and e.get("cmd") == "resume" and lost["ts"] < e["ts"] < mark]
        checks.append(check("early_resume_refused", "PASS" if all(e.get("phase") == "PAUSED_ROUTE_LOST" for e in early) else "FAIL",
                            f"{len(early)} resume attempt(s) before reconnect"))
        after = [e for e in after if e["ts"] >= mark]
        if not manual_resume:
            late = [e for e in events if e["kind"] == "CMD" and e.get("cmd") == "resume" and e["ts"] >= mark]
            checks.append(check("no_harness_resume_after_reconnect", "PASS" if not late else "FAIL",
                                f"{len(late)} harness resume call(s) after the reconnect mark (auto-resume expected)"))
    good = [e for e in after if e.get("verified") == "true" and e.get("comm") == e.get("recorder") == e.get("requested")]
    bad = [e for e in after if e not in good]
    checks.append(check("resume_only_when_both_layers_confirmed", "PASS" if good and not bad else "FAIL",
                        f"{len(good)} verified RECORDING, {len(bad)} unverified after loss"))
    same = {e.get("requested") for e in st if e.get("requested") not in (None, "none")}
    checks.append(check("same_stable_id", "PASS" if len(same) == 1 else "FAIL", f"{len(same)} distinct requested id(s)"))
    title = "Reconnect (same stableId, verified resume)" + (" [manual resume]" if manual_resume else " [auto-resume]")
    return result("S4", title, checks)


# ----------------------------------------------------------------------------- S8
def _tok(stable: Optional[str]) -> str:
    return stable if stable else "none"


def uid_window_patches(ev: Evidence) -> List[P.PatchEvent]:
    """Input patches of every AudioFlinger track our uid created (a resume may create a new track)."""
    seen, out = set(), []
    for w in windows(ev):
        for p in w.events:
            key = (p.ts, p.kind, p.old, p.new, p.thread)
            if key not in seen:
                seen.add(key)
                out.append(p)
    return sorted(out, key=lambda p: p.ts)


def s8_mid_switch(ev: Evidence, target_stable: Optional[str], max_wrong_ms: int = 500) -> dict:
    """Mid-recording `switch` to `target_stable` (None = built-in mic).

    wrong-device window = (patch to the new device AFTER the resume log: the app already says RECORDING on the
    new device while the input is still elsewhere) + (patch BEFORE leaving RECORDING: the old session was still
    recording while the input had already moved). Both components are reported separately.
    """
    title = "Mid-recording switch"
    if not ev.profile.has_app_state:
        return result("S8", title, [check("app_state", "SKIP", "needs BtRecAcceptance STATE evidence")])
    events = ev.app_events()
    cmds = [e for e in events if e["kind"] == "CMD" and e.get("cmd") == "switch"]
    if not cmds:
        return result("S8", title, [check("switch_issued", "FAIL", "no switch CMD logged by the hook")])
    t_cmd = cmds[0]["ts"]
    want = _tok(target_stable)
    checks = [check("switch_issued", "PASS", f"switch -> {want} at {t_cmd.time()}")]
    metrics: dict = {"target": want}
    results = [e for e in events if e["kind"] == "RESULT" and e.get("cmd") == "switch" and e["ts"] >= t_cmd]
    if results:
        r = results[0]
        metrics["switch_result_ok"] = r.get("ok")
        checks.append(check("switch_result_ok", "PASS" if r.get("ok") == "true" else "FAIL",
                            f"ok={r.get('ok')} phase={r.get('phase')} err={r.get('err')}"))
    st = [e for e in events if e["kind"] == "STATE" and e["ts"] >= t_cmd]
    leave = next((e for e in st if e.get("phase") != "RECORDING"), None)
    if leave is None:
        checks.append(check("paused_then_recording", "FAIL", "never left RECORDING after the switch command"))
        return result("S8", title, checks, metrics)
    resume = next((e for e in st if e["ts"] > leave["ts"] and e.get("phase") == "RECORDING"), None)
    seq_ok = leave.get("phase") == "PAUSED" and resume is not None
    checks.append(check("paused_then_recording", "PASS" if seq_ok else "FAIL",
                        f"left RECORDING as {leave.get('phase')} (err={leave.get('err')}); "
                        + (f"RECORDING again after {ms(resume['ts'] - leave['ts'])} ms" if resume
                           else "never returned to RECORDING")))
    if resume is not None:
        good = (resume.get("verified") == "true" and resume.get("requested") == want
                and (want == "none" or resume.get("recorder") == want))
        checks.append(check("verified_on_new_device", "PASS" if good else "FAIL",
                            f"requested={resume.get('requested')} comm={resume.get('comm')} "
                            f"recorder={resume.get('recorder')} verified={resume.get('verified')} (want {want})"))
    target_set = {BUILTIN_IN} if target_stable is None else BT_IN
    patches = [p for p in uid_window_patches(ev) if p.ts >= t_cmd]
    metrics["patch_sequence"] = [f"{p.kind}:{p.old}->{p.new}@{p.ts.time()}" for p in patches]
    moved = next((p for p in patches if p.kind == "CREATE" and p.new in target_set), None)
    if moved is None:
        checks.append(check("input_patch_moved", "FAIL",
                            f"no AudioFlinger CREATE patch to {sorted(target_set)} for our uid after the switch"))
    else:
        checks.append(check("input_patch_moved", "PASS", f"{moved.old}->{moved.new} at {moved.ts.time()}"))
        metrics["leave_to_patch_ms"] = ms(moved.ts - leave["ts"])
        if resume is not None:
            before = max(0, ms(leave["ts"] - moved.ts))
            after = max(0, ms(moved.ts - resume["ts"]))
            metrics.update(patch_to_resume_ms=ms(resume["ts"] - moved.ts), leave_to_resume_ms=ms(resume["ts"] - leave["ts"]),
                           wrong_device_before_pause_ms=before, wrong_device_after_resume_ms=after,
                           wrong_device_window_ms=before + after)
            checks.append(check("wrong_device_window_ms", "PASS" if before + after <= max_wrong_ms else "FAIL",
                                f"{before} ms recorded on the old input after the patch moved (before pause log) + "
                                f"{after} ms RECORDING logged before the patch reached the new device "
                                f"(limit {max_wrong_ms} ms); leave->patch {metrics['leave_to_patch_ms']} ms, "
                                f"patch->resume log {metrics['patch_to_resume_ms']} ms", before + after))
    if ev.files_before is None or ev.files_after is None:
        checks.append(check("single_output_file", "INCONCLUSIVE", "recording file listing not collected"))
    else:
        new = sorted(set(ev.files_after) - set(ev.files_before))
        checks.append(check("single_output_file", "PASS" if len(new) == 1 else "FAIL",
                            f"{len(new)} new rec_*.m4a file(s) after the run: {new}. Proves no second file was "
                            "created; not that the audio is gapless/continuous."))
    # The hook logs the session's output file on every STATE line (file=<name>): a switch
    # must keep one file across PAUSED -> RECORDING, so all non-null values must agree.
    names = sorted({e["file"] for e in events
                    if e["kind"] == "STATE" and e.get("file") not in (None, "", "none")})
    if not names:
        checks.append(check("same_file_in_state", "INFO", "no file= values in STATE lines (APK predates the hook field)"))
    else:
        checks.append(check("same_file_in_state", "PASS" if len(names) == 1 else "FAIL",
                            f"output file(s) reported across the switch: {names}"))
    return result("S8", title, checks, metrics)


# ----------------------------------------------------------------------------- S9
def s9_auto_resume(ev: Evidence, stable: str, max_resume_ms: int = 15000,
                   reconnect_label: str = "earbuds_out_of_case") -> dict:
    """Earbuds into case (PAUSED_ROUTE_LOST) then out again: the app must resume by itself."""
    title = "Auto-resume after reconnect"
    if not ev.profile.has_app_state:
        return result("S9", title, [check("app_state", "SKIP", "needs BtRecAcceptance STATE evidence")])
    events = ev.app_events()
    st = [e for e in events if e["kind"] == "STATE"]
    lost = next((e for e in st if e.get("phase") == "PAUSED_ROUTE_LOST"), None)
    if lost is None:
        return result("S9", title, [check("paused_route_lost_first", "FAIL", "never reached PAUSED_ROUTE_LOST")])
    checks = [check("paused_route_lost_first", "PASS", f"at {lost['ts'].time()}")]
    mark = next((t for t, l in ev.marks if l == reconnect_label), None)
    manual = [e for e in events if e["kind"] == "CMD" and e.get("cmd") == "resume" and e["ts"] > lost["ts"]]
    checks.append(check("no_harness_resume", "PASS" if not manual else "FAIL",
                        f"{len(manual)} harness resume call(s) after PAUSED_ROUTE_LOST (must be 0)"))
    after = [e for e in st if e["ts"] > lost["ts"]]
    rec = [e for e in after if e.get("phase") == "RECORDING"]
    # Wrong-device invariant: no RECORDING state after the loss may be on the built-in mic, on another
    # device, or unverified - at ANY point, including a resume that later turns out fine.
    wrong = [e for e in rec if e.get("requested") != stable or e.get("verified") != "true"
             or str(e.get("recorder", "")).startswith("BUILTIN_MIC") or e.get("recorder") != stable]
    checks.append(check("never_resumed_on_builtin_or_unverified", "PASS" if not wrong else "FAIL",
                        f"{len(rec)} RECORDING state(s) after loss, {len(wrong)} not verified on {stable}"))
    good = next((e for e in rec if e not in wrong), None)
    metrics: dict = {}
    if good is None:
        checks.append(check("auto_resumed", "FAIL", "no verified RECORDING on the same stableId after the loss"))
    else:
        ref = mark or lost["ts"]
        d = max(0, ms(good["ts"] - ref))
        metrics.update(resume_after_reconnect_ms=d, reference="operator_mark" if mark else "paused_route_lost",
                       lost_to_resume_ms=ms(good["ts"] - lost["ts"]))
        early = mark is not None and good["ts"] < mark
        checks.append(check("auto_resumed", "PASS" if d <= max_resume_ms else "FAIL",
                            f"verified RECORDING on {stable} {d} ms after "
                            f"{'the reconnect mark' if mark else 'PAUSED_ROUTE_LOST (no reconnect mark)'}"
                            f"{' (resume preceded the Enter press)' if early else ''} (limit {max_resume_ms} ms)", d))
    return result("S9", title, checks, metrics)


# ----------------------------------------------------------------------------- S5
def s5_builtin_then_bt(ev: Evidence, win: RecWindow, max_pause_ms: int = 500) -> dict:
    checks = []
    first = next((p for p in win.events if p.kind == "CREATE"), None)
    checks.append(check("starts_on_builtin_mic", "PASS" if first and first.new == BUILTIN_IN else "FAIL",
                        f"first patch: {first.new if first else None}"))
    switch = first_bt_patch(win)
    if switch is None:
        checks.append(check("no_silent_input_switch", "PASS", "AudioFlinger input stayed on built-in mic"))
    elif not ev.profile.has_app_state:
        checks.append(check("no_silent_input_switch", "SKIP", f"input switched to {switch.new}; app emits no state"))
    else:
        paused = next((e for e in _state_events(ev) if e["ts"] >= switch.ts and e.get("phase") in
                       ("PAUSED_ROUTE_LOST", "PAUSED", "ERROR", "IDLE")), None)
        if paused is None:
            checks.append(check("no_silent_input_switch", "FAIL", f"input switched to {switch.new}, app kept RECORDING"))
        else:
            d = ms(paused["ts"] - switch.ts)
            checks.append(check("no_silent_input_switch", "PASS" if d <= max_pause_ms else "FAIL",
                                f"input switched to {switch.new}; app left RECORDING after {d} ms", d))
    return result("S5", "Built-in session, BT connects mid-recording", checks)


# ----------------------------------------------------------------------------- S6
def s6_cleanup(ev: Evidence) -> dict:
    if not ev.post_audio:
        return result("S6", "Cleanup", [check("post_dump", "INCONCLUSIVE", "no post-stop dumpsys audio")])
    post = P.parse_audio_dump(ev.post_audio)
    pre = P.parse_audio_dump(ev.pre_audio) if ev.pre_audio else None
    uid, checks = ev.uid, []
    mine = [c for c in post.live_route_clients if c[0] == uid]
    transient = [e for e in post.route_client_events if e[2] == uid]
    checks.append(check("no_live_route_client", "FAIL" if mine else "PASS",
                        f"{len(mine)} live RouteClient(s) for uid {uid}; {len(transient)} add/remove history events"))
    leaked = bool(post.sco_on_by_app) and not (pre and pre.sco_on_by_app)
    checks.append(check("no_bt_sco_flag_leak", "FAIL" if leaked else "PASS",
                        f"mBtScoOnByApp={post.sco_on_by_app}; setBluetoothScoOn by uid: "
                        f"{[e for e in post.sco_on_events if e[1] == uid]}"))
    if pre:
        checks.append(check("audio_mode_restored", "PASS" if post.actual_mode == pre.actual_mode else "FAIL",
                            f"pre={pre.actual_mode} post={post.actual_mode}"))
        checks.append(check("comm_device_restored", "PASS" if post.comm_device_active == pre.comm_device_active else "FAIL",
                            f"pre={pre.comm_device_active} post={post.comm_device_active}"))
    else:
        checks.append(check("audio_mode_restored", "PASS" if post.actual_mode == "MODE_NORMAL" else "FAIL",
                            f"post={post.actual_mode} (no pre dump; assuming MODE_NORMAL baseline)"))
    act = [r for r in post.active_recordings if r[0] == uid]
    checks.append(check("no_active_recording", "FAIL" if act else "PASS", f"{len(act)} active record client(s)"))
    if ev.profile.has_app_state:
        st = _state_events(ev)
        checks.append(check("app_state_idle", "PASS" if st and st[-1].get("phase") == "IDLE" else "FAIL",
                            f"last phase={st[-1].get('phase') if st else None}"))
    return result("S6", "Cleanup after stop", checks)


# ----------------------------------------------------------------------------- S7
def call_state_values(text: Optional[str]) -> Optional[List[str]]:
    import re
    if text is None:
        return None
    return sorted(set(re.findall(r"mCallState=\d+", text)))


def s7_row(ev: Evidence, win: RecWindow, label: str, pre_calls: Optional[str] = None) -> dict:
    row = {"label": label, "input_device": None, "source": None, "input_flags": None, "sample_rate": None,
           "channels": None, "effect_chains": None, "audio_mode": None, "mode_owner": None,
           "comm_device": None, "set_mode_events": [], "telecom_changed": "n/a"}
    for snap in reversed(snaps_in(ev, win)):
        dev = input_device_for_uid(snap, ev.uid)
        if dev:
            row.update(input_device=(dev["device"] or "").replace("AUDIO_DEVICE_", ""), source=dev["source"],
                       input_flags=dev["input_flags"], sample_rate=dev["sample_rate"], channels=dev["channels"],
                       effect_chains=dev["effect_chains"], audio_mode=snap.audio_dump.actual_mode,
                       mode_owner=snap.audio_dump.mode_owner, comm_device=snap.audio_dump.comm_device_active)
            during = call_state_values(snap.calls)
            before = call_state_values(pre_calls)
            if during is not None and before is not None:
                row["telecom_changed"] = "yes" if during != before else "no"
            row["set_mode_events"] = [f"{m}@{p}" for t, m, p in snap.audio_dump.set_mode_events
                                      if P.audio_event_ts(t, ev.year) >= win.start]
            break
    return row


def s7_table(rows: List[dict]) -> str:
    keys = [k for k in rows[0] if k != "label"]
    w = max(len(k) for k in keys)
    cols = [str(r["label"]) for r in rows]
    cw = [max(len(c), *(len(str(r[k])) for k in keys for r in [rows[i]])) for i, c in enumerate(cols)]
    out = [" " * w + " | " + " | ".join(c.ljust(cw[i]) for i, c in enumerate(cols))]
    out.append("-" * len(out[0]))
    for k in keys:
        out.append(k.ljust(w) + " | " + " | ".join(str(r[k]).ljust(cw[i]) for i, r in enumerate(rows)))
    return "\n".join(out)


def s7_compare(rows: List[dict]) -> dict:
    checks = []
    for r in rows:
        ok = r["input_device"] in BT_IN
        checks.append(check(f"{r['label']}_reaches_bt_input", "PASS" if ok else "FAIL", f"input={r['input_device']}"))
    metrics = {"rows": rows, "table": s7_table(rows) if rows else ""}
    if len(rows) == 2:
        diff = [k for k in rows[0] if k != "label" and rows[0][k] != rows[1][k]]
        metrics["differences"] = diff
        side = {r["label"]: (r.get("audio_mode"), r.get("set_mode_events"), r.get("telecom_changed")) for r in rows}
        metrics["advisory"] = ("Prefer the mode that reaches BT input with no mode change, no telecom change and "
                               f"no extra processing. Side effects per mode: {side}")
    return result("S7", "A/B audio mode comparison", checks, metrics)
