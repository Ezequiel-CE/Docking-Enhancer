"""The two extra buttons, L4 and R4, from the Pico through the mirror daemon, on the handheld.

As a DualSense Edge, which SDL reads, and as an 8BitDo Ultimate 2C, which the kernel reads: each button
does what its row of the table says and nothing without one; held, let go, together and with others; let
go by an unplug or a stop; and what "Find a button" hears from a button, from one the pad swallows and from
one it sends as a copy of another. Then as a shortcut, as the quick menu, and as what another button does.

  python tools/pico-pad/test/extras_check.py <adb serial> [mode...]

Same needs as odin_check.py, and like it stops the app: open it again afterwards. extras_test.py runs these
same steps on the PC against a stand-in.

Back, Home and Recent apps really run, so whatever is open gets them. Close app is only tapped, which must
close nothing: holding it would close what is in front. The panel itself is the app's, which is stopped here.
"""
import json
import sys
import time

from odin_check import KEYS, STICK, TMP, WANT, Check, Watch
from pad import parse_buttons

# The codes each pad's extras have in the daemon: SDL's paddles, or the kernel's own for the 8BitDo.
# Which of the 8BitDo's two is the left one comes from SDL's database, not from a real pad.
EDGE = dict(l4=0x2c6, r4=0x2c4, fnl=0x2c7, fnr=0x2c5)
EIGHTBITDO = dict(l4=0x132, r4=0x135)
EXTRA_CODES = {"ps5edge": EDGE, "ps5edgebt": EDGE, "8bitdobt": EIGHTBITDO, "8bitdo": EIGHTBITDO}
SIDES = dict(l4=0x132, r4=0x135)  # what the built-in pad calls them
MENU, BACK, HOME, RECENTS, MOUSE, CLOSE = range(1, 7)  # enum shortcut in config.h
SETTLE = 0.6  # a report over Bluetooth can take 0.4 s, and an event that should not come needs time to show


def down(*names):
    return sorted((1, KEYS[n], 1) for n in names)


def up(*names):
    return sorted((1, KEYS[n], 0) for n in names)


class ExtrasCheck(Check):
    watch, generation = None, 1  # setup() leaves table 1

    # ---- the handheld; extras_test.py puts its stand-in here ----

    def begin(self, mode):
        self.ok(f"{mode}: the handheld takes it", self.pad.mode(mode))
        time.sleep(2.5)
        self.pad.state()
        self.sh(f"rm -f {TMP}/capture")
        if not self.launch(mode):
            return False
        self.ok(f"{mode}: read with {WANT[mode][0]}", self.driver() == WANT[mode][0], self.driver())
        self.watch = Watch(self.sh, self.target)
        return True

    def launch(self, mode):
        source, hide, _ = self.source()
        self.start(source, hide, f"--capture-file {TMP}/capture --menu-file {TMP}/menu")
        self.until(lambda: self.running() or not self.alive(), 6)
        return self.ok(f"{mode}: the mirror starts", self.alive(), self.sh(f"tail -3 {TMP}/log"))

    def announced(self):
        line = next((l for l in self.heartbeat().splitlines() if l.startswith("extras")), "")
        return [int(c) for c in line.split()[1:]]

    def order(self, text):
        self.sh(f"timeout 1 sh -c 'echo {text} > {TMP}/ctl'")

    def bind(self, rows, **options):
        self.generation += 1
        config = dict(generation=self.generation, home_as_back=False, rumble=True, rumble_strength=100,
                      activation_buzz=False, mapping=dict(bindings=rows), **options)
        self.sh(f"echo '{json.dumps(config)}' > {TMP}/config.tmp; mv {TMP}/config.tmp {TMP}/config.json")
        self.order("reload")
        if self.until(lambda: f"generation {self.generation}" in self.heartbeat().splitlines(), 4) is None:
            self.ok("the daemon takes the new table", False)

    def hold(self, names="", seconds=0):
        """Hold exactly these, and the key events that followed."""
        self.watch.take()
        self.pad.state(parse_buttons(names) if names else 0)
        time.sleep(SETTLE + seconds)
        return [e for e in self.watch.take() if e[0] == 1]

    def find(self, names):
        """What a capture step writes for a press, and what reached the game meanwhile."""
        self.sh(f": > {TMP}/capture")
        self.order("capture button")
        time.sleep(0.3)
        events = self.hold(names) + self.hold()
        self.order("capture off")
        return self.sh(f"cat {TMP}/capture"), events

    def menu(self):
        """What the daemon told the app's panel since the menu opened."""
        lines = self.sh(f"cat {TMP}/menu 2>/dev/null").split("\n")
        return ["open" if l.startswith("open ") else l for l in lines if l]

    def keep_menu(self):
        """The app's panel is up: without this the daemon ends the menu after 1.5 s."""
        self.order("menu keep")

    def across_the_menu(self):
        """Left stick pushed and b pressed with the menu open, both still held as l4 closes it: where the
        game then has the stick (-1..1), and what it heard of b."""
        full = 32767
        self.hold("l4")
        self.keep_menu()
        self.hold()
        self.watch.take()
        self.pad.state(parse_buttons("b"), lx=full)
        time.sleep(SETTLE)
        inside = self.watch.take()
        self.pad.state(parse_buttons("b+l4"), lx=full)
        time.sleep(SETTLE)
        after = self.watch.take()
        x = next((v for t, code, v in reversed(after) if (t, code) == (3, STICK["lx"])), 0)
        self.pad.state()
        time.sleep(SETTLE)
        return round(x / full, 2), [e for e in inside if e[0] == 3], [e for e in after + self.watch.take() if e[:2] == (1, KEYS["b"])]

    def pointer(self):
        return self.sh("grep -c 'Docking Enhancer Mouse' /proc/bus/input/devices") != "0"

    def leave(self, how):
        """Unplug the pad or stop the mirror with L4 held; the key events it caused."""
        self.hold("l4")
        self.watch.take()
        if how == "unplug":
            self.pad.order("unplug")
            self.until(lambda: not self.alive(), 5)
        self.stop()
        time.sleep(0.5)
        events = [e for e in self.watch.take() if e[0] == 1]
        self.pad.order("plug")
        self.until(lambda: self.pad.order("status")["usb"] == "ready", 8)
        self.pad.state()
        time.sleep(2)
        if how == "unplug":
            self.launch("after the unplug")
        return events

    # ---- the steps ----

    def same(self, what, got, want):
        self.ok(what, sorted(got) == want, got)

    def one(self, mode):
        print("==", mode, flush=True)
        if not self.begin(mode):
            return
        codes, sdl = EXTRA_CODES[mode], WANT[mode][0].startswith("sdl")
        if sdl:
            missing = set(codes.values()) - set(self.announced())
            self.ok(f"{mode}: the daemon announces its extra buttons", not missing, sorted(missing))

        # "Nothing": the daemon keeps quiet by itself about SDL's extras, and needs a row for the kernel's.
        self.bind([] if sdl else [[0, c, 0, 3, 0, 0] for c in codes.values()])
        for name in codes:
            self.same(f"{mode}: {name} with nothing to do sends nothing", self.hold(name) + self.hold(), [])
        self.same(f"{mode}: l4 and r4 together, the same", self.hold("l4+r4") + self.hold(), [])
        self.same(f"{mode}: an ordinary button still works", self.hold("a"), down("a"))
        self.hold()

        table = [[0, codes["l4"], 0, 0, KEYS["a"], 0], [0, codes["r4"], 0, 0, KEYS["b"], 0]]
        self.bind(table)
        for name, does in (("l4", "a"), ("r4", "b")):
            self.same(f"{mode}: {name} presses {does}, only that", self.hold(name), down(does))
            self.same(f"{mode}: {name} lets go of it", self.hold(), up(does))
        self.same(f"{mode}: both at once", self.hold("l4+r4"), down("a", "b"))
        self.same(f"{mode}: l4 let go, r4 still held", self.hold("r4"), up("a"))
        self.same(f"{mode}: then r4", self.hold(), up("b"))
        self.same(f"{mode}: with lb held, lb first", self.hold("lb"), down("lb"))
        self.same(f"{mode}: with lb held, l4 adds a", self.hold("lb+l4"), down("a"))
        self.same(f"{mode}: with lb held, both let go", self.hold(), up("a", "lb"))
        self.same(f"{mode}: held for two seconds, one press", self.hold("l4", 2), down("a"))
        self.same(f"{mode}: and one release", self.hold(), up("a"))

        self.hold("a")
        self.same(f"{mode}: a held, l4 changes nothing", self.hold("a+l4"), [])
        self.same(f"{mode}: a let go, l4 keeps it down", self.hold("l4"), [])
        self.same(f"{mode}: l4 let go, now it is up", self.hold(), up("a"))

        # Pads that swallow the button, or send another in its place.
        self.same(f"{mode}: a mute l4 does nothing", self.hold("l4=none") + self.hold(), [])
        self.same(f"{mode}: an l4 that copies x arrives as x", self.hold("l4=x"), down("x"))
        self.same(f"{mode}: and is let go as x", self.hold(), up("x"))
        for names, want in (("l4", f"button {codes['l4']}"), ("r4", f"button {codes['r4']}"), ("l4=none", ""),
                            ("l4=x", f"button {KEYS['x']}")):
            heard, events = self.find(names)
            self.ok(f"{mode}: find a button, pressing {names}", heard == want, heard)
            self.same(f"{mode}: find a button, {names} stays out of the game", events, [])

        self.shortcuts(mode, codes)
        self.sides(mode, codes)
        self.bind(table)
        self.same(f"{mode}: unplugged with l4 held, a is let go", self.leave("unplug"), up("a"))
        self.bind(table)
        self.same(f"{mode}: works again after the replug", self.hold("l4") + self.hold(), sorted(down("a") + up("a")))
        self.same(f"{mode}: stopped with l4 held, a is let go", self.leave("stop"), up("a"))

    def shortcuts(self, mode, codes):
        def row(name, shortcut):
            return [0, codes[name], 0, 4, shortcut, 0]

        for shortcut, what in ((BACK, "Back"), (HOME, "Home"), (RECENTS, "Recent apps"), (CLOSE, "a tap of Close app")):
            self.bind([row("l4", shortcut)])
            self.same(f"{mode}: l4 as {what} sends the game nothing", self.hold("l4") + self.hold(), [])

        self.bind([row("l4", MOUSE)])
        self.ok(f"{mode}: no pointer before Mouse mode", not self.pointer())
        self.same(f"{mode}: l4 as Mouse mode sends the game nothing", self.hold("l4") + self.hold(), [])
        self.ok(f"{mode}: and turns it on", self.pointer())
        self.same(f"{mode}: again, nothing", self.hold("l4") + self.hold(), [])
        self.ok(f"{mode}: and turns it off", not self.pointer())

        self.bind([row("l4", MENU)])
        self.hold("a")
        self.same(f"{mode}: the menu opening lets go of a", self.hold("a+l4"), up("a"))
        self.keep_menu()
        self.hold()
        self.same(f"{mode}: with the menu open the game gets nothing", self.hold("b") + self.hold("x") + self.hold(), [])
        self.ok(f"{mode}: the menu gets it", self.menu()[:1] == ["open"] and self.menu()[-2:] == ["b 1", "b 0"], self.menu())
        self.same(f"{mode}: l4 again, nothing", self.hold("l4") + self.hold(), [])
        self.ok(f"{mode}: and the menu closes", self.menu()[-1:] == ["close"], self.menu())
        self.same(f"{mode}: the game has the pad back", self.hold("b") + self.hold(), sorted(down("b") + up("b")))

        x, inside, b = self.across_the_menu()
        self.same(f"{mode}: a stick moved in the menu stays out of the game", inside, [])
        self.ok(f"{mode}: the menu closing tells the game where the stick is", x >= 0.97, x)
        self.same(f"{mode}: a b held out of the menu stays out of the game", b, [])

        self.hold("l4")
        self.hold("", 6)
        self.ok(f"{mode}: a menu nobody shows closes by itself", self.menu()[-1:] == ["close"], self.menu())
        self.same(f"{mode}: and the pad comes back", self.hold("b") + self.hold(), sorted(down("b") + up("b")))

        for on in (True, False):
            self.sh(f": > {TMP}/menu")
            self.bind([], quick_menu=on, triggers=dict(menu=[KEYS["back"], KEYS["rb"]]))
            self.hold("back+rb", 0.5)
            self.keep_menu()
            self.hold()
            opened = self.menu()[:1] == ["open"]
            self.ok(f"{mode}: select + r1 {'opens' if on else 'does not open'} the menu", opened == on, self.menu())
            if opened:
                self.hold("back+rb", 0.5)
                self.hold()
                self.ok(f"{mode}: and closes it", self.menu()[-1:] == ["close"], self.menu())

    def sides(self, mode, codes):
        """An ordinary button, and the extra itself, as the console's own L4 and R4."""
        for name, code in SIDES.items():
            self.bind([[0, KEYS["x"], 0, 0, code, 0], [0, codes[name], 0, 0, code, 0]])
            for source in ("x", name):
                self.same(f"{mode}: {source} as {name}", self.hold(source), [(1, code, 1)])
                self.same(f"{mode}: {source} lets go of {name}", self.hold(), [(1, code, 0)])


def main():
    if len(sys.argv) < 2:
        raise SystemExit(__doc__)
    check = ExtrasCheck(sys.argv[1])
    check.setup()
    try:
        for mode in sys.argv[2:] or EXTRA_CODES:
            check.one(mode)
            check.stop()
            if check.watch:
                check.watch.close()
                check.watch = None
    finally:
        check.teardown()
    print(f"{check.passed} passed, {len(check.failed)} failed")
    sys.exit(bool(check.failed))


if __name__ == "__main__":
    main()
