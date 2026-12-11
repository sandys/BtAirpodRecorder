"""Synthetic tests for S8 (mid-recording switch), S9 (auto-resume) and the S4 auto/manual resume rule."""
import os
import sys
import unittest
from datetime import datetime, timedelta

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import adbdriver as D  # noqa: E402
import parsers as P  # noqa: E402
import scenarios as S  # noqa: E402

T0 = datetime(2026, 12, 11, 12, 0, 0)
BT = "BLUETOOTH_SCO:X"
UID = 1


def at(ms):
    return T0 + timedelta(milliseconds=ms)


def line(ms, msg):
    return P.LogLine(at(ms), 1, 1, "I", "BtRecAcceptance", msg)


def state(ms, phase, requested=BT, comm=BT, recorder=BT, verified="true", err="none", file=None):
    suffix = f" file={file}" if file else ""
    return line(ms, f"STATE seq=1 phase={phase} requested={requested} comm={comm} recorder={recorder} "
                    f"verified={verified} awaiting=false engine=MEDIA_RECORDER err={err}{suffix}")


def cmd(ms, name):
    return line(ms, f"CMD cid={name}-1 cmd={name} up_ms=1")


def result_line(ms, name, ok="true", phase="RECORDING", err="none"):
    return line(ms, f"RESULT cid={name}-1 cmd={name} ok={ok} phase={phase} err={err} up_ms=1")


def patch(ms, old, new, kind="CREATE"):
    return P.PatchEvent(at(ms), kind, old, new, "AudioIn_1", 1)


def evidence(lines, patches=(), marks=(), before=None, after=None):
    thread = P.InputThread(name="AudioIn_1", historical=False, adds=[(at(-5000), UID, 99)], patches=list(patches))
    snap = S.Snap(at(0), "s0")
    snap.__dict__["threads"] = [thread]  # bypass flinger text parsing (cached_property)
    return S.Evidence(UID, "pkg", 2026, S.OURS, list(lines), [snap], list(marks), None, None, before, after)


def by_name(res):
    return {c["name"]: c for c in res["checks"]}


def s8_bt_to_mic(patch_ms=1300, resume_ms=2000, **kw):
    lines = [state(0, "RECORDING"), cmd(1000, "switch"), state(1100, "PAUSED", verified="false"),
             state(resume_ms, "RECORDING", requested="none", comm="none", recorder="BUILTIN_MIC:0"),
             result_line(resume_ms + 10, "switch")]
    patches = [patch(patch_ms, "IN_BLUETOOTH_SCO_HEADSET", "IN_BUILTIN_MIC")]
    return evidence(lines, patches, before=["rec_1.m4a"], after=["rec_1.m4a", "rec_2.m4a"]), kw


class S8Tests(unittest.TestCase):
    def test_pass_and_metrics_bt_to_mic(self):
        ev, _ = s8_bt_to_mic()
        res = S.s8_mid_switch(ev, None)
        self.assertEqual(res["status"], "PASS", res["checks"])
        m = res["metrics"]
        self.assertEqual((m["leave_to_patch_ms"], m["patch_to_resume_ms"], m["leave_to_resume_ms"]), (200, 700, 900))
        self.assertEqual(m["wrong_device_window_ms"], 0)

    def test_pass_mic_to_bt(self):
        lines = [state(0, "RECORDING", requested="none", comm="none", recorder="BUILTIN_MIC:0"),
                 cmd(1000, "switch"), state(1100, "PAUSED", verified="false"), state(1900, "RECORDING")]
        ev = evidence(lines, [patch(1500, "IN_BUILTIN_MIC", "IN_BLUETOOTH_SCO_HEADSET")],
                      before=[], after=["rec_5.m4a"])
        self.assertEqual(S.s8_mid_switch(ev, BT)["status"], "PASS")

    def test_wrong_device_window_when_resume_logged_before_patch(self):
        ev, _ = s8_bt_to_mic(patch_ms=2400)  # RECORDING logged at 2000, input moved at 2400
        res = S.s8_mid_switch(ev, None, max_wrong_ms=500)
        self.assertEqual(res["metrics"]["wrong_device_after_resume_ms"], 400)
        self.assertEqual(res["status"], "PASS")
        res = S.s8_mid_switch(ev, None, max_wrong_ms=300)
        self.assertEqual(by_name(res)["wrong_device_window_ms"]["status"], "FAIL")

    def test_same_file_in_state_pass_and_fail(self):
        mic = dict(requested="none", comm="none", recorder="BUILTIN_MIC:0")
        same = [state(0, "RECORDING", file="rec_1.m4a"), cmd(1000, "switch"),
                state(1100, "PAUSED", verified="false", file="rec_1.m4a"),
                state(2000, "RECORDING", file="rec_1.m4a", **mic)]
        res = S.s8_mid_switch(evidence(same, [patch(1300, "IN_BLUETOOTH_SCO_HEADSET", "IN_BUILTIN_MIC")]), None)
        self.assertEqual(by_name(res)["same_file_in_state"]["status"], "PASS")
        split = same[:-1] + [state(2000, "RECORDING", file="rec_2.m4a", **mic)]
        res = S.s8_mid_switch(evidence(split, [patch(1300, "IN_BLUETOOTH_SCO_HEADSET", "IN_BUILTIN_MIC")]), None)
        self.assertEqual(by_name(res)["same_file_in_state"]["status"], "FAIL")
        self.assertEqual(res["status"], "FAIL")

    def test_wrong_device_window_when_patch_precedes_pause_log(self):
        ev, _ = s8_bt_to_mic(patch_ms=1000 + 50)  # moved 50 ms before the PAUSED log at 1100
        res = S.s8_mid_switch(ev, None)
        self.assertEqual(res["metrics"]["wrong_device_before_pause_ms"], 50)

    def test_fails_without_pause_or_resume(self):
        ev = evidence([state(0, "RECORDING"), cmd(1000, "switch"), state(1500, "RECORDING", requested="none")])
        self.assertEqual(by_name(S.s8_mid_switch(ev, None))["paused_then_recording"]["status"], "FAIL")
        failed = evidence([state(0, "RECORDING"), cmd(1000, "switch"),
                           state(1100, "PAUSED", verified="false", err="SWITCH_ROUTE_FAILED")])
        res = S.s8_mid_switch(failed, None)
        self.assertEqual(res["status"], "FAIL")
        self.assertIn("never returned", by_name(res)["paused_then_recording"]["detail"])

    def test_fails_when_verification_or_target_wrong(self):
        ev, _ = s8_bt_to_mic()
        self.assertEqual(S.s8_mid_switch(ev, BT)["status"], "FAIL")  # resumed on built-in, target was BT
        unverified = evidence([cmd(1000, "switch"), state(1100, "PAUSED", verified="false"),
                               state(2000, "RECORDING", requested="none", comm="none", recorder="BUILTIN_MIC:0",
                                     verified="false")],
                              [patch(1300, "IN_BLUETOOTH_SCO_HEADSET", "IN_BUILTIN_MIC")])
        self.assertEqual(by_name(S.s8_mid_switch(unverified, None))["verified_on_new_device"]["status"], "FAIL")

    def test_fails_when_input_patch_never_moves(self):
        ev = evidence([state(0, "RECORDING"), cmd(1000, "switch"), state(1100, "PAUSED"),
                       state(2000, "RECORDING", requested="none", comm="none", recorder="BUILTIN_MIC:0")], [])
        self.assertEqual(by_name(S.s8_mid_switch(ev, None))["input_patch_moved"]["status"], "FAIL")

    def test_single_output_file(self):
        ev, _ = s8_bt_to_mic()
        ev.files_after = ["rec_1.m4a", "rec_2.m4a", "rec_3.m4a"]
        self.assertEqual(by_name(S.s8_mid_switch(ev, None))["single_output_file"]["status"], "FAIL")
        ev.files_before = None
        self.assertEqual(by_name(S.s8_mid_switch(ev, None))["single_output_file"]["status"], "INCONCLUSIVE")

    def test_no_switch_command_fails(self):
        self.assertEqual(S.s8_mid_switch(evidence([state(0, "RECORDING")]), None)["status"], "FAIL")

    def test_switch_result_error_is_reported(self):
        ev, _ = s8_bt_to_mic()
        ev.logcat.append(result_line(2100, "switch", ok="false", err="SWITCH_ROUTE_FAILED"))
        ev.logcat.pop(4)  # drop the ok=true result
        self.assertEqual(by_name(S.s8_mid_switch(ev, None))["switch_result_ok"]["status"], "FAIL")


def s9_lines(resume_ms=16000, mark_ms=12000, **resumed):
    kw = dict(requested=BT, comm=BT, recorder=BT, verified="true")
    kw.update(resumed)
    return [state(0, "RECORDING"), state(5000, "PAUSED_ROUTE_LOST", verified="false", recorder="none"),
            state(resume_ms, "RECORDING", **kw)], [(at(mark_ms), "earbuds_out_of_case")]


class S9Tests(unittest.TestCase):
    def test_auto_resume_within_limit(self):
        lines, marks = s9_lines()
        res = S.s9_auto_resume(evidence(lines, marks=marks), BT, 15000)
        self.assertEqual(res["status"], "PASS", res["checks"])
        self.assertEqual(res["metrics"]["resume_after_reconnect_ms"], 4000)

    def test_limit_is_configurable(self):
        lines, marks = s9_lines()
        res = S.s9_auto_resume(evidence(lines, marks=marks), BT, 3000)
        self.assertEqual(by_name(res)["auto_resumed"]["status"], "FAIL")

    def test_resume_onto_builtin_mic_fails(self):
        lines, marks = s9_lines(requested="none", comm="none", recorder="BUILTIN_MIC:0")
        res = S.s9_auto_resume(evidence(lines, marks=marks), BT)
        self.assertEqual(by_name(res)["never_resumed_on_builtin_or_unverified"]["status"], "FAIL")
        self.assertEqual(by_name(res)["auto_resumed"]["status"], "FAIL")

    def test_transient_builtin_recording_fails_even_if_later_ok(self):
        lines, marks = s9_lines()
        lines.insert(2, state(8000, "RECORDING", requested=BT, recorder="BUILTIN_MIC:0", verified="false"))
        res = S.s9_auto_resume(evidence(lines, marks=marks), BT)
        self.assertEqual(by_name(res)["never_resumed_on_builtin_or_unverified"]["status"], "FAIL")

    def test_harness_resume_call_fails(self):
        lines, marks = s9_lines()
        lines.insert(2, cmd(13000, "resume"))
        self.assertEqual(by_name(S.s9_auto_resume(evidence(lines, marks=marks), BT))["no_harness_resume"]["status"], "FAIL")

    def test_never_resumed_or_never_lost(self):
        lines, marks = s9_lines()
        self.assertEqual(S.s9_auto_resume(evidence(lines[:2], marks=marks), BT)["status"], "FAIL")
        self.assertEqual(S.s9_auto_resume(evidence(lines[:1], marks=marks), BT)["status"], "FAIL")

    def test_resume_before_operator_enter_is_not_negative(self):
        lines, marks = s9_lines(resume_ms=9000, mark_ms=12000)
        res = S.s9_auto_resume(evidence(lines, marks=marks), BT)
        self.assertEqual(res["metrics"]["resume_after_reconnect_ms"], 0)
        self.assertEqual(res["status"], "PASS")


class S4ResumeModeTests(unittest.TestCase):
    def lines(self, with_resume_cmd):
        lines = [state(0, "RECORDING"), state(1000, "PAUSED_ROUTE_LOST", verified="false", recorder="none"),
                 state(9000, "RECORDING")]
        if with_resume_cmd:
            lines.insert(2, cmd(8000, "resume"))
        return lines, [(at(7000), "earbuds_out_of_case")]

    def test_auto_mode_rejects_harness_resume_after_reconnect(self):
        lines, marks = self.lines(True)
        res = S.s4_reconnect(evidence(lines, marks=marks))
        self.assertEqual(by_name(res)["no_harness_resume_after_reconnect"]["status"], "FAIL")
        self.assertIn("auto-resume", res["title"])

    def test_auto_mode_passes_without_resume_call(self):
        lines, marks = self.lines(False)
        self.assertEqual(S.s4_reconnect(evidence(lines, marks=marks))["status"], "PASS")

    def test_manual_mode_allows_resume_calls(self):
        lines, marks = self.lines(True)
        res = S.s4_reconnect(evidence(lines, marks=marks), manual_resume=True)
        self.assertNotIn("no_harness_resume_after_reconnect", by_name(res))
        self.assertEqual(res["status"], "PASS")


class HookAndListing(unittest.TestCase):
    def test_switch_hook_argv(self):
        argv = D.hook_command("p.k", "switch", "c9", {"stable_id": "none"})
        self.assertEqual(argv[argv.index("cmd") - 1:argv.index("cmd") + 2], ["--es", "cmd", "switch"])
        self.assertIn(["--es", "stable_id", "none"], [argv[i:i + 3] for i in range(len(argv))])

    def test_recordings_listing(self):
        text = "rec_1700000000000.m4a\nnotes.txt\nrec_2.m4a.tmp\nrec_5.m4a\n"
        self.assertEqual(P.parse_recordings_listing(text), ["rec_1700000000000.m4a", "rec_5.m4a"])
        self.assertEqual(P.parse_recordings_listing("ls: No such file or directory"), [])


if __name__ == "__main__":
    unittest.main()
