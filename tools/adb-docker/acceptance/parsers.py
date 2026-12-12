"""Pure parsers for logcat, `dumpsys media.audio_flinger`, `dumpsys audio` and BtRecAcceptance lines.

Python 3 stdlib only. Nothing here touches adb, so everything is replayable on saved captures.
"""
import re
from dataclasses import dataclass, field
from datetime import datetime, timedelta
from typing import Dict, Iterable, Iterator, List, Optional, Tuple

# --------------------------------------------------------------------------- privacy
# Matches full and Android-truncated ("xx:xx:xx:xx:fd:48") Bluetooth MACs. Everything the harness
# writes to disk goes through mask().
MAC_RE = re.compile(r"(?i)\b(?:[0-9a-fx]{2}[:_]){5}[0-9a-fx]{2}\b")


def mask(text: str) -> str:
    return MAC_RE.sub("XX:XX:XX:XX:XX:XX", text)


# --------------------------------------------------------------------------- logcat
LOGCAT_RE = re.compile(
    r"^(\d{4})-(\d\d)-(\d\d) (\d\d):(\d\d):(\d\d)\.(\d{3})\s+(\d+)\s+(\d+) ([VDIWEFA]) (.*?)\s*: (.*)$"
)


@dataclass
class LogLine:
    ts: datetime
    pid: int
    tid: int
    level: str
    tag: str
    msg: str

    @property
    def text(self) -> str:
        return f"{self.tag}: {self.msg}"


def parse_logcat_line(line: str) -> Optional[LogLine]:
    m = LOGCAT_RE.match(line.rstrip("\n"))
    if not m:
        return None
    y, mo, d, h, mi, s, ms = (int(x) for x in m.groups()[:7])
    return LogLine(datetime(y, mo, d, h, mi, s, ms * 1000), int(m.group(8)), int(m.group(9)),
                   m.group(10), m.group(11), m.group(12))


def iter_logcat(lines: Iterable[str], needles: Optional[Tuple[str, ...]] = None) -> Iterator[LogLine]:
    """Parse only lines containing one of `needles` (cheap substring prefilter) when given."""
    for line in lines:
        if needles and not any(n in line for n in needles):
            continue
        parsed = parse_logcat_line(line)
        if parsed:
            yield parsed


# --------------------------------------------------------------------------- BtRecAcceptance
def parse_acceptance_line(msg: str) -> Optional[dict]:
    """`STATE seq=3 phase=RECORDING ...` -> {'kind': 'STATE', 'seq': '3', ...}."""
    parts = msg.strip().split(" ")
    if not parts or parts[0] not in ("STATE", "CMD", "RESULT", "DEVICE", "COMM", "ROUTER"):
        return None
    out = {"kind": parts[0]}
    for p in parts[1:]:
        if "=" in p:
            k, v = p.split("=", 1)
            # DEVICE/COMM lines carry a device `kind=` field: never let it overwrite the line type.
            out["dev_kind" if k == "kind" else k] = v
    return out


def acceptance_events(lines: Iterable[LogLine]) -> List[dict]:
    events = []
    for ll in lines:
        if ll.tag != "BtRecAcceptance":
            continue
        ev = parse_acceptance_line(ll.msg)
        if ev:
            ev["ts"] = ll.ts
            events.append(ev)
    return events


# --------------------------------------------------------------------------- recordings
REC_FILE_RE = re.compile(r"^rec_\d+\.m4a$")


def parse_recordings_listing(text: str) -> List[str]:
    """`ls -1` output of the app's external files dir -> sorted recording file names (rec_<ms>.m4a)."""
    return sorted(n for n in (line.strip() for line in text.splitlines()) if REC_FILE_RE.match(n))


# --------------------------------------------------------------------------- codec
def parse_codec(lines: Iterable[LogLine]) -> dict:
    """Last `g_bt_sco_codec_type=` / `g_sco_samplerate=` / `bt_wbs=` / `bt_lc3_swb=` parameters seen."""
    info: dict = {}
    for ll in lines:
        for key, rx in (("codec", r"g_bt_sco_codec_type=(\w+)"), ("sco_sample_rate", r"g_sco_samplerate=(\d+)"),
                        ("wbs", r"bt_wbs=(\w+)"), ("lc3_swb", r"bt_lc3_swb=(\w+)")):
            m = re.search(rx, ll.msg)
            if m:
                info[key] = m.group(1)
                info["codec_ts"] = ll.ts
    return info


# --------------------------------------------------------------------------- audio_flinger
def _md_hms(year: int, md: str, hms: str) -> datetime:
    mo, d = (int(x) for x in md.split("-"))
    h, mi, rest = hms.split(":")
    s, _, frac = rest.partition(".")
    return datetime(year, mo, d, int(h), int(mi), int(s), int((frac + "000")[:3]) * 1000)


@dataclass
class Track:
    active: bool
    id: int
    pid: int
    uid: int
    session: int
    port: int
    source: Optional[int] = None


@dataclass
class PatchEvent:
    ts: datetime
    kind: str  # CREATE | RELEASE
    old: str  # e.g. IN_BUILTIN_MIC (AUDIO_DEVICE_ prefix stripped)
    new: str
    thread: str
    io_handle: Optional[int]


@dataclass
class InputThread:
    name: str
    historical: bool
    io_handle: Optional[int] = None
    standby: Optional[bool] = None
    sample_rate: Optional[int] = None
    channels: Optional[int] = None
    input_device: Optional[str] = None  # AUDIO_DEVICE_IN_...
    source_id: Optional[int] = None
    source: Optional[str] = None
    input_flags: Optional[str] = None
    frames_read: Optional[int] = None
    effect_chains: Optional[int] = None
    tracks: List[Track] = field(default_factory=list)
    adds: List[Tuple[datetime, int, int]] = field(default_factory=list)  # (ts, uid, pid) AT::add rows
    patches: List[PatchEvent] = field(default_factory=list)
    power50: List[Tuple[datetime, float]] = field(default_factory=list)


THREAD_HDR = re.compile(r"^(-)?\s?(\w+) thread 0x[0-9a-f]+, name (\w+), tid \d+, type \d+ \((\w+)\)")
PATCH_RE = re.compile(
    r"(\d\d-\d\d) (\d\d:\d\d:\d\d\.\d+) CFG_EVENT_(CREATE|RELEASE)_AUDIO_PATCH: old device 0x[0-9a-f]+ \((\w+)\) "
    r"new device 0x[0-9a-f]+ \((\w+)\)"
)
ADD_RE = re.compile(
    r"(\d\d-\d\d) (\d\d:\d\d:\d\d\.\d+) AT::add\s+\(0x[0-9a-f]+\)\s+(?:yes|no)\s+(\d+)\s+(\d+)/\s*(\d+)\s+(\d+)\s+(\d+)"
)
TRACK_RE = re.compile(
    r"^\s+(yes|no)\s+(\d+)\s+(\d+)/\s*(\d+)\s+(\d+)\s+(\d+)\s+\w\s+0x[0-9a-f]+\s+[0-9a-f]+\s+[0-9a-f]+\s+\d+\s+(\d+)"
)
POWER_ROW = re.compile(r"^\s+(\d\d-\d\d) (\d\d:\d\d:\d\d\.\d+):\s*\[?\s*((?:-?\d+\.\d+\s*)+)")
POWER_CONT = re.compile(r"^\s{10,}((?:-?\d+\.\d+\s*)+)$")


def _strip_dash(line: str, hist: bool) -> str:
    return re.sub(r"^-\s?", "", line) if hist and line.startswith("-") else line


def parse_flinger(text: str, year: int) -> List[InputThread]:
    """Parse the RECORD ('Input') thread blocks of `dumpsys media.audio_flinger`."""
    threads: List[InputThread] = []
    cur: Optional[InputThread] = None
    in_tracks = False
    in_power50 = False
    power_step = timedelta(milliseconds=50)
    for raw in text.splitlines():
        h = THREAD_HDR.match(raw)
        if h:
            in_tracks = in_power50 = False
            cur = InputThread(name=h.group(3), historical=bool(h.group(1))) if h.group(4) == "RECORD" else None
            if cur:
                threads.append(cur)
            continue
        if cur is None:
            continue
        line = _strip_dash(raw, cur.historical)
        s = line.strip()
        for rx, attr, conv in (
            (r"I/O handle: (\d+)", "io_handle", int), (r"Sample rate: (\d+) Hz", "sample_rate", int),
            (r"Channel count: (\d+)", "channels", int), (r"Frames read: (\d+)", "frames_read", int),
            (r"Input device: 0x[0-9a-f]+ \((\w+)\)", "input_device", str),
            (r"AudioStreamIn: 0x[0-9a-f]+ flags \d+ \((\w+)\)", "input_flags", str),
            (r"(\d+) Effect Chains", "effect_chains", int),
        ):
            m = re.match(rx, s)
            if m and getattr(cur, attr) is None:
                setattr(cur, attr, conv(m.group(1)))
        m = re.match(r"Audio source: (\d+) \((\w+)\)", s)
        if m and cur.source_id is None:
            cur.source_id, cur.source = int(m.group(1)), m.group(2)
        m = re.match(r"Standby: (yes|no)", s)
        if m and cur.standby is None:
            cur.standby = m.group(1) == "yes"
        if re.search(r"\d+ Tracks of which", s):
            in_tracks = True
            continue
        if in_tracks:
            t = TRACK_RE.match(line)
            if t:
                cur.tracks.append(Track(t.group(1) == "yes", int(t.group(2)), int(t.group(3)), int(t.group(4)),
                                        int(t.group(5)), int(t.group(6)), int(t.group(7))))
            elif "Effect Chains" in s or "Local log" in s:
                in_tracks = False
        m = ADD_RE.search(line)
        if m:
            cur.adds.append((_md_hms(year, m.group(1), m.group(2)), int(m.group(5)), int(m.group(4))))
        m = PATCH_RE.search(line)
        if m:
            cur.patches.append(PatchEvent(_md_hms(year, m.group(1), m.group(2)), m.group(3),
                                          m.group(4).replace("AUDIO_DEVICE_", ""),
                                          m.group(5).replace("AUDIO_DEVICE_", ""), cur.name, cur.io_handle))
        if "Signal power history (resolution: 50.0 ms)" in s:
            in_power50 = True
            continue
        if in_power50:
            pr = POWER_ROW.match(line)
            if pr:
                base = _md_hms(year, pr.group(1), pr.group(2))
                for i, v in enumerate(pr.group(3).split()):
                    cur.power50.append((base + power_step * i, float(v)))
            elif s == "":
                in_power50 = False
    return threads


def uid_threads(threads: List[InputThread], uid: int) -> List[InputThread]:
    return [t for t in threads if not t.historical and any(tr.uid == uid and tr.active for tr in t.tracks)]


# --------------------------------------------------------------------------- dumpsys audio
@dataclass
class AudioDump:
    requested_mode: Optional[str] = None
    actual_mode: Optional[str] = None
    mode_owner: Optional[str] = None
    comm_device_active: Optional[str] = None  # e.g. 'bt_sco_hs' / 'earpiece'
    comm_device_applied: Optional[str] = None
    live_route_clients: List[Tuple[int, str]] = field(default_factory=list)
    sco_on_by_app: Optional[bool] = None
    sco_state: Optional[str] = None
    active_recordings: List[Tuple[int, int]] = field(default_factory=list)  # (uid, session)
    set_mode_events: List[Tuple[str, str, str]] = field(default_factory=list)  # (md hms, mode, package)
    sco_on_events: List[Tuple[str, int]] = field(default_factory=list)  # (md hms, uid)
    route_client_events: List[Tuple[str, str, int]] = field(default_factory=list)  # (md hms, add|remove, uid)


def parse_audio_dump(text: str) -> AudioDump:
    d = AudioDump()
    lines = text.splitlines()
    in_clients = False
    for i, line in enumerate(lines):
        s = line.strip()
        m = re.match(r"- Requested mode = (\w+)", s)
        if m:
            d.requested_mode = m.group(1)
        m = re.match(r"- Actual mode = (\w+)", s)
        if m:
            d.actual_mode = m.group(1)
        if s == "Mode owner:" or s == "- Mode owner:":
            d.mode_owner = lines[i + 1].strip() if i + 1 < len(lines) else None
        m = re.match(r"Active communication device: .*?type:(\w+)", s)
        if m:
            d.comm_device_active = m.group(1)
        m = re.match(r"Applied Preferred communication device: .*?type:(\w+)", s)
        if m:
            d.comm_device_applied = m.group(1)
        m = re.match(r"mBtScoOnByApp=(\w+)", s)
        if m:
            d.sco_on_by_app = m.group(1) == "true"
        m = re.match(r"mScoAudioState: (\w+)", s)
        if m:
            d.sco_state = m.group(1)
        if s.startswith("Clients (top of stack first):"):
            in_clients = True
            continue
        if in_clients:
            m = re.match(r"\[RouteClient: (\d+)\(([\w.]+)\)", s)
            if m:
                d.live_route_clients.append((int(m.group(1)), m.group(2)))
            else:
                in_clients = False
        m = re.match(r"session:(\d+) -- source client=.*?-- uid:(\d+) --", s)
        if m and i > 0 and re.match(r"riid \d+; active\? true", lines[i - 1].strip()):
            d.active_recordings.append((int(m.group(2)), int(m.group(1))))
        m = re.match(r"(\d\d-\d\d \d\d:\d\d:\d\d:\d+) setMode\((\w+)\) from package=([\w.]+)", s)
        if m:
            d.set_mode_events.append((m.group(1), m.group(2), m.group(3)))
        m = re.match(r"(\d\d-\d\d \d\d:\d\d:\d\d:\d+) setBluetoothScoOn update mBtScoOnByApp = true uid = (\d+)", s)
        if m:
            d.sco_on_events.append((m.group(1), int(m.group(2))))
        m = re.match(r"(\d\d-\d\d \d\d:\d\d:\d\d:\d+) (addClient|removeClient): \[RouteClient: (\d+)\(", s)
        if m:
            d.route_client_events.append((m.group(1), "add" if m.group(2) == "addClient" else "remove", int(m.group(3))))
    return d


def audio_event_ts(stamp: str, year: int) -> datetime:
    """`12-11 15:44:41:854` (colon before ms in dumpsys audio) -> datetime."""
    md, hms = stamp.split(" ")
    h, mi, s, ms = hms.split(":")
    mo, d = md.split("-")
    return datetime(year, int(mo), int(d), int(h), int(mi), int(s), int(ms) * 1000)
