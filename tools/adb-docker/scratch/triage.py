#!/usr/bin/env python3
"""Build a coarse timeline of a capture session: voicenote, recording, BT, routing.

Usage: triage.py <session_dir> [since HH:MM:SS]
Writes <session_dir>/timeline.txt and prints counts + first/last matches.
"""
import os
import re
import sys

RUN = sys.argv[1]
SINCE = sys.argv[2] if len(sys.argv) > 2 else "00:00:00"
LOG = os.path.join(RUN, "logcat_all.txt")

CATS = {
    "voicenote": re.compile(r"voicenote|VoiceNote|VoiceRecorder|com\.sec\.android\.app\.voicenote", re.I),
    "record": re.compile(r"AudioRecord|MediaRecorder|startRecording|stopRecording|RecordThread|"
                         r"createRecord|startInput|stopInput|AudioSource|input_source|getInputForAttr", re.I),
    "comm_route": re.compile(r"setCommunicationDevice|clearCommunicationDevice|CommunicationRoute|"
                             r"communication device|MODE_IN_COMMUNICATION|setMode|audio mode|"
                             r"startBluetoothSco|stopBluetoothSco|setBluetoothScoOn|ScoAudio|SCO", re.I),
    "bt_profile": re.compile(r"HeadsetService|HeadsetStateMachine|A2dpService|LeAudio|BluetoothHeadset|"
                             r"HFP|AudioStateMachine|onAudioStateChanged|CONNECTION_STATE|"
                             r"ACTION_ACL|BluetoothAdapter|bta_ag|btif_hf|sco_", re.I),
    "routing": re.compile(r"setPreferredDevice|routedDevice|onRoutingChanged|setForceUse|"
                          r"AudioDeviceInventory|onAudioDevice|devices.*added|setDeviceConnectionState|"
                          r"preferredDevice|AUDIO_DEVICE_IN_BLUETOOTH|AUDIO_DEVICE_IN_BUILTIN|"
                          r"BT_SCO|BLE_HEADSET|BLUETOOTH_SCO", re.I),
}
TS = re.compile(r"^\d{4}-(\d\d-\d\d) (\d\d:\d\d:\d\d)\.\d+")

hits = {k: [] for k in CATS}
out = []
with open(LOG, errors="replace") as fh:
    for line in fh:
        m = TS.match(line)
        if not m or m.group(1) != "12-11" or m.group(2) < SINCE:
            continue
        tags = [k for k, rx in CATS.items() if rx.search(line)]
        if tags:
            for k in tags:
                hits[k].append(line.rstrip())
            out.append(f"[{','.join(tags)}] {line.rstrip()}")

with open(os.path.join(RUN, "timeline.txt"), "w") as fh:
    fh.write("\n".join(out))
print("timeline lines:", len(out))
for k, v in hits.items():
    print(f"{k}: {len(v)}")
    if v:
        print("  first:", v[0][:200])
        print("  last: ", v[-1][:200])
