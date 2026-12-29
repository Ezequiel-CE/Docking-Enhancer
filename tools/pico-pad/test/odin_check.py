"""The mirror daemon against the Pico, on the handheld: every controller, over a real USB port or Bluetooth.

The Pico hangs from the handheld's dock and changes controller over WiFi; this runs the installed
daemon by hand onto a virtual copy of the built-in pad, and watches both ends. For each controller:
what the scan lists, the driver that reads it, every control's code, rest at start and stop, rumble
reaching the pad and ending with the mirror, an unplug, and a replug.

  python tools/pico-pad/test/odin_check.py <adb serial> [mode...]

The ones ending in bt must have been paired with the handheld by hand, once each (pad.py mode ps4bt).
It force-stops the app (its supervisor would take the pad); open it again afterwards. Needs su on the
handheld and .claude/skills/mirror-e2e's vgamepad already pushed.
"""
import os
import re
import subprocess
import sys
import threading
import time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
from guard import GuardedPad  # noqa: E402
from pad import BUTTONS, EXTRAS  # noqa: E402

TMP = "/data/local/tmp/pico-check"
APP = "/data/data/com.odininputmirror/files"
DAEMON = os.environ.get("E2E_DAEMON", f"{APP}/bin/input_mirror")  # a file on the handheld, to test a build not installed
LOW, HIGH = -32768, 32767
# The driver each one should be read with, and the name the scan should list (None: SDL has no driver
# for it, or for the PS3 one it is off on Linux, where the kernel's does everything).
WANT = dict(xbox360=("sdl xbox360", "Xbox 360 Controller"), xboxone=("sdl xboxone", "Xbox One S Controller"),
            ps3=("kernel", None), ps4=("sdl ps4", "PS4 Controller"), ps5=("sdl ps5", "DualSense Wireless Controller"),
            switch=("sdl switchpro", ""), switchpro=("sdl switchpro", "Nintendo Switch Pro Controller"),
            generic=("kernel", None), xboxonebt=("sdl xboxone", "Xbox One S Controller"),
            ps4bt=("sdl ps4", "PS4 Controller"), ps5bt=("sdl ps5", "DualSense Wireless Controller"),
            switchprobt=("sdl switchpro", "Nintendo Switch Pro Controller"),
            ps5edge=("sdl ps5", "DualSense Edge Wireless Controller"), ps5edgebt=("sdl ps5", "DualSense Edge Wireless Controller"),
            **{"8bitdobt": ("kernel", None), "8bitdo": ("kernel", None)})
NO_MOTORS = ("switch", "generic", "8bitdo", "8bitdobt")
KEYS = dict(a=0x130, b=0x131, x=0x133, y=0x134, lb=0x136, rb=0x137, back=0x13a, start=0x13b, guide=0x13c,
            l3=0x13d, r3=0x13e)
HAT = dict(up=(0x11, -1), down=(0x11, 1), left=(0x10, -1), right=(0x10, 1))
STICK = dict(lx=0x00, ly=0x01, rx=0x02, ry=0x05)  # the built-in pad has its right stick on Z/RZ
TRIGGER = dict(lt=0x0a, rt=0x09)


class Shell:
    """One root shell kept open: a new adb call for each command would take most of the run."""

    def __init__(self, serial):
        self.adb = ["adb", "-s", serial, "shell"]
        self.p = subprocess.Popen(self.adb + ["su"], stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                                  stderr=subprocess.DEVNULL)

    def __call__(self, command):
        self.p.stdin.write((command + "\necho; echo @@done\n").encode())
        self.p.stdin.flush()
        out = []
        while True:
            line = self.p.stdout.readline()
            if not line:
                raise RuntimeError("the handheld's shell closed")
            line = line.decode(errors="replace").rstrip("\r\n")
            if line == "@@done":
                return "\n".join(out).strip()
            out.append(line)


class Watch:
    """What a node receives, as (type, code, value)."""

    def __init__(self, sh, node):
        self.sh, self.events = sh, []
        self.p = subprocess.Popen(sh.adb + [f"su -c 'echo $$; exec getevent {node}'"], stdout=subprocess.PIPE)
        self.pid = int(self.p.stdout.readline())
        threading.Thread(target=self.read, daemon=True).start()
        time.sleep(0.6)

    def read(self):
        for line in self.p.stdout:
            f = line.split()
            if len(f) == 3 and len(f[2]) == 8:
                t, c, v = (int(x, 16) for x in f)
                if t:
                    self.events.append((t, c, v - (1 << 32) if v >> 31 else v))

    def take(self):
        got, self.events = self.events, []
        return got

    def close(self):
        # On the handheld too: left alone it outlives adb, and spins on a whole core once its node is gone.
        self.sh(f"kill {self.pid}")
        self.p.kill()


class Check:
    def __init__(self, serial):
        self.sh, self.pad, self.serial = Shell(serial), GuardedPad(), serial
        self.passed, self.failed = 0, []

    def ok(self, what, good, seen=""):
        if good:
            self.passed += 1
        else:
            self.failed.append(what)
        print(f"  {'ok  ' if good else 'FAIL'} {what}" + (f"  [{seen}]" if seen != "" and not good else ""), flush=True)
        return good

    def until(self, test, seconds):
        """Seconds it took, or None."""
        t = time.monotonic()
        while time.monotonic() - t < seconds:
            if test():
                return time.monotonic() - t
            time.sleep(0.05)
        return None

    def setup(self):
        self.sh("am force-stop com.odininputmirror; for p in $(pidof input_mirror); do kill $p; done; sleep 0.5")
        self.pad.watch(self.serial)
        self.pad.order("plug")
        self.sh(f"rm -rf {TMP}; mkdir -p {TMP}; cp {DAEMON} {TMP}/pico_mirror; chmod 755 {TMP}/pico_mirror; mkfifo {TMP}/dst.fifo {TMP}/ctl")
        self.sh(f"echo '{{ \"generation\": 1, \"home_as_back\": false, \"rumble\": true, \"rumble_strength\": 100, \"activation_buzz\": false, \"mapping\": {{ \"bindings\": [] }} }}' > {TMP}/config.json")
        self.sh(f"/data/local/tmp/vgamepad --name 'Pico Check Target' --vendor 0x2020 --product 0x0112 --layout odin --path-file {TMP}/dst.path < {TMP}/dst.fifo > /dev/null 2>&1 & exec 4> {TMP}/dst.fifo")
        self.until(lambda: self.sh(f"cat {TMP}/dst.path 2>/dev/null"), 3)
        self.target = self.sh(f"cat {TMP}/dst.path")
        print("target", self.target, "daemon", self.sh(f"md5sum {TMP}/pico_mirror").split()[0][:8])

    def teardown(self):
        self.stop()
        self.pad.done()
        self.sh("exec 4>&-; sleep 0.3")
        self.sh(f"rm -rf {TMP}")

    def start(self, source, hide, more=""):
        self.sh(f"rm -f {TMP}/pid {TMP}/heartbeat {TMP}/log; {TMP}/pico_mirror '{source}' {self.target} {hide} --pid-file {TMP}/pid "
                f"--heartbeat-file {TMP}/heartbeat --hidden-state-file {TMP}/hidden --usb-state-file {TMP}/usb "
                f"--rumble-state-file {TMP}/rumble --config-file {TMP}/config.json --control-fifo {TMP}/ctl {more} > {TMP}/log 2>&1 &")

    def alive(self):
        return self.sh(f"p=$(cat {TMP}/pid 2>/dev/null); [ -n \"$p\" ] && [ -d /proc/$p ] && echo yes") == "yes"

    def running(self):
        return "\nrumble ok" in "\n" + self.heartbeat() or "no_ff" in self.heartbeat().replace("-", "_")

    def heartbeat(self):
        return self.sh(f"cat {TMP}/heartbeat 2>/dev/null")

    def driver(self):
        m = re.search(r"^input (.*)$", self.heartbeat(), re.M)
        return m[1] if m else ""

    def stop(self):
        self.sh(f"p=$(cat {TMP}/pid 2>/dev/null); [ -n \"$p\" ] && kill $p 2>/dev/null")
        return self.until(lambda: not self.alive(), 5)

    def source(self):
        """(source, --hide-node, scan line) as the app would choose them, and the twin's node."""
        scan = self.sh(f"{TMP}/pico_mirror --scan 2>/dev/null").splitlines()
        line = next((l for l in scan if l.startswith("pad\t")), "")
        blocks = self.sh("cat /proc/bus/input/devices").split("\n\n")
        twin = next((re.search(r"event\d+", b)[0] for b in blocks if "Vendor=2020 Product=0111" in b and "Mouse" not in b), None)
        twin = f"/dev/input/{twin}" if twin else None
        usb = self.sh("for i in /sys/bus/usb/devices/*:*; do c=$(cat $i/bInterfaceClass)$(cat $i/bInterfaceSubClass)$(cat $i/bInterfaceProtocol); "
                      "case $c in ff5d01|ff47d0) basename $i;; esac; done")
        if line:
            return line.split("\t")[1], f"--hide-node {twin}" if twin else "", line
        if usb:
            return f"sdl:{usb}#0", f"--hide-node {twin}" if twin else "", "(libusb, not in the scan)"
        return twin, f"--hide-node {twin}", "(not in the scan)"

    def tap(self, watch, rest=0.12, **state):
        """Hold and let go, each once the one before showed: the radio delays some by more than a tap."""
        watch.take()
        self.pad.state(**state)
        self.slowest = max(self.slowest, self.until(lambda: watch.events, 1) or 1)
        time.sleep(0.12)
        held = len(watch.events)
        self.pad.state()
        self.slowest = max(self.slowest, self.until(lambda: len(watch.events) > held, 1) or 1)
        time.sleep(rest)
        return watch.take()

    def controls(self, watch, mode):
        self.slowest = 0
        rest = dict.fromkeys(("lx", "ly", "rx", "ry", "lt", "rt"), 0)
        # The kernel's drivers add the triggers' digital buttons and pass on an 8-bit stick's jitter.
        kernel = WANT[mode][0] == "kernel"
        for name, bit in BUTTONS.items():
            if name in EXTRAS[1:]:  # extras_check.py presses these
                continue
            slowest = self.slowest
            got = self.tap(watch, 0.4 if name == "guide" else 0.12, buttons=bit)  # SDL holds a guide press for 0.25 s
            want = [(1, KEYS[name], 1), (1, KEYS[name], 0)] if name in KEYS else \
                   [(3, HAT[name][0], HAT[name][1]), (3, HAT[name][0], 0)] if name in HAT else None
            if want is None:
                self.slowest = slowest  # a button nobody forwards
                print(f"       {name}: {got}")
            else:
                self.ok(f"{mode}: {name}", got == want, got)
        for table, ends in ((STICK, (HIGH, LOW)), (TRIGGER, (255,))):
            for name, code in table.items():
                for end in ends:
                    got = self.tap(watch, **{**rest, name: end})
                    if name[1] == "y":
                        end = -end  # the pad's own Y grows upward
                    if mode == "generic" and table is TRIGGER:  # its triggers are only buttons
                        key = 0x138 if name == "lt" else 0x139
                        self.ok(f"{mode}: {name}", (1, key, 1) in got and (1, key, 0) in got, got)
                        continue
                    values = [v for t, c, v in got if (t, c) == (3, code)]
                    peak = max(values, key=abs, default=0)
                    full = 32767 if table is STICK else self.trigger_max
                    self.ok(f"{mode}: {name} {'+' if end > 0 else '-'}",
                            values and abs(peak) >= full * 0.97 and (peak > 0) == (end > 0) and abs(values[-1]) <= full * 0.02
                            and (kernel or all((t, c) == (3, code) for t, c, _ in got)), got)

        print(f"       slowest event, from the order to the pad: {self.slowest * 1000:.0f} ms")

    def rumble(self):
        s = self.pad.order("status")
        return tuple(int(x) for x in s["rumble"].split(",")), int(s["orders"])

    def one(self, mode):
        print("==", mode, flush=True)
        self.ok(f"{mode}: the handheld takes it", self.pad.mode(mode))
        time.sleep(2.5)
        self.pad.state()
        source, hide, line = self.source()
        print("       scan:", line.replace("\t", " | "))
        name = WANT[mode][1]
        if name is not None:
            self.ok(f"{mode}: the scan lists it {name}".rstrip(), line.startswith("pad") and line.split("\t")[8].startswith(name), line)
        self.start(source, hide)
        took = self.until(lambda: self.running() or not self.alive(), 6)
        if not self.ok(f"{mode}: the mirror starts", self.alive(), self.sh(f"tail -3 {TMP}/log")):
            return
        print(f"       {source} ready in {took or 6:.1f} s")
        self.ok(f"{mode}: read with {WANT[mode][0]}", self.driver() == WANT[mode][0], self.driver())
        watch = Watch(self.sh, self.target)
        self.trigger_max = int(re.search(r"000a.*?max (\d+)", self.sh(f"getevent -p {self.target}"))[1])
        self.controls(watch, mode)

        # Rumble: the app's test order, then one cut short by the stop.
        on = None
        if mode not in NO_MOTORS:
            before = self.rumble()[1]
            self.sh(f"timeout 1 sh -c 'echo rumble test > {TMP}/ctl'")
            on = self.until(lambda: any(self.rumble()[0]), 1)
            self.ok(f"{mode}: rumble reaches the pad", on is not None, f"{self.rumble()} was {before}")
        if on is not None:
            off = self.until(lambda: not any(self.rumble()[0]), 2)
            self.ok(f"{mode}: rumble ends", off is not None, self.rumble())
            self.sh(f"timeout 1 sh -c 'echo rumble test > {TMP}/ctl'")
            self.until(lambda: any(self.rumble()[0]), 1)

        self.pad.state(buttons=BUTTONS["lb"], lx=HIGH, rt=255)
        time.sleep(0.2)
        watch.take()
        took = self.stop()
        time.sleep(0.3)
        got = watch.take()
        trigger = (1, 0x139, 0) if mode == "generic" else (3, 9, 0)
        self.ok(f"{mode}: the stop lets go of what was held", {(1, 0x136, 0), (3, 0, 0), trigger} <= set(got), got)
        self.ok(f"{mode}: stops in time", took is not None and took < 2.5, took)
        self.ok(f"{mode}: no rumble left after the stop", not any(self.rumble()[0]), self.rumble())
        self.ok(f"{mode}: nothing left hidden or claimed", self.sh(f"ls {TMP}/hidden {TMP}/usb 2>/dev/null") == "")
        self.pad.state()

        # Started with a button and a stick already held.
        time.sleep(1)
        source, hide, _ = self.source()
        self.pad.state(buttons=BUTTONS["rb"], ly=HIGH)
        self.start(source, hide)
        self.until(self.running, 6)
        time.sleep(0.5)
        watch.take()
        self.pad.state(buttons=BUTTONS["rb"] | BUTTONS["a"], ly=HIGH)
        time.sleep(0.15)
        self.pad.state()
        time.sleep(0.2)
        got = watch.take()
        self.ok(f"{mode}: started with controls held, all come back to rest", (1, 0x130, 0) in got and
                {c: v for t, c, v in got if t == 1}.get(0x137, 0) == 0 and {c: v for t, c, v in got if t == 3}.get(1, 0) in range(-700, 700), got)

        # Pulled out with a button down, and back.
        self.pad.state(buttons=BUTTONS["x"])
        time.sleep(0.15)
        watch.take()
        self.pad.order("unplug")
        took = self.until(lambda: not self.alive(), 5)
        self.ok(f"{mode}: unplugged, the mirror ends", took is not None)
        time.sleep(0.3)
        self.ok(f"{mode}: unplugged, lets go of the button", (1, 0x133, 0) in watch.take())
        self.ok(f"{mode}: unplugged, nothing left hidden", self.sh(f"ls {TMP}/hidden 2>/dev/null") == "")
        self.stop()
        self.pad.order("plug")
        self.until(lambda: self.pad.order("status")["usb"] == "ready", 8)
        time.sleep(2)
        source, hide, _ = self.source()
        self.start(source, hide)
        self.until(self.running, 6)
        watch.take()
        self.pad.press(BUTTONS["b"], 80)
        time.sleep(0.4)
        self.ok(f"{mode}: replugged, mirrors again", (1, 0x131, 1) in watch.take(), self.sh(f"tail -3 {TMP}/log"))
        self.stop()
        watch.close()


def main():
    if len(sys.argv) < 2:
        raise SystemExit(__doc__)
    check = Check(sys.argv[1])
    check.setup()
    try:
        for mode in sys.argv[2:] or WANT:
            check.one(mode)
    finally:
        check.teardown()
    print(f"{check.passed} passed, {len(check.failed)} failed")
    sys.exit(bool(check.failed))


if __name__ == "__main__":
    main()
