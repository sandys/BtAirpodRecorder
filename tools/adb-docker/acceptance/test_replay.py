"""Replay the parsers/scenarios against the REAL Samsung Voice Recorder captures (uid 10338).

These assertions are the known facts of the reference sessions, reproduced from raw dumps/logcat.
Skipped (not failed) when the personal capture directories are absent.
"""
import os
import sys
import unittest
from datetime import datetime

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import replay  # noqa: E402
import scenarios as S  # noqa: E402

UID, PKG = 10338, "com.sec.android.app.voicenote"


@unittest.skipUnless(all(os.path.isdir(d) for d in replay.default_sessions()), "Samsung captures not present")
class SamsungReplay(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.ev = replay.load_session_dirs(replay.default_sessions(), UID, PKG, "samsung")
        cls.wins = S.windows(cls.ev)
        cls.by_start = {w.start.strftime("%H:%M:%S"): w for w in cls.wins}

    def test_three_recordings_found(self):
        self.assertEqual(sorted(self.by_start), ["15:35:37", "15:42:44", "15:44:15"])

    def test_s1_rec2_input_device_is_sco_in_snapshot_0070(self):
        snap = next(s for s in self.ev.snaps if s.name == "0070_154248")
        dev = S.input_device_for_uid(snap, UID)
        self.assertEqual(dev["device"], "AUDIO_DEVICE_IN_BLUETOOTH_SCO_HEADSET")
        self.assertEqual((dev["source"], dev["sample_rate"], dev["channels"]), ("AUDIO_SOURCE_MIC", 48000, 1))
        res = S.s1_bt_happy_path(self.ev, self.by_start["15:42:44"])
        checks = {c["name"]: c for c in res["checks"]}
        self.assertEqual(checks["snapshot_input_device_is_bt"]["status"], "PASS")
        self.assertEqual(checks["route_status_verified"]["status"], "SKIP")

    def test_s1_codec_is_msbc_16k(self):
        m = S.s1_bt_happy_path(self.ev, self.by_start["15:42:44"])["metrics"]
        self.assertEqual(m["sco"]["codec"], "msbc")
        self.assertEqual(m["sco"]["sco_sample_rate"], "16000")

    def test_s2_rec2_builtin_then_sco_race(self):
        win = self.by_start["15:42:44"]
        self.assertEqual([(p.ts.strftime("%H:%M:%S.%f")[:-3], p.new) for p in win.events[:2]],
                         [("15:42:44.427", "IN_BUILTIN_MIC"), ("15:42:44.674", "IN_BLUETOOTH_SCO_HEADSET")])
        m = S.s2_startup(self.ev, win)
        self.assertEqual(m["metrics"]["builtin_first_ms"], 247)  # .427 -> .674 (not 360 ms)
        self.assertEqual(m["metrics"]["start_to_bt_ms"], 255)  # track created .419 -> SCO .674
        self.assertEqual(m["checks"][0]["status"], "FAIL")  # Samsung baseline fails our invariant
        self.assertEqual(m["metrics"]["leading_digital_silence_ms"], 1150)

    def test_s2_rec1_had_no_race_rec3_waited_9_6_s(self):
        self.assertEqual(S.s2_startup(self.ev, self.by_start["15:35:37"])["checks"][0]["status"], "PASS")
        m = S.s2_startup(self.ev, self.by_start["15:44:15"])["metrics"]
        self.assertEqual(m["builtin_first_ms"], 9594)

    def test_s3_sco_drop_to_app_pause_is_748_ms(self):
        win = self.by_start["15:44:15"]
        res = S.s3_route_loss(self.ev, win)
        m = res["metrics"]
        self.assertEqual(m["loss_ts"], datetime(2026, 12, 11, 15, 44, 39, 590000).isoformat())
        self.assertEqual(m["pause_ts"], datetime(2026, 12, 11, 15, 44, 40, 338000).isoformat())
        self.assertEqual(m["loss_to_pause_ms"], 748)
        self.assertEqual(m["wrong_device_window_ms"], 748)
        self.assertEqual(res["status"], "FAIL")  # 748 ms exceeds our 500 ms default target
        self.assertEqual(S.s3_route_loss(self.ev, win, max_pause_ms=1000)["status"], "PASS")  # configurable

    def test_s3_normal_stop_is_not_a_route_loss(self):
        res = S.s3_route_loss(self.ev, self.by_start["15:42:44"])
        self.assertEqual(res["status"], "INCONCLUSIVE")

    def test_mode_is_normal_in_recording_snapshot(self):
        snap = next(s for s in self.ev.snaps if s.name == "0070_154248")
        self.assertEqual(snap.audio_dump.requested_mode, "MODE_NORMAL")
        self.assertEqual(snap.audio_dump.actual_mode, "MODE_NORMAL")
        row = S.s7_row(self.ev, self.by_start["15:42:44"], "NORMAL")
        self.assertEqual((row["input_device"], row["audio_mode"]), ("IN_BLUETOOTH_SCO_HEADSET", "MODE_NORMAL"))

    def test_s6_cleanup_flags_sco_leak_for_uid(self):
        res = S.s6_cleanup(self.ev)
        by = {c["name"]: c for c in res["checks"]}
        self.assertEqual(res["status"], "FAIL")
        self.assertEqual(by["no_bt_sco_flag_leak"]["status"], "FAIL")
        self.assertIn("10338", by["no_bt_sco_flag_leak"]["detail"])
        self.assertEqual(by["audio_mode_restored"]["status"], "PASS")
        self.assertEqual(by["no_active_recording"]["status"], "PASS")
        # RouteClient for uid 10338 exists only as a transient add/remove event (15:44:41.852), not live.
        self.assertEqual(by["no_live_route_client"]["status"], "PASS")
        self.assertIn("2 add/remove history events", by["no_live_route_client"]["detail"])


if __name__ == "__main__":
    unittest.main()
