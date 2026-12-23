# Pico test pad, stage 1: Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A Raspberry Pi Pico 2 WH plugged into the dock is an Xbox 360 pad to the Odin, and one button of it reaches the mirror's target.

**Architecture:** Firmware in C on pico-sdk. TinyUSB has no XInput class, so a small class driver registered through `usbd_app_driver_get_cb` claims the vendor interface. The USB bytes (descriptors, input report, rumble packet) live in a module with no SDK includes, so they are tested on the PC before any board exists. No WiFi in this stage.

**Tech Stack:** pico-sdk 2.3.1 (TinyUSB 0.18.0, commit 86ad6e56), Arm GNU Toolchain 15.2.rel1, picotool 2.3.1, the CMake 3.22.1 and Ninja already in the Android SDK.

**Spec:** the project handoff of 2026-12-23, "Pico como mando de prueba y pulido de SDL" (Parte 1). Stages 2 to 7 (WiFi control, rumble report, GameSir clone, mode switch, tests, Switch Pro) get their own plans.

## Global Constraints

- Local only: no push, no PR, work on `feat/pico-and-sdl-polish`. Conventional Commits, no AI attribution.
- Board: `PICO_BOARD=pico2_w`.
- Identity: `045e:028e`, class ff/ff/ff, interface ff/5d/01. For testing our own app only; the firmware is never shipped in the APK or a release.
- Downloads are pinned by version and SHA-256, cached in `%USERPROFILE%\.docking-enhancer\pico-cache`, refused on mismatch, as `scripts/build-sdl-deps.ps1` does.
- The Pico takes a dock USB port and the dock takes the Odin's, so device checks run over wireless adb.
- Warn the user before closing the app or rumbling, and say exactly when to press.

## Review Focus

1. **Host sleeps or the pad is replugged mid-press:** the next connection starts with every control at rest (Task 2, `reset`).
2. **SDL opens the pad twice (scan, then mirror):** the pad answers again after the interface is released and claimed (Task 4, step 4).
3. **OUT packets other than rumble (LED `01 03 xx`):** ignored, never read as rumble (Task 1).
4. **Host asks for the unknown vendor control request `c1 01`:** stalled, and the pad keeps working (Task 2).
5. **The dock gives little power:** the pad stays connected for 10 minutes (Task 4, step 5).

## Files

| File | Responsibility |
|---|---|
| `tools/pico-pad/xinput_proto.{h,c}` | Descriptors, report encoding, rumble parsing. No SDK includes. |
| `tools/pico-pad/xinput_driver.{h,c}` | TinyUSB class driver: endpoints and transfers. |
| `tools/pico-pad/main.c` | Board setup, TinyUSB descriptor callbacks, the one button. |
| `tools/pico-pad/tusb_config.h`, `CMakeLists.txt` | Build configuration. |
| `tools/pico-pad/VERSIONS` | Pinned downloads, in the format of `third-party/sdl/VERSIONS`. |
| `tools/pico-pad/test/proto_test.c`, `test/run.sh` | Host tests. |
| `scripts/build-pico-pad.ps1` | Fetch, verify, build the `.uf2`. |

---

### Task 1: The bytes, tested on the PC

**Interfaces:**
- Produces, in `xinput_proto.h`:

```c
#define XINPUT_EP_IN 0x81
#define XINPUT_EP_OUT 0x01
#define XINPUT_REPORT_LEN 20
enum { XB_A = 0x1000 };  // buttons as in bytes 2-3 of the report, little endian
struct xinput_state { uint16_t buttons; uint8_t lt, rt; int16_t lx, ly, rx, ry; };
extern const uint8_t xinput_device_desc[18];
extern const uint8_t xinput_config_desc[49];
void xinput_encode(const struct xinput_state *s, uint8_t out[XINPUT_REPORT_LEN]);
// 1 and both motors when `p` is a rumble packet, else 0.
int xinput_parse_rumble(const uint8_t *p, size_t len, uint8_t *strong, uint8_t *weak);
```

- [ ] **Step 1:** Write `test/proto_test.c`, with `run.sh` using the flags of `android/app/src/test/native/run.sh` (ASan and UBSan included). Assertions:
  - at rest the report is `00 14` followed by 18 zero bytes;
  - `XB_A` gives byte 2 = `00`, byte 3 = `10`; `lx = -32768` gives bytes 6-7 = `00 80`; `rt = 255` gives byte 5 = `ff`;
  - `00 08 00 80 40 00 00 00` is rumble, strong `80`, weak `40`; `01 03 02` and a 4-byte `00 08 00 80` are not;
  - the device descriptor carries `5e 04 8e 02` at offset 8 and class `ff ff ff` at offset 4;
  - the configuration's wTotalLength is 49 and walking it by bLength ends exactly at 49.
- [ ] **Step 2:** `sh tools/pico-pad/test/run.sh` in WSL. Expected: does not compile yet.
- [ ] **Step 3:** Implement. The configuration after its 9-byte header (1 interface, bus powered, 500 mA):

```
09 04 00 00 02 ff 5d 01 00
11 21 00 01 01 25 81 14 00 00 00 00 13 01 08 00 00
07 05 81 03 20 00 04
07 05 01 03 20 00 08
```

- [ ] **Step 4:** Run again. Expected: all pass.
- [ ] **Step 5:** Commit `feat(pico): add the Xbox 360 wire format`.

### Task 2: Class driver and firmware

**Interfaces:**
- Consumes: everything in `xinput_proto.h`.
- Produces, in `xinput_driver.h`:

```c
// Queues a report. false while the last one is in flight or the pad is not configured.
bool xinput_send(const struct xinput_state *s);
// Implemented by main.c; called from tud_task().
void xinput_on_rumble(uint8_t strong, uint8_t weak);
```

- [ ] **Step 1:** `xinput_driver.c`: `usbd_app_driver_get_cb` returns one `usbd_class_driver_t`.
  - `open` accepts only ff/5d/01, opens both endpoints, arms OUT, and returns 40 (interface + 17-byte descriptor + two endpoints); any other interface returns 0.
  - `reset` forgets the endpoints and any pending report. `control_xfer_cb` returns false, which stalls.
  - `xfer_cb` on OUT parses rumble, then arms OUT again whatever the packet was.
- [ ] **Step 2:** `main.c`: the button is BOOTSEL, read every 10 ms with `get_bootsel_button()` from pico-examples `picoboard/button` (BSD-3, keep its notice). A report goes out only when the state changes, and once at rest on `tud_mount_cb`.
- [ ] **Step 3:** The rumble echo, so a test needs nobody at the board: 500 ms after a rumble whose motors are not both 0, press A for 100 ms. At most one echo pending. Stage 2 removes it.
- [ ] **Step 4:** Commit with Task 3, whose build is what checks it.

### Task 3: Reproducible build

- [ ] **Step 1:** Fill `VERSIONS`: pico-sdk tag 2.3.1, TinyUSB at 86ad6e56c1700e85f1c5678607a762cfe3aa2f47 (GitHub source archives leave submodules out, so it unpacks into `lib/tinyusb`), Arm GNU 15.2.rel1 mingw-w64 zip (296 MB), picotool-2.3.1-x64-win.zip from pico-sdk-tools v2.3.1-0. Compute each SHA-256 on first download and compare it with the publisher's where there is one.
- [ ] **Step 2:** `scripts/build-pico-pad.ps1` builds out of tree in `%USERPROFILE%\.docking-enhancer\pico-build`, because the repo path has a space and OneDrive syncs it. Warnings are errors for our files.
- [ ] **Step 3:** Run it. Expected: `pico-pad.uf2`, and `picotool info` on it reports an RP2350 ARM image.
- [ ] **Step 4:** Run it with one digit of a hash changed. Expected: it refuses and builds nothing. Restore it.
- [ ] **Step 5:** Commit `feat(pico): pose as an Xbox 360 pad`.

### Task 4: On the PC, then on the Odin (needs the board)

- [ ] **Step 1:** The user holds BOOTSEL while plugging the Pico into the PC; copy the `.uf2` to the drive that appears.
- [ ] **Step 2:** Windows lists "Xbox 360 Controller for Windows"; in `joy.cpl`, BOOTSEL lights button 1.
- [ ] **Step 3:** With the Odin on the USB cable, `adb tcpip 5555` and `adb connect <ip>:5555`. The user moves the Pico and the Odin to the dock.
- [ ] **Step 4:** Run `input_mirror --scan` twice. Expected both times: one line with `xbox360` and `045e:028e`.
- [ ] **Step 5:** Start the mirror from the app and capture the target with `getevent -lt`. Expected: `input sdl xbox360` in the heartbeat; the activation buzz brings back one `BTN_GAMEPAD` DOWN and UP; BOOTSEL gives another pair; after 10 minutes the pad is still there and the mirror started once.
- [ ] **Step 6:** Write what the dock and power did in `tools/pico-pad/README.md`, and commit.

## Before our firmware: a 5-minute check

GP2040-CE publishes a `Pico2` build (0.7.12 and 0.8.0) with an XInput mode. Flashing it first tells a dock or cable problem from a bug of ours. Unverified: that the Pico2 build runs on the 2 WH, which has the same chip plus the radio.
