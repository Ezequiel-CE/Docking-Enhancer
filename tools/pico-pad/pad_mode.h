// The controllers this pad can pose as. No SDK includes: the host tests build the modes too.
#pragma once

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#define PAD_USB_MAX 64     // the most a full-speed interrupt endpoint carries
#define PAD_PACKET_MAX 80  // Bluetooth packets are longer

// Named by position, as on an Xbox pad: XB_A is the bottom face button on every mode.
enum {
    XB_UP = 0x0001, XB_DOWN = 0x0002, XB_LEFT = 0x0004, XB_RIGHT = 0x0008,
    XB_START = 0x0010, XB_BACK = 0x0020, XB_L3 = 0x0040, XB_R3 = 0x0080,
    XB_LB = 0x0100, XB_RB = 0x0200, XB_GUIDE = 0x0400,
    PAD_EXTRA = 0x0800,  // touchpad click or Capture, where the pad has one
    XB_A = 0x1000, XB_B = 0x2000, XB_X = 0x4000, XB_Y = 0x8000,
};

// Sticks are positive to the right and up.
struct pad_state {
    uint16_t buttons;
    uint8_t lt, rt;
    int16_t lx, ly, rx, ry;
};

struct pad_bluetooth {
    uint16_t vid, pid, version;
    uint8_t longest;  // longer packets are cut to this
};

struct pad_mode {
    const char *name;             // as the `mode` order spells it
    const struct pad_bluetooth *bluetooth;  // NULL for a USB pad; otherwise there are no USB descriptors
    const uint8_t *device_desc;   // 18 bytes
    const uint8_t *config_desc;
    const uint8_t *report_desc;   // NULL when the pad is not HID
    uint16_t report_desc_len;
    const char *maker, *product;  // Latin-1
    bool has_serial;
    uint16_t period_ms;           // how often it talks with nothing changed; 0 is never

    // A new connection starts. May be NULL, like the functions below but `next`.
    void (*reset)(void);
    // Writes the next packet to `out` and returns its length, or 0 with nothing to say. Called when the
    // state changed, when the host sent something, and every period_ms.
    size_t (*next)(const struct pad_state *s, uint8_t out[PAD_PACKET_MAX]);
    // The host sent an output report, by either pipe; its report id comes first.
    void (*out)(const uint8_t *p, size_t len);
    // A feature report, id first; NULL when the pad has no such report.
    const uint8_t *(*feature)(uint8_t id, size_t *len);
};

extern const struct pad_mode mode_xbox360, mode_xboxone, mode_ps3, mode_ps4, mode_ps5, mode_switch,
    mode_switchpro, mode_generic, mode_xboxonebt, mode_ps4bt, mode_ps5bt, mode_switchprobt;

// NULL past the last one.
const struct pad_mode *pad_mode_at(size_t i);
const struct pad_mode *pad_mode_find(const char *name);

// Packets a mode owes the host, sent before its next input. A full queue drops the packet.
void pad_reply(const uint8_t *p, size_t len);
bool pad_reply_take(uint8_t out[PAD_PACKET_MAX], size_t *len);
void pad_reply_clear(void);

// Implemented by main.c and the tests: the motors, in the units of each pad.
void pad_on_rumble(uint8_t strong, uint8_t weak);

// What the modes share.
void put16(uint8_t *p, uint16_t v);
uint8_t axis8(int16_t v);       // 0..255, 0x80 centred
uint8_t axis8_down(int16_t v);  // the same, growing downwards
uint8_t hat8(uint16_t buttons); // 0 is up, clockwise; 8 centred
// Bit i of the result is the button in from[i]; 0 leaves the bit clear.
uint16_t pick_buttons(uint16_t buttons, const uint16_t *from, size_t n);
#define PICK(buttons, ...) \
    pick_buttons(buttons, (const uint16_t[]){__VA_ARGS__}, sizeof((const uint16_t[]){__VA_ARGS__}) / 2)

#define USB_DEVICE_DESC(cls, sub, proto, vid, pid, version, serial) \
    {18, 0x01, 0x00, 0x02, cls, sub, proto, 64, (vid) & 0xff, (vid) >> 8, (pid) & 0xff, (pid) >> 8, \
     (version) & 0xff, (version) >> 8, 1, 2, serial, 1}

// One HID interface with an IN and an OUT endpoint, bus powered, 500 mA.
#define HID_CONFIG_DESC(report_len, ep_out, interval) \
    {9, 0x02, 41, 0, 1, 1, 0, 0x80, 250, \
     9, 0x04, 0, 0, 2, 0x03, 0, 0, 0, \
     9, 0x21, 0x11, 0x01, 0, 1, 0x22, (report_len) & 0xff, (report_len) >> 8, \
     7, 0x05, 0x81, 0x03, 64, 0, interval, \
     7, 0x05, ep_out, 0x03, 64, 0, interval}
