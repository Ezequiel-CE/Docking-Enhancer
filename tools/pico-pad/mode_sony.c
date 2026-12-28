// The three PlayStation pads. Linux and SDL read feature reports from each before they use it.
#include <string.h>

#include "mode_data.h"
#include "pad_mode.h"

static uint8_t counter;
static uint8_t contact[2][4];  // the two fingers as PS4 and PS5 send them: number, then x and y, 12 bits each
static uint8_t next_contact;

static void reset(void) {
    counter = 0;
    memset(contact, 0, sizeof contact);
    contact[0][0] = contact[1][0] = 0x80;  // lifted
    next_contact = 1;
}

// Each touch gets a number, kept with the high bit set once the finger leaves. Checked against SDL 3.4.0.
static void touch(const struct pad_state *s, uint16_t height, uint8_t *first, uint8_t *second) {
    for (int i = 0; i < 2; i++) {
        uint8_t *c = contact[i];
        if (!s->finger[i].down) {
            c[0] |= 0x80;
            continue;
        }
        if (c[0] & 0x80) {
            c[0] = next_contact;
            next_contact = (next_contact + 1) & 0x7f;
        }
        uint16_t x = s->finger[i].x, y = s->finger[i].y < height ? s->finger[i].y : height - 1;
        c[1] = (uint8_t)x;
        c[2] = (uint8_t)((x >> 8 & 0x0f) | (y & 0x0f) << 4);
        c[3] = (uint8_t)(y >> 4);
    }
    memcpy(first, contact[0], 4);
    memcpy(second, contact[1], 4);
}

// The two button bytes PS4 and PS5 share, after the hat.
static void ds_buttons(const struct pad_state *s, uint8_t *p) {
    uint32_t b = s->buttons;
    p[0] = (uint8_t)(hat8(b) | PICK(b, 0, 0, 0, 0, XB_X, XB_A, XB_B, XB_Y));
    p[1] = (uint8_t)(PICK(b, XB_LB, XB_RB, 0, 0, XB_BACK, XB_START, XB_L3, XB_R3) | (s->lt > 0) << 2 | (s->rt > 0) << 3);
    p[2] = (uint8_t)PICK(b, XB_GUIDE, PAD_EXTRA);
}

static void sticks(const struct pad_state *s, uint8_t *p) {
    p[0] = axis8(s->lx);
    p[1] = axis8_down(s->ly);
    p[2] = axis8(s->rx);
    p[3] = axis8_down(s->ry);
}

// ---- PS3 ----

static const uint8_t ps3_device[] = USB_DEVICE_DESC(0, 0, 0, 0x054c, 0x0268, 0x0100, 0);
static const uint8_t ps3_config[] = HID_CONFIG_DESC(sizeof ps3_report_desc, 0x02, 1);

static size_t ps3_next(const struct pad_state *s, uint8_t out[PAD_PACKET_MAX]) {
    uint32_t b = s->buttons;
    memset(out, 0, 49);
    out[0] = 0x01;
    out[2] = (uint8_t)PICK(b, XB_BACK, XB_L3, XB_R3, XB_START, XB_UP, XB_RIGHT, XB_DOWN, XB_LEFT);
    out[3] = (uint8_t)(PICK(b, 0, 0, XB_LB, XB_RB, XB_Y, XB_B, XB_A, XB_X) | (s->lt > 0) | (s->rt > 0) << 1);
    out[4] = (uint8_t)PICK(b, XB_GUIDE);
    sticks(s, out + 6);
    // How hard each button is pressed, which is also how the triggers report.
    static const uint32_t pressure[] = {XB_UP, XB_RIGHT, XB_DOWN, XB_LEFT, 0, 0, XB_LB, XB_RB, XB_Y, XB_B, XB_A, XB_X};
    for (size_t i = 0; i < sizeof pressure / sizeof *pressure; i++) out[14 + i] = b & pressure[i] ? 0xff : 0;
    out[18] = s->lt;
    out[19] = s->rt;
    out[29] = 0x02;  // plugged in
    out[30] = 0xee;  // charging
    out[31] = 0x10;  // wired
    for (int i = 41; i < 49; i += 2) {  // lying still; these are high byte first
        out[i] = 0x01;
        out[i + 1] = 0xff;
    }
    return 49;
}

static void ps3_out(const uint8_t *p, size_t len) {
    if (len < 6 || p[0] != 0x01) return;
    // Linux leaves out the report id, only for this pad: a padding byte of 1 stands first, then 0xff, how long.
    const uint8_t *weak = p + (p[1] == 0xff ? 2 : 3);
    pad_on_rumble(weak[2], weak[0]);  // the weak motor is only on or off
}

static const uint8_t *ps3_feature(uint8_t id, size_t *len) {
    static const uint8_t f2[17] = {0xf2, 0xff, 0xff, 0x00, 0x00, 0x11, 0x22, 0x33, 0x44, 0x55};  // its address, made up
    static const uint8_t f5[8] = {0xf5};                                                        // paired to none
    if (id == 0xf2) return *len = sizeof f2, f2;
    if (id == 0xf5) return *len = sizeof f5, f5;
    return NULL;
}

const struct pad_mode mode_ps3 = {
    .name = "ps3",
    .device_desc = ps3_device,
    .config_desc = ps3_config,
    .report_desc = ps3_report_desc,
    .report_desc_len = sizeof ps3_report_desc,
    .maker = "Sony",
    .product = "PLAYSTATION(R)3 Controller",
    .period_ms = 10,
    .next = ps3_next,
    .out = ps3_out,
    .feature = ps3_feature,
};

// ---- PS4 ----

static const uint8_t ps4_device[] = USB_DEVICE_DESC(0, 0, 0, 0x054c, 0x09cc, 0x0100, 0);
static const uint8_t ps4_config[] = HID_CONFIG_DESC(sizeof ps4_report_desc, 0x03, 5);

static size_t ps4_next(const struct pad_state *s, uint8_t out[PAD_PACKET_MAX]) {
    memset(out, 0, 64);
    out[0] = 0x01;
    sticks(s, out + 1);
    ds_buttons(s, out + 5);
    out[7] |= (uint8_t)(counter << 2);
    out[8] = s->lt;
    out[9] = s->rt;
    put16(out + 10, (uint16_t)(counter * 750));  // 5.33 us ticks, 4 ms a report
    out[30] = s->battery == BATTERY_USED ? s->level : s->battery == BATTERY_CHARGING ? 0x10 | s->level : 0x1b;
    out[33] = 1;  // touch records that follow: Linux reads no more than these
    out[34] = counter;
    touch(s, 942, out + 35, out + 39);
    counter++;
    return 64;
}

static void ps4_out(const uint8_t *p, size_t len) {
    if (len >= 6 && p[0] == 0x05 && (p[1] & 1)) pad_on_rumble(p[5], p[4]);
}

static const uint8_t *ps4_feature(uint8_t id, size_t *len) {
    switch (id) {
        case 0x02: return *len = sizeof ps4_feature_02, ps4_feature_02;
        case 0x12: return *len = sizeof ps4_feature_12, ps4_feature_12;
        case 0x81: return *len = sizeof ps4_feature_81, ps4_feature_81;
        case 0xa3: return *len = sizeof ps4_feature_a3, ps4_feature_a3;
        default: return NULL;
    }
}

const struct pad_mode mode_ps4 = {
    .name = "ps4",
    .device_desc = ps4_device,
    .config_desc = ps4_config,
    .report_desc = ps4_report_desc,
    .report_desc_len = sizeof ps4_report_desc,
    .maker = "Sony Interactive Entertainment",
    .product = "Wireless Controller",
    .period_ms = 4,
    .reset = reset,
    .next = ps4_next,
    .out = ps4_out,
    .feature = ps4_feature,
};

// ---- PS5 ----

static const uint8_t ps5_device[] = USB_DEVICE_DESC(0, 0, 0, 0x054c, 0x0ce6, 0x0100, 0);
static const uint8_t ps5_config[] = HID_CONFIG_DESC(sizeof ps5_report_desc, 0x03, 4);

static size_t ps5_next(const struct pad_state *s, uint8_t out[PAD_PACKET_MAX]) {
    static uint32_t ticks;
    memset(out, 0, 64);
    out[0] = 0x01;
    sticks(s, out + 1);
    out[5] = s->lt;
    out[6] = s->rt;
    out[7] = counter++;
    ds_buttons(s, out + 8);
    ticks += 12000;  // a third of a microsecond each, 4 ms a report
    put16(out + 28, (uint16_t)ticks);
    put16(out + 30, (uint16_t)(ticks >> 16));
    touch(s, PAD_TOUCH_HEIGHT, out + 33, out + 37);
    out[53] = s->battery == BATTERY_USED ? s->level : s->battery == BATTERY_CHARGING ? 0x10 | s->level : 0x2a;
    return 64;
}

static void ps5_out(const uint8_t *p, size_t len) {
    if (len < 5 || p[0] != 0x02) return;
    // Rumble lasts while its bit stays set: SDL stops it by leaving the bit out, Linux by sending zeros.
    bool on = p[1] & 3;
    pad_on_rumble(on ? p[4] : 0, on ? p[3] : 0);
}

static const uint8_t *ps5_feature(uint8_t id, size_t *len) {
    static const uint8_t pairing[20] = {0x09, 0x55, 0x44, 0x33, 0x22, 0x11, 0x00, 0x08, 0x25};  // its address, made up
    switch (id) {
        case 0x05: return *len = sizeof ps5_feature_05, ps5_feature_05;
        case 0x09: return *len = sizeof pairing, pairing;
        case 0x20: return *len = sizeof ps5_feature_20, ps5_feature_20;
        default: return NULL;
    }
}

const struct pad_mode mode_ps5 = {
    .name = "ps5",
    .device_desc = ps5_device,
    .config_desc = ps5_config,
    .report_desc = ps5_report_desc,
    .report_desc_len = sizeof ps5_report_desc,
    .maker = "Sony Interactive Entertainment",
    .product = "DualSense Wireless Controller",
    .period_ms = 4,
    .reset = reset,
    .next = ps5_next,
    .out = ps5_out,
    .feature = ps5_feature,
};

// ---- DualSense Edge: a DualSense with two paddles and two function buttons ----
// Its report descriptor is taken to be the DualSense's: ours was not read from a real one.

static const uint8_t ps5edge_device[] = USB_DEVICE_DESC(0, 0, 0, 0x054c, 0x0df2, 0x0100, 0);

static size_t ps5edge_next(const struct pad_state *s, uint8_t out[PAD_PACKET_MAX]) {
    size_t len = ps5_next(s, out);
    out[10] |= (uint8_t)PICK(s->buttons, 0, 0, 0, 0, PAD_FNL, PAD_FNR, PAD_L4, PAD_R4);
    return len;
}

const struct pad_mode mode_ps5edge = {
    .name = "ps5edge",
    .device_desc = ps5edge_device,
    .config_desc = ps5_config,
    .report_desc = ps5_report_desc,
    .report_desc_len = sizeof ps5_report_desc,
    .maker = "Sony Interactive Entertainment",
    .product = "DualSense Edge Wireless Controller",
    .period_ms = 4,
    .reset = reset,
    .next = ps5edge_next,
    .out = ps5_out,
    .feature = ps5_feature,
};
