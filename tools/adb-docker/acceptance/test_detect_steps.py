"""Operator steps detected from the phone's Bluetooth log (no Enter): adbdriver.Run.prompt."""
import os
import sys
import tempfile
import threading
import time
import unittest
from datetime import datetime

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import adbdriver as D  # noqa: E402
import parsers as P  # noqa: E402

T = datetime(2026, 12, 12, 13, 5, 0)


class FakeAdb:
    def now(self):
        return T


def run():
    r = D.Run(FakeAdb(), tempfile.mkdtemp(), 1, "pkg")
    r.auto_detect = True
    return r


class DetectTests(unittest.TestCase):
    def test_into_case_waits_for_acl_down_and_uses_its_timestamp(self):
        r = run()
        acl = P.LogLine(datetime(2026, 12, 12, 13, 5, 7, 250000), 1, 2, "I", "BluetoothRemoteDevices",
                        "aclStateChangeCallback: BR/EDR Disconnected XX:XX:XX:XX:FD:48(Public ) reason: 19")
        threading.Timer(0.5, lambda: r.lines.append(acl)).start()
        t0 = time.time()
        ts = r.prompt("earbuds_into_case", "Put the earbuds in the case NOW.")
        self.assertGreaterEqual(time.time() - t0, 0.4)
        self.assertEqual(ts, acl.ts)
        self.assertEqual(r.marks[-1], (acl.ts, "earbuds_into_case"))

    def test_old_lines_before_the_prompt_do_not_count(self):
        r = run()
        r.lines.append(P.LogLine(T, 1, 2, "I", "BluetoothRemoteDevices",
                                 "aclStateChangeCallback: BR/EDR Connected XX"))
        up = P.LogLine(datetime(2026, 12, 12, 13, 5, 9), 1, 2, "I", "BluetoothRemoteDevices",
                       "aclStateChangeCallback: BR/EDR Connected XX")
        threading.Timer(0.3, lambda: r.lines.append(up)).start()
        self.assertEqual(r.prompt("earbuds_out_of_case", "Take them out."), up.ts)

    def test_preparatory_step_does_not_wait(self):
        r = run()
        t0 = time.time()
        r.prompt("speak", "Start speaking now.")
        self.assertLess(time.time() - t0, 0.2)

    def test_in_ears_does_not_wait_when_headset_connected(self):
        r = run()
        r.bt_present = lambda: True
        t0 = time.time()
        r.prompt("earbuds_in_ears", "Earbuds in ears.")
        self.assertLess(time.time() - t0, 0.2)

    def test_in_ears_waits_for_acl_up_when_headset_off(self):
        r = run()
        r.bt_present = lambda: False
        up = P.LogLine(datetime(2026, 12, 12, 13, 6, 0), 1, 2, "I", "BluetoothRemoteDevices",
                       "aclStateChangeCallback: BR/EDR Connected XX")
        threading.Timer(0.3, lambda: r.lines.append(up)).start()
        old_sleep = D.time.sleep
        D.time.sleep = lambda s: old_sleep(min(s, 0.2))  # skip the 4 s profile settle delay
        try:
            r.prompt("earbuds_in_ears", "Earbuds in ears.")
        finally:
            D.time.sleep = old_sleep
        self.assertEqual(r.marks[-1][1], "earbuds_in_ears")

    def test_timeout_raises(self):
        r = run()
        old = D.DETECT_TIMEOUT_S
        D.DETECT_TIMEOUT_S = 0.5
        try:
            with self.assertRaises(RuntimeError):
                r.prompt("earbuds_out_of_case", "Take them out.")
        finally:
            D.DETECT_TIMEOUT_S = old


if __name__ == "__main__":
    unittest.main()
