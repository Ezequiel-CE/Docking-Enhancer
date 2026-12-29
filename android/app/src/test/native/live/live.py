#!/usr/bin/env python3
"""The real daemon, with the address checker on, against real evdev devices of this Linux machine.

What it must always give back, however it ends: every node, the pad's grab, and a target with nothing
held. Needs root, /dev/uinput and evdev (`modprobe evdev uinput`; WSL's kernel has both).
Run it with run.sh, or one test with `run.sh kill`."""
import array, fcntl, json, os, random, resource, shlex, shutil, signal, struct, subprocess, sys, tempfile, time

BIN = sys.argv[1]
EV_SYN, EV_KEY, EV_ABS = 0, 1, 3
A, B, SELECT, START, MODE = 0x130, 0x131, 0x13A, 0x13B, 0x13C
KEYS = [0x130, 0x131, 0x133, 0x134, 0x136, 0x137, SELECT, START, MODE, 0x13D, 0x13E]
# The Odin's own: two sticks, two triggers, the d-pad.
STICK = {0: (-32768, 32767), 1: (-32768, 32767), 2: (-32768, 32767), 5: (-32768, 32767), 9: (0, 32767), 10: (0, 32767),
         16: (-1, 1), 17: (-1, 1)}


def ioc(way, kind, number, size):
    return way << 30 | size << 16 | ord(kind) << 8 | number


def wait(what, seconds=5.0):
    end = time.time() + seconds
    while time.time() < end:
        if what():
            return True
        time.sleep(0.005)
    return bool(what())


class Pad:
    """A device of the kernel's, made through uinput."""

    def __init__(self, name, vendor, product, axes=STICK):
        self.axes = axes
        self.fd = os.open("/dev/uinput", os.O_RDWR | os.O_NONBLOCK)
        for kind in (EV_KEY, EV_ABS):
            fcntl.ioctl(self.fd, ioc(1, "U", 100, 4), kind)
        for key in KEYS:
            fcntl.ioctl(self.fd, ioc(1, "U", 101, 4), key)
        for code, (low, high) in axes.items():
            fcntl.ioctl(self.fd, ioc(1, "U", 103, 4), code)
            fcntl.ioctl(self.fd, ioc(1, "U", 4, 28), struct.pack("<HxxIiiiii", code, 0, low, high, 0, 0, 0))
        fcntl.ioctl(self.fd, ioc(1, "U", 3, 92), struct.pack("<HHHH80sI", 3, vendor, product, 1, name.encode(), 0))
        fcntl.ioctl(self.fd, ioc(0, "U", 1, 0))
        text = array.array("b", [0] * 64)
        fcntl.ioctl(self.fd, ioc(2, "U", 44, 64), text)
        self.input = "/sys/devices/virtual/input/" + text.tobytes().split(b"\0")[0].decode()
        assert wait(lambda: any(e.startswith("event") for e in os.listdir(self.input)))
        self.node = "/dev/input/" + next(e for e in os.listdir(self.input) if e.startswith("event"))
        assert wait(lambda: os.path.exists(self.node))
        self.look = os.open(self.node, os.O_RDWR | os.O_NONBLOCK)

    def send(self, *events):
        data = b"".join(struct.pack("<qqHHi", 0, 0, *e) for e in events) + struct.pack("<qqHHi", 0, 0, 0, 0, 0)
        os.write(self.fd, data)

    def down(self):
        bits = array.array("B", [0] * 96)
        fcntl.ioctl(self.look, ioc(2, "E", 0x18, 96), bits)
        return {i for i in range(768) if bits[i // 8] >> (i % 8) & 1}

    def at(self, code):
        info = array.array("i", [0] * 6)
        fcntl.ioctl(self.look, ioc(2, "E", 0x40 + code, 24), info)
        return info[0]

    def grabbed(self):
        """Whether somebody else has it."""
        try:
            fcntl.ioctl(self.look, ioc(1, "E", 0x90, 4), 1)
        except OSError:
            return True
        fcntl.ioctl(self.look, ioc(1, "E", 0x90, 4), 0)
        return False

    def unplug(self):
        if self.fd is not None:
            fcntl.ioctl(self.fd, ioc(0, "U", 2, 0))
            os.close(self.fd)
            os.close(self.look)
            self.fd = None
            # The daemon's own copy of a node is not the kernel's to delete here, as it is ueventd's there.
            if os.path.exists(self.node):
                os.unlink(self.node)


class Bench:
    """A handheld: its own pad, a real one, the firmware's copy of that, and the app's directory."""

    def __init__(self, axes=STICK):
        self.dir = tempfile.mkdtemp(prefix="live")
        self.target = Pad("Built-in", 0x2020, 0x0112)
        self.pad = Pad("Test pad", 0x1234, 0x5678, axes)
        # Another name than the pad's: beside a copy of the same name the pad's own node is rightly left out.
        self.twin = Pad("Test pad copy", 0x2020, 0x0111)
        self.pads = [self.target, self.pad, self.twin]
        self.state = self.dir
        self.proc = None
        self.tools = os.path.join(self.dir, "tools")
        os.mkdir(self.tools)
        for tool in ("settings", "input", "dumpsys", "am", "cmd"):
            self.tool(tool, "echo null")
        os.mkfifo(self.path("fifo"))
        self.sdl = None
        self.config()

    def path(self, name):
        return os.path.join(self.dir, name)

    def tool(self, name, script):
        with open(os.path.join(self.tools, name), "w") as f:
            f.write("#!/bin/sh\n%s\n" % script)
        os.chmod(f.name, 0o755)

    def config(self, generation=1, **options):
        with open(self.path("config.tmp"), "w") as f:
            json.dump({"generation": generation, "activation_buzz": False, "rumble": False, **options}, f)
        os.rename(f.name, self.path("config"))

    def start(self, limit=None, wait_running=True, watched=False):
        states = ["--hidden-state-file", os.path.join(self.state, "hidden"), "--rumble-state-file",
                  os.path.join(self.state, "rumble"), "--usb-state-file", os.path.join(self.state, "usb")]
        self.heal_args = [BIN, "--heal"] + states
        args = [BIN, self.pad.node, self.target.node, "--input-driver", "kernel", "--hide-node", self.twin.node,
                "--hide-node", self.pad.node, "--config-file", self.path("config"), "--control-fifo", self.path("fifo"),
                "--capture-file", self.path("capture"), "--menu-file", self.path("menu"), "--pid-file", self.path("pid"),
                "--heartbeat-file", self.path("beat")] + states
        self.env = dict(os.environ, PATH=self.tools + ":" + os.environ["PATH"])
        if self.sdl is not None:
            args[1] = "sdl:/dev/hidraw0#0"
            args[args.index("--input-driver") + 1] = "auto"
            del args[args.index(self.pad.node) - 1:args.index(self.pad.node) + 1]
            self.env.update(LIVE_SDL_FIFO=self.path("sdl"), LIVE_SDL_NODES=" ".join(self.sdl_nodes))
        self.log = open(self.path("log"), "ab")
        if watched:  # the launch script of RootMirrorProcessRepository, which heals a mirror that was killed
            args = ["sh", "-c", '"$@"; [ $? -gt 128 ] && %s; :' % shlex.join(self.heal_args), "sh"] + args
        self.proc = subprocess.Popen(args, env=self.env, stdin=subprocess.DEVNULL, stdout=self.log, stderr=self.log,
                                     preexec_fn=limit)
        if wait_running:
            assert wait(self.running), "it did not start:\n" + self.said()

    def republish(self):
        """SDL reads the pad, and the firmware has deleted its nodes: only its service, which opened them before,
        still reads them (`pad.look`)."""
        self.touchpad = Pad("Test pad Touchpad", 0x1234, 0x5678)
        self.pads.append(self.touchpad)
        self.sdl_nodes = [self.pad.node, self.touchpad.node]
        for node in self.sdl_nodes:
            os.unlink(node)
        os.mkfifo(self.path("sdl"))
        self.sdl = os.open(self.path("sdl"), os.O_RDWR | os.O_NONBLOCK)

    def press(self, *events):
        """The pad sends this: the kernel reads it, and so does SDL."""
        self.pad.send(*events)
        os.write(self.sdl, b"".join(struct.pack("<qqHHi", 0, 0, *e) for e in events + ((0, 0, 0),)))

    def service_reads(self):
        got = []
        while True:
            try:
                data = os.read(self.pad.look, 24 * 64)
            except BlockingIOError:
                return got
            got += [e for e in struct.iter_unpack("<qqHHi", data) if e[2] != EV_SYN]

    def running(self):
        try:
            return "state running" in open(self.path("beat")).read() and (self.sdl is not None or self.pad.grabbed())
        except OSError:
            return False

    def said(self):
        return open(self.path("log"), errors="replace").read()[-3000:]

    def end(self, how=signal.SIGTERM):
        self.proc.send_signal(how)
        self.proc.wait(5)

    def heal(self):
        subprocess.run(self.heal_args, env=self.env, stdout=self.log, stderr=self.log, timeout=10, check=True)

    def tell(self, data):
        fd = os.open(self.path("fifo"), os.O_WRONLY | os.O_NONBLOCK)
        try:
            os.write(fd, data)
        except BlockingIOError:
            pass
        finally:
            os.close(fd)

    def all_is_given_back(self, twin=True):
        assert not self.pad.grabbed(), "the pad is still grabbed"
        assert os.path.exists(self.pad.node), "the pad is still hidden"
        assert not twin or os.path.exists(self.twin.node), "the twin is still hidden"
        for name in ("hidden", "rumble", "usb", "hidden.tmp"):
            assert not os.path.exists(os.path.join(self.state, name)), name + " is left behind"
        assert not [n for n in os.listdir("/dev") if n.startswith(".input_mirror")], "a staged node is left in /dev"
        self.nothing_is_held()

    def nothing_is_held(self):
        assert not self.target.down(), "held: %s" % [hex(k) for k in self.target.down()]
        for code in STICK:
            assert abs(self.target.at(code)) <= 1, "axis %d is at %d" % (code, self.target.at(code))

    def close(self):
        if self.proc is not None and self.proc.poll() is None:
            self.proc.kill()
            self.proc.wait()
        for pad in self.pads:
            pad.unplug()
        said = self.said() if self.proc is not None else ""
        if self.sdl is not None:
            os.close(self.sdl)
        shutil.rmtree(self.dir)
        assert "Sanitizer" not in said and "runtime error" not in said, said


def play_until(bench, done):
    while not done():
        bench.pad.send((EV_KEY, A, 0), (EV_ABS, 0, 0), (EV_ABS, 16, 0))
        hold(bench)
        time.sleep(0.001)


def cut(bench, how):
    """End it anywhere from its launch to a little after it plays, the pad being played all along."""
    began = time.time()
    if not hasattr(bench, "takes"):
        bench.start(wait_running=False)
        play_until(bench, lambda: bench.target.down() or time.time() > began + 5)
        bench.takes = time.time() - began
        bench.end()
    moment = random.random() * bench.takes * 1.4
    began = time.time()
    bench.start(wait_running=False)
    play_until(bench, lambda: time.time() > began + moment)
    bench.cut_playing = getattr(bench, "cut_playing", 0) + bool(bench.target.down())
    bench.end(how)
    bench.pad.send((EV_KEY, A, 0), (EV_ABS, 0, 0), (EV_ABS, 16, 0))


def hold(bench):
    bench.pad.send((EV_KEY, A, 1), (EV_ABS, 0, 30000), (EV_ABS, 16, 1))


# ---- the tests ----

def play(b):
    """It forwards, hides both nodes, and gives everything back."""
    b.start()
    assert wait(lambda: not os.path.exists(b.twin.node) and not os.path.exists(b.pad.node))
    hold(b)
    assert wait(lambda: A in b.target.down() and b.target.at(0) == 30000 and b.target.at(16) == 1)
    b.end()
    assert b.proc.returncode == 0
    b.all_is_given_back()


def stop(b):
    """TERM at any moment of a start."""
    for i in range(30):
        cut(b, signal.SIGTERM)
        # Before its handlers are up a TERM just ends it, with nothing done yet.
        assert b.proc.returncode in (0, -signal.SIGTERM), b.proc.returncode
        b.all_is_given_back()
    assert 0 < b.cut_playing < 30, b.cut_playing


def kill(b):
    """KILL at any moment, with a button held; then the heal the app runs."""
    for i in range(30):
        cut(b, signal.SIGKILL)
        b.heal()
        b.all_is_given_back()
    assert 0 < b.cut_playing < 30, b.cut_playing


def heal_killed(b):
    """The heal itself is killed; the next one finishes."""
    for i in range(15):
        b.start()
        assert wait(lambda: not os.path.exists(b.twin.node))
        b.end(signal.SIGKILL)
        healer = subprocess.Popen(b.heal_args, env=b.env, stdout=b.log, stderr=b.log)
        time.sleep(random.random() * 0.04)
        healer.kill()
        healer.wait()
        b.heal()
        assert os.path.exists(b.pad.node) and os.path.exists(b.twin.node)
        assert not os.path.exists(b.path("hidden"))
    for left in [n for n in os.listdir("/dev") if n.startswith(".input_mirror")]:
        os.unlink("/dev/" + left)
        print("      (a staged node was left in /dev: %s)" % left)


def watched_kill(b):
    """Killed while it plays: its launch script lets go of the buttons at once, with no app to ask for it."""
    slowest = 0
    for i in range(10):
        b.start(watched=True)
        hold(b)
        assert wait(lambda: A in b.target.down())
        b.pad.send((EV_KEY, A, 0), (EV_ABS, 0, 0), (EV_ABS, 16, 0))
        hold(b)
        os.kill(int(open(b.path("pid")).read()), signal.SIGKILL)
        began = time.time()
        assert wait(lambda: not b.target.down(), 2), "still held"
        slowest = max(slowest, time.time() - began)
        b.proc.wait(3)
        b.all_is_given_back()
        b.pad.send((EV_KEY, A, 0), (EV_ABS, 0, 0), (EV_ABS, 16, 0))
    print("      (let go after %.0f ms at most)" % (slowest * 1000))


def watcher_killed(b):
    """The script is killed first, then the mirror: the heal the app runs is still there."""
    b.start(watched=True)
    hold(b)
    assert wait(lambda: A in b.target.down())
    b.proc.kill()
    b.proc.wait(3)
    os.kill(int(open(b.path("pid")).read()), signal.SIGKILL)
    assert wait(lambda: not b.pad.grabbed())
    b.heal()
    b.all_is_given_back()


def heal_spares_the_new(b):
    """A heal that comes late, with the next mirror already playing or starting, takes nothing from it."""
    for i in range(20):
        b.start()
        b.end(signal.SIGKILL)
        b.start(wait_running=i % 2 == 0)
        if i % 2:
            time.sleep(random.random() * 0.15)
        else:
            hold(b)
            assert wait(lambda: A in b.target.down())
        b.heal()
        assert wait(b.running), b.said()
        if i % 2:
            hold(b)
        assert wait(lambda: A in b.target.down()), "the heal let go of the new mirror's button"
        time.sleep(0.05)
        assert A in b.target.down() and b.target.at(0) == 30000
        assert not os.path.exists(b.twin.node) and not os.path.exists(b.pad.node), "the heal showed a pad again"
        assert os.path.exists(b.path("hidden")), "the heal took the new mirror's record"
        b.end()
        b.all_is_given_back()
        b.pad.send((EV_KEY, A, 0), (EV_ABS, 0, 0), (EV_ABS, 16, 0))


def flood(b):
    """Far more events than it can read: what is lost is asked for again."""
    b.start()
    b.proc.send_signal(signal.SIGSTOP)
    for i in range(20000):
        b.pad.send((EV_ABS, 0, i % 2 * 100 + i), (EV_KEY, KEYS[i % 6], i // 6 % 2))
        if i == 10000:
            b.proc.send_signal(signal.SIGCONT)
    b.pad.send((EV_KEY, B, 1), (EV_ABS, 0, -12345))
    assert wait(lambda: b.target.down() == b.pad.down() and b.target.at(0) == -12345), (b.target.down(), b.pad.down(), b.target.at(0))
    assert "events dropped" in b.said()
    b.end()
    b.all_is_given_back()


def unplug(b):
    """The pad leaves with everything held."""
    b.start()
    hold(b)
    assert wait(lambda: A in b.target.down())
    b.pad.unplug()
    b.proc.wait(3)
    b.nothing_is_held()
    assert os.path.exists(b.twin.node) and not os.path.exists(b.path("hidden"))
    assert not os.path.exists(b.path("pid")) and not os.path.exists(b.path("beat"))


def target_gone(b):
    """The handheld's own pad leaves: the daemon must not go on holding the other."""
    b.start()
    b.target.unplug()
    hold(b)
    b.proc.wait(3)
    assert not b.pad.grabbed() and os.path.exists(b.pad.node) and os.path.exists(b.twin.node)


def twins(b):
    """Two identical pads: the other one is left alone."""
    other = Pad("Test pad", 0x1234, 0x5678)
    b.pads.append(other)
    b.start()
    assert wait(lambda: not os.path.exists(b.pad.node))
    assert not other.grabbed() and os.path.exists(other.node)
    other.send((EV_KEY, B, 1))
    time.sleep(0.1)
    assert not b.target.down()
    b.end()
    b.all_is_given_back()


def few_files(b):
    """Out of file descriptors at every point of a start."""
    for most in range(4, 24):
        b.start(limit=lambda: resource.setrlimit(resource.RLIMIT_NOFILE, (most, most)), wait_running=False)
        wait(lambda: b.proc.poll() is not None or b.running(), 1)
        if b.proc.poll() is None:
            b.end()
        b.all_is_given_back()


def full_storage(b):
    """No room for a record: nothing is hidden, and the pad still plays."""
    b.state = b.path("full")
    os.mkdir(b.state)
    subprocess.run(["mount", "-t", "tmpfs", "-o", "size=4k", "none", b.state], check=True)
    try:
        with open(os.path.join(b.state, "fill"), "wb", 0) as f:
            f.write(b"x" * 4096)
        b.start()
        hold(b)
        assert wait(lambda: A in b.target.down())
        assert os.path.exists(b.twin.node) and os.path.exists(b.pad.node)
        b.end(signal.SIGKILL)
        assert not b.pad.grabbed()
    finally:
        subprocess.run(["umount", b.state], check=True)


def hung_command(b):
    """An Android command that never ends, and the daemon killed meanwhile."""
    b.tool("input", "touch '%s'; exec sleep 3" % b.path("ran"))
    b.config(home_as_back=True)
    b.start()
    b.pad.send((EV_KEY, MODE, 1))
    time.sleep(0.05)
    b.pad.send((EV_KEY, MODE, 0))
    assert wait(lambda: os.path.exists(b.path("ran")))
    hold(b)
    assert wait(lambda: A in b.target.down())  # and it does not hold up the pad
    b.end(signal.SIGKILL)
    assert not b.pad.grabbed()


def noise(b):
    """Garbage on the fifo and in the config, and signals, while it plays."""
    b.start()
    for i in range(300):
        what = random.randrange(5)
        if what == 0:
            b.tell(os.urandom(random.randrange(1, 3000)))
        elif what == 1:
            with open(b.path("config"), "wb") as f:
                f.write(os.urandom(random.randrange(9000)))
            b.tell(b"reload\n")
        elif what == 2:
            b.tell(b"hide /dev/input/event%d\nhide /dev/input/event../../null\nhide %s\n" % (random.randrange(99), b"a" * 90))
        elif what == 3:
            b.proc.send_signal(random.choice([signal.SIGSTOP, signal.SIGWINCH, signal.SIGCHLD]))
            b.proc.send_signal(signal.SIGCONT)
        b.pad.send((EV_KEY, random.choice(KEYS), i % 2), (EV_ABS, 0, random.randrange(-32768, 32767)))
    assert b.proc.poll() is None, b.said()
    b.config(generation=99)
    b.tell(b"\nreload\ncapture off\nmenu close\n")
    assert wait(lambda: "generation 99" in open(b.path("beat")).read() or "99" in open(b.path("beat")).read())
    b.pad.send(*[(EV_KEY, k, 0) for k in KEYS], (EV_ABS, 0, 0))
    b.pad.send((EV_KEY, B, 1))
    assert wait(lambda: b.target.down() == {B})
    b.end()
    b.all_is_given_back()


def liar(b):
    """Axes with no travel, or all there is."""
    b.pad.unplug()
    b.pad = Pad("Test pad", 0x1234, 0x5678, {0: (-2 ** 31, 2 ** 31 - 1), 1: (0, 0), 2: (2 ** 31 - 2, 2 ** 31 - 1), 5: (-5, -1), 16: (0, 2 ** 31 - 1)})
    b.pads.append(b.pad)
    b.config(virtual_mouse=True, quick_menu=True)
    b.start()
    for i in range(500):
        b.pad.send((EV_ABS, random.choice([0, 1, 2, 5, 16]), random.choice([-2 ** 31, -1, 0, 1, 2 ** 31 - 1])))
    b.pad.send((EV_KEY, A, 1))
    assert wait(lambda: A in b.target.down())
    b.end()
    assert b.proc.returncode == 0, b.said()
    assert not b.target.down()


def long_run(b):
    """Settings changed over and over: no file, process or thread piles up."""
    def holding():
        proc = "/proc/%d/" % b.proc.pid
        return len(os.listdir(proc + "fd")), len(os.listdir(proc + "task"))

    b.start()
    before = None
    for i in range(1, 201):
        b.config(generation=i, home_as_back=True, rumble=i % 2 == 0, bindings=[[0, A, 0, 0, B, 0]] if i % 3 else [])
        b.tell(b"reload\ncapture stick\ncapture off\nmonitor on\nmonitor off\n")
        b.pad.send((EV_KEY, MODE, i % 2))
        if i % 20 == 0:
            assert wait(lambda: str(i) in open(b.path("beat")).read().split())
            before = before or holding()
    assert holding() == before, (before, holding())
    children = open("/proc/%d/task/%d/children" % (b.proc.pid, b.proc.pid)).read().split()
    assert len(children) < 5, children
    b.end()
    assert b.proc.returncode == 0, b.said()
    b.all_is_given_back()


def held_by_number(b):
    """SDL's pad, its nodes deleted by the firmware: the daemon keeps the firmware's service from reading them, and
    lets go of them however it ends."""
    b.republish()
    for how in [signal.SIGTERM, signal.SIGKILL] * 5:
        b.start()
        assert wait(lambda: b.pad.grabbed() and b.touchpad.grabbed(), 1), "not held:\n" + b.said()
        b.service_reads()
        b.press((EV_KEY, A, 1), (EV_ABS, 0, 30000))
        assert wait(lambda: A in b.target.down() and b.target.at(0) == 30000)
        assert not b.service_reads(), "the service still reads the pad"
        b.press((EV_KEY, A, 0), (EV_ABS, 0, 0))
        assert wait(lambda: not b.target.down())
        b.end(how)
        assert not b.pad.grabbed() and not b.touchpad.grabbed(), "still held"
        b.heal()
        b.pad.send((EV_KEY, B, 1), (EV_KEY, B, 0))
        assert len(b.service_reads()) == 2, "the service does not read the pad again"
        assert os.path.exists(b.twin.node)
        assert not [n for n in os.listdir("/dev") if n.startswith(".input_mirror")], "a node is left in /dev"
    b.start()
    assert wait(b.pad.grabbed, 1)
    b.pad.unplug()
    os.close(b.sdl)
    b.sdl = None
    b.proc.wait(3)
    assert not b.touchpad.grabbed()
    b.nothing_is_held()


def held_by_the_firmware(b):
    """The firmware's service has the pad for itself: the daemon plays on without it, as soon as ever."""
    b.republish()
    took = []
    for theirs in (0, 1):
        if theirs:
            fcntl.ioctl(b.pad.look, ioc(1, "E", 0x90, 4), 1)
        began = time.time()
        b.start()
        took.append(time.time() - began)
        b.service_reads()
        b.press((EV_KEY, A, 1))
        assert wait(lambda: A in b.target.down())
        if theirs:
            assert b.service_reads(), "the service lost its pad"
        b.press((EV_KEY, A, 0))
        assert wait(lambda: not b.target.down())
        b.end()
        assert b.proc.returncode == 0
    assert took[1] < took[0] + 0.1, took


def held_once_let_go(b):
    """A control held as the mirror starts: the service has to read its release, or the firmware's copy of the pad
    would come back with it down."""
    b.republish()
    for held, rest in (((EV_KEY, A, 1), (EV_KEY, A, 0)), ((EV_ABS, 16, -1), (EV_ABS, 16, 0)), ((EV_ABS, 0, 32000), (EV_ABS, 0, 90)),
                       ((EV_ABS, 9, 32767), (EV_ABS, 9, 0))):
        b.press(held)
        b.start()
        time.sleep(0.4)
        assert not b.pad.grabbed(), "taken with %s held" % (held,)
        b.service_reads()
        b.press(rest)
        assert wait(b.pad.grabbed, 1), "never taken"
        assert [e[2:] for e in b.service_reads()] == [rest], "the service missed the release"
        b.end()


TESTS = [play, stop, kill, heal_killed, watched_kill, watcher_killed, heal_spares_the_new, flood, unplug, held_by_number, held_by_the_firmware, held_once_let_go, target_gone, twins, few_files, full_storage, hung_command, noise, liar, long_run]


def main():
    if os.geteuid() != 0 or not os.path.exists("/dev/uinput"):
        print("needs root and /dev/uinput")
        return 2
    only = sys.argv[2:]
    failed = 0
    for test in TESTS:
        if only and test.__name__ not in only:
            continue
        random.seed(7)
        began, bench, why = time.time(), None, None
        try:
            bench = Bench()
            test(bench)
        except Exception as e:
            why = "%s: %s" % (type(e).__name__, e)
            if bench is not None and bench.proc is not None:
                why += "\n" + bench.said()
        finally:
            try:
                if bench is not None:
                    bench.close()
            except Exception as e:
                why = why or str(e)
        print("%s %s (%.1f s): %s" % ("FAIL" if why else "ok  ", test.__name__, time.time() - began, why or test.__doc__), flush=True)
        failed += why is not None
    return 1 if failed else 0


sys.exit(main())
