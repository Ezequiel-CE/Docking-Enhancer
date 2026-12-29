"""Docking Enhancer itself against the Pico: what its supervisor does as controllers come and go.

For each controller plugged in with the app open: one start (not two), read with the right driver, the
firmware's twin hidden even when it shows up after the start, rumble reaching the pad, a clean stop when it leaves. It presses no buttons, since the app writes into the
handheld's own pad and would drive whatever is on screen.

  python tools/pico-pad/test/app_check.py <adb serial> [mode...]

It turns auto-mirror on for the run. The app's settings are copied first to the file app.sh uses and
put back at the end; a copy left by a killed run is restored before anything else. Needs the handheld
docked (or a debug build with forced dock) and no other external pad.
"""
import re
import sys
import time

from extras_check import EXTRA_CODES
from odin_check import APP, NO_MOTORS, WANT, Check

PREFS = "/data/data/com.odininputmirror/shared_prefs/input_mirror.xml"
BACKUP = "/data/local/tmp/e2e-app-prefs.bak"
LOG = f"{APP}/input_mirror.log"
SETTLE = 14  # long enough for a second start to show: Android lists a pad's nodes over several ticks


class AppCheck(Check):
    def restore(self):
        self.sh(f"if [ -s {BACKUP} ]; then am force-stop com.odininputmirror; cat {BACKUP} > {PREFS} && rm -f {BACKUP}; fi")

    def setup(self):
        self.restore()
        self.pad.order("unplug")
        self.sh(f"am force-stop com.odininputmirror; cat {PREFS} > {BACKUP}; sed -i '/name=\"auto_mirror_enabled\"/d; "
                f"/name=\"manual_external_/d; s#</map>#<boolean name=\"auto_mirror_enabled\" value=\"true\" /></map>#' {PREFS}")
        self.sh("am start -n com.odininputmirror/.MainActivity > /dev/null 2>&1")
        self.pad.watch(self.serial)
        time.sleep(6)

    def teardown(self):
        self.restore()  # first: a stopped run raises on the next order
        self.pad.done()
        self.sh("am start -n com.odininputmirror/.MainActivity > /dev/null 2>&1")

    def beat(self, name):
        m = re.search(rf"^{name} (.*)$", self.sh(f"cat {APP}/input_mirror.heartbeat 2>/dev/null"), re.M)
        return m[1] if m else ""

    def one(self, mode):
        print("==", mode, flush=True)
        self.pad.order("unplug")
        self.pad.order(f"mode {mode}")
        ended = self.until(lambda: not self.sh("pidof input_mirror"), 15)
        self.ok(f"{mode}: no mirror without a pad", ended is not None)
        # A size, not a line count: the log is cut from the top when it grows.
        size = int(self.sh(f"stat -c %s {LOG}") or 0)
        self.pad.order("plug")
        took = self.until(lambda: self.beat("rumble") not in ("", "off") and self.beat("input"), 20)
        self.ok(f"{mode}: the app mirrors it", took is not None)
        time.sleep(SETTLE)
        log = self.sh(f"tail -c +{size + 1} {LOG}")
        starts = re.findall(r"=== \S+ (\S+) start (.*?) ===", log)
        print(f"       ready in {took or 20:.1f} s; " + " ; ".join(" ".join(s) for s in starts))
        self.ok(f"{mode}: one start", len(starts) == 1, len(starts))
        self.ok(f"{mode}: read with {WANT[mode][0]}", self.beat("input") == WANT[mode][0], self.beat("input"))
        # The handheld's own pad is 2020:0112. A twin is 2020:0111, as is the handheld's virtual mouse.
        seen = self.sh("for e in /sys/class/input/event*; do [ \"$(cat $e/device/id/vendor)$(cat $e/device/id/product)\" = 20200111 ] && "
                       "[ -e /dev/input/${e##*/} ] && ! grep -q Mouse $e/device/name && echo ${e##*/}; done")
        self.ok(f"{mode}: no twin left for the games", seen == "", seen)
        if mode == "8bitdobt":
            # The kernel reads it, so the daemon hears of L4 and R4 only from the app: a row for each, and one
            # that goes nowhere (target 3) while it has nothing to do.
            rows = self.sh(f"cat {APP}/input_mirror.config.json").replace(" ", "")
            for name, code in EXTRA_CODES["8bitdobt"].items():
                self.ok(f"{mode}: the app tells the daemon about {name}", f"[0,{code}," in rows)
        if mode not in NO_MOTORS:
            self.ok(f"{mode}: rumble available", self.beat("rumble") == "ok", self.beat("rumble"))
            self.sh(f"timeout 1 sh -c 'echo rumble test > {APP}/input_mirror.ctl'")
            self.ok(f"{mode}: rumble reaches the pad", self.until(lambda: any(self.rumble()[0]), 1) is not None)


if __name__ == "__main__":
    if len(sys.argv) < 2:
        raise SystemExit(__doc__)
    check = AppCheck(sys.argv[1])
    check.setup()
    try:
        for name in sys.argv[2:] or WANT:
            check.one(name)
    finally:
        check.teardown()
    print(f"{check.passed} passed, {len(check.failed)} failed")
    sys.exit(bool(check.failed))
