---
name: mirror-e2e
description: >
  End-to-end test suite for the Docking Enhancer mirror, run against synthetic controllers on a
  real handheld. Covers event forwarding, hiding and restoring the external pad, orphan recovery,
  the owner watchdog, and the refusal to unlink the wrong device. Use when changing input_mirror.c,
  the hide/restore or heal paths, the supervisor lifecycle, or before shipping a release — and
  whenever a robustness fix needs proof it works rather than proof it compiles.
---

# Mirror e2e suite

Unit tests cover the pure logic; this covers everything that only breaks on real hardware — evdev
grabs, `/dev/input` node lifetimes, SELinux labels, and a root daemon outliving its app. Those are
exactly the failures that leave a user with a **controller that no longer works**, so they deserve
proof, not inspection.

## Prerequisites

- The Odin connected over adb, **unlocked and awake**.
- The app installed (the suite copies and tests *its* daemon binary, not a fresh build, so what runs
  is what ships).
  The app extracts that binary only when a mirror starts, so right after installing a build with a
  new daemon the copy in its files dir is still the old one. Start a mirror once, or stage it by
  hand: `adb push android/app/src/main/assets/input_mirror/input_mirror /data/local/tmp/im_new` then
  `adb shell su -c "'cat /data/local/tmp/im_new > /data/data/com.odininputmirror/files/bin/input_mirror'"`.
- `ANDROID_NDK_HOME`, or an NDK under `%LOCALAPPDATA%\Android\Sdk\ndk` (the build script finds it).

No physical external controller is needed. That is the point of the harness.

## Running it

```powershell
.\.claude\skills\mirror-e2e\scripts\build-harness.ps1
adb shell sh /data/local/tmp/e2e.sh
```

The runner prints `PASS`/`FAIL` per assertion and exits non-zero if anything failed. It force-stops
the app first (its supervisor would otherwise fight the suite for the controllers) and cleans up
after itself. **Relaunch the app afterwards** if you want the mirror back.

From Git Bash, invoke adb through PowerShell — Git Bash mangles `/data/local/tmp/...` into a Windows
path.

## Nothing is pressed outside the tests' own screen

A virtual pad is a pad: Android sends its buttons to whatever is in front, and once that opened a game. So
every run first puts up `NeutralScreen` (`scripts/NeutralScreen.java`, run by `app_process`; nothing is
installed), a window that holds the focus and eats every key. If it loses the focus, an app other than this
one or the home screen comes to the front, or somebody touches the screen, the virtual pads (`guard.h`) and
the Pico (`tools/pico-pad/test/guard.py`) let go of everything and leave, and the run ends with `ABORT` or
`STOPPED`. A run that cannot put the screen in front does not start. New scripts must go through
`guard-lib.sh` or `guard.py`; the host tests are `tests/guard_test.sh` (root, uinput) and
`tools/pico-pad/test/guard_test.py`.

`E2E_DAEMON=<file on the handheld>` tests that daemon binary instead of the installed app's.

## What each test proves

| Test | Failure it would catch |
|---|---|
| T1 forwarding | Events dropped, reordered, or missing SYN framing — the mirror silently mangling input. Includes a 40-frame burst, which is what exercises the batched reads. |
| T2 hide/restore | The external pad not disappearing while mirroring, or worse, not coming back on a clean stop. |
| T3 orphan heal | A hard-killed daemon leaving a node hidden that `--heal` cannot recover. |
| T4 owner watchdog | A daemon outliving its app (uninstall, cleared data) and keeping the pad grabbed and hidden forever. |
| T5 identity refusal | The daemon unlinking an unrelated device after event numbers renumber. |
| T6 hot reload | A settings change silently not taking effect, a malformed config being adopted, or the daemon restarting to apply one — which would release the grab and flash the pad visible. |
| T7 capture | The mapping wizard seeing nothing, or worse, the controller still driving the game while the user maps it — pressing A to bind it would also press A in whatever is on screen. |
| T8 remap | A saved mapping not reaching the forwarding path, or a control the user skipped being changed anyway. |
| T9 axis→button | A trigger bound to a button slot firing on noise, or never releasing once past the threshold. |
| T10 button→axis | A button bound to a stick direction arriving at partial deflection, or sticking at full. |
| T11 capture expiry | A wizard that died mid-step leaving the pad permanently mute, with no way to revive it from the controller itself. |
| T12 virtual mouse | The pointer failing to appear on Select+R3, the pad still driving the game while the cursor is up, or — worst — a uinput pointer outliving the daemon with nothing left to destroy it. |
| T13 untwinned source | A pad the firmware did not republish (two pads connected) staying listed in games while it is mirrored, because the daemon refused to hide a node with its real vendor. |
| T14 twinned meanwhile | A pad listed twice after the mirror stops: the firmware twinned it while it was hidden, and the daemon brought its real node back next to the twin. |
| T15 Nintendo layout | The face-button swap ignoring the app's `--nintendo-layout`, so a handheld whose Nintendo mode the daemon does not know by id gets A and B the wrong way round. |
| T16 hide vendor | The daemon still trusting a fixed list of handheld vendors, so a new handheld's twins are never hidden — or hiding the built-in pad itself, which carries that same vendor. |
| T17 axis rescale | A pad read from its raw HID node (0..255 axes) reaching the target unscaled: buttons work, sticks and triggers look dead. |
| T18 layout bridge | An xpad or DualShock read from its own node (right stick on RX/RY, triggers on Z/RZ) reaching a HID-layout pad code for code: right stick dead, triggers driving the right stick. |
| T19 monitor | The live test view showing nothing, or the mirror going dead while it is open: `monitor on` must echo what reaches the target AND keep forwarding, and `monitor off` must stop the echo. |
| T20 game rumble | Game vibration not reaching the external pad, the handheld still vibrating (setting not switched), the sink classed as a gamepad, the user's `vibrate_input_devices` not given back exactly (clean stop, live toggle off, or `--heal` after SIGKILL), or a pad without force feedback stopping the mirror. Also the 150 ms activation buzz and its `activation_buzz` switch, and the user's strength (50% halves it, 0% is silence). |
| T21 SDL fallback | A pad SDL has no driver for (no hidraw, no USB interface) not starting, or starting late: `auto` and `sdl` must both fall back to the kernel path within the 3 s bound and forward as before. |
| T22 scan | `--scan` failing, or listing an evdev node or a firmware pad: the app builds its controller list from it. |
| T23 custom combos | The buttons the user chose for Back or mouse mode not taking effect live, or the old ones still firing. |
| T24 failed start | A daemon that failed to start leaving its pid and heartbeat behind, which the app reads as a running mirror. |
| T25 capture hand-over | A button held when the wizard opens staying pressed in the game, or one of two commands sent together being lost. |

## Real controllers, simulated: `pads.sh`

`vgamepad` makes uinput devices, which SDL never sees. `pads.sh` plugs in **whole HID devices** through
`/dev/uhid` instead (`vhid`): each has a hidraw node, the kernel binds its real driver (hid-sony for a
054c:09cc), the firmware twins it, and SDL opens it — the same path a pad on a USB cable takes. The
pads come from `profiles/*.hid`, recordings of real controllers in hid-recorder's line format plus the
feature replies their drivers ask for, and `T:` lines saying what each control must do.

```powershell
.\.claude\skills\mirror-e2e\scriptsuild-harness.ps1
adb shell sh /data/local/tmp/pads.sh            # every profile
adb shell sh /data/local/tmp/pads.sh generic    # one
```

For every profile: the scan name, the driver the mirror reads it with, the twin hidden while mirroring
and back after, the target at rest when the mirror starts, every control landing on the right target
code, a held control released on stop, a clean stop on unplug, a fast replug, and (with two profiles
or more) a mode switch. The target is `vgamepad --layout odin`, the built-in pad's layout and ranges.

**Unplug any real pad sharing a profile's name first** (a real GameSir in PS4 mode, for its profile):
the suite finds the firmware's twin by name. It parks the app like `e2e.sh`; relaunch it afterwards.

With the PS4 profile it goes on to what only that pad has: its battery in the heartbeat (through SDL and
through the kernel's driver), the touchpad's click kept from the game until it is assigned, and the
touchpad as a mouse — a finger laid down moves nothing, one points, two scroll, and no click stays pressed
when the option goes off or the pad is pulled out. No profile has paddles: SDL needs a real pad for those.

### The app itself: `app.sh`

`pads.sh` drives the daemon by hand; `app.sh` leaves the **app's supervisor** in charge and plugs the
same virtual pads in and out, as a user would: a pad plugged with the app open, the app opened with
pads already in (daemon stopped first, as after a reboot), a second pad with no favourite (must not
take the mirror over), the mirrored pad pulled out (the mirror moves to the one left), a fast
replug, a favourite among two pads, and the "disconnected" notice (only when no pad is left to mirror). Each start must reach `Running` within 30 s, once.

```powershell
adb shell sh /data/local/tmp/app.sh
```

**It changes the app's settings** (auto-mirror on, its own favourite). It copies
`shared_prefs/input_mirror.xml` to `/data/local/tmp/e2e-app-prefs.bak` first and writes it back at the
end, on failure too; a copy left by a killed run is restored by the next run before anything else.
Needs dock (or the forced-dock debug build) and no real external pad connected.

### Adding a controller

1. Plug the real pad in, with the mirror not reading it. Find its node:
   `adb shell "for h in /sys/class/hidraw/*; do echo \$h; grep HID_NAME \$h/device/uevent; done"`
2. Record it at rest: `adb shell su -c '/data/local/tmp/hidrec /dev/hidrawN 3' > pad.hid`.
3. Keep the `N:`, `I:`, `R:` and `F:` lines; replace any MAC or serial in the `F:` replies with a
   made-up one. Take the first `E:` report as `T: rest`.
4. Add `T: scan`, `T: driver` and one `T: set` per control (see the header of `pads.sh`; the
   profiles show the codes Android expects).

Xbox pads over USB are not HID and cannot be simulated this way: the Odin kernel has no dummy_hcd,
raw-gadget or USB/IP. They need a USB gadget on separate hardware.

`hidrec`'s descriptor parser has a host test: in WSL,
`cc -I scripts tests/hidrec_parse_test.c scripts/hidrec_parse.c -o /tmp/t && /tmp/t`.

## Measuring what the mirror costs

```
adb shell sh /data/local/tmp/latency.sh 300
```

Runs the shipped daemon between two synthetic pads and times a button press round trip. Timing lives
inside the injecting process because the source cannot be read while the daemon holds it grabbed, and
timing across two processes would mean correlating two clock domains.

It reports a **control** first — the same round trip with no daemon in between — because the raw
figure includes uinput, the input core and the harness's own wake-up. The mirror's real contribution
is the difference. Measured on an Odin 2 Portal, 300 samples: control median 21µs, mirrored median
59–61µs, so the daemon adds **roughly 0.04ms** (p95 ≈ 0.11ms). Well under a tenth of a percent of one
60Hz frame, against the 10–25ms a Bluetooth pad already spends on radio.

Treat that number as device-and-moment specific rather than a constant. An earlier run of this same
harness recorded ~0.09ms, and re-measuring the *older* daemon binary on the same device the same
afternoon gave ~0.05ms — so the gap was measurement conditions (thermal state, governor), not a code
change. Which is the point of the control run: compare the two figures **from the same session**, and
never a fresh mirrored figure against a remembered one.

Re-run it after touching the forwarding path. A regression there is invisible to every other test in
this suite, which only checks that events arrive, never how fast.

## Design rules

**The product is tested through its no-root path.** `su` appears in the runner only as *scaffolding*
— copying the binary out of the app's private dir, killing a daemon to stage an orphan, cleaning up.
The daemon itself is exercised the same way the app runs it. If a test ever needs root to make a
product behaviour work, that is a finding, not a fix.

**Assert on the filesystem and the framework, not on log lines.** A node is restored when
`/dev/input/eventN` is back *and* `dumpsys input` lists it — the second half is what catches a
missing SELinux label, which is invisible to `ls`.

## Device quirks this harness learned the hard way

- **The handheld hijacks foreign controllers.** Create a uinput gamepad with any vendor other than
  `0x2020` and the firmware republishes it as a `0x2020` twin and *deletes the original node*. A
  foreign-vendor pad therefore never keeps a `/dev` entry. This is the same mechanism behind the real
  external pad having no node of its own, and it is why T5's decoy is `--plain` (a non-controller the
  firmware ignores) instead of a foreign-vendor pad.
- **`getevent` labels `0x130` as `BTN_GAMEPAD`**, not `BTN_SOUTH`/`BTN_A` — all aliases of one code.
  Asserting on the wrong alias reads as a forwarding bug that is not there. The same trap sits on the
  virtual mouse: `0x110` prints as **`BTN_MOUSE`**, never `BTN_LEFT`. `BTN_RIGHT` (`0x111`) has no
  alias and prints as itself, so only the left click misleads.
- **Absolute axes dedupe.** The input core drops an ABS event repeating its current value, so any
  synthetic burst must alternate values or it arrives half empty.
- **A physical pad sleeps mid-run.** The reason the suite uses synthetic devices at all.

## Manual checklist — the app layer

The suite stops at the daemon boundary; the supervisor, the UI and the physical pad need a person.
Run these against a debug build with `FORCE_DOCK_MODE_FOR_DEV = true` (and set it back before
committing). Watch the system side with `pidof input_mirror`, `dumpsys input | grep -i 8bitdo`, and
`run-as com.odininputmirror cat files/input_mirror.hidden`.

1. **Auto-start** — with Automatic Mirror on, wake the pad. The mirror should start on its own, hide
   the pad, and beat its heartbeat.
2. **Rapid toggling** — hammer the three switches out of order for ~45s, then stop and leave the app
   alone. See the settled behaviour below for what "correct" looks like.
3. **Mouse mode** — Select+R3. The cursor must appear *without* moving the stick, then respond to
   both sticks, A/B clicks and the R1 shade toggle.
4. **Internal picker** — turn Automatic Mirror off, tap the Local Controller card. The pad currently
   acting as external must not be listed.
5. **Combos** — Select+Start for 3s force-stops the foreground app; Home acts as Back.
6. **Disconnect / reconnect** — power the pad off, wait, power it on. The daemon must exit restoring
   the node and clearing the state file, and a fresh mirror must start once the pad is back.

### Settled behaviour worth knowing (measured, not assumed)

- **Restarts flash the pad visible for ~0.5–1s.** `EVIOCGRAB` is exclusive, so the old daemon must
  release before the new one grabs, and a game open at that moment can briefly see two controllers.
  Inherent to a restart, not a defect. What changed is how often you pay it: settings no longer
  restart the daemon (they reload through the control fifo, covered by T6), so only a change of which
  devices are mirrored costs a restart now. **The rapid-toggling figures below were measured under
  the old restart-per-toggle behaviour and need re-measuring.**
- **Rapid toggling never stranded the pad.** Five restarts in 45s of hammering, and the dangerous
  state — hidden with no daemon running — did not occur once: each daemon restores before dying and
  the next one re-hides.
- **The 10s restart throttle is what keeps that sane**, holding five restarts instead of dozens.
  Flags read stale while a change waits out the throttle; they converge within one window (verified
  over 9 consecutive samples) once the toggling stops.
- **Reconnect takes ~5s** after the pad reappears — the supervisor's waiting-for-device poll.

## Still unverified

- **`link()` failing during restore.** The recovery path exists but cannot be forced without
  sabotaging the filesystem; covered by inspection, not by test.
- **Reconnect that renumbers.** Every observed reconnect reused the same `eventN` and device numbers,
  so the path where a pad returns under a *different* node has only been exercised synthetically
  (T5's identity check), never end to end.
Two of these closed together in a single reboot run:

- **Boot autostart.** The receiver brings the supervisor up on its own — confirmed with the app's UI
  never opened — and the mirror starts as soon as the pad reconnects.
- **Node renumbering.** That same reboot moved the pad from `event9` (13:73) to `event10` (13:74),
  and the mirror hid the right node regardless, because devices resolve by GUID before path. Trusting
  the stale path would have aimed the unlink at an unrelated device — the case T5 exists to refuse.

A third closed itself by accident: the suite SIGKILLs any live mirror at setup, which orphaned the
real pad's node. The state file kept the record and the supervisor healed it unprompted, exercising
T3's path against real hardware rather than a synthetic pad.

A fourth needed no rig at all: installing on an ordinary phone shows the unsupported notice, so the
`PServerBinder` gate is confirmed to turn a non-handheld away instead of half-running.

What is left is untestable here rather than unverified: a failing `link()` (unforceable without
sabotaging the filesystem) and two external pads at once.

### Testing against a real dock

The dock occupies the USB port adb uses, which is why the real `DisplayManager` path went unobserved
for so long — `FORCE_DOCK_MODE_FOR_DEV` returns before that code is ever reached, so a forced-dock
run proves nothing about it. Use wireless adb: while still on the cable run `adb tcpip 5555`, take
the device IP from `adb shell ip route`, then `adb connect <ip>:5555` and unplug. The link does not
survive a reboot, so re-pair over USB afterwards.

Verified end to end this way: docking is detected (a display with a non-default id, state ON), the
mirror starts and hides the pad, and undocking stops it and hands the pad back with no hidden-state
record left behind.

Use a **Bluetooth** pad for the undock half. With a 2.4GHz dongle plugged into the dock, undocking
disconnects the controller along with the display, and "the pad did not come back" becomes
indistinguishable from "the pad is gone" — a confound that costs a full test cycle to spot.

There is no CI story: every test here needs the handheld attached. That is a property of the
product, not a gap in the suite.

## Adding a test

Follow the existing shape in `scripts/e2e.sh`: stage the state with the synthetic pads, act, then
assert with `expect_exists` / `expect_missing` / `expect_contains`. Prefer asserting the *user-visible
consequence* (the node is back, the pad is listed) over an implementation detail — an assertion tied
to internals will fail on the next refactor without any behaviour having changed.

If a new test needs a device shape `vgamepad` cannot make, extend it there rather than scripting
raw uinput ioctls in shell.
