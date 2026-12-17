# SDL as the controller driver layer — design

Date: 2026-12-17. Branch: `feat/sdl-input` (from `feat/game-rumble`, d329ced). Decided with the user in
the project thread the same day, after the feasibility spike on `spike/sdl-daemon`.

## Intent

One driver layer for external controllers, the way Steam does it: SDL3's controller drivers read the
pad, rumble it, identify it and lay out its buttons. We stop porting one controller family at a time
(we did the Xbox 360 from Linux xpad; One/Series, PS5, Switch and the GameCube adapter were next).

Gains:
- Xbox One/Series (GIP), PS4/PS5, Switch Pro and Joy-Con, the Wii U/Switch GameCube adapter, Stadia,
  Steam and others, with rumble where SDL has it, without us porting protocols.
- Issue #2 ("not detecting my gamecube adapter"): SDL drives the adapter (057e:0337) over libusb, one
  pad per port.
- Detection and default mapping come from the same code Steam relies on, instead of our hand-rolled
  `/proc` + USB scan and database translation (the source of the empty-list, generic "Controller" and
  dongle-as-keyboard bugs).
- The open question about firmware twins translating codes twice (AGENTS.md) stops mattering for SDL
  pads: SDL reads the real device, never the twin.

## What stays ours

SDL replaces the *input side* only. These stay, unchanged unless a task says so:
- the uinput target (the internal pad Android and games see), mappings applied on top, combos
  (Home-as-Back, Select+Start kill, Select+R3 mouse), the virtual mouse, the capture step;
- the rumble sink and `vibrate_input_devices` (how game rumble reaches the daemon);
- hiding the real pad's node and the firmware twin, the evdev grab, heal, heartbeat, the config/fifo
  protocol, the supervisor;
- the kernel force-feedback path (`pad_out`, private node + EVIOCSFF) for pads SDL has no HIDAPI
  driver for (see Decisions).

## Approaches considered

1. **Port each protocol family into the daemon** (as done for the 360). Small binary, full control,
   but one family at a time, each needing hardware to test.
2. **Embed SDL3** (chosen). Covers every family SDL covers at once. Costs binary size and an external
   dependency to pin and update.
3. Steam Input API — not usable: needs the closed Steam client, which does not exist for Android.

## Spike results (spike/sdl-daemon, 8c0404e / 819c61d)

- SDL 3.2.8 builds static with the NDK configured as a **Linux** target (Android's own backends need
  Java). Two patch hunks: `SDL_ANDROID_AS_LINUX` keeps `SDL_PLATFORM_LINUX` on bionic; `sdlchecks.cmake`
  skips `target_get_dynamic_library` for a static libusb.
- Needs **libudev-zero** (ISC; daemonless libudev over sysfs, found by SDL via `dlsym(RTLD_DEFAULT)`,
  so the binary links `--export-dynamic`) and **libusb 1.0.27** (LGPL-2.1; Xbox pads over USB are not
  HID, SDL drives them over libusb).
- Probe binary 1.6 MB stripped (input_mirror today ~80 KB).
- Under `u:r:pservice:s0` (PServer), hands-on: the GameSir in PS4 mode (HIDAPI_PS4 on hidraw), the
  8BitDo Ultimate 2C dongle in X-input and the 360 knock-off (HIDAPI_XBOX_360 over libusb) were read and
  rumbled. SDL detached xpad from the 360 and reattached it on close. No SELinux denials.
- SDL also lists the internal pad (2020:0112) and firmware twins (2020:0111) through its evdev backend.
- 8BitDo 2C over Bluetooth / D-input: no rumble in any SDL version (SDL `main` says the 2C has none).

## Decisions

- **SDL is the single driver path for every pad SDL has a HIDAPI driver for** (hidraw or libusb). Our
  usbfs 360 driver (`xinput_usb.c` claim/scan, `x360.c`) is removed once the SDL path passes the same
  tests on device. Its USB state record and heal stay (SDL's libusb detach needs them after a KILL).
- **Pads with no SDL HIDAPI driver stay on today's kernel path** (evdev read + `pad_out`). SDL's own
  evdev backend is not used: it needs the real pad's `/dev/input` node, which this firmware often
  deletes and republishes as a twin, while `pad_out` already finds the real device through sysfs and a
  private node. So there is no separate "fallback" to build: the kernel path is the path for those pads.
- **Fallback:** when SDL cannot open a pad it was asked for (or its driver fails to start), the daemon
  uses the kernel path for it (the evdev node, or the kernel driver SDL reattached for a USB pad) and
  says so in the heartbeat. This is robustness item 2 from the game-rumble review.
- SDL runs on a **thread the daemon owns**; the main loop stays a `poll()` loop. The thread owns every
  SDL call and talks to the main thread through two pipes (events out, rumble commands in). SDL's own
  signal handlers are off (`SDL_HINT_NO_SIGNAL_HANDLERS`).
- **GameCube adapter:** each port is its own pad. Until phase 2 lets the user pick, the daemon takes the
  first port with a controller in it. No adapter is available to test; this is verified only by SDL's
  code and reports.
- **Pin a release:** SDL **3.4.0**, libusb **1.0.27**, libudev-zero at a fixed commit, each verified by
  SHA-256. Patches live in the repo. Updating is a deliberate commit.
- **Size target:** stripped `input_mirror` ≤ 2.0 MB. Anything SDL builds that the daemon does not use is
  off (video, audio, render, camera, GPU, dialog, power, dbus, ibus).
- **Latency must be measured** before the usbfs driver is removed: getevent timestamps on the uinput
  target for the same pad on the old path vs. SDL (`latency.sh` for the pipeline; a hand test on the
  360 knock-off for the source side). SDL must not be slower by more than 2 ms median.
- **Licences** in `NOTICE.md`: SDL (zlib), libusb (LGPL-2.1, static: our full source is GPL-2.0, so the
  LGPL relinking condition is met; ship its licence and source location), libudev-zero (ISC).

## Phases

1. **SDL reads and rumbles.** Daemon-only; the app is unchanged. The daemon upgrades the source it is
   given (an evdev path or `usb:BUS:DEV:IFACE`) to SDL when SDL has a HIDAPI driver for the same
   physical device. Then the usbfs 360 driver is removed.
2. **SDL detects.** `input_mirror --scan` lists pads through SDL, even with the mirror off. The app's
   list comes from it, merged with the kernel scan for pads SDL has no driver for. Identity and the
   favourite are keyed on SDL's GUID plus serial (else USB port / hidraw parent). Internal pad and twins
   filtered out. Sources become `sdl:<path>#<n>`.
3. **SDL lays out buttons.** For SDL pads the default mapping is identity (SDL already delivers
   canonical buttons and axes); the database translation is skipped; the wizard becomes an override.
   Saved mappings captured in raw codes for a pad that moves to SDL are kept per driver and not applied
   to the SDL path.

Each phase ends with host tests, unit tests, the e2e suite and a hands-on test with the user's pads:
GameSir (PS4 mode), 8BitDo 2C dongle (X-input), 360 knock-off. No GameCube adapter or One/Series pad is
available: those stay "supported by SDL, untested here".
