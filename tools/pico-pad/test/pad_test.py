"""pad.py without a pad: what it sends for each thing it is asked."""
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
import pad  # noqa: E402

REST = " 0 0 0 0 0 0"


class Recorder(pad.Pad):
    def __init__(self):
        super().__init__("127.0.0.1")
        self.sock.close()
        self.sent = []

    def order(self, text):
        self.sent.append(text)
        return {"usb": "ready"}


class PadTest(unittest.TestCase):
    def setUp(self):
        self.pad = Recorder()
        self.now = 0.0
        self.addCleanup(setattr, pad, "time", pad.time)
        test = self

        class Clock:
            @staticmethod
            def monotonic():
                return test.now

            @staticmethod
            def sleep(seconds):
                test.now += seconds

        pad.time = Clock

    def run_cli(self, *args):
        pad.run(self.pad, args[0], list(args[1:]))
        return self.pad.sent

    def test_a_state_without_fingers_is_the_order_older_firmware_knows(self):
        self.assertEqual(self.run_cli("state", "a", "lx=-5"), ["state 1000 0 0 -5 0 0 0"])

    def test_l4_and_r4_alone_together_and_with_other_buttons(self):
        for names, bits in (("l4", "10000"), ("r4", "20000"), ("l4+r4", "30000"), ("l4+a+lb", "11100"),
                            ("fnl", "40000"), ("fnr", "80000")):
            self.pad.sent = []
            self.assertEqual(self.run_cli("press", names), [f"state {bits}{REST}", f"state 0{REST}"])

    def test_a_mute_button_sends_nothing(self):
        self.assertEqual(self.run_cli("press", "l4=none"), [f"state 0{REST}"] * 2)

    def test_a_button_that_copies_another_arrives_as_that_one(self):
        self.assertEqual(self.run_cli("press", "l4=x+r4"), [f"state 24000{REST}", f"state 0{REST}"])

    def test_a_press_lasts_what_it_is_told(self):
        self.run_cli("press", "l4", "1500")
        self.assertAlmostEqual(self.now, 1.5)

    def test_an_unknown_button_is_refused(self):
        for names in ("l5", "l4=l5", "none", ""):
            with self.assertRaises(SystemExit):
                self.run_cli("press", names)

    def test_touch_leaves_one_or_two_fingers_and_lifts_them(self):
        self.assertEqual(self.run_cli("touch", "960", "540"), [f"state 0{REST} 960 540 -1 -1"])
        self.assertEqual(self.run_cli("touch", "1", "2", "3", "4")[-1], f"state 0{REST} 1 2 3 4")
        self.assertEqual(self.run_cli("touch")[-1], f"state 0{REST}")
        with self.assertRaises(SystemExit):
            self.run_cli("touch", "1")

    def test_a_state_holds_buttons_and_a_finger_at_once(self):
        self.assertEqual(self.run_cli("state", "extra", "touch=960,540"), [f"state 800{REST} 960 540 -1 -1"])

    def test_a_swipe_goes_from_one_end_to_the_other_and_lifts(self):
        sent = self.run_cli("swipe", "100", "500", "900", "300", "200")
        self.assertEqual(sent[0], f"state 0{REST} 100 500 -1 -1")
        self.assertEqual(sent[-2], f"state 0{REST} 900 300 -1 -1")
        self.assertEqual(sent[-1], f"state 0{REST}")
        xs = [int(s.split()[8]) for s in sent[:-1]]
        self.assertGreater(len(xs), 5)
        self.assertEqual(xs, sorted(xs))
        self.assertAlmostEqual(self.now, 0.2, delta=0.03)

    def test_a_scroll_moves_two_fingers_side_by_side(self):
        sent = self.run_cli("scroll", "200", "800", "200")
        for s in sent[:-1]:
            x1, y1, x2, y2 = map(int, s.split()[8:])
            self.assertEqual(y1, y2)
            self.assertGreater(x2 - x1, 300)
        self.assertEqual([sent[0].split()[9], sent[-2].split()[9]], ["200", "800"])
        self.assertEqual(sent[-1], f"state 0{REST}")

    def test_battery_goes_in_tenths(self):
        for args, want in ((("15",), "1 used"), (("5",), "0 used"), (("100",), "10 used"),
                           (("20", "charging"), "2 charging"), (("full",), "10 full"), (("auto",), "auto")):
            self.assertEqual(self.run_cli("battery", *args)[-1], f"battery {want}")
        for args in ((), ("101",), ("-1",), ("50", "dancing"), ("full", "charging")):
            with self.assertRaises(SystemExit):
                self.run_cli("battery", *args)


if __name__ == "__main__":
    unittest.main()
