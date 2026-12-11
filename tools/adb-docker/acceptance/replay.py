"""Build Evidence from existing capture directories (tools/adb-docker/scratch/capture.py layout)."""
import glob
import os
import re
from datetime import datetime
from typing import List

import parsers as P
import scenarios as S

LOGS = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "logs")
LOGCAT_NEEDLES = ("pauseRecord", "g_bt_sco_codec_type", "BtRecAcceptance")


def load_session_dirs(session_dirs: List[str], uid: int, package: str, profile: str = "samsung") -> S.Evidence:
    ev = S.Evidence(uid=uid, package=package, year=0, profile=S.PROFILES[profile])
    seen = set()
    for sd in session_dirs:
        m = re.search(r"session-(\d{4})(\d\d)(\d\d)-", sd)
        if not m:
            raise ValueError(f"not a capture session dir: {sd}")
        y, mo, d = (int(x) for x in m.groups())
        ev.year = y
        for audio_path in sorted(glob.glob(os.path.join(sd, "snap", "*_audio.txt"))):
            base = os.path.basename(audio_path)
            idx, hms = base.split("_")[:2]
            ts = datetime(y, mo, d, int(hms[:2]), int(hms[2:4]), int(hms[4:6]))
            recs_path = audio_path.replace("_audio.txt", "_recs.txt")
            ev.snaps.append(S.Snap(ts, f"{idx}_{hms}", _read(audio_path),
                                   _read(recs_path) if os.path.exists(recs_path) else "", None, y))
        logcat = os.path.join(sd, "logcat_all.txt")
        if os.path.exists(logcat):
            with open(logcat, errors="replace") as fh:
                for line in fh:
                    if line in seen or not any(n in line for n in LOGCAT_NEEDLES):
                        continue
                    seen.add(line)
                    ll = P.parse_logcat_line(line)
                    if ll:
                        ev.logcat.append(ll)
        if os.path.exists(os.path.join(sd, "pre_audio.txt")):
            ev.pre_audio = _read(os.path.join(sd, "pre_audio.txt"))
        if os.path.exists(os.path.join(sd, "post_audio.txt")):
            ev.post_audio = _read(os.path.join(sd, "post_audio.txt"))
    ev.snaps.sort(key=lambda s: s.ts)
    ev.logcat.sort(key=lambda l: l.ts)
    return ev


def _read(path: str) -> str:
    with open(path, errors="replace") as fh:
        return fh.read()


def default_sessions() -> List[str]:
    return [os.path.join(LOGS, "session-20261211-153747"), os.path.join(LOGS, "session-20261211-154342")]
