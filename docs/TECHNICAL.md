# Technical notes

Design detail, hard-won platform behaviour and build instructions. The [README](../README.md) covers
what the app does; this covers how, and why it is built the way it is.

## Architecture

Android multi-module project under `android/`:

- **`:app`** — Compose UI, the foreground supervisor service, the boot receiver
- **`:data`** — repositories, the privileged shell (`PServerShell`/`PServerExec`), device resolution
- **`:domain`** — pure Kotlin use cases, models, interfaces

Dependency direction is `app -> data -> domain`.

The mirroring itself is a small native C binary, [`input_mirror.c`](../android/app/src/main/native/input_mirror.c),
shipped as an app asset:

1. Opens the **source** (external controller) read-only and grabs it exclusively (`EVIOCGRAB`) so its
   input no longer reaches the system directly.
2. Opens the **target** (internal controller) read-write and replays every event onto it, so the
   whole system sees the external pad as the internal one.
3. Unlinks the external controller's `/dev/input` node, which makes Android drop it from the device
   list. The node is recreated on exit.
4. Writes `pid` and `heartbeat` files the app polls to track liveness.

## Running without root

The stock firmware ships a privileged `PServerBinder` service. The app obtains it by reflection and
drives it with a raw binder transaction that executes a shell command as root — no Magisk, no `su`.
Same technique as ClusterTune and PULSE.

Two properties of the service shape the implementation:

- It **returns only the first line of stdout and no exit code**, so reads stage their full output
  through a file the app reads back, and status checks use a token in stdout rather than an exit
  code.
- It **cannot service overlapping transactions**, so every call is serialized process-wide.

The daemon is launched in the foreground inside a backgrounded `sh` script — never `setsid` or an
inline `&`, because the binary handles `SIGHUP` and would otherwise exit the moment the transaction
returns.

### The Odin 2 Mini

The Mini publishes `PServerBinder` — the handle resolves and reports itself alive — but every
transaction against it throws `DeadObjectException`, because the process behind the service is gone.
Confirmed on firmware `V1.0.0.117_20240626`.

Nothing in the app can work around a service that isn't running, so availability is decided by
whether the service **answers a real transaction**, not by whether it resolves. Devices that fail
that check are told so rather than left with an app that installs fine and silently does nothing. If
a newer firmware brings the service back, the app should work with no changes.

## Hiding the external controller

Two platform details make this possible:

- An **open file descriptor outlives `unlink()`**, so deleting the node cuts the framework off
  without costing the daemon its input stream.
- Android's `EventHub` **watches `/dev/input` with inotify** and drops a device the moment its entry
  vanishes.

Restoring it is the fiddly half. The node is rebuilt (`mknod` + owner `root:input` + `0666` + the
`u:object_r:input_device:s0` SELinux label) in a staging path **outside** `/dev/input`, then
hard-linked into place — so `EventHub` only ever sees a fully-labelled node and never races a
half-built one.

Before unlinking anything the daemon confirms the node's identity via `EVIOCGID`: event numbers get
recycled across reconnects, so a path resolved a moment ago may point at a different device by the
time the daemon acts on it. What it hid is recorded to a state file, so a crash can be healed rather
than leaving a controller invisible. The supervisor heals orphans on its next tick.

## Changing a setting without restarting

Options used to be fixed at launch, so every toggle restarted the daemon — and a restart has to
release the exclusive `EVIOCGRAB` before the next session can take it, leaving the pad visible to
the whole system for about a second. Instead:

1. The app serialises the live options to `input_mirror.config.json` in its own directory, writing a
   temp file and `rename()`-ing it into place. Rename within one filesystem is atomic, so the daemon
   can never read a half-written document and neither side needs a lock.
2. The app writes `reload` to a fifo it created itself with `Os.mkfifo`. **This deliberately does not
   go through PServer**, whose transactions are serialized process-wide — the app owns both the
   config and the fifo, so a toggle never queues behind anything.
3. The daemon watches that fifo in the same `poll()` as the source, and swaps its config between two
   events. The forwarding path and the grab are untouched.

The fifo is opened `O_RDWR` by the daemon so it is its own phantom writer: as the only reader it
would otherwise get `POLLHUP` on every gap between writes and spin the loop. The app writes with
`O_NONBLOCK`, so a dead daemon fails immediately instead of blocking the writer forever.

Applying a config is a reconcile, not an assignment: a flag turning **off** may own live state that
only the old value knows how to unwind — dropping the virtual mouse while its pointer exists would
strand a uinput device and a visible cursor. Turning one **on** needs no such care.

The acknowledgement closes the loop. Each change advances a generation the daemon echoes in its
heartbeat, so the app can tell an applied change from one in flight. A config that fails to parse is
never adopted: the running one survives, and the generation the app is waiting for simply never
arrives. The supervisor bounds that wait per generation:

- It pushes the config up to **3 times**, one per tick.
- If the echo still has not come, it **restarts the daemon once**. A fresh daemon also gets the
  options as command-line flags, which it falls back to when the config file is unusable.
- If even that daemon does not echo the generation, it **holds**: no more pushes or restarts, and one
  log line. More restarts would only flash the pad visible on every round.

The switch on screen keeps the value the user chose throughout; the app does not flip it back. If
the fifo cannot be written at all, the supervisor stops the daemon straight away and the next tick
starts a fresh one. A newer change starts the count over.

The one thing that still restarts the daemon is changing **which devices** are mirrored.

An app update also restarts it, once: the previous version's daemon outlives the update. The launch
script writes the SHA-256 of the binary it launches to `input_mirror.launched`, and a running daemon whose
record is missing or differs from the bundled binary is replaced on the next docked tick.

## App ↔ daemon protocol

Everything the app and the daemon exchange, in one place. All files live in the app's `filesDir`;
the app chooses every path and passes it on the command line, so none of these names is baked into
the daemon.

**Command line.** `input_mirror SOURCE TARGET [options]`, where `SOURCE` and `TARGET` are
`/dev/input/eventN` paths. `SOURCE` may instead be `usb:BUS:DEV:IFACE`: an XInput interface
(class ff/5d/01) that SDL reads through libusb, taking it from xpad if bound. Such a source has no
kernel path: when SDL does not open it the run ends ("no driver") and the supervisor holds. The app
lists such pads from `/sys/bus/usb/devices`. Options:

| Option | Meaning |
|---|---|
| `--home-as-back`, `--combo-hold-kill-app`, `--virtual-mouse` | Starting values of the live options. Used until a config is adopted, and as the fallback when it is unusable. |
| `--nintendo-layout` | The built-in pad is in a Nintendo-layout mode: swap A/B and X/Y on unmapped buttons. Fixed for the daemon's lifetime. |
| `--hide-node PATH` (repeatable) | A node to unlink while running and recreate on exit. |
| `--hidden-state-file PATH` | Where the daemon records what it hid (`input_mirror.hidden`), and the pad it writes to, so a crash can be healed: the nodes come back and nothing stays held. |
| `--rumble-state-file PATH` | Where the daemon records `vibrate_input_devices` before setting it to 1 (`input_mirror.rumble`). Without it the daemon never touches the setting, so it never creates the rumble sink. |
| `--usb-state-file PATH` | Where the daemon records a claimed USB pad as `bus dev iface` (`input_mirror.usb`), so a crash can hand it back to its kernel driver. SDL's libusb hold on a pad is recorded the same way. |
| `--input-driver auto\|sdl\|kernel` | Who reads the pad. `auto` (the default): SDL when the source is a pad SDL has a HIDAPI driver for (its hidraw node, or its USB interface through libusb), the kernel otherwise, at once when no SDL driver takes the pad, or when SDL does not open it within 3 s. `sdl`: the same for now (it still falls back). `kernel`: never SDL. |
| `--config-file PATH` | The live config (`input_mirror.config.json`). |
| `--control-fifo PATH` | The command channel (`input_mirror.ctl`). |
| `--capture-file PATH` | Where capture results are appended (`input_mirror.capture`). |
| `--menu-file PATH` | What the quick menu's panel has to know (`input_mirror.menu`). |
| `--pid-file PATH`, `--heartbeat-file PATH` | Liveness files (`input_mirror.pid`, `input_mirror.heartbeat`). |

`input_mirror --heal [--hidden-state-file PATH] [--rumble-state-file PATH] [--usb-state-file PATH]`
is a separate mode: it recreates whatever a dead daemon left hidden, reconnects the kernel driver of a
USB pad it had claimed, puts `vibrate_input_devices` back to the recorded value (deleting it when the
record says `null`), and exits.

**Config file.** JSON, written with temp-file-and-rename:

```json
{
  "generation": 7,
  "home_as_back": true,
  "combo_hold_kill_app": false,
  "virtual_mouse": false,
  "touchpad_mouse": false,
  "quick_menu": false,
  "rumble": true,
  "rumble_strength": 100,
  "activation_buzz": true,
  "triggers": { "kill_app": [314, 315], "mouse": [314, 318], "back": [316], "menu": [314, 311] },
  "mapping": {
    "bindings": [[0, 304, 0, 0, 305, 0], [1, 0, 1, 1, 3, 1]]
  }
}
```

`generation` is required; a document without a non-negative one is ignored. A missing boolean keeps
its running value; a missing `bindings` clears the mapping (see Known limitations). Each binding is
`[source_kind, source_code, source_dir, target_kind, target_code, target_dir]`, where kind is `0` a
button, `1` a whole axis and `2` one half of an axis, codes are evdev `KEY_*`/`ABS_*` numbers, and dir
is `1` or `-1` (ignored for buttons). A row with an unknown kind or an out-of-range code is dropped
on its own. Two more kinds are for targets only: `3` sends the button nowhere, and `4` runs a shortcut
instead, `target_code` being which: `1` quick menu, `2` Back, `3` Home, `4` Recent apps, `5` Mouse mode, `6`
Close app (held as long as its combo). The game never gets a button that has a shortcut.

`rumble_strength` is a percentage (clamped to 0-100) applied to every vibration the pad gets, the
activation buzz included. Changing it on a running daemon plays a short sample at the new strength.

`touchpad_mouse` lets the pad's own touchpad move the pointer while everything else plays on. It needs a
pad SDL reports touches for (PS4, PS5) and has no command-line flag. The daemon makes its uinput mouse
when the option comes on and keeps it until it goes off or the run ends, sharing it with Mouse mode:
adding or removing an input device cuts a vibration in progress.

`quick_menu` turns the menu's combo on. A button given shortcut `1` opens the menu either way. The press that
completes the combo is held back: held for half a second it opens the menu and the game never gets it,
let go of sooner it reaches the game as a 50 ms tap.

Extra buttons arrive on codes of their own: `KEY_RECORD` (Share, Capture, the PS5's mic), the paddles on
`BTN_TRIGGER_HAPPY5` to `8` as xpad numbers them (right upper and lower, left upper and lower), and the
touchpad's click on `BTN_TRIGGER_HAPPY9`. On a pad SDL reads they reach the game only through a row of the
binding table. A pad passing as another model has that model's list, not its own, so the app can also add
one by asking for a press; it keeps them by the pad's full GUID, version included.

The GameSir Tegenaria Lite in its Xbox modes (3537:1093 and 3537:1094) leaves its two back buttons out of the
report SDL reads. They come on a HID channel of its own, which `gamesir.c` reads beside SDL: report `0x10`,
byte 14, `0x04` the left one and `0x08` the right. It streams by itself, and the daemon writes nothing to
it. Linux shows that channel inside one hidraw node that also describes a keyboard and a mouse, so it is
found by its usage page (`0xFFF0`) and not by how the descriptor starts.

A pad the kernel reads sends its extra buttons on codes of its own (an 8BitDo Ultimate 2C's paddles are
`BTN_C` and `BTN_Z`). The app takes them from the pad's line in SDL's database, whose numbers count over the
real pad's buttons and not its twin's, and offers those the twin declares. The daemon cannot tell them from
the rest, so one with nothing to do travels as a row to nowhere: `[0, CODE, 0, 3, 0, 0]`.

`triggers` names the buttons behind each shortcut, as the pad's own codes (before any remap). `kill_app`,
`mouse` and `menu` take exactly two buttons, `back` one or two. A missing block or action keeps its running
value; a list that is there but unusable falls back to the factory one shown above, never to none.

**Control fifo.** The app creates it with `Os.mkfifo` and writes one command per line, non-blocking:

| Command | Effect |
|---|---|
| `reload` | Re-read the config file. |
| `capture button` | Stop forwarding and report the next button press (or trigger pull). |
| `capture stick` | Stop forwarding and report the next two axes moved. |
| `capture chord` | Stop forwarding and report the one or two buttons pressed together, once all are released. |
| `capture off` | End the capture step and resume forwarding. |
| `rumble test` | Shake the controller once, at the configured strength. |
| `menu keep` | The panel is still on screen. The first must come within 1.5 s and the next ones within 5 s, or the menu ends and the game has the pad again. |
| `menu close` | The panel is gone: forward again. |
| `hide PATH` | Hide this node too. The firmware publishes its twin of a pad seconds after the pad, often once the mirror is already reading it; restarting for it would cut the game off. |

A capture step with no command for 30 s ends on its own, so a crashed wizard cannot leave the pad mute.

Commands run in the order they were written, all of them, however many arrive together. Opening a
capture first releases on the target whatever was held.

**Heartbeat.** Rewritten while the daemon runs. Line 1 is a monotonic time in milliseconds; the
liveness check goes by the file's date (stale after 5 s). Line 2 is `state opening|running`: until it says `running` the daemon has
not got its pad yet and may still fail, so the app does not call the mirror up. Line 3 is
`generation N`, the config the daemon is actually running. Line 4 is `rumble ok|no_ff|off`: game vibration is reaching the external pad, the
pad cannot take it (no force feedback the daemon can reach), or it is off (turned off, or it failed).
Line 5 is `input sdl <type>` (SDL reads the pad; `<type>` is SDL's name for it, such as `ps4` or
`xbox360`) or `input kernel`. Then, only when the pad says it, `battery N` or `battery N charging`: its
level, 0 to 100, read once a minute. Under SDL, `extras CODE CODE...` lists the buttons the pad has beyond
a standard one, by the code each arrives as, and is there even when it lists none; and a last line describes the pad it holds, in the exact format
of `input_mirror --scan` (`pad <source> <vid:pid> <guid> <serial> <driver> <rumble> <syspath> <name>`,
tab-separated): a scan cannot open a pad the daemon holds, so the app takes it from here. Each line is
`key value`, and a reader skips keys it does not know.
The pid file holds the daemon's pid; the daemon deletes both on exit, a failed start included, but only
if they are still its own.

**Capture file.** Append-only, one result per line:

- `button CODE` — a key press.
- `axis_button CODE SIGN` — an axis pushed past the threshold in a button step (an analog trigger).
- `stick FIRST SECOND FIRST_SIGN SECOND_SIGN` — the two axes moved in a stick step, in order.
- `chord CODE` or `chord CODE CODE` — the button or pair pressed in a chord step.
- `chord_axis` — a trigger or the d-pad was pressed in a chord step; neither can be a shortcut.

**Menu file.** Written by the daemon while the quick menu is open, and emptied each time it opens. The app
watches its folder for changes. One line each:

- `open TIME` — the first line; the time tells one menu from the next.
- `up 1`, `up 0`, and the same for `down`, `left`, `right`, `a` and `b` — pressed and let go, after the mapping
  that was in force when the menu opened.
- `close` — the controller closed it, or nobody was showing it.

While it is open nothing reaches the game: what was held is let go first, as for a capture step.

The menu's brightness is `screen_brightness`, written through the shell so the app needs no permission for it,
and its percentage follows the curve of Android's own bar. The volume is the media stream's, in the steps
Android has. A held button moves a bar faster than the console takes it: only the last value waiting is
written, and the console is read again half a second after it settles.

## Latency

**The mirror adds roughly 0.04 ms to a button press** (p95 ≈ 0.11 ms), measured on an Odin 2 Portal
over 300 presses. An earlier run recorded 0.09 ms; re-measuring the older daemon alongside the current
one gave the same ~0.04 ms, so that spread is the device's own state on the day rather than anything
in the code. Only compare a mirrored figure against the control run from the same session.

The figure is the difference against a control run of the same round trip with no daemon in between,
so it excludes the measurement harness's own overhead. For scale, that is a fraction of a percent of a
single 60Hz frame, against the 10–25 ms a Bluetooth pad already spends on radio. Forwarding costs one
read and one write per event, with the daemon at `nice -20`.

Reproduce it with the e2e suite's `latency.sh`.

## Known limitations

- Event node paths (`/dev/input/eventX`) are unstable across reconnects and reboots, so controllers
  are resolved by GUID first and path second.
- Controller GUIDs derive from vendor + product only, so two identical controllers of the same model
  share a GUID and can't be told apart.
- "Home as Back" injects a framework-level Back key, on the release of a press shorter than 700 ms;
  a longer hold (how many pads power off) sends nothing. Apps reading controllers directly via evdev
  (some emulators) may not react to it.
- While hidden, the external pad is invisible to everything — it stays connected at the transport
  level (still paired in Bluetooth settings, still enumerated over USB) but is no longer an input
  device to anything but the daemon.
- The virtual mouse can't drag the notification shade open the way a finger swipe does, so **R1**
  toggles it via a system command. The app tracks that state itself, so closing the shade another way
  may cost one extra press to resync.
- The mirror writes directly to the internal controller's evdev node, which depends on the device
  exposing it that way. (The virtual mouse is the exception — it creates its own `uinput` pointer.)
- **Custom mappings do not move the combos or the mouse buttons.** The shortcut buttons (Select+Start
  and Select+R3 unless changed in Settings) and the A/B/R1 controls inside mouse mode all read the pad's *physical* codes, because the mapping is
  applied on the forwarding path and those never reach it. This is deliberate: a combo that moved
  when you remapped your face buttons would be a combo you could accidentally remap away, with no way
  left to get back. Remapping A does change what the game sees; it does not change which button
  left-clicks in mouse mode.
- **A config without a `bindings` key clears the mapping** rather than keeping the one in force. Every
  other field in a partial config falls back to the running value; this one does not, because
  "no bindings" has to be expressible — otherwise a cleared mapping could never be pushed to a live
  daemon. The app always writes the key explicitly, empty array included.

## Building from source

**Prerequisites:** JDK 17, Android SDK (compileSdk 35), and an NDK only if you intend to change the C
core — a prebuilt binary is committed.

```powershell
# App
.\android\gradlew.bat -p .\android :app:assembleDebug
adb install -r .\android\app\build\outputs\apk\debug\app-debug.apk

# Native binary (only when input_mirror.c changes). Uses ANDROID_NDK_HOME if set,
# otherwise the newest NDK under %LOCALAPPDATA%\Android\Sdk\ndk.
.\scripts\build-input-mirror.ps1
```

The daemon is one binary split across a few translation units — `input_mirror.c` holds the mirror
loop and its handlers, `config.c` the live configuration and control fifo, `hide_nodes.c` the
hide/restore/heal of `/dev/input` entries, `mapping.c` the per-controller remapping, `capture.c` the
wizard's capture step, `combos.c` the shortcut buttons, `mouse.c` the virtual pointer, `touchpad.c` what fingers on a
pad's touchpad mean for it, `quick_menu.c` the controller's side of the quick menu, `gamesir.c` the GameSir's back buttons, and `evdev.c` the few write primitives the rest
share. The build script compiles every `.c` in that directory, so adding a module means dropping a
file in rather than editing the script.

It builds with `-Werror` and the usual hardening for something that runs as root
(`-fstack-protector-strong`, `-D_FORTIFY_SOURCE=2`, PIE, full RELRO, non-executable stack). Because
the artifact is committed rather than built by CI, a warning that nobody's local build surfaces would
otherwise ship unnoticed — `-Werror` is what makes the build itself the thing that refuses.

`scripts/build-input-mirror.ps1` records the binary's SHA-256 beside it.
It also records a hash of the sources it used (`native/`, and the versions and patches in
`third-party/sdl`). `scripts/check-input-mirror-sync.ps1` verifies that both still match, and the
tracked `pre-commit` hook (install once with `scripts/install-hooks.ps1`) refuses a commit that touches
those sources without staging the rebuilt binary. That trio is as close to CI as a project needing a handheld to test can get.

### The controller driver layer (SDL3)

The daemon links SDL3 statically, with libusb and libudev-zero, for its controller drivers (see
`docs/superpowers/specs/2026-12-17-sdl-input-design.md`). `scripts/build-input-mirror.ps1` first runs
`scripts/build-sdl-deps.ps1`, which downloads the versions pinned in `third-party/sdl/VERSIONS`
(refusing any archive whose SHA-256 differs), applies `third-party/sdl/patches`, and builds the three
static libraries into `android/app/build/sdl-deps`. That step needs the SDK's CMake (SDK Manager →
CMake) besides the NDK, and runs only when those inputs change.

SDL is built for the handheld as a **Linux** target (`third-party/sdl/linux-ndk.cmake`): its Android
backends need Java, which a root daemon does not have. The patch keeps `SDL_PLATFORM_LINUX` defined on
bionic and lets libusb link statically. libudev-zero answers SDL's libudev calls from sysfs, since
Android runs no udev daemon; SDL finds those symbols with `dlsym`, so the daemon links it whole and with
`--export-dynamic`.

`sdl-3.4.0-no-driver.patch` lets the daemon ask whether SDL has turned a device down
(`HIDAPI_IsPathWithoutDriver`). SDL never offers a device to its drivers twice, so a plain HID pad goes
to the kernel right away instead of losing its first 3 s.

`sdl-3.4.0-usb-held-pads.patch` lets `--scan` list a USB Xbox pad that its kernel driver holds
(`HIDAPI_GetHeldPad`). The scan leaves such a pad to xpad, so it never opens; listed anyway, it has the
same source and GUID before the mirror takes it as after. `sdl-3.4.0-switch-hat.patch` starts the last
d-pad position of input-only Switch pads at centred: it started at up, and the first up was lost.

It targets `arm64-v8a` and drops the result into
`android/app/src/main/assets/input_mirror/input_mirror`, which is tracked intentionally so users
don't need an NDK. **Rebuild and commit it in the same commit as any native source change**, or the
repo describes one daemon and ships another.

Stack: Kotlin 2.0.21 · Compose + Material 3 (BOM 2024.10.01) · Gradle 8.11.1 · AGP 8.7.3 · JVM 17 ·
minSdk 28 · target/compileSdk 35.


**Measured on the Odin (2026-12-17).** The kernel path costs what it did before SDL was linked in:
median 0.19 ms (p95 0.87 ms) for a mirrored press with this binary, 0.16 ms (p95 0.67 ms) with the
last one without SDL, over 300 presses with `latency.sh`, which is run-to-run noise. SDL reads a pad
on its own event pump, which checks the pads every millisecond (`EVENT_POLL_INTERVAL_NS`), so it adds
at most ~1 ms on top. By hand: the knock-off 360 and the 8BitDo dongle (X-input) gave every button,
trigger, stick and the d-pad through SDL and rumbled; a `kill -9` left the 360 without a driver and
`--heal` gave it back to xpad. The daemon's SDL sees only the pad it was asked for (our
`SDL_HIDAPI_ONLY_PATH` patch): without it SDL took every USB pad from its driver while it ran.
## Testing

Unit tests cover the pure logic. Everything that only breaks on real hardware — evdev grabs, node
lifetimes, SELinux labels, a daemon outliving its app — is covered by an on-device e2e suite driven
by synthetic controllers, which lives in `.claude/skills/mirror-e2e/`.

The C sources also have host tests, in `android/app/src/test/native/`. `run.sh` compiles the daemon
together with the tests using the host C compiler (`cc`, or `$CC`), with AddressSanitizer and
UndefinedBehaviorSanitizer, and runs them with no device. They cover the combos, capture, mouse mode,
config reload, exit cleanup and `--heal`. They need Linux or WSL for the `linux/input.h` headers.

Unit tests, compilation, the host daemon tests and `scripts/check-input-mirror-sync.ps1` can all run
without a device, so they could run in CI. The tests that matter most for this app, the e2e suite,
cannot: they need the handheld attached.
