"""extras_check.py without a handheld: a stand-in plays the daemon, right and then wrong in each way that matters."""
import contextlib
import io
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import extras_check  # noqa: E402
from extras_check import EXTRA_CODES, KEYS, ExtrasCheck  # noqa: E402
from pad import BUTTONS, parse_buttons  # noqa: E402


class StandIn(ExtrasCheck):
    """What the daemon does with a button table, in a few lines. `fault` breaks one thing."""

    def __init__(self, fault=None):
        self.passed, self.failed, self.fault = 0, [], fault
        self.rows, self.held, self.down = [], 0, set()
        self.lines, self.menu_open, self.mouse, self.options = [], False, False, {}

    def begin(self, mode):
        self.codes = {**KEYS, **EXTRA_CODES[mode]}
        self.sdl = mode.startswith("ps5edge")
        return True

    def announced(self):
        return [] if self.fault == "silent" else list(EXTRA_CODES["ps5edge"].values())

    def bind(self, rows, **options):
        self.rows, self.options = rows, options

    def sh(self, command):  # only ever empties the menu file here
        self.lines = []

    def menu(self):
        return list(self.lines)

    def pointer(self):
        return self.mouse

    def keep_menu(self):
        pass

    def across_the_menu(self):
        return 0 if self.fault == "stick lost" else 1.0, [], []

    def toggle_menu(self):
        self.menu_open = not self.menu_open
        self.lines = ["open"] if self.menu_open else self.lines + ["close"]

    # What pressing these runs, and what the menu hears of it.
    def run_shortcuts(self, before, now, seconds):
        for row in self.rows:
            if row[3] == 4 and any(c == row[1] and now & ~before & BUTTONS[n] for n, c in self.codes.items()):
                if row[4] == extras_check.MENU:
                    self.toggle_menu()
                elif row[4] == extras_check.MOUSE and self.fault != "no mouse":
                    self.mouse = not self.mouse
        combo = parse_buttons("back+rb")
        if (self.options.get("quick_menu") or self.fault == "combo always") and now & combo == combo:
            self.toggle_menu()
        if self.menu_open:
            for bits, value in ((before & ~now, 0), (now & ~before, 1)):
                self.lines += [f"{n} {value}" for n in ("a", "b") if bits & BUTTONS[n]]
        if self.menu_open and seconds >= 5 and self.fault != "menu stays":
            self.toggle_menu()

    def targets(self, bits):
        out = set()
        for name, code in self.codes.items():
            if not bits & BUTTONS[name]:
                continue
            row = next((r for r in self.rows if r[1] == code), None)
            if self.fault == "swapped" and name in ("l4", "r4"):
                other = self.codes["r4" if name == "l4" else "l4"]
                row = next((r for r in self.rows if r[1] == other), None)
            if row is None:
                if name in KEYS or not self.sdl or self.fault == "leaks":
                    out.add(code)
            elif row[3] == 0:
                out.add(row[4])
            elif row[3] == 4 and self.fault == "shortcut leaks":
                out.add(code)
            elif self.fault == "leaks":
                out.add(code)
        return out

    def hold(self, names="", seconds=0):
        before, self.held = self.held, parse_buttons(names) if names else 0
        self.run_shortcuts(before, self.held, seconds)
        now = set() if self.menu_open and self.fault != "menu leaks" else self.targets(self.held)
        if self.fault == "early release" and self.held and self.targets(before & ~self.held):
            now -= self.targets(before & ~self.held)
        events = [(1, c, 0) for c in sorted(self.down - now)] + [(1, c, 1) for c in sorted(now - self.down)]
        self.down = now
        if seconds and self.fault == "repeats":
            events *= 2
        return events

    def find(self, names):
        code = next((c for n, c in self.codes.items() if parse_buttons(names) & BUTTONS[n]), None)
        return ("" if code is None else f"button {code}"), ([(1, code, 1)] if self.fault == "find leaks" else [])

    def leave(self, how):
        self.hold("l4")
        gone = [] if self.fault == how else [(1, c, 0) for c in self.down]
        self.down = set()
        return gone


def failures(mode, fault=None):
    check = StandIn(fault)
    with contextlib.redirect_stdout(io.StringIO()):
        check.one(mode)
    return check.failed


class ExtrasTest(unittest.TestCase):
    def test_a_daemon_that_works_passes_on_every_pad(self):
        for mode in extras_check.EXTRA_CODES:
            self.assertEqual(failures(mode), [], mode)

    def test_each_fault_is_noticed(self):
        for fault in ("swapped", "leaks", "repeats", "early release", "find leaks", "unplug", "stop", "shortcut leaks",
                      "no mouse", "menu leaks", "menu stays", "combo always", "stick lost"):
            for mode in extras_check.EXTRA_CODES:
                self.assertNotEqual(failures(mode, fault), [], f"{fault} on {mode}")
        self.assertNotEqual(failures("ps5edge", "silent"), [])


if __name__ == "__main__":
    unittest.main()
