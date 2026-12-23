# Game rumble on the external controller

Goal: games' vibration reaches the external controller while the mirror runs, and the handheld's
body stops vibrating.

- **Phase 1.** The daemon creates a uinput "rumble sink" with `FF_RUMBLE` and sets
  `Settings.System vibrate_input_devices=1`, so Android redirects system vibrations to it (proven on
  the Odin: exact effects arrive, the body stops vibrating). Each effect is replicated 1:1 onto the
  real pad with `EVIOCSFF`.
- **Phase 2.** For XInput 360 pads over USB/dongle (8BitDo Ultimate 2C dongle in X-input,
  `2dc8:310a`, which the Odin's kernel doesn't drive; the knock-off 360 dongle `045e:028e` bound to
  xpad without FF), the daemon acts as a user-space 360 driver ported from Linux xpad (GPL-2.0, same
  licence; credit in `NOTICE.md`, keep xpad's copyright header in the new file): reads reports over
  usbfs, turns them into evdev events for the mirror, and sends rumble with the 360 packet.

Reference code that already worked on the Odin: local branch `spike/gamesir-rumble`
(`rumble_sink.c` 87288e7, a4b4484; `x360_rumble.c` cef2e74, 4abd599, c1ea477). Reference only; not
merged.

## Workflow rules

- Never push, never open PRs. Branch `feat/game-rumble` from `development`; merge locally into
  `development` at the end.
- Conventional Commits, no AI attribution trailer.
- Rebuild `assets/input_mirror/input_mirror` (+ `.sha256`) with `scripts/build-input-mirror.ps1` in
  the same commit as every daemon C change; verify with `scripts/check-input-mirror-sync.ps1`.
- Device installs: `:app:assembleDebug -PforceDock=true`; `FORCE_DOCK_MODE_FOR_DEV` never committed
  as true.
- A daemon change is not done until the on-device e2e suite passes.
- Host tests: `sh android/app/src/test/native/run.sh`. Unit tests (from `android/`):
  `./gradlew :domain:test :data:testDebugUnitTest :app:testDebugUnitTest`.
- App UI is English; use the exact strings below.
- Where this brief conflicts with the code, keep the intent, follow the code, and note the
  deviation in the commit body.

## Global constraints

- Sink: name "Docking Enhancer Rumble", `EV_FF` with `FF_RUMBLE`, `ff_effects_max` 16, `EV_KEY` with
  only `KEY_F24` (Android classes it KEYBOARD|VIBRATOR, never gamepad).
- Setting: save the previous value of `settings get system vibrate_input_devices` into its own state
  file (`--rumble-state-file`) BEFORE changing, then put 1. On sink destroy restore it
  (`settings delete system vibrate_input_devices` if it was null). `--heal` restores it too.
- Toggle "Controller rumble" on the main screen ("Game vibration goes to the external controller
  instead of the handheld."), default ON, travels in the config as `"rumble": true` and applies live
  (create/destroy sink without restarting the mirror; generation echo as today).
- Heartbeat gains a line `rumble ok|no_ff|off`.
- Any FF or usbfs failure turns off only rumble, with a log line; button mirroring never stops
  because of it.
- Card hint when rumble is `no_ff`: "This controller can't rumble in its current mode." plus, for
  known models: GameSir Tegenaria Lite (`3537:1093`, `3537:1094`): "For rumble, switch it to PS4
  mode: hold Home + B for 2 s." 8BitDo Ultimate 2C (`2dc8:301c`, `2dc8:301b`): "For rumble, use its
  2.4G dongle in X-input mode: hold X while turning it on." (the 8BitDo one is added with phase 2).
- Private pad node: mknod in `/dev` (NOT `/dev/input`; `/data` is nodev), open `O_RDWR`, unlink
  immediately (the fd survives), so nothing to heal.

## Review focus

Each has a test in the owning task:

- daemon dies with the setting at 1 → `--heal` restores it even with no hidden nodes;
- previous value "1"/"0" restored exactly;
- a 17th upload or an erase of an unknown id is answered with an error and doesn't touch the id
  table;
- source is the firmware twin (vendor 0x2020, no FF) → real pad found by uniq+name;
- two pads of the same model without uniq → no output (better no rumble than the wrong pad);
- phase 2: short or non-input reports (0x08 status, LED) produce no events.

## Task 0: pad output (pad_out.c/.h) + activation buzz

- `pad_out.h`: `struct pad_candidate { char event_dir[64]; char name[128]; char uniq[64]; unsigned
  vendor; int has_ff_rumble; dev_t rdev; }`; `int pad_out_pick(const struct pad_candidate *source,
  const struct pad_candidate *all, int count)` (pure: the source itself if it has FF; else the only
  FF candidate with equal non-empty uniq; else the only FF candidate with the same name; ambiguity →
  -1); `int pad_out_scan(struct pad_candidate *out, int max)` reading
  `/sys/class/input/event*/device/{name,uniq,id/vendor,capabilities/ff}` and `dev` (FF_RUMBLE = bit
  0x50 of the hex bitmap); `struct pad_out { int fd; ...function pointers for upload/play/erase so
  host tests can fake them, like run_command today }`; `int pad_out_open(struct pad_out *o, int
  source_fd)`; `int pad_out_rumble(struct pad_out *o, unsigned short strong, unsigned short weak,
  unsigned short duration_ms)`; `void pad_out_close(struct pad_out *o)`.
- Private node `/dev/de_ff_<pid>` with the same SELinux label `hide_nodes.c` gives a restored node:
  extract the mknod + `setxattr("security.selinux")` block from `restore_hidden_nodes` into `int
  make_input_node(const char *path, dev_t rdev)` in `hide_nodes.h` and use it from both places
  (existing restore tests must pass unchanged).
- config: `int activation_buzz`, key `"activation_buzz"`, default 1. After the grab and after
  `write_hidden_state`: `pad_out_open`; if `activation_buzz`, `pad_out_rumble(0x8000, 0x8000, 150)`.
  Close on exit. (Its Settings toggle comes later in another plan; default on.)
- Tests: `test_pick_ff_node_source_has_ff`, `test_pick_ff_node_prefers_real_pad` (twin 0x2020 no FF
  uniq "aa:bb" + real 0x054c FF same uniq → real), `test_pick_ff_node_by_name_without_uniq`,
  `test_pick_ff_node_ambiguous_returns_none`, `test_pick_ff_node_none`,
  `test_config_activation_buzz_default_on`.
- Commit: `feat(daemon): buzz the controller when the mirror starts`

## Task 1: sink + effect replication (rumble_sink.c/.h, pad_out generic effects)

- pad_out: `int pad_out_upload(struct pad_out *o, const struct ff_effect *effect, int real_id)` (-1
  = new; returns real id or -1), `int pad_out_play(struct pad_out *o, int real_id, int count)` (0 =
  stop), `int pad_out_erase(struct pad_out *o, int real_id)`.
- `struct ff_map { int real_id[16]; }`; `ff_map_init`, `ff_map_get` (-1 if absent/out of range),
  `ff_map_set` (-1 if sink_id not 0..15), `ff_map_clear`.
- `struct rumble_sink { int fd; struct ff_map map; struct pad_out *out; }`; `rumble_sink_create`;
  `rumble_sink_handle` (on POLLIN: `EV_UINPUT` `UI_FF_UPLOAD`/`UI_FF_ERASE` with
  `UI_BEGIN_FF_*`/`UI_END_FF_*`, and `EV_FF` play/stop); `rumble_sink_destroy` (stop playing
  effects, destroy device). An effect the real pad rejects is answered with an error to the sink.
- Tests: `test_ff_map_roundtrip`, `test_ff_map_out_of_range`, `test_ff_map_full_rejects_upload`
  (-ENOSPC, table unchanged), `test_sink_upload_replicates` (fake pad_out gets the same ff_effect,
  real_id -1), `test_sink_play_stop_maps_ids` (sink 0 → real 5).
- Commit: `feat(daemon): mirror system rumble onto the pad`

## Task 2: Android setting, --heal, loop

- `vibrate_setting.c/.h`: `int vibrate_setting_restore_command(const char *previous, char *out,
  size_t size)` (pure: NULL or "null" → delete; digits only → put <value>; anything else → delete);
  `int vibrate_setting_save(const char *state_path)`; `int vibrate_setting_restore(const char
  *state_path)` (restore and delete the file).
- `input_mirror.c`: `--rumble-state-file PATH`; `--heal` also restores the setting; the sink fd
  joins the poll; `apply_config` creates/destroys the sink on `"rumble"` (config int `rumble`
  default 1); `enum rumble_state { RUMBLE_OFF, RUMBLE_NO_FF, RUMBLE_OK }` → heartbeat line (grow the
  heartbeat buffer as needed). `pad_out_open` failed → `RUMBLE_NO_FF`, no sink, setting untouched.
  Exit order: destroy sink, restore setting, then today's cleanup (hidden nodes first stays the top
  priority).
- Tests: `test_restore_command_null`, `test_restore_command_keeps_previous_value`,
  `test_restore_command_rejects_garbage` ("1; reboot" → delete),
  `test_heal_restores_vibrate_setting_alone`, `test_heartbeat_reports_rumble`,
  `test_config_rumble_off_destroys_sink`.
- Commit: `feat(daemon): route game rumble to the controller`

## Task 3: app toggle, state, hint

- `MirrorSettings`/`MirrorStatus` `rumble: Boolean = true`; `MirrorSettingsRepository`/Android impl
  `setRumbleEnabled` (bumps generation); configJson `"rumble"`; `--rumble-state-file` at launch and
  in `healOrphanedHideNodes` (which now also runs when only that file exists);
  `InputMirrorFiles.rumbleStateFile`; new domain `DaemonHeartbeat(generation: Long?, rumble:
  RumbleState?)` with `enum RumbleState { OK, NO_FF, OFF }` and `internal fun parseHeartbeat(lines)`
  in data, `appliedConfigGeneration` uses it; `MirrorProcessRepository.readHeartbeat():
  DaemonHeartbeat? = null`; `MirrorViewModel`/`MirrorScreen` toggle + card hint when `NO_FF`; domain
  `object RumbleHints { fun hintFor(vendorId: Int, productId: Int): String? }` using the REAL pad's
  ids (mappingKey), not the twin's.
- Tests: `heartbeatParsesRumble`, `configJsonCarriesRumble`, `healRunsWithOnlyRumbleState`,
  `gamesirHint` (contains "Home + B"), `unknownPadHasNoHint`.
- Commit: `feat(app): add controller rumble toggle and hints`

## Task 4: verify phase 1 on the Odin

- e2e additions with a vgamepad created with `EV_FF`/`FF_RUMBLE`: (a) mirror on, `cmd
  vibrator_manager synced -f oneshot 300` → vgamepad gets an upload + play of 300 ms; (b) `dumpsys
  input` shows the sink without the gamepad class; (c) stop mirror → setting back to previous; (d)
  kill -9 then `--heal` → same; (e) `"rumble": false` via reload → sink gone, daemon pid unchanged.
  Activation buzz: vgamepad receives a ~150 ms effect at start; with `activation_buzz` false
  nothing; without FF the mirror still starts.
- Install the debug build with the flag. Ask the user: GameSir in PS4 mode (Home+B), a game that
  vibrates → pad vibrates, Odin doesn't; undock → Odin vibrates again; 8BitDo over Bluetooth → card
  shows the hint.
- Revert flag, clean status.

## Task 5: detect + claim XInput (xinput_usb.c/.h)

- `struct xinput_id { unsigned short vendor, product; const char *name; }` + the `XTYPE_XBOX360`
  device table from current upstream xpad (includes `2dc8:310a`). `int xinput_iface_matches(cls,
  subcls, proto)` → 1 for ff/5d/01. `int xinput_usb_scan(const char *sysfs_root, struct
  xinput_usb_dev *out, int max)`: walk `<root>/bus/usb/devices/*:*`, match by class (like Windows)
  or table; record bus, dev, iface, IN/OUT endpoints, whether a driver holds it. `int
  xinput_usb_claim(...)`: open `/dev/bus/usb/BBB/DDD`, `USBDEVFS_DISCONNECT` if a driver holds it,
  `CLAIMINTERFACE`, init: control IN 0xC1/0x01/0x0100 len 20 (may fail, fine) + LED packet `01 03
  02` to OUT (the 8BitDo only starts streaming after it). `void xinput_usb_release(...)`:
  `RELEASEINTERFACE` + `USBDEVFS_CONNECT`. `--usb-state-file` with "bus dev iface"; `--heal` does
  CONNECT on what it lists.
- Tests: `test_xinput_class_match`, `test_xinput_table_has_8bitdo_2c`,
  `test_xinput_scan_parses_sysfs` (fake sysfs tree in a temp dir), `test_usb_state_roundtrip`.
- Commit: `feat(daemon): claim XInput 360 pads over usbfs`

## Task 6: 360 reports → evdev, rumble

- `int x360_parse(const unsigned char *report, int length, const struct x360_state *prev, struct
  input_event *out, int max, struct x360_state *next)`: exactly like `xpad360_process_packet` (take
  the byte/bit layout from upstream source, not memory): buttons
  BTN_SOUTH/EAST/NORTH/WEST/TL/TR/SELECT/START/MODE/THUMBL/THUMBR, d-pad ABS_HAT0X/HAT0Y, sticks
  ABS_X/Y/RX/RY (Y inverted like xpad), triggers ABS_Z/ABS_RZ 0..255; emit only changes +
  SYN_REPORT. `void x360_axis_ranges(struct axis_range *out)`. `int x360_rumble_packet(strong, weak,
  out[8])` → `00 08 00 <strong> <weak> 00 00 00`. A pad_out backed by usbfs: own effect table; play
  sends the packet and the loop schedules the stop by duration.
- Tests: `test_x360_a_button` (byte 3 = 0x10 → BTN_SOUTH 1 + SYN; same report again → nothing),
  `test_x360_dpad_to_hat`, `test_x360_left_stick`, `test_x360_triggers`,
  `test_x360_ignores_non_input_reports`, `test_x360_rumble_packet`.
- Commit: `feat(daemon): translate XInput 360 reports`

## Task 7: mirror with a usbfs source

- Source arg can be `usb:BBB:DDD:IFACE`: no EVIOCGRAB, no nodes to hide; async interrupt URBs
  (`USBDEVFS_SUBMITURB` / `REAPURBNDELAY`, usbfs fd in poll with POLLOUT); events from `x360_parse`
  go through the same path as evdev (capture, combos, mouse, forward); pad_out is the usbfs one;
  ENODEV ends the run through normal shutdown.
- Tests: `test_source_arg_usb`, `test_usb_events_reach_combos` (Select+Start held 3 s fires
  kill-app), `test_usb_unplug_ends_run`.
- Commit: `feat(daemon): mirror an XInput pad read over usbfs`

## Task 8: app lists and picks USB XInput pads

- `AndroidInputDeviceRepository`: besides `/proc/bus/input/devices`, scan `/sys/bus/usb/devices`
  via PServer for ff/5d/01; list a pad once even if the Odin's xpad also publishes it as evdev (the
  usbfs entry wins because it can rumble). `ControllerDevice` path `usb:BBB:DDD:IFACE`, stableId =
  the USB port path (survives the daemon detaching xpad). `--usb-state-file` at launch and heal.
  Check `ResolveAutoMirrorDecisionUseCase` if it compares `/dev/input` paths. Add the 8BitDo hint.
- Tests: `usbXInputPadIsListed`, `xpadBoundPadListedOnce`, `detachKeepsTheSameController` (decision
  Running, not StopForSourceChange), `startRequestCarriesUsbSource` (hideNodes empty).
- Commit: `feat(app): mirror XInput pads the kernel cannot drive`

## Task 9: verify phase 2

- Full e2e. Install the debug build with the flag. Ask the user: 8BitDo 2C with dongle in X-input →
  appears in the app, mirror takes it, all buttons/axes in Gamepad Tester, a game makes it vibrate,
  undock frees the dongle; 360 dongle: same, and after the mirror it returns to xpad; kill -9 with
  the 360 claimed → heal returns it to xpad.
- Revert flag, clean status.

## Finish

Dispatch one fresh reviewer on the whole branch diff vs `development`; fix what it finds; rerun
host + unit tests (+ e2e if the daemon changed); then merge `feat/game-rumble` into `development`
locally (no push).
