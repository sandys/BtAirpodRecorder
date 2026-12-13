"""adb-in-Docker driver: commands, logcat stream, dumpsys pollers, operator prompts, app hook calls.

Everything here talks to the phone and is therefore NOT exercised by the offline unit tests except the
pure helpers (hook_command, parse_device_time). Python 3 stdlib only.
"""
import gzip
import os
import re
import shlex
import subprocess
import threading
import time
import uuid
from datetime import datetime, timedelta
from typing import Callable, List, Optional, Tuple

import parsers as P
import scenarios as S

ACTIVITY_CLASS = "com.robustbluetoothheadsetvoicenotes.debug.AcceptanceActivity"
LIVE_NEEDLES = ("BtRecAcceptance", "g_bt_sco_codec_type", "APM_AudioPolicyManager", "AHAL_Module",
                "AudioFlinger", "BluetoothAudioRouter", "RecorderCoordinator", "aclStateChangeCallback")

# Physical operator steps detected from the phone's own Bluetooth log (no Enter needed). The event's
# device timestamp becomes the scenario mark. Steps not listed are preparatory and do not wait.
ACL_DOWN = r"BluetoothRemoteDevices: aclStateChangeCallback: BR/EDR Disconnected"
ACL_UP = r"BluetoothRemoteDevices: aclStateChangeCallback: BR/EDR Connected"
DETECTORS = {
    "earbuds_into_case": (ACL_DOWN, "earbuds disconnecting (ACL down)"),
    "earbuds_out_of_case": (ACL_UP, "earbuds reconnecting (ACL up)"),
    "earbuds_connect_midrec": (ACL_UP, "earbuds connecting (ACL up)"),
    "earbuds_in_case": (ACL_DOWN, "earbuds disconnecting (ACL down)"),
}
DETECT_TIMEOUT_S = 300


def hook_command(package: str, cmd: str, cid: str, extras: Optional[dict] = None,
                 component_class: str = ACTIVITY_CLASS) -> List[str]:
    """argv (after `adb shell`) for one hook invocation. Ints become --ei, everything else --es."""
    argv = ["am", "start", "-W", "-n", f"{package}/{component_class}", "--es", "cmd", cmd, "--es", "cid", cid]
    for k, v in (extras or {}).items():
        if v is None:
            continue
        # `adb shell` joins argv with spaces and the phone's shell re-splits it: quote values that need it
        # (no-op for ids like BLUETOOTH_SCO:AA:BB or "none").
        argv += ["--ei", k, str(v)] if isinstance(v, int) and not isinstance(v, bool) else ["--es", k, shlex.quote(str(v))]
    return argv


def recordings_dir(package: str) -> str:
    """RecorderCoordinator writes rec_<ms>.m4a to context.getExternalFilesDir(null)."""
    return f"/sdcard/Android/data/{package}/files"


def parse_device_time(text: str) -> Optional[datetime]:
    text = text.strip()
    for fmt in ("%Y-%m-%d %H:%M:%S.%f", "%Y-%m-%d %H:%M:%S"):
        try:
            return datetime.strptime(text[:23] if "." in text else text[:19], fmt)
        except ValueError:
            continue
    return None


class Adb:
    def __init__(self, serial: str, container: str = "adb-usb"):
        self.base = ["docker", "exec", container, "adb", "-s", serial]
        self.offset = timedelta(0)  # device_naive_time - host_naive_time

    def run(self, args: List[str], timeout: int = 60) -> str:
        try:
            return subprocess.run(self.base + args, capture_output=True, text=True, timeout=timeout,
                                  errors="replace").stdout
        except subprocess.TimeoutExpired:
            return "<timeout>\n"

    def shell(self, *args: str, timeout: int = 60) -> str:
        return self.run(["shell", *args], timeout)

    def popen(self, args: List[str]) -> subprocess.Popen:
        return subprocess.Popen(self.base + args, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True,
                                errors="replace")

    def calibrate_clock(self) -> timedelta:
        t0 = datetime.now()
        # One quoted shell string: `adb shell` joins argv with spaces, so an unquoted format with a space
        # reached `date` as two arguments and calibration silently stayed at 0 (phone was ~0.4 s behind).
        dev = parse_device_time(self.shell("date '+%Y-%m-%d %H:%M:%S.%N'", timeout=15).strip()[:23])
        t1 = datetime.now()
        if not dev:
            raise RuntimeError("could not read the phone clock for calibration")
        self.offset = dev - (t0 + (t1 - t0) / 2)
        return self.offset

    def now(self) -> datetime:
        return datetime.now() + self.offset


class Run:
    """One live recording session: logcat stream + dumpsys pollers + marks. Builds an Evidence."""

    def __init__(self, adb: Adb, out_dir: str, uid: int, package: str, interval: float = 1.0):
        self.adb, self.out_dir, self.uid, self.package, self.interval = adb, out_dir, uid, package, interval
        self.lines: List[P.LogLine] = []
        self.raw_kept: List[str] = []
        self.flinger: List[Tuple[datetime, str]] = []
        self.audio: List[Tuple[datetime, str]] = []
        self.marks: List[Tuple[datetime, str]] = []
        self.pre_audio = self.post_audio = ""
        self.files_before: Optional[List[str]] = None
        self.files_after: Optional[List[str]] = None
        self._stop = threading.Event()
        self._threads: List[threading.Thread] = []
        self._proc: Optional[subprocess.Popen] = None
        self._lock = threading.Lock()
        # When True, prompts with a detector wait for the physical event in the phone's log instead of
        # Enter, so physical scenarios can be re-run unattended except for the action itself.
        self.auto_detect = True
        os.makedirs(os.path.join(out_dir, "snap"), exist_ok=True)

    # ---- lifecycle
    def start(self) -> None:
        self.pre_audio = self.adb.shell("dumpsys", "audio", timeout=90)
        self._save("pre_audio.txt", self.pre_audio)
        self._save("pre_bluetooth_manager.txt", self.adb.shell("dumpsys", "bluetooth_manager", timeout=90))
        self._proc = self.adb.popen(["logcat", "-b", "all", "-v", "threadtime,year", "-T", "1"])
        self._threads = [threading.Thread(target=self._read_logcat, daemon=True),
                         threading.Thread(target=self._poll, args=("media.audio_flinger", self.flinger), daemon=True),
                         threading.Thread(target=self._poll, args=("audio", self.audio), daemon=True)]
        for t in self._threads:
            t.start()

    def stop(self) -> None:
        self._stop.set()
        if self._proc:
            self._proc.terminate()
        for t in self._threads:
            t.join(timeout=10)
        self.post_audio = self.adb.shell("dumpsys", "audio", timeout=90)
        self._save("post_audio.txt", self.post_audio)
        self._save("post_bluetooth_manager.txt", self.adb.shell("dumpsys", "bluetooth_manager", timeout=90))
        self._save("post_audio_policy.txt", self.adb.shell("dumpsys", "media.audio_policy", timeout=90))
        self._save("logcat_filtered.txt", "".join(self.raw_kept))

    # ---- workers
    def _read_logcat(self) -> None:
        assert self._proc and self._proc.stdout
        for line in self._proc.stdout:
            if not any(n in line for n in LIVE_NEEDLES) and f" {self.uid} " not in line:
                continue
            ll = P.parse_logcat_line(line)
            if ll:
                with self._lock:
                    self.lines.append(ll)
                    self.raw_kept.append(P.mask(line))

    def _poll(self, service: str, sink: List[Tuple[datetime, str]]) -> None:
        i = 0
        while not self._stop.is_set():
            t0 = time.time()
            ts = self.adb.now()
            text = self.adb.shell("dumpsys", service, timeout=30)
            with self._lock:
                sink.append((ts, text))
            name = f"{service.replace('.', '_')}_{i:05d}_{ts.strftime('%H%M%S')}.txt.gz"
            with gzip.open(os.path.join(self.out_dir, "snap", name), "wt") as fh:
                fh.write(P.mask(text))
            i += 1
            self._stop.wait(max(0.0, self.interval - (time.time() - t0)))

    def _save(self, name: str, text: str) -> None:
        with open(os.path.join(self.out_dir, name), "w") as fh:
            fh.write(P.mask(text))

    def list_recordings(self) -> Optional[List[str]]:
        out = self.adb.shell("ls", "-1", recordings_dir(self.package), timeout=20)
        if "No such file" in out or "Permission denied" in out or "<timeout>" in out:
            return None
        return P.parse_recordings_listing(out)

    # ---- operator / marks
    def mark(self, label: str) -> datetime:
        ts = self.adb.now()
        self.marks.append((ts, label))
        return ts

    def prompt(self, label: str, message: str, auto: bool = False) -> datetime:
        print(f"\n[{self.adb.now().strftime('%H:%M:%S.%f')[:-3]}] OPERATOR: {message}", flush=True)
        if auto:
            return self.mark(label)
        self.notify(message)
        try:
            return self._prompt_wait(label)
        finally:
            self.notify(None)

    def notify(self, message: Optional[str]) -> None:
        """Show the operator instruction in ONE place: the app's persistent status notification when a
        recording service is running, otherwise a single shell notification. None clears both. Best effort."""
        try:
            if message is None:
                self.hook("instruct", {"text": "none"}, wait_s=8.0)
                self.adb.shell("cmd notification cancel devicetest 2>/dev/null", timeout=15)
                return
            res = self.hook("instruct", {"text": message}, wait_s=8.0)
            if res and res.get("ok") == "true":
                self.adb.shell("cmd notification cancel devicetest 2>/dev/null", timeout=15)
                return
            quoted = shlex.quote(message)
            self.adb.shell(f"cmd notification post -S bigtext -t 'Test step: do this now' devicetest {quoted}",
                           timeout=15)
        except Exception:  # noqa: BLE001 - instructions are a convenience; never fail a scenario on them
            pass

    def _prompt_wait(self, label: str) -> datetime:
        detector = DETECTORS.get(label)
        if self.auto_detect:
            if detector is None:
                if label == "earbuds_in_ears" and not self.bt_present():
                    # Headset is off/disconnected: wait for it to connect before the scenario records.
                    print(f"    -> waiting for the headset to connect (up to {DETECT_TIMEOUT_S}s)", flush=True)
                    ts = self.wait_log(ACL_UP, DETECT_TIMEOUT_S)
                    if ts is None:
                        raise RuntimeError("headset never connected; turn it on / take it out of the case")
                    time.sleep(4)  # let HFP/SCO profiles come up after the ACL link
                return self.mark(label)  # preparatory step: no further wait
            if label == "earbuds_in_case" and not self.bt_present():
                print("    -> earbuds already disconnected", flush=True)
                return self.mark(label)
            print(f"    -> waiting for: {detector[1]} (up to {DETECT_TIMEOUT_S}s)", flush=True)
            ts = self.wait_log(detector[0], DETECT_TIMEOUT_S)
            if ts is None:
                raise RuntimeError(f"step '{label}' not observed within {DETECT_TIMEOUT_S}s ({detector[1]})")
            print(f"    -> observed at {ts.strftime('%H:%M:%S.%f')[:-3]}", flush=True)
            self.marks.append((ts, label))
            return ts
        input("    -> press Enter when done ")
        return self.mark(label)

    def bt_present(self) -> bool:
        """True if the app's router lists a Bluetooth SCO/LE communication device right now."""
        return any(d.get("list") == "comm" and d.get("dev_kind", "").startswith(("BLUETOOTH_SCO", "BLE_HEADSET"))
                   for d in self.devices())

    def wait_log(self, pattern: str, timeout_s: float) -> Optional[datetime]:
        """Device timestamp of the first new log line (any tag) matching `pattern`."""
        rx = re.compile(pattern)
        start = len(self.lines)
        deadline = time.time() + timeout_s
        while time.time() < deadline:
            for ll in list(self.lines)[start:]:
                if rx.search(f"{ll.tag}: {ll.msg}"):
                    return ll.ts
            time.sleep(0.2)
        return None

    # ---- hook calls
    def hook(self, cmd: str, extras: Optional[dict] = None, wait_s: float = 25.0) -> Optional[dict]:
        cid = f"{cmd}-{uuid.uuid4().hex[:6]}"
        out = self.adb.shell(*hook_command(self.package, cmd, cid, extras), timeout=60)
        if "Error" in out or "Permission Denial" in out:
            raise RuntimeError(f"hook {cmd} failed: {out.strip()[:300]}")
        self.mark(f"hook:{cmd}")
        deadline = time.time() + wait_s
        while time.time() < deadline:
            for e in P.acceptance_events(list(self.lines)):
                if e["kind"] == "RESULT" and e.get("cid") == cid:
                    return e
            time.sleep(0.2)
        return None

    def wait_phase(self, phase: str, timeout: float = 15.0) -> Optional[dict]:
        deadline = time.time() + timeout
        t0 = self.adb.now()
        while time.time() < deadline:
            for e in P.acceptance_events(list(self.lines)):
                if e["kind"] == "STATE" and e.get("phase") == phase and e["ts"] >= t0 - timedelta(seconds=1):
                    return e
            time.sleep(0.2)
        return None

    def devices(self) -> List[dict]:
        """DEVICE lines emitted for this hook call: selected by command id, not by clock comparison."""
        res = self.hook("devices")
        time.sleep(0.5)
        evs = P.acceptance_events(list(self.lines))
        if res is None:
            return []
        cid = res.get("cid")
        start = next((i for i, e in enumerate(evs) if e["kind"] == "CMD" and e.get("cid") == cid), None)
        end = next((i for i, e in enumerate(evs) if e["kind"] == "RESULT" and e.get("cid") == cid), None)
        if start is None or end is None:
            return []
        return [e for e in evs[start + 1:end] if e["kind"] == "DEVICE"]

    # ---- evidence
    def evidence(self, profile: S.Profile = S.OURS, year: Optional[int] = None) -> S.Evidence:
        year = year or self.adb.now().year
        ev = S.Evidence(self.uid, self.package, year, profile, list(self.lines), [], list(self.marks),
                        self.pre_audio, self.post_audio, self.files_before, self.files_after)
        audio = self.audio
        for ts, text in self.flinger:
            near = min(audio, key=lambda a: abs((a[0] - ts).total_seconds()), default=None)
            ev.snaps.append(S.Snap(ts, ts.strftime("%H%M%S.%f")[:10], near[1] if near else "", text, None, year))
        return ev


def poll_gaps(stamps: List[datetime]) -> dict:
    gaps = [(b - a).total_seconds() for a, b in zip(stamps, stamps[1:])]
    return {"n": len(stamps), "max_gap_s": round(max(gaps), 2) if gaps else None,
            "mean_gap_s": round(sum(gaps) / len(gaps), 2) if gaps else None}
