"""Synthetic tests for the pure parts: masking, hook argv, BtRecAcceptance parsing and OUR-profile scenarios."""
import os
import sys
import unittest
from datetime import datetime, timedelta

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import adbdriver as D  # noqa: E402
import parsers as P  # noqa: E402
import scenarios as S  # noqa: E402

T0 = datetime(2026, 12, 11, 12, 0, 0)


def st(offset_ms, phase, verified="true", requested="BLUETOOTH_SCO:X", comm="BLUETOOTH_SCO:X",
       recorder="BLUETOOTH_SCO:X"):
    msg = (f"STATE seq=1 phase={phase} requested={requested} comm={comm} recorder={recorder} "
           f"verified={verified} awaiting=false engine=MEDIA_RECORDER")
    return P.LogLine(T0 + timedelta(milliseconds=offset_ms), 1, 1, "I", "BtRecAcceptance", msg)


def patch(offset_ms, kind, old, new, thread="AudioIn_1"):
    return P.PatchEvent(T0 + timedelta(milliseconds=offset_ms), kind, old, new, thread, 1)


def win(*events):
    return S.RecWindow(T0, T0 + timedelta(seconds=60), "AudioIn_1", list(events))


def ev_with(lines, marks=()):
    return S.Evidence(1, "pkg", 2026, S.OURS, list(lines), [], list(marks))


class Helpers(unittest.TestCase):
    def test_mask_full_and_truncated_mac(self):
        t = "addr=AA:BB:CC:DD:EE:FF and xx:xx:xx:xx:fd:48 BLUETOOTH_SCO:11:22:33:44:55:66"
        self.assertNotRegex(P.mask(t), r"(?i)[0-9a-f]{2}:[0-9a-f]{2}:[0-9a-f]{2}")
        self.assertNotIn("fd:48", P.mask(t))

    def test_hook_argv(self):
        argv = D.hook_command("p.k", "start", "c1", {"stable_id": "none", "sample_rate": 16000, "x": None})
        self.assertEqual(argv[:5], ["am", "start", "-W", "-n", f"p.k/{D.ACTIVITY_CLASS}"])
        self.assertIn(["--ei", "sample_rate", "16000"], [argv[i:i + 3] for i in range(len(argv))])
        self.assertIn(["--es", "stable_id", "none"], [argv[i:i + 3] for i in range(len(argv))])
        self.assertNotIn("x", argv)

    def test_hook_argv_quotes_text_with_spaces(self):
        # adb shell re-splits on spaces: an instruction must stay one --es value.
        argv = D.hook_command("p.k", "instruct", "c2", {"text": "Put the earbuds in the case NOW, don't wait"})
        i = argv.index("text")
        self.assertEqual(argv[i + 1], "'Put the earbuds in the case NOW, don'\"'\"'t wait'")
        self.assertEqual(D.hook_command("p.k", "switch", "c3", {"stable_id": "BLUETOOTH_SCO:AA:BB"})[-1],
                         "BLUETOOTH_SCO:AA:BB")

    def test_parse_acceptance_line(self):
        e = P.parse_acceptance_line("STATE seq=4 phase=PAUSED_ROUTE_LOST requested=none verified=false")
        self.assertEqual((e["kind"], e["phase"], e["verified"]), ("STATE", "PAUSED_ROUTE_LOST", "false"))
        self.assertIsNone(P.parse_acceptance_line("hello world"))

    def test_device_line_kind_field_does_not_overwrite_line_type(self):
        # Regression (first live run): DEVICE lines carry kind=<device kind>; it replaced the line type,
        # so no DEVICE event was ever found and the harness reported "no BT device".
        e = P.parse_acceptance_line("DEVICE list=comm stable=BLUETOOTH_SCO:AA kind=BLUETOOTH_SCO product=Buds")
        self.assertEqual((e["kind"], e["dev_kind"], e["list"]), ("DEVICE", "BLUETOOTH_SCO", "comm"))

    def test_calibrate_clock_quotes_the_date_format(self):
        # Regression: an unquoted format reached `date` as two args, calibration silently stayed 0.
        seen = []

        class FakeAdb(D.Adb):
            def shell(self, *args, timeout=60):
                seen.append(args)
                return "2026-12-12 13:01:26.559445823\n"

        offset = FakeAdb("S", "c").calibrate_clock()
        self.assertEqual(len(seen[0]), 1)
        self.assertIn("'+%Y-%m-%d %H:%M:%S.%N'", seen[0][0])
        self.assertNotEqual(offset.total_seconds(), 0.0)

    def test_logcat_line(self):
        ll = P.parse_logcat_line("2026-12-11 15:44:40.338 12733 12733 I VR#EngineOperationHelper: pauseRecord")
        self.assertEqual((ll.pid, ll.tag, ll.msg), (12733, "VR#EngineOperationHelper", "pauseRecord"))
        self.assertEqual(ll.ts, datetime(2026, 12, 11, 15, 44, 40, 338000))

    def test_device_time(self):
        self.assertEqual(D.parse_device_time("2026-12-11 15:44:40.338123"), datetime(2026, 12, 11, 15, 44, 40, 338000))
        self.assertIsNone(D.parse_device_time("garbage"))


class OurProfileScenarios(unittest.TestCase):
    def test_s2_flags_builtin_first_and_passes_clean_start(self):
        racy = win(patch(8, "CREATE", "NONE", "IN_BUILTIN_MIC"), patch(255, "CREATE", "IN_BUILTIN_MIC", "IN_BLUETOOTH_SCO_HEADSET"))
        self.assertEqual(S.s2_startup(ev_with([]), racy)["checks"][0]["status"], "FAIL")
        clean = win(patch(40, "CREATE", "NONE", "IN_BLUETOOTH_SCO_HEADSET"))
        self.assertEqual(S.s2_startup(ev_with([]), clean)["checks"][0]["status"], "PASS")

    def test_s3_latency_and_threshold(self):
        w = win(patch(1000, "CREATE", "IN_BLUETOOTH_SCO_HEADSET", "IN_BUILTIN_MIC"))
        lines = [st(2500, "PAUSED_ROUTE_LOST", verified="false")]
        r = S.s3_route_loss(ev_with(lines), w, max_pause_ms=2000)
        self.assertEqual((r["status"], r["metrics"]["loss_to_pause_ms"]), ("PASS", 1500))
        self.assertEqual(S.s3_route_loss(ev_with(lines), w, max_pause_ms=1000)["status"], "FAIL")
        self.assertEqual(S.s3_route_loss(ev_with([]), w)["status"], "FAIL")  # never paused

    def test_s4_requires_verified_resume_only(self):
        lines = [st(0, "RECORDING"), st(1000, "PAUSED_ROUTE_LOST", verified="false", recorder="none"),
                 st(9000, "RECORDING")]
        self.assertEqual(S.s4_reconnect(ev_with(lines))["status"], "PASS")
        bad = lines[:2] + [st(9000, "RECORDING", verified="false", recorder="BUILTIN_MIC:x")]
        self.assertEqual(S.s4_reconnect(ev_with(bad))["status"], "FAIL")

    def test_s5_silent_switch_fails_pause_passes(self):
        w = win(patch(10, "CREATE", "NONE", "IN_BUILTIN_MIC"), patch(5000, "CREATE", "IN_BUILTIN_MIC", "IN_BLE_HEADSET"))
        silent = ev_with([st(100, "RECORDING", requested="none", comm="none", recorder="BUILTIN_MIC:a")])
        self.assertEqual(S.s5_builtin_then_bt(silent, w)["status"], "FAIL")
        ok = ev_with([st(5400, "PAUSED_ROUTE_LOST")])
        self.assertEqual(S.s5_builtin_then_bt(ok, w)["status"], "PASS")

    def test_s6_live_route_client_and_mode(self):
        post = ("## AudioDeviceBroker\n    Clients (top of stack first):\n"
                "      [RouteClient: 1(pkg) mDevice: x]\n  mBtScoOnByApp=false\n"
                "## Audio mode: \n- Requested mode = MODE_IN_COMMUNICATION\n- Actual mode = MODE_IN_COMMUNICATION\n")
        ev = ev_with([st(0, "IDLE")])
        ev.post_audio = post
        res = S.s6_cleanup(ev)
        by = {c["name"]: c["status"] for c in res["checks"]}
        self.assertEqual(by["no_live_route_client"], "FAIL")
        self.assertEqual(by["audio_mode_restored"], "FAIL")
        self.assertEqual(by["no_bt_sco_flag_leak"], "PASS")

    def test_s7_table_and_compare(self):
        rows = [dict(label="NORMAL", input_device="IN_BLUETOOTH_SCO_HEADSET", audio_mode="MODE_NORMAL"),
                dict(label="IN_COMMUNICATION", input_device="IN_BUILTIN_MIC", audio_mode="MODE_IN_COMMUNICATION")]
        res = S.s7_compare(rows)
        self.assertEqual(res["status"], "FAIL")
        self.assertIn("IN_COMMUNICATION", res["metrics"]["table"])
        self.assertEqual(res["metrics"]["differences"], ["input_device", "audio_mode"])

    def test_leading_silence_run(self):
        s = [(T0 + timedelta(milliseconds=50 * i), db) for i, db in enumerate([-90, -90, -90, -20, -90])]
        self.assertEqual(S.leading_silence_ms(s, T0, None), 150)


if __name__ == "__main__":
    unittest.main()
