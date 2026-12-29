#!/usr/bin/env python3
"""Drive the Pico test pad over WiFi.

  pad.py status                     is it there, is USB up, last rumble it received
  pad.py press a [ms]               press and release (several at once: a+lb)
  pad.py state lx=-32768 rt=255 a   leave the controls like this; with nothing, all at rest
  pad.py touch 960 540 [x2 y2]      leave one or two fingers on the touchpad; with nothing, lift them
  pad.py swipe x1 y1 x2 y2 [ms]     slide one finger
  pad.py scroll y1 y2 [ms]          slide two fingers up or down
  pad.py battery 15 [charging]      what PS4 and PS5 say they have left; or full, or auto (as at power-up)
  pad.py unplug | plug              leave and rejoin the USB bus
  pad.py mode ps5                   become another controller, and wait until USB is up again
  pad.py pair                       over Bluetooth: forget the host and be visible to a new one
  pad.py bootsel                    restart as a drive, ready for new firmware

Modes: xbox360 (at power-up) xboxone ps3 ps4 ps5 switch switchpro generic ps5edge 8bitdo
Over Bluetooth: xboxonebt ps4bt ps5bt switchprobt ps5edgebt 8bitdobt; `usb=pairing` means it waits to be paired
Buttons go by position: a is the bottom one on every controller. `extra` is Capture or the
touchpad's click. `l4` and `r4` are the paddles of ps5edge and the 8BitDo's buttons beside the bumpers;
`fnl` and `fnr` are ps5edge's function buttons. To fake a pad that swallows a button or copies another onto
it, say what it sends instead: `press l4=none`, `press l4=x`.
The touchpad goes from 0,0 to 1919,1079 (941 on PS4). The battery is sent in tenths, and a host shows five
more: 15 is read as 15 %, 20 as 25 %. Over Bluetooth, all this waits for the host to ask for long packets.

PICO_PAD_IP skips the search. Anyone on the network can send these orders: it is a test tool.
"""
import os
import socket
import sys
import time

PORT = 36028
BUTTONS = dict(up=0x1, down=0x2, left=0x4, right=0x8, start=0x10, back=0x20, l3=0x40, r3=0x80,
               lb=0x100, rb=0x200, guide=0x400, extra=0x800, a=0x1000, b=0x2000, x=0x4000, y=0x8000,
               l4=0x10000, r4=0x20000, fnl=0x40000, fnr=0x80000)
EXTRAS = ("extra", "l4", "r4", "fnl", "fnr")  # only some controllers have them
AXES = ("lt", "rt", "lx", "ly", "rx", "ry")


class Pad:
    def __init__(self, ip=None):
        # The pad ignores an order numbered before the last one; the clock keeps growing across runs.
        self.seq = int(time.time() * 1000) & 0xFFFFFFFF
        self.sock = None
        self.ip = ip or os.environ.get("PICO_PAD_IP") or self._find()
        self.sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)

    def _next(self):
        self.seq = (self.seq + 1) & 0xFFFFFFFF
        return self.seq

    def _find(self):
        # From every local address: a broadcast leaves by one interface only, and a VPN may own it.
        socks = []
        for addr in socket.gethostbyname_ex(socket.gethostname())[2]:
            s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
            s.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
            try:
                s.bind((addr, 0))
            except OSError:
                s.close()
                continue
            s.setblocking(False)
            socks.append(s)
        try:
            for _ in range(10):
                for s in socks:
                    try:
                        s.sendto(b"%d status" % self._next(), ("255.255.255.255", PORT))
                    except OSError:
                        pass
                time.sleep(0.2)
                for s in socks:
                    try:
                        data, (ip, _port) = s.recvfrom(256)
                    except OSError:
                        continue
                    if b" ok usb=" in data:
                        return ip
        finally:
            for s in socks:
                s.close()
        raise SystemExit("The pad does not answer on this network")

    def order(self, text):
        """Send until answered. Repeats keep their number, so the pad acts once."""
        seq = self._next()
        for _ in range(60):  # while it calls a host over Bluetooth, the radio can leave WiFi for seconds
            self.sock.sendto(f"{seq} {text}".encode(), (self.ip, PORT))
            deadline = time.monotonic() + 0.2
            while (left := deadline - time.monotonic()) > 0:
                self.sock.settimeout(left)
                try:
                    data, _ = self.sock.recvfrom(256)
                except OSError:
                    break
                number, _, rest = data.decode("ascii", "replace").partition(" ")
                if number == str(seq):
                    return dict(f.split("=") for f in rest.split()[1:])
                if rest == "error":
                    raise ValueError(f"The pad refused: {text}")
        raise SystemExit("The pad stopped answering")

    def state(self, buttons=0, touch=(), **axes):
        """`touch` is one or two (x, y)."""
        text = "state %x " % buttons + " ".join(str(axes.get(a, 0)) for a in AXES)
        if touch:
            text += "".join(" %d %d" % f for f in (list(touch) + [(-1, -1)])[:2])
        return self.order(text)

    def press(self, buttons, ms=100):
        self.state(buttons)
        time.sleep(ms / 1000)
        return self.state()

    def slide(self, start, end, ms=300):
        """Move the fingers in `start` to `end`, as fast as the network takes it, and lift them."""
        begin, part = time.monotonic(), 0
        while part < 1:
            part = min(1, (time.monotonic() - begin) * 1000 / ms)
            self.state(touch=[(round(a + (c - a) * part), round(b + (d - b) * part))
                              for (a, b), (c, d) in zip(start, end)])
            time.sleep(0.01)
        return self.state()

    def battery(self, percent, how="used"):
        return self.order(f"battery {percent // 10} {how}")

    def mode(self, name, seconds=10):
        """False when the host did not take the new controller."""
        self.order(f"mode {name}")
        deadline = time.monotonic() + seconds
        while time.monotonic() < deadline:
            if self.order("status")["usb"] == "ready":
                return True
            time.sleep(0.1)
        return False


def parse_buttons(names):
    value = 0
    for name in names.lower().split("+"):
        name, fakes, sent = name.partition("=")
        for known in (name, sent) if fakes else (name,):
            if known not in BUTTONS and not (fakes and known == "none"):
                raise SystemExit(f"Unknown button {known}. There are: {' '.join(BUTTONS)}")
        value |= BUTTONS.get(sent if fakes else name, 0)
    return value


def numbers(args, *counts):
    if len(args) not in counts:
        raise SystemExit(__doc__)
    try:
        return [int(a) for a in args]
    except ValueError:
        raise SystemExit(__doc__)


def pairs(values):
    return list(zip(values[::2], values[1::2]))


def run(pad, order, args):
    """One order of the command line; the pad's last answer."""
    if order == "press":
        if not args:
            raise SystemExit("press needs a button")
        return pad.press(parse_buttons(args[0]), int(args[1]) if len(args) > 1 else 100)
    if order == "state":
        buttons, axes, touch = 0, {}, ()
        for arg in args:
            name, eq, value = arg.partition("=")
            if eq and name in AXES:
                axes[name] = int(value)
            elif eq and name == "touch":
                touch = pairs(numbers(value.split(","), 2, 4))
            else:
                buttons |= parse_buttons(arg)
        return pad.state(buttons, touch, **axes)
    if order == "touch":
        return pad.state(touch=pairs(numbers(args, 0, 2, 4)))
    if order == "swipe":
        x1, y1, x2, y2, ms = (numbers(args, 4, 5) + [300])[:5]
        return pad.slide([(x1, y1)], [(x2, y2)], ms)
    if order == "scroll":
        y1, y2, ms = (numbers(args, 2, 3) + [300])[:3]
        return pad.slide([(600, y1), (1200, y1)], [(600, y2), (1200, y2)], ms)
    if order == "battery":
        if args == ["auto"]:
            return pad.order("battery auto")
        if args == ["full"]:
            return pad.battery(100, "full")
        how = args[1] if len(args) == 2 else "used"
        percent = numbers(args[:1], 1)[0]
        if len(args) > 2 or how not in ("used", "charging") or not 0 <= percent <= 100:
            raise SystemExit("battery needs 0 to 100, and charging or nothing after it; or full, or auto")
        return pad.battery(percent, how)
    if order == "mode":
        if len(args) != 1:
            raise SystemExit("mode needs a name")
        if not pad.mode(args[0]):
            print("The host did not take it")
        return pad.order("status")
    return pad.order(order)


ORDERS = ("status", "press", "state", "touch", "swipe", "scroll", "battery", "unplug", "plug", "mode", "pair", "bootsel")


def main(argv):
    if not argv or argv[0] not in ORDERS:
        raise SystemExit(__doc__)
    pad = Pad()
    answer = run(pad, argv[0], argv[1:])
    print(pad.ip, " ".join(f"{k}={v}" for k, v in answer.items()))


if __name__ == "__main__":
    main(sys.argv[1:])
