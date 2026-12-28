"""Partial positions and diagonals, for every controller the Pico can pose as.

odin_check.py pushes each control all the way, one at a time. This one holds sticks and triggers part
of the way, sweeps them, and moves several controls at once: the target must follow in proportion, with
no dead zone, no jump and nothing leaking from one axis into another.

  python tools/pico-pad/test/analog_check.py <adb serial> [mode...]

Same setup as odin_check.py: it force-stops the app.
"""
import re
import sys
import time

from odin_check import HAT, STICK, TRIGGER, WANT, Check, Watch
from pad import BUTTONS

FULL = 32767
SLACK = 0.03  # an 8-bit stick has steps of 0.8 %, and its centre is half a step off
DIGITAL_TRIGGERS = ("switch", "switchpro", "switchprobt", "generic")
PARTIAL = (0.1, 0.25, 0.5, 0.75)
# These reach the mirror through the firmware's twin, which flattens the first tenth of a stick. Without
# the mirror Android gets the same.
FIRMWARE_TWIN = ("ps3", "generic", "8bitdo", "8bitdobt")
DIAGONALS = ((1, 1), (1, -1), (-1, -1), (-1, 1))


class AnalogCheck(Check):
    def put(self, buttons=0, **parts):
        """Hold these (-1..1 for sticks, up positive; 0..1 for triggers), and return where the target is."""
        self.pad.state(buttons, **{k: round(v * (255 if k in TRIGGER else FULL)) for k, v in parts.items()})
        # Over Bluetooth a report can take 200 ms: wait for the first event, then until they stop.
        self.until(lambda: self.watch.events, 0.5)
        seen = -1
        while seen != len(self.watch.events):
            seen = len(self.watch.events)
            time.sleep(0.08)
        for kind, code, value in self.watch.take():
            if kind == 3:
                self.at[code] = value
        now = {k: self.at.get(c, 0) / FULL * (-1 if k[1] == "y" else 1) for k, c in STICK.items()}
        now.update({k: self.at.get(c, 0) / self.trigger_max for k, c in TRIGGER.items()})
        return now

    def off(self, got, **want):
        """How far the worst axis is from where it should be; what is not named should be at rest."""
        return max(((abs(got[k] - want.get(k, 0)), k, round(got[k], 3)) for k in got), key=lambda e: e[0])

    def check(self, what, rows):
        """One line per group, naming the worst position."""
        worst = max(rows, key=lambda r: r[1][0])
        self.ok(what, worst[1][0] <= SLACK, f"{worst[0]}: {worst[1][1]} at {worst[1][2]}")
        self.worst = max(self.worst, worst[1][0])

    def one(self, mode):
        print("==", mode, flush=True)
        self.ok(f"{mode}: the handheld takes it", self.pad.mode(mode))
        time.sleep(2.5)
        self.pad.state()
        source, hide, _ = self.source()
        self.start(source, hide)
        self.until(lambda: self.running() or not self.alive(), 6)
        if not self.ok(f"{mode}: read with {WANT[mode][0]}", self.driver() == WANT[mode][0], self.driver()):
            return
        kernel = mode in FIRMWARE_TWIN
        partial = PARTIAL[1:] if kernel else PARTIAL
        self.watch, self.at, self.worst = Watch(self.sh, self.target), {}, 0
        self.trigger_max = int(re.search(r"000a.*?max (\d+)", self.sh(f"getevent -p {self.target}"))[1])

        # SDL learns how far a Switch Pro stick travels as it goes: until it has touched its edge once, 70 % reads as full.
        for s in (1, -1):
            for name in STICK:
                self.put(**{name: s})
        self.put()

        for name in STICK:
            self.check(f"{mode}: {name} part of the way", [
                (f"{name} {s * p:+.2f}", self.off(self.put(**{name: s * p}), **{name: s * p})) for p in partial for s in (1, -1)])
        if mode not in DIGITAL_TRIGGERS:
            for name in TRIGGER:
                self.check(f"{mode}: {name} part of the way", [
                    (f"{name} {p}", self.off(self.put(**{name: p}), **{name: p})) for p in partial])

        sweep = [self.put(lx=i / 10)["lx"] for i in range(-10, 11)]
        flat = 2 if kernel else 0  # steps the firmware's dead zone may swallow
        steps = [b - a for a, b in zip(sweep, sweep[1:])]
        self.ok(f"{mode}: a sweep never stalls or goes back", min(steps) >= 0 and sum(s <= 0.05 for s in steps) <= flat,
                [round(v, 2) for v in sweep])

        for x, y in (("lx", "ly"), ("rx", "ry")):
            self.check(f"{mode}: {x[0]} stick diagonals", [
                (f"{sx * p:+.2f},{sy * p:+.2f}", self.off(self.put(**{x: sx * p, y: sy * p}), **{x: sx * p, y: sy * p}))
                for p in (0.35, 0.7, 1) for sx, sy in DIAGONALS])
        both = dict(lx=0.6, ly=-0.3, rx=-0.45, ry=0.8)
        if mode not in DIGITAL_TRIGGERS:
            both.update(lt=0.4, rt=0.7)
        # In two steps on the way in and out: a dozen changes in one report overflow a buffer in the firmware's
        # com.odin.mapping, mirror or no mirror. It crashes and takes every twin and the built-in pad with it.
        sticks = {k: v for k, v in both.items() if k in STICK}
        self.put(**sticks)
        self.check(f"{mode}: everything at once", [("all", self.off(self.put(BUTTONS["a"] | BUTTONS["rb"], **both), **both))])
        self.put(**sticks)
        self.put()
        # Around the d-pad without jumping from down to up, which no thumb does and the firmware's twin loses.
        for v, h in (("up", "right"), ("down", "right"), ("down", "left")):
            self.put(BUTTONS[v] | BUTTONS[h])
            got = tuple(self.at.get(HAT[d][0], 0) for d in (v, h))
            self.ok(f"{mode}: d-pad {v}+{h}", got == (HAT[v][1], HAT[h][1]), got)
        self.put()
        self.put(BUTTONS["up"] | BUTTONS["left"])
        got = (self.at.get(0x11, 0), self.at.get(0x10, 0))
        self.ok(f"{mode}: d-pad up+left", got == (-1, -1), got)
        self.check(f"{mode}: all back at rest", [("rest", self.off(self.put()))])
        self.ok(f"{mode}: d-pad back at rest", self.at.get(0x10, 0) == self.at.get(0x11, 0) == 0)
        print(f"       worst error {self.worst * 100:.1f} %")
        self.watch.close()
        self.stop()


if __name__ == "__main__":
    if len(sys.argv) < 2:
        raise SystemExit(__doc__)
    check = AnalogCheck(sys.argv[1])
    check.setup()
    try:
        for name in sys.argv[2:] or WANT:
            check.one(name)
    finally:
        check.teardown()
    print(f"{check.passed} passed, {len(check.failed)} failed")
    sys.exit(bool(check.failed))
