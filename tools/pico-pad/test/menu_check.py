"""The quick menu of the installed app, opened from the Pico with Select + R1: the panel comes up, stays while
it is answered, and hands the pad back as it is when it closes.

  python tools/pico-pad/test/menu_check.py <adb serial> [mode...]

The settings are copied first and put back at the end, as in app_check.py. The app writes into the handheld's
own pad, so everything pressed here lands on the tests' screen (guard.py).
"""
import re
import sys
import time

from app_check import PREFS, AppCheck
from odin_check import KEYS, STICK, Watch
from pad import BUTTONS, parse_buttons


class MenuCheck(AppCheck):
    def setup(self):
        super().setup()
        self.sh(f"am force-stop com.odininputmirror; sed -i '/name=\"quick_menu\"/d; s#</map>#<boolean name=\"quick_menu\" value=\"true\" /></map>#' {PREFS}; "
                "am start -n com.odininputmirror/.MainActivity > /dev/null 2>&1")
        time.sleep(4)

    def panel(self):
        return "Quick menu" in self.sh("dumpsys window windows | grep 'Window #'")

    def toggle(self, **axes):
        """Select + R1, held long enough, over whatever else is held."""
        self.pad.state(parse_buttons("back+rb"), **axes)
        time.sleep(1.1)
        self.pad.state(**axes)

    def one(self, mode):
        print("==", mode, flush=True)
        self.pad.order("unplug")
        self.pad.order(f"mode {mode}")
        self.until(lambda: not self.sh("pidof input_mirror"), 15)
        self.pad.order("plug")
        if not self.ok(f"{mode}: the app mirrors it", self.until(lambda: self.beat("rumble") not in ("", "off") and self.beat("input"), 20) is not None):
            return
        time.sleep(8)
        node = self.sh("for e in /sys/class/input/event*; do [ \"$(cat $e/device/id/vendor)$(cat $e/device/id/product)\" = 20200112 ] && echo ${e##*/}; done").split()[0]
        full = int(re.search(r"0000 .*?max (\d+)", self.sh(f"getevent -p /dev/input/{node} | grep -A1 'ABS'"))[1])
        watch = Watch(self.sh, f"/dev/input/{node}")
        self.ok(f"{mode}: no panel yet", not self.panel())

        self.toggle()
        self.ok(f"{mode}: select + r1 brings the panel", self.until(self.panel, 2) is not None)
        time.sleep(7)
        self.ok(f"{mode}: it is still there after seven seconds", self.panel())

        watch.take()
        # Up, on the first line, changes nothing; to a side it would move the brightness of the screen.
        self.pad.state(ly=32767, rt=200)
        time.sleep(0.4)
        got = watch.take()
        self.ok(f"{mode}: a stick and a trigger moved in the menu stay out of the game", got == [], got[:6])
        self.toggle(ly=32767, rt=200)
        self.ok(f"{mode}: select + r1 takes it away", self.until(lambda: not self.panel(), 2) is not None)
        time.sleep(0.3)
        got = watch.take()
        y = next((v for t, c, v in reversed(got) if (t, c) == (3, STICK["ly"])), 0)
        self.ok(f"{mode}: the game knows the stick is held", y <= -full * 0.97, got[-6:])
        self.ok(f"{mode}: and the trigger", any(t == 3 and c == 9 and v > 0 for t, c, v in got), got[-6:])
        self.ok(f"{mode}: and hears no select or r1", not [e for e in got if e[:2] in ((1, KEYS["back"]), (1, KEYS["rb"]))], got[-6:])
        self.pad.state()
        time.sleep(0.4)
        got = watch.take()
        self.ok(f"{mode}: let go, it comes back to the centre", any((t, c) == (3, STICK["ly"]) and abs(v) < full * 0.03 for t, c, v in got), got)
        self.pad.press(BUTTONS["x"])
        time.sleep(0.3)
        got = watch.take()
        self.ok(f"{mode}: and the pad works", (1, KEYS["x"], 1) in got and (1, KEYS["x"], 0) in got, got)
        watch.close()


if __name__ == "__main__":
    if len(sys.argv) < 2:
        raise SystemExit(__doc__)
    check = MenuCheck(sys.argv[1])
    try:
        check.setup()
        for name in sys.argv[2:] or ("xbox360", "ps5"):
            check.one(name)
    finally:
        check.teardown()
    print(f"{check.passed} passed, {len(check.failed)} failed")
    sys.exit(bool(check.failed))
