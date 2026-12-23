#!/usr/bin/env python3
"""Drive the Pico test pad over WiFi.

  pad.py status                     is it there, is USB up, last rumble it received
  pad.py press a [ms]               press and release (several at once: a+lb)
  pad.py state lx=-32768 rt=255 a   leave the controls like this; with nothing, all at rest
  pad.py unplug | plug              leave and rejoin the USB bus
  pad.py mode ps5                   become another controller, and wait until USB is up again
  pad.py pair                       over Bluetooth: forget the host and be visible to a new one
  pad.py bootsel                    restart as a drive, ready for new firmware

Modes: xbox360 (at power-up) xboxone ps3 ps4 ps5 switch switchpro generic
Over Bluetooth: xboxonebt ps4bt ps5bt switchprobt; `usb=pairing` means it waits to be paired
Buttons go by position: a is the bottom one on every controller. `extra` is Capture or the touchpad.

PICO_PAD_IP skips the search. Anyone on the network can send these orders: it is a test tool.
"""
import os
import socket
import sys
import time

PORT = 36028
BUTTONS = dict(up=0x1, down=0x2, left=0x4, right=0x8, start=0x10, back=0x20, l3=0x40, r3=0x80,
               lb=0x100, rb=0x200, guide=0x400, extra=0x800, a=0x1000, b=0x2000, x=0x4000, y=0x8000)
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

    def state(self, buttons=0, **axes):
        return self.order("state %x " % buttons + " ".join(str(axes.get(a, 0)) for a in AXES))

    def press(self, buttons, ms=100):
        self.state(buttons)
        time.sleep(ms / 1000)
        return self.state()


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
        if name not in BUTTONS:
            raise SystemExit(f"Unknown button {name}. There are: {' '.join(BUTTONS)}")
        value |= BUTTONS[name]
    return value


def main(argv):
    if not argv or argv[0] not in ("status", "press", "state", "unplug", "plug", "mode", "pair", "bootsel"):
        raise SystemExit(__doc__)
    order, args = argv[0], argv[1:]
    if order == "press" and not args:
        raise SystemExit("press needs a button")
    if order == "mode" and len(args) != 1:
        raise SystemExit("mode needs a name")
    pad = Pad()
    if order == "press":
        answer = pad.press(parse_buttons(args[0]), int(args[1]) if len(args) > 1 else 100)
    elif order == "state":
        buttons, axes = 0, {}
        for arg in args:
            name, eq, value = arg.partition("=")
            if eq and name in AXES:
                axes[name] = int(value)
            else:
                buttons |= parse_buttons(arg)
        answer = pad.state(buttons, **axes)
    elif order == "mode":
        if not pad.mode(args[0]):
            print("The host did not take it")
        answer = pad.order("status")
    else:
        answer = pad.order(order)
    print(pad.ip, " ".join(f"{k}={v}" for k, v in answer.items()))


if __name__ == "__main__":
    main(sys.argv[1:])
