"""The touchpad as a mouse, with a real USB pad: the Pico posing as a PS4 or PS5 controller.

One finger moves the pointer, two scroll, the click clicks, and nothing of it reaches the game. Turning the
option off or pulling the pad with the click held must still let go of it.

  python tools/pico-pad/test/touch_check.py <adb serial> [ps4] [ps5]

Same setup as odin_check.py: it force-stops the app.
"""
import sys
import time

from extras_check import ExtrasCheck
from odin_check import Watch
from pad import BUTTONS

BTN_LEFT, REL_X, REL_Y, REL_WHEEL = 0x110, 0, 1, 8


class TouchCheck(ExtrasCheck):
    def mouse(self):
        return self.sh("awk '/^N:/{n=/\"Docking Enhancer Mouse\"/} /^H:/&&n{if(match($0,/event[0-9]+/)) print substr($0,RSTART,RLENGTH)}' "
                       "/proc/bus/input/devices")

    def rel(self, events, code):
        return sum(v for t, c, v in events if (t, c) == (2, code))

    def during(self, act):
        """(what the pointer got, what the game got)"""
        self.pointer_watch.take()
        self.watch.take()
        act()
        time.sleep(0.4)
        return self.pointer_watch.take(), self.watch.take()

    def click(self, down):
        self.pad.state(BUTTONS["extra"] if down else 0)

    def turn(self, on):
        self.bind([], touchpad_mouse=on)
        node = None
        if on:
            self.until(self.mouse, 3)
            node = self.mouse()
            time.sleep(0.4)
            self.pointer_watch = Watch(self.sh, f"/dev/input/{node}")
        return node

    def away_from_the_edges(self):
        """A click on the status bar opens Android's own panel: take the pointer to a corner, then well inside."""
        for _ in range(4):
            self.pad.slide([(1700, 800)], [(200, 100)], 250)
        self.during(lambda: None)
        x = y = 0
        for _ in range(12):
            if x >= 300 and y >= 250:  # Android stretches this up to about three times
                break
            got, _ = self.during(lambda: self.pad.slide([(400, 300)], [(550 if x < 300 else 400, 420 if y < 250 else 300)], 250))
            x, y = x + self.rel(got, REL_X), y + self.rel(got, REL_Y)

    def one(self, mode):
        print("==", mode, flush=True)
        if not self.begin(mode):
            return
        self.turn(False)
        self.ok(f"{mode}: no mouse while the option is off", self.mouse() == "")
        self.ok(f"{mode}: the option brings the mouse", self.turn(True))

        for what, a, b, code, sign in (("right", (400, 400), (1100, 400), REL_X, 1), ("left", (1100, 400), (400, 400), REL_X, -1),
                                       ("down", (800, 200), (800, 700), REL_Y, 1), ("up", (800, 700), (800, 200), REL_Y, -1)):
            got, game = self.during(lambda: self.pad.slide([a], [b], 400))
            other = self.rel(got, REL_Y if code == REL_X else REL_X)
            self.ok(f"{mode}: a finger {what} moves the pointer {what}", self.rel(got, code) * sign > 50 and abs(other) < 20 and
                    not self.rel(got, REL_WHEEL), (self.rel(got, REL_X), self.rel(got, REL_Y), self.rel(got, REL_WHEEL)))
            self.ok(f"{mode}: and the game gets nothing", game == [], game)
        for what, y1, y2 in (("down", 200, 700), ("up", 700, 200)):
            got, game = self.during(lambda: self.pad.slide([(600, y1), (1200, y1)], [(600, y2), (1200, y2)], 400))
            wheel = self.rel(got, REL_WHEEL)
            self.ok(f"{mode}: two fingers {what} scroll", wheel != 0 and (wheel > 0) == (what == "down"), wheel)
            self.ok(f"{mode}: and the pointer stays", self.rel(got, REL_X) == self.rel(got, REL_Y) == 0)
        got, game = self.during(lambda: self.pad.state(touch=[(900, 400)]) and self.pad.state())
        self.ok(f"{mode}: resting a finger moves nothing", got == [], got)

        self.away_from_the_edges()
        got, game = self.during(lambda: self.click(True))
        self.ok(f"{mode}: the click presses the left button", (1, BTN_LEFT, 1) in got and game == [], (got, game))
        got, game = self.during(lambda: self.click(False))
        self.ok(f"{mode}: and lets go of it", (1, BTN_LEFT, 0) in got and game == [], (got, game))
        got, game = self.during(lambda: self.pad.press(BUTTONS["a"]))
        self.ok(f"{mode}: the buttons still reach the game", (1, 0x130, 1) in game and got == [], (got, game))

        for i in range(4):  # it used to be lost now and then
            self.during(lambda: self.click(True))
            got, _ = self.during(lambda: self.turn(False))
            self.ok(f"{mode}: turned off with the click held, it is let go ({i + 1})", (1, BTN_LEFT, 0) in got, got)
            self.click(False)
            self.pointer_watch.close()
            self.turn(True)
        self.during(lambda: self.click(True))
        got, _ = self.during(lambda: self.pad.order("unplug") and self.until(lambda: not self.alive(), 5))
        self.ok(f"{mode}: unplugged with the click held, it is let go", (1, BTN_LEFT, 0) in got, got)
        self.ok(f"{mode}: and no mouse is left", self.mouse() == "")
        self.pointer_watch.close()
        self.pad.order("plug")


if __name__ == "__main__":
    if len(sys.argv) < 2:
        raise SystemExit(__doc__)
    check = TouchCheck(sys.argv[1])
    try:
        check.setup()
        for name in sys.argv[2:] or ("ps4", "ps5"):
            check.one(name)
            check.stop()
            if check.watch:
                check.watch.close()
    finally:
        check.teardown()
    print(f"{check.passed} passed, {len(check.failed)} failed")
    sys.exit(bool(check.failed))
