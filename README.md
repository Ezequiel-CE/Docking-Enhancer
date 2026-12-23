<div align="center">

<img src="android/app/src/main/res/mipmap-xxxhdpi/ic_launcher.png" width="88" alt="Docking Enhancer icon">

# Docking Enhancer

**Play docked with the controller in your hands — no remapping, no root.**

![Android](https://img.shields.io/badge/Android-9%2B-3DDC84?logo=android&logoColor=white)
![License](https://img.shields.io/badge/license-GPL--2.0-blue)
![Root](https://img.shields.io/badge/root-not%20required-brightgreen)

<br>

<img src="docking-enhancer-ui.png" alt="Docking Enhancer" width="820">

<br><br>

<img src="docking-enhancer-ui-2.png" alt="Controller mapping editor, showing a pad mapped from its bundled profile" width="820">

</div>

## What it does

Dock your handheld to a TV and games still expect its *built-in* controller, not the pad you're
actually holding — so every session starts with remapping. Docking Enhancer grabs your external
controller and replays its input onto the internal controller's input device, so everything just
sees the built-in pad. Nothing to remap, ever.

It runs without root, using a privileged service the stock firmware already ships.

## Features

- **Automatic** — starts on its own while docked, and survives reboots
- **Fast start** — reacts to the dock and to a controller connecting the moment they happen, instead
  of waiting for the next status check
- **On/off notices** — a short "Docking Enhancer activated" / "deactivated" toast whenever the mirror
  starts or stops, and the firmware's own "controller connected" pop-up is silenced
- **Favorite controller** — tap the star next to a pad and it is the only one ever mirrored; while
  it is away the mirror waits for it instead of grabbing another. Pads are told apart by their real
  MAC/serial (or USB port), so two of the same model no longer look like one
- **Hides the external pad** while mirroring, so games see one controller instead of a phantom player 2
- **Mapping** — your controller drawn on screen (Xbox, PlayStation or Switch): swap what any button
  does, use a preset, map all buttons in one guided pass driven from the pad itself, or try it and
  watch every button and stick light up. Pads the bundled
  [SDL database](third-party/gamecontrollerdb/NOTICE.md) knows arrive already mapped
- **Virtual mouse** — Select + R3 (changeable in Settings) turns the pad into a pointer for tapping through Android UI
- **Back** on a tap of Home (holding Home to power the pad off sends nothing), and **Close app** on Select + Start held 3s; both can be moved to other buttons in Settings
- **Rumble** — game vibration goes to the controller in your hands, as strong as you set it
- **Console options** — turn the console's own screen off while docked, and power it from the charger
  instead of the battery, on handhelds whose firmware supports it
- **Nintendo layout aware** — swaps A/B and X/Y when targeting the Odin's Nintendo profile
- **Gamepad-navigable UI** — set it up without touching the screen
- **Settings & diagnostics** — the ⚙ gear has the shortcuts' buttons, rumble strength and whether the
  status notification is allowed, and exports a troubleshooting report (see [Reporting a problem](#reporting-a-problem))
- **~0.04 ms of added latency** — a fraction of one 60Hz frame ([measured](docs/TECHNICAL.md#latency))

## Install

1. Download the APK from [Releases](../../releases) and install it (allow "unknown sources" if
   prompted). It installs over any older version.
2. Open it once and allow notifications. **Automatic mirror** is on from the start. If it says the
   console's controls were not found, pick them with **Choose controls**.
3. Connect a controller and dock. It takes over on its own.

That's the whole setup, and you only do it once.

## Supported devices

| Device | Status |
| --- | --- |
| **AYN Odin 2 / Portal** | ✅ Tested |
| **Retroid Pocket 5** | ✅ Tested |
| **Retroid Pocket 6** | 🟡 Supported, untested |
| **AYN Odin 2 Mini** | ❌ Not supported ([why](docs/TECHNICAL.md#the-odin-2-mini)) |
| Other handhelds with `PServerBinder` | 🟡 Likely to work, untested |

### Adding a handheld

Every supported handheld is one line in the profile table in
[`HandheldProfiles.kt`](android/data/src/main/java/com/odininputmirror/data/HandheldProfiles.kt),
built only from what `/proc/bus/input/devices` shows with an external pad connected:

```kotlin
HandheldProfile("Retroid Pocket 5", vendorId = 0x2022, builtInPadProductIds = setOf(0x3002), twinProductIds = setOf(0x3001)),
```

| Field | What to put there |
| --- | --- |
| `vendorId` | The vendor id of the built-in pad. The firmware republishes every external pad under it (the "twin") |
| `builtInPadProductIds` | The built-in pad's product id(s), one per mode if it has modes |
| `twinProductIds` | Optional: the product id the firmware gives a republished external pad |
| `nintendoLayoutProductIds` | Optional: the built-in pad's id(s) in a Nintendo-layout mode, so A/B and X/Y get swapped |

An unlisted handheld that republishes pads the same way is still detected without an entry: the app
infers its vendor the first time an external pad is connected, and remembers it afterwards.

Support is decided at runtime by whether the firmware's service actually answers — not by a model
list — so any handheld with a working one has a good chance. Devices without it are told so instead
of silently doing nothing.

## Reporting a problem

Controller not detected, mirror not starting, buttons wrong? A diagnostics report is what makes it
fixable:

1. Reproduce the problem once (dock, connect the pad, press the buttons that misbehave).
2. Open the app, tap the **⚙ gear** at the top right, and find **Report a problem**.
3. Tap **Share** to send it straight from the share sheet, or **Save to Downloads** to get a
   text file in `Downloads/DockingEnhancer/` (Android 10+) that you can copy over USB.
4. [Open an issue](../../issues/new) describing what you did and what happened, and attach the file.

The report includes the app version, the device model, every input device Android and the kernel
see, which controllers the app picked, the mirror's own output and the app's recent history.
Bluetooth addresses are masked. **Clear logs** starts the history fresh, which helps when you want a
report that only covers the problem.

## How it works

A small native daemon reads the external controller, grabs it exclusively, and replays every event
onto the internal controller's `/dev/input` node. While mirroring it also unlinks the external pad's
node so Android drops it from the device list, and puts it back on exit.

Privileged work goes through the stock firmware's `PServerBinder` service via a raw binder
transaction — the same no-root technique used by ClusterTune and PULSE.

Details, design notes and the build instructions live in **[docs/TECHNICAL.md](docs/TECHNICAL.md)**.

## Credits

The no-root PServer technique comes from [**ClusterTune**](https://github.com/AurelioB/ClusterTune),
and the `PServerBinder` access code is adapted from [**PULSE**](https://github.com/keiretrogaming/pulse).
Controllers are read through [**SDL3**](https://libsdl.org) ([zlib](third-party/sdl/licenses/SDL3-LICENSE.txt))
and the [**HIDAPI**](https://github.com/libusb/hidapi) it includes ([BSD-style](third-party/sdl/licenses/hidapi-LICENSE-bsd.txt)),
with [**libusb**](https://libusb.info) ([LGPL v2.1](third-party/sdl/licenses/libusb-COPYING.txt)) and
[**libudev-zero**](https://github.com/illiliti/libudev-zero) ([ISC](third-party/sdl/licenses/libudev-zero-LICENSE.txt)).
Full third-party notices in [NOTICE.md](NOTICE.md).

Built with heavy help from an AI coding assistant (Anthropic's Claude), always directed and reviewed
by the maintainer — every change compiled, unit-tested and confirmed on a real handheld before
shipping. Spelled out here for transparency.

Not affiliated with AYN.

## License

[GNU General Public License v2.0](LICENSE). Please keep the attribution above intact in any fork —
the GPL requires it.

### Third-party licenses

The mirror daemon (`input_mirror`) links these libraries statically. Their full licence texts are in
[`third-party/sdl/licenses`](third-party/sdl/licenses), and the pinned versions in
[`third-party/sdl/VERSIONS`](third-party/sdl/VERSIONS).

| Component | License | Text |
|---|---|---|
| [SDL3](https://libsdl.org) 3.4.0, altered by [our patch](third-party/sdl/patches/sdl-3.4.0.patch) | zlib | [SDL3-LICENSE.txt](third-party/sdl/licenses/SDL3-LICENSE.txt) |
| HIDAPI (part of SDL3) | BSD-style (one of its three options) | [hidapi-LICENSE.txt](third-party/sdl/licenses/hidapi-LICENSE.txt), [hidapi-LICENSE-bsd.txt](third-party/sdl/licenses/hidapi-LICENSE-bsd.txt) |
| [libusb](https://libusb.info) 1.0.27 | GNU LGPL v2.1 | [libusb-COPYING.txt](third-party/sdl/licenses/libusb-COPYING.txt) |
| [libudev-zero](https://github.com/illiliti/libudev-zero) | ISC | [libudev-zero-LICENSE.txt](third-party/sdl/licenses/libudev-zero-LICENSE.txt) |

libusb is LGPL and linked statically, so you can rebuild the daemon against your own libusb. This
repository is its complete source: point the libusb line in `third-party/sdl/VERSIONS` (URL, SHA-256,
directory) at an archive of your modified libusb, then run `scripts/build-sdl-deps.ps1` and `scripts/build-input-mirror.ps1`. The binary they
produce replaces `android/app/src/main/assets/input_mirror/input_mirror`.

The controller database ([SDL_GameControllerDB](third-party/gamecontrollerdb/LICENSE.txt)), the
button glyphs ([PromptFont](third-party/promptfont/LICENSE.txt)) and the typeface
([Barlow](third-party/barlow/LICENSE.txt)) carry their own licences, credited in
[NOTICE.md](NOTICE.md).
