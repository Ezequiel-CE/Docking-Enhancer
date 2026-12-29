"""guard.py without a handheld or a Pico."""
import sys
import threading
import time
import unittest
from pathlib import Path
from unittest import mock

sys.path[:0] = [str(Path(__file__).resolve().parent), str(Path(__file__).resolve().parents[1])]
import guard  # noqa: E402


class GuardTest(unittest.TestCase):
    def setUp(self):
        self.sent = []
        patches = (mock.patch.object(guard.Pad, "order", lambda pad, text: self.sent.append(text)),
                   mock.patch.object(guard.Pad, "__init__", lambda pad: None), mock.patch.object(guard, "FRESH", 0.3))
        for p in patches:
            p.start()
            self.addCleanup(p.stop)
        self.pad = guard.GuardedPad()
        self.pad.lock = threading.Lock()
        self.addCleanup(setattr, self.pad, "over", True)

    def up(self):
        self.pad.said = time.monotonic()
        threading.Thread(target=self.pad._patrol, daemon=True).start()

    def stopped(self):
        time.sleep(0.15)
        self.assertEqual(self.sent[-2:], ["state 0 0 0 0 0 0 0", "unplug"])
        with self.assertRaises(guard.Stopped):
            self.pad.press(1)
        self.assertEqual(self.sent[-1], "unplug")

    def test_no_press_before_the_screen(self):
        with self.assertRaises(guard.Stopped):
            self.pad.state(1)
        self.assertEqual(self.sent, [])

    def test_presses_with_it(self):
        self.up()
        self.pad.state(1)
        self.assertEqual(self.sent, ["state 1 0 0 0 0 0 0"])

    def test_another_app_lets_go_and_ends(self):
        self.up()
        self.pad.state(1)
        self.pad._listen([b"ok\n", b"stop com.game came to the front\n"])
        self.stopped()

    def test_silence_lets_go_and_ends(self):
        self.up()
        self.pad.state(1)
        time.sleep(0.35)
        self.stopped()


if __name__ == "__main__":
    unittest.main()
