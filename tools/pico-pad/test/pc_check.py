#!/usr/bin/env python3
"""Check the pad end to end on Windows: orders go over WiFi, results are read back through XInput.

Plug the pad into this PC, with no other XInput pad. Not checked: guide, which opens the Game Bar.
"""
import ctypes
import os
import sys
import time

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), ".."))
from pad import BUTTONS, EXTRAS, Pad  # noqa: E402

xinput = ctypes.WinDLL("xinput1_4")


class Gamepad(ctypes.Structure):
    _fields_ = [("buttons", ctypes.c_ushort), ("lt", ctypes.c_ubyte), ("rt", ctypes.c_ubyte),
                ("lx", ctypes.c_short), ("ly", ctypes.c_short), ("rx", ctypes.c_short), ("ry", ctypes.c_short)]


class State(ctypes.Structure):
    _fields_ = [("packet", ctypes.c_uint), ("pad", Gamepad)]


class Vibration(ctypes.Structure):
    _fields_ = [("strong", ctypes.c_ushort), ("weak", ctypes.c_ushort)]


REST = (0,) * 7


def read():
    s = State()
    if xinput.XInputGetState(slot, ctypes.byref(s)) != 0:
        return None
    return tuple(getattr(s.pad, f) for f, _ in Gamepad._fields_)


def wait_for(expected, seconds=1.0):
    """The time it took, or None."""
    start = time.perf_counter()
    while time.perf_counter() - start < seconds:
        if read() == expected:
            return time.perf_counter() - start
        time.sleep(0.001)
    return None


passed = failed = 0


def check(name, ok):
    global passed, failed
    passed, failed = passed + bool(ok), failed + (not ok)
    if not ok:
        print("FAIL", name, "- now:", read())


slots = [i for i in range(4) if xinput.XInputGetState(i, ctypes.byref(State())) == 0]
if len(slots) != 1:
    raise SystemExit(f"Expected one XInput pad, found {len(slots)}")
slot = slots[0]
pad = Pad()

pad.state()
check("at rest", wait_for(REST) is not None)
for name, bit in BUTTONS.items():
    if name == "guide" or name in EXTRAS:  # an Xbox 360 pad has no extra buttons
        continue
    pad.state(bit)
    check(name, wait_for((bit,) + REST[1:]) is not None)
for i, axis in enumerate(("lt", "rt", "lx", "ly", "rx", "ry"), 1):
    for value in ((255, 1) if i < 3 else (32767, -32768, 1)):
        pad.state(**{axis: value})
        check(f"{axis}={value}", wait_for(REST[:i] + (value,) + REST[i + 1:]) is not None)
pad.state(BUTTONS["a"] | BUTTONS["lb"], lt=10, rt=20, lx=-1, ly=2, rx=-3, ry=4)
check("everything at once", wait_for((0x1100, 10, 20, -1, 2, -3, 4)) is not None)
pad.state()
check("back to rest", wait_for(REST) is not None)

times = []
for i in range(50):
    start = time.perf_counter()
    pad.state(BUTTONS["a"] if i % 2 == 0 else 0)
    if wait_for(((0x1000 if i % 2 == 0 else 0),) + REST[1:]) is not None:
        times.append((time.perf_counter() - start) * 1000)
check("50 fast changes", len(times) == 50)

before = int(pad.order("status")["orders"])
xinput.XInputSetState(slot, ctypes.byref(Vibration(0x8000, 0x4000)))
time.sleep(0.2)
answer = pad.order("status")
check(f"rumble arrives ({answer})", answer["rumble"] == "128,64" and int(answer["orders"]) > before)
xinput.XInputSetState(slot, ctypes.byref(Vibration(0, 0)))
time.sleep(0.2)
check("rumble stops", pad.order("status")["rumble"] == "0,0")

for held in (1.0, 0.1):
    pad.state(BUTTONS["b"])
    wait_for((0x2000,) + REST[1:])
    check("unplug", pad.order("unplug")["usb"] == "unplugged")
    time.sleep(held)
    if held == 1.0:
        check("gone from the PC", read() is None)
    pad.order("plug")
    time.sleep(0.3)
    check(f"back at rest after {held} s, with B held before", wait_for(REST, 8) is not None)
    check("ready", pad.order("status")["usb"] == "ready")
    pad.press(BUTTONS["x"], 50)
pad.state()

if times:
    times.sort()
    print(f"order to XInput: median {times[len(times) // 2]:.0f} ms, worst {times[-1]:.0f} ms")
print(f"{passed} passed, {failed} failed")
sys.exit(failed != 0)
