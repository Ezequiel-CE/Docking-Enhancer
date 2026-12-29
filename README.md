<div align="center">

<img src="android/app/src/main/res/mipmap-xxxhdpi/ic_launcher.png" width="88" alt="Docking Enhancer icon">

# Docking Enhancer

**Play docked with the controller in your hands — no remapping, no root.**

![Android](https://img.shields.io/badge/Android-9%2B-3DDC84?logo=android&logoColor=white)
![License](https://img.shields.io/badge/license-GPL--2.0-blue)
![Root](https://img.shields.io/badge/root-not%20required-brightgreen)

<br>

<img src="docs/images/home.png" alt="Main screen: a PS4 controller playing as the Odin, with the shortcuts, rumble and dock options below" width="820">

</div>

## What it does

Dock your handheld to a TV and games still expect its *built-in* controller, not the pad you're
actually holding — so every session starts with remapping. Docking Enhancer grabs your external
controller and replays its input onto the internal controller's input device, so everything just
sees the built-in pad. Nothing to remap, ever.

It runs without root, using a privileged service the stock firmware already ships.

## Features

### Playing

- **Automatic** — starts on its own the moment you dock and a controller connects, and comes back
  after a reboot or an app update
- **One controller, player 1** — the external pad is hidden while mirroring, so games never see a
  phantom player 2
- **Xbox, PlayStation and Switch pads** — read with [SDL3](https://libsdl.org)'s own drivers, over USB
  or Bluetooth. Pads SDL has no driver for are read through Android's kernel instead
- **Rumble** — game vibration goes to the controller in your hands, as strong as you set it
- **PlayStation touchpad as a mouse** — one finger moves the pointer and two scroll, while the rest of
  the controller keeps playing. Turn it on in **⚙ Settings**
- **Favorite controller** — tap the star next to a pad and it is the only one ever mirrored; while it
  is away the mirror waits for it. Two pads of the same model are told apart
- **Nintendo layout aware** — swaps A/B and X/Y when targeting the Odin's Nintendo profile
- **~0.04 ms of added latency** — a fraction of one 60Hz frame ([measured](docs/TECHNICAL.md#latency))

### Shortcuts on the controller

| Shortcut | Default buttons | What it does |
| --- | --- | --- |
| **Back** | Tap Home | Goes back. Holding Home, as to power the pad off, does nothing |
| **Close app** | Hold Select + Start for 3 seconds | Closes the app in front |
| **Mouse mode** | Hold Select + R3 for half a second | Left stick moves a pointer, right stick scrolls, A and B click, R1 opens the notification shade |
| **Quick menu** | Hold Select + R1 for half a second | Opens a small menu over the game |

Each one has its own switch, and **⚙ Settings** lets you move it to other buttons. It tells you when a
button you pick already does something else.

<div align="center">

<img src="docs/images/quick-menu.png" alt="Quick menu open over a game, Friday Night Funkin': brightness, volume and rumble sliders, and switches for the dock options, the button swap and the touchpad" width="820">

</div>

The **quick menu** has brightness, volume and rumble, the dock options below, a swap of A/B and X/Y, and
the touchpad's mouse. It shows only what your console and controller have.

### When docked

- **Screen off** — turns the console's own screen off
- **Charging separation** — powers the console from the charger instead of the battery

These two appear only on handhelds whose firmware supports them.

### Made for the couch

The whole app can be used with the controller, without touching the screen. A short notice tells you
when the mirror starts and stops, when the controller disconnects and when its battery is low, if it
reports one. It replaces the firmware's own "controller connected" pop-up, and **⚙ Settings** can turn it off.

## Mapping

Most controllers arrive already mapped. To change something, press **Mapping** on the main screen: your
controller is drawn there, as an Xbox, PlayStation or Switch pad.

<table>
<tr>
<td width="50%"><img src="docs/images/mapping.png" alt="Mapping screen: the controller in the middle and its buttons on both sides"></td>
<td width="50%"><img src="docs/images/extra-button.png" alt="Choosing what an extra button does: a PS4 controller's touchpad press, with the Quick menu shortcut selected"></td>
</tr>
</table>

- **Change one button** — pick it and choose what it should do
- **Presets** — swap the face buttons, or use the d-pad as the left stick
- **Map all buttons** — press each one as it lights up, for pads that arrive with the wrong buttons
- **Try it** — watch every button light up and the sticks move as you play with them

- **Extra buttons** — give paddles, L4 and R4, Share or a touchpad press something to do: another button, or
  a shortcut such as the quick menu, Back, Home, recent apps, mouse mode or closing the app

L1 and R1 move between these options.

Which extra buttons can be used depends on the controller and on the mode it is in: some never send them,
or send a copy of another button. If one is missing from the list, the app can look for it while you press it.

**Reset** puts everything back. Pads SDL does not read are mapped from the bundled
[controller database](third-party/gamecontrollerdb/NOTICE.md).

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
fixable. It lives in **⚙ Settings**, at the top right of the main screen:

1. Reproduce the problem once (dock, connect the pad, press the buttons that misbehave).
2. Open the app, then **⚙ Settings**, and find **Report a problem**.
3. Tap **Share** to send it straight from the share sheet, or **Save to Downloads** to get a
   text file in `Downloads/DockingEnhancer/` (Android 10+) that you can copy over USB.
4. [Open an issue](../../issues/new) describing what you did and what happened, and attach the file.

The report includes the app version, the device model, every input device Android and the kernel
see, which controllers the app picked, the mirror's own output and the app's recent history.
Bluetooth addresses and serial numbers are masked. **Clear logs** starts the history fresh, which helps when you want a
report that only covers the problem.

## How it works

A small native daemon reads the external controller (through SDL3 when it has a driver for it, from the
kernel otherwise), holds it exclusively, and replays every event onto the internal controller's
`/dev/input` node. While mirroring it also unlinks the external pad's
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
| [SDL3](https://libsdl.org) 3.4.0, altered by [our patches](third-party/sdl/patches) | zlib | [SDL3-LICENSE.txt](third-party/sdl/licenses/SDL3-LICENSE.txt) |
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
