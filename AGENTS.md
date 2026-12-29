# AGENTS

## Stack
- Native Android (Kotlin) with Jetpack Compose + Material 3. No React Native.
- Gradle 8.11.1, Android Gradle Plugin 8.7.3, Kotlin 2.0.21, Java/JVM 17.
- Compose BOM 2024.10.01, activity-compose 1.9.3, lifecycle 2.8.7.
- No root: privileged commands run through the stock firmware's PServerBinder service (reflection + binder transact). minSdk 28, target/compileSdk 35.
- App id is `com.odininputmirror`. App label is `Docking Enhancer` (`strings.xml`).

## Repo layout that matters
- Android multi-module project under `android/`.
- `:app` — Compose UI + `MainActivity` (ComponentActivity) + `MainApplication` (plain Application; starts the supervisor only when `isPServerSupported()`) + supervisor service + boot receiver. UI lives in `android/app/src/main/java/com/odininputmirror/ui/`.
- `:data` — Android/process impl (`InputMirrorGraph`, repositories, `MirrorShell` → `PServerShell` over PServerBinder, `PServerExec`).
- `:domain` — pure Kotlin use cases + interfaces + models.
- Dependency direction is `app -> data -> domain`.
- `MirrorViewModel` (in `:app` `ui`) wraps `InputMirrorGraph` and exposes a `MirrorUiState` StateFlow. It does not poll: it observes `MirrorStateStore`, which the supervisor fills on every tick (2.5 s while active, 6 s while waiting for a device, 8 s when idle). `MirrorScreen` renders it.

## Commands (source of truth: Gradle files)
- Build debug APK (from repo root): `.\android\gradlew.bat -p .\android :app:assembleDebug`
- Install: `adb install -r .\android\app\build\outputs\apk\debug\app-debug.apk`
- Unit tests: from `android/`, run `./gradlew :domain:test :data:testDebugUnitTest :app:testDebugUnitTest`.
  `:domain` is a plain JVM module, so its task is `test` — `:domain:testDebugUnitTest` does not exist.
- Daemon host tests (Linux/WSL, no NDK, no device): `sh android/app/src/test/native/run.sh`.
  It ends with random runs (`fuzz_test.c`); a failure prints its number, and `fuzz_test play <number> 1` replays it.
- The daemon against real evdev devices of a Linux kernel, killed and starved at every point of a run (no handheld;
  root, `evdev` and `uinput`, which WSL has): `wsl -u root -- sh android/app/src/test/native/live/run.sh [test...]`.
- Check the committed binary matches its sources: `powershell -File scripts/check-input-mirror-sync.ps1`.
- Compile without packaging (fastest sanity check): `./gradlew :app:compileDebugKotlin`
- Build native mirror binary: `powershell -ExecutionPolicy Bypass -File scripts/build-input-mirror.ps1`
  (first builds SDL3/libusb/libudev-zero via `scripts/build-sdl-deps.ps1`; needs the SDK's CMake).
- Release APK: `./gradlew :app:assembleRelease`. Left UNSIGNED unless `android/keystore.properties`
  exists — deliberate, so a missing keystore never silently ships a debug-signed build.

## Bringing the project up
- Needs JDK 17, Android SDK (compileSdk 35), and an NDK for the native binary. Build scripts read
  `ANDROID_NDK_HOME` and otherwise fall back to the newest NDK under `%LOCALAPPDATA%\Android\Sdk\ndk`.
  Both use the NDK's `windows-x86_64` toolchain, so they run on Windows only.
- Needs a physical handheld exposing `PServerBinder`. **There is no emulator path**: no such service,
  no internal controller node to write into, and no external pad to grab.
- `FORCE_DOCK_MODE_FOR_DEV` makes a debug build behave as if docked, so the mirror runs without an
  external display. Set it with `-PforceDock=true` on the Gradle command; `build.gradle` stays `false`.
- **Development installs use the forced-dock debug build by default.** Whenever a debug APK is built
  to install on the handheld during development, build it with
  `.\android\gradlew.bat -p .\android :app:assembleDebug -PforceDock=true`, unless the user says
  explicitly not to (e.g. to test real dock detection). Standing request from the user, 2026-12-07.
- Debug and release are signed with different keys, so switching between them forces an uninstall,
  which wipes settings (`allowBackup="false"`). Expect to re-enable the toggles afterwards; only
  `autoMirrorEnabled` defaults back to true.
- From Git Bash, call adb through PowerShell. Git Bash rewrites `/data/local/tmp/...` into a Windows
  path, and the command fails with a `No such file or directory` that points nowhere near the cause.

## Native binary flow (non-obvious)
- Core mirroring is native C: `android/app/src/main/native/input_mirror.c`.
- Build script `scripts/build-input-mirror.ps1` uses `ANDROID_NDK_HOME` (else the newest local NDK) and compiles with `aarch64-linux-android23-clang`.
- Output must be `android/app/src/main/assets/input_mirror/input_mirror` (tracked intentionally via `.gitignore` exceptions).
- At runtime Kotlin copies that asset to app files dir and launches it via the no-root PServer shell (`RootMirrorProcessRepository` → `MirrorShell.launchDaemon`). The daemon runs foreground inside a backgrounded `sh` script — never `setsid`/inline `&` (input_mirror catches SIGHUP and would exit).
- The launch script also heals: when the daemon dies by a signal it runs `--heal` at once, so no button stays
  down until the app notices. The daemon holds a `flock` on the target node for as long as it lives, and a heal that
  finds it taken touches nothing: that is what keeps a late heal off the next mirror. A clean exit needs no heal.

## Runtime/ops constraints
- No root. Privileged commands go through PServerBinder (`PServerShell`), which returns only the first stdout line and no exit code — reads stage output through a file, status checks use a stdout token. On devices without the service, `isPServerSupported()` is false: the UI shows an "Unsupported device" dialog and the supervisor idles.
- Mirroring writes directly to `/dev/input/eventX` (the pservice SELinux domain can open input/uinput nodes).
- Event node paths are unstable across reconnects/reboots; device resolution matches by GUID first, then path (`findSavedControllerDevice`).
- Start/stop/restart is decided every tick by `ResolveAutoMirrorDecisionUseCase`, driven from the foreground service `InputMirrorSupervisorService`; it only acts while `autoMirrorEnabled` is true and the device is docked.
- Liveness is heartbeat/pid based in data layer (`RootMirrorProcessRepository` + process files), not just a simple process-name check.
- Toggling the UI switches (`homeAsBack`, `comboHoldKillApp`, `virtualMouse`) or editing a mapping must only persist settings and advance `configGeneration`; the mirror starts/stops via the supervisor and `startMirror`/`stopMirror`. The supervisor pushes the new config to the running daemon (config file + `reload` on the control fifo) and waits for the daemon to echo the generation in its heartbeat. `LiveSettingsWatch` bounds that: 3 pushes, then one restart, then it holds. Only a change of source/target devices or hidden nodes restarts the daemon directly. The protocol is in `docs/TECHNICAL.md` ("App ↔ daemon protocol").

## Testing
- Unit tests cover the pure logic: use cases, device resolution, settings, process/file handling.
- **No screen scrolls** (the user's rule): everything fits, as in the design. The tests built on `ScreenFitsTest`
  lay every screen out with Robolectric, in its fullest state, at the Odin's size and on a TV, and fail if
  something scrolls, is cut, or cannot be reached with the D-pad. A new screen needs its case there. Their
  pictures land in `android/app/build/screens/`. Lists of unknown length use `FitGrid`.
- Everything that only breaks on real hardware — evdev grabs, `/dev/input` node lifetimes, SELinux
  labels, a root daemon outliving its app — is covered by the on-device e2e suite in
  `.claude/skills/mirror-e2e/` (tracked; see its `SKILL.md`). Run it with:
  `.\.claude\skills\mirror-e2e\scripts\build-harness.ps1` then `adb shell sh /data/local/tmp/e2e.sh`.
- The suite drives synthetic uinput controllers, so no physical pad is needed and runs are
  reproducible. It force-stops the app first; relaunch the app afterwards.
- Test pads press only into the suite's own screen (`NeutralScreen`, see `SKILL.md`): their buttons reach
  whatever is in front, and once opened a game. Never send a press without it.
- The e2e suite cannot run in CI: it needs the handheld attached. Unit tests, compilation, the
  daemon host tests and the binary sync check need no device, so those could.
- A change to the daemon or the hide/restore paths is not done until the e2e suite passes on-device.
  Compiling is not evidence — these are failure paths, and they only fail on hardware.

## Commit conventions
- Conventional Commits: `<type>(<scope>): <imperative summary>`, subject ≤50 chars (hard cap 72), no
  trailing period.
- Body only when the "why" is not obvious from the diff. Explain intent and consequence, not a
  file-by-file recap of what the diff already shows.
- **Never** add a `Co-Authored-By: Claude` trailer, or any other AI attribution, to a commit.
- Rebuild and commit `assets/input_mirror/input_mirror` in the SAME commit as the `input_mirror.c`
  change it was built from. That binary is tracked and shipped; letting it drift from its source
  means the repo describes one daemon and runs another.

## Device realities that cost time
- The handheld republishes any external controller under its own vendor id (`0x2020`) and deletes the
  original node. That is why the real external pad often has no `/dev` entry of its own, and why a
  synthetic pad with a foreign vendor id never keeps one.
- `getevent` labels `0x130` as `BTN_GAMEPAD`; `BTN_SOUTH` and `BTN_A` are aliases of the same code.
  Asserting on the wrong alias reads as a forwarding bug that is not there.
- The input core drops an absolute event repeating its current value, so a synthetic axis burst must
  alternate values or half of it silently vanishes.
- The firmware's twin flattens the first tenth of each stick. Pads the kernel reads (PS3, generic) get it
  with or without the mirror; SDL pads do not.
- A dozen controls changing in one report crash `com.odin.mapping` (a stack buffer in `librsinput.so`),
  mirror or no mirror. Every twin and the built-in pad's node go with it. After one crash, replugging the
  same pad brought no twin back; another kind of pad did. Scripts should stagger such changes.
  Its crash dump of 2026-12-29 (PS4 pad, three buttons and a stick held, some 130 reports a second) says why, by the
  layout of its stack, not by its code: each change becomes several events (a button two, an axis one, a d-pad move
  four) in an array of 16, and the 17th lands on the stack's guard. Reports it reads together add up, so a few
  controls are enough when it falls behind. It reads the pad's own kernel node, mirror or no mirror. An Xbox 360 pad,
  which the daemon takes from the kernel, took 6720 such reports. The daemon now takes a republished SDL pad's own
  nodes by device number (`hold_unlisted_nodes`), which keeps the service from reading
  them: on the Odin its twin got 0 of 3 presses with PS4 and PS5 pads, and 3 of 3 without the grab (2026-12-29),
  over USB and over Bluetooth, where an Xbox One pad did the same. The
  same fast changes then ran for 40 s, 6720 reports, where 270 had crashed it. Pads the kernel reads through the twin
  (8BitDo, PS3, generic) are not protected: the twin is the source, so the service has to go on reading the pad. The log says "holding ... by its number", or "cannot hold" where a
  firmware has the grab, and all is then as before. A pad with a button always down at rest (the GameSir in Switch mode) is never taken. It also never closes the nodes of pads that
  left (1965 of them open then); whether that slows it is unknown.
- The Odin's built-in pad is called "Xbox Wireless Controller", as is every Xbox pad over Bluetooth, and so
  is that pad's twin. Tell the built-in one by its id (2020:0112), never by name alone.
- Bluetooth pads sleep on their own mid-session. A mirror that "stopped working" is usually that.

## Open questions (need hardware this repo's author does not have)
- **Does a firmware twin translate a pad with non-standard raw codes?** `DefaultMappingSeeder` skips
  the database default when the twin's KEY/ABS bits equal the internal pad's, on the theory that such
  a twin is the firmware's own template and already speaks the handheld's layout (applying the
  database entry, written for the REAL pad's raw codes, would translate twice). Verified only on the
  Odin with an 8BitDo Ultimate 2C in X-input mode: its twin carries the Odin pad's exact bits and none
  of the 8BitDo's own, and every control arrived with the Odin's codes — but the 8BitDo's raw codes
  are standard already, so the default was identity and could not show a double translation. Still
  unmeasured with a pad whose raw codes are NOT standard (Switch Pro, an 8BitDo in Switch/D-input
  mode, the DB entries with `x:b2,y:b3`).
- How to settle it: with the mirror stopped, run `adb shell getevent -lt /dev/input/eventN` on the
  twin node (the firmware-vendor entry carrying the pad's name in `/proc/bus/input/devices`), press
  A, B, X, Y, LB, RB, LT, RT, Select, Start, L3, R3, d-pad up/down/left/right, each stick fully right,
  in that order, and compare each code with what the internal pad sends for the same physical button.
  Same codes as the internal pad's layout: the rule holds. The pad's raw codes: the twin passes
  through and the rule must change. A worked capture of the 8BitDo case is in
  `docs/evdev/odin-8bitdo-2c-twin.txt`.
- The alternative considered was "skip when the twin's bits DIFFER from the real pad's". It agrees on
  the Odin, but it describes the pad rather than the firmware: it misfires when a firmware clones the
  real pad's bits and still translates its codes, and when a pad's own bits happen to equal the
  template. Revisit if a measurement contradicts the chosen rule.
- **Measured 2026-12-23, and it contradicts the rule:** the Odin's twin of a Hori Switch pad
  (0f0d:0092, posed by the Pico) has the internal pad's bits and still sends the pad's own, untranslated
  codes. It costs nothing today, since SDL reads that pad and the twin is only hidden; it would matter
  for a pad SDL has no driver for.
- **GameSir in Switch mode has no working ZL/ZR** (measured 2026-12-17, USB): every input report carries
  `0x80` in all three button bytes, ZL and ZR read as held at rest, and pressing them changes nothing
  in the report. Same on a PC's gamepad tester, so it is the pad, not SDL or the daemon. The daemon's
  rest reset keeps them from reaching Android as held; there is nothing to forward.
- **GameSir over Bluetooth:** `known_pads` in `sdl_map.c` tells the GameSir from the pad it passes as by
  its USB version, 0x0179. (The GUID's name CRC cannot: SDL renames every 054c:09cc "PS4 Controller", so
  a real DualShock 4 has the same one.) SDL reports version 0 for every Bluetooth pad, so there the
  GameSir falls back to "PS4 Controller" without the Select quirk. Telling it apart would take its
  Bluetooth name: read it with the pad paired in PS4 mode.
- **GameSir back buttons can carry a macro stored in the pad** (measured 2026-12-28): pressing the left one
  moved the left stick, then RB, Y, d-pad and A, with the same timing to a few ms every time, under every mode. It reads
  like a mirror pressing buttons by itself. M + the button, then the button again with nothing between, clears
  it, one mode at a time. In PS4 mode the right one sends a touch at (480, 466); whether every unit does is
  unknown.
- **Right stick not scrolling in mouse mode entered with a paddle** (reported once, 2026-12-28, 8BitDo Ultimate
  2C as 2dc8:301c; "with Select + R3 it does"). Not reproduced and not fixed. A later recording of an entry by
  L4 has 100 `REL_WHEEL` events and the page moved. Both ways in run `toggle_mouse_mode`, and host runs of
  entering, scrolling and leaving, by either way and in random order, never lost the wheel; real time and the
  main loop were not covered. A stick pushed about a third of its way scrolls one step every 1.7 s, which
  can pass for not scrolling. If it comes back, record `getevent -lt` on the handheld: with `REL_WHEEL` in it the
  fault is after the daemon, without it before.
- **Retroid Pocket 6:** the rule assumes its twin's bits equal its built-in pad's (2022:3001). Confirm
  with a `/proc/bus/input/devices` dump taken with an external pad connected.

## Known install quirk on Odin
- Install may fail with `Failed to parse APK file` / `avc ... Permission denied` even when build succeeds.
- Fallback: `adb install -r android/app/build/outputs/apk/debug/app-debug.apk`, then launch `com.odininputmirror/.MainActivity`.

## Agent-local files
- `.agents/` is intentionally gitignored; do not re-add it to tracking.
- Third-party skills under `.claude/skills/` stay untracked, but `skills-lock.json` IS tracked so a
  collaborator can reproduce the same tooling with `npx skills` — vendoring the skills themselves
  would mean redistributing other authors' work under this repo's licence.
- `.claude/skills/mirror-e2e/` is the exception and is tracked: it is this project's own e2e suite
  (see its `SKILL.md`), not reinstallable tooling. Its `build/` output stays ignored.
