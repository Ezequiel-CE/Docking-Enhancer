// The controllers that also work over Bluetooth, as they are there: other packets than on a cable, short
// ones until the host sets the pad up, and a checksum on Sony's. What a pad says is taken from its USB
// mode wherever both agree. The descriptors list only the reports the hosts tested here use; the first
// report of each is laid out as on the real pad.
#include <string.h>

#include "mode_data.h"
#include "pad_mode.h"

static bool full;  // long packets, after the host asked for them

// Sony's: the USB mode keeps the fingers.
static void reset(void) {
    full = false;
    mode_ps4.reset();
}

// CRC-32 over the HID transaction byte, which is not part of the packet, and the packet.
static void sign(uint8_t transaction, uint8_t *p, size_t len) {
    uint32_t crc = 0xffffffff;
    for (size_t i = 0; i <= len - 4; i++) {
        crc ^= i == 0 ? transaction : p[i - 1];
        for (int k = 0; k < 8; k++) crc = crc >> 1 ^ (crc & 1 ? 0xedb88320 : 0);
    }
    put16(p + len - 4, (uint16_t)~crc);
    put16(p + len - 2, (uint16_t)(~crc >> 16));
}

#define VENDOR(id, kind, count) 0x85, id, 0x09, id, 0x95, count, kind, 0x02
#define INPUT 0x81
#define OUTPUT 0x91
#define FEATURE 0xb1

// Sticks, hat, 14 buttons and a counter, triggers: 9 bytes, on PS4 and PS5 alike. Then vendor bytes.
#define SONY_SHORT_REPORT \
    0x05, 0x01, 0x09, 0x05, 0xa1, 0x01, 0x85, 0x01, 0x09, 0x30, 0x09, 0x31, 0x09, 0x32, 0x09, 0x35, \
    0x15, 0x00, 0x26, 0xff, 0x00, 0x75, 0x08, 0x95, 0x04, 0x81, 0x02, 0x09, 0x39, 0x15, 0x00, 0x25, \
    0x07, 0x35, 0x00, 0x46, 0x3b, 0x01, 0x65, 0x14, 0x75, 0x04, 0x95, 0x01, 0x81, 0x42, 0x65, 0x00, \
    0x05, 0x09, 0x19, 0x01, 0x29, 0x0e, 0x15, 0x00, 0x25, 0x01, 0x75, 0x01, 0x95, 0x0e, 0x81, 0x02, \
    0x06, 0x00, 0xff, 0x09, 0x20, 0x75, 0x06, 0x95, 0x01, 0x15, 0x00, 0x25, 0x7f, 0x81, 0x02, 0x05, \
    0x01, 0x09, 0x33, 0x09, 0x34, 0x15, 0x00, 0x26, 0xff, 0x00, 0x75, 0x08, 0x95, 0x02, 0x81, 0x02, \
    0x06, 0x00, 0xff

// ---- PS4 ----

static const uint8_t ps4_desc[] = {
    SONY_SHORT_REPORT,
    VENDOR(0x11, INPUT, 77), VENDOR(0x11, OUTPUT, 77),
    VENDOR(0x02, FEATURE, 36), VENDOR(0x05, FEATURE, 40), VENDOR(0xa3, FEATURE, 48),
    0xc0,
};

static size_t ps4_next(const struct pad_state *s, uint8_t out[PAD_PACKET_MAX]) {
    uint8_t usb[PAD_PACKET_MAX];
    mode_ps4.next(s, usb);
    if (!full) {
        memcpy(out, usb, 10);
        return 10;
    }
    memset(out, 0, 78);
    out[0] = 0x11;
    out[1] = 0xc0;
    memcpy(out + 3, usb + 1, 63);
    if (s->battery == BATTERY_AUTO) out[32] = 0x0b;  // on battery, full
    sign(0xa1, out, 78);
    return 78;
}

static void ps4_out(const uint8_t *p, size_t len) {
    if (len < 78 || p[0] != 0x11) return;
    full = true;
    if (p[3] & 1) pad_on_rumble(p[7], p[6]);
}

static const uint8_t *ps4_feature(uint8_t id, size_t *len) {
    static uint8_t calibration[41];
    if (id == 0x02) full = true;
    if (id != 0x05) return mode_ps4.feature(id, len);
    full = true;
    // As in 0x02, but the three upper ends of the gyroscope before the three lower ones.
    static const uint8_t from[6] = {7, 11, 15, 9, 13, 17};
    memcpy(calibration, ps4_feature_02, sizeof ps4_feature_02);
    calibration[0] = 0x05;
    for (int i = 0; i < 6; i++) memcpy(calibration + 7 + 2 * i, ps4_feature_02 + from[i], 2);
    sign(0xa3, calibration, sizeof calibration);
    return *len = sizeof calibration, calibration;
}

const struct pad_mode mode_ps4bt = {
    .name = "ps4bt",
    .bluetooth = &(const struct pad_bluetooth){0x054c, 0x09cc, 0x0100, 78},
    .report_desc = ps4_desc,
    .report_desc_len = sizeof ps4_desc,
    .product = "Wireless Controller",
    .period_ms = 8,
    .reset = reset,
    .next = ps4_next,
    .out = ps4_out,
    .feature = ps4_feature,
};

// ---- PS5 ----

static const uint8_t ps5_desc[] = {
    SONY_SHORT_REPORT,
    VENDOR(0x31, INPUT, 77), VENDOR(0x31, OUTPUT, 77),
    VENDOR(0x05, FEATURE, 40), VENDOR(0x09, FEATURE, 19), VENDOR(0x20, FEATURE, 63),
    0xc0,
};

static size_t ps5_wrap(const struct pad_mode *usb_mode, const struct pad_state *s, uint8_t out[PAD_PACKET_MAX]) {
    static uint8_t counter;
    uint8_t usb[PAD_PACKET_MAX];
    if (!full) {
        mode_ps4.next(s, out);  // the short packet is the PS4 one
        return 10;
    }
    usb_mode->next(s, usb);
    memset(out, 0, 78);
    out[0] = 0x31;
    out[1] = (uint8_t)(counter++ << 4 | 1);
    memcpy(out + 2, usb + 1, 63);
    sign(0xa1, out, 78);
    return 78;
}

static size_t ps5_next(const struct pad_state *s, uint8_t out[PAD_PACKET_MAX]) {
    return ps5_wrap(&mode_ps5, s, out);
}

static size_t ps5edge_next(const struct pad_state *s, uint8_t out[PAD_PACKET_MAX]) {
    return ps5_wrap(&mode_ps5edge, s, out);
}

static void ps5_out(const uint8_t *p, size_t len) {
    if (len < 78 || p[0] != 0x31) return;
    full = true;
    // SDL puts the effects right after a 2; Linux counts in that byte and adds another.
    p += p[1] == 0x02 ? 2 : 3;
    bool on = p[0] & 3;
    pad_on_rumble(on ? p[3] : 0, on ? p[2] : 0);
}

static const uint8_t *ps5_feature(uint8_t id, size_t *len) {
    static uint8_t signed_copy[64];
    const uint8_t *usb = mode_ps5.feature(id, len);
    if (usb == NULL) return NULL;
    full = true;
    memcpy(signed_copy, usb, *len);
    sign(0xa3, signed_copy, *len);
    return signed_copy;
}

const struct pad_mode mode_ps5bt = {
    .name = "ps5bt",
    .bluetooth = &(const struct pad_bluetooth){0x054c, 0x0ce6, 0x0100, 78},
    .report_desc = ps5_desc,
    .report_desc_len = sizeof ps5_desc,
    .product = "DualSense Wireless Controller",
    .period_ms = 8,
    .reset = reset,
    .next = ps5_next,
    .out = ps5_out,
    .feature = ps5_feature,
};

const struct pad_mode mode_ps5edgebt = {
    .name = "ps5edgebt",
    .bluetooth = &(const struct pad_bluetooth){0x054c, 0x0df2, 0x0100, 78},
    .report_desc = ps5_desc,
    .report_desc_len = sizeof ps5_desc,
    .product = "DualSense Edge Wireless Controller",
    .period_ms = 8,
    .reset = reset,
    .next = ps5edge_next,
    .out = ps5_out,
    .feature = ps5_feature,
};

// ---- Switch Pro ----

static const uint8_t pro_desc[] = {
    0x05, 0x01, 0x09, 0x05, 0xa1, 0x01,
    // The short report: 16 buttons, hat, four 16-bit axes.
    0x85, 0x3f, 0x05, 0x09, 0x19, 0x01, 0x29, 0x10, 0x15, 0x00, 0x25, 0x01, 0x75, 0x01, 0x95, 0x10, 0x81, 0x02,
    0x05, 0x01, 0x09, 0x39, 0x15, 0x00, 0x25, 0x07, 0x75, 0x04, 0x95, 0x01, 0x81, 0x42,
    0x75, 0x04, 0x95, 0x01, 0x81, 0x01,
    0x09, 0x30, 0x09, 0x31, 0x09, 0x33, 0x09, 0x34, 0x16, 0x00, 0x00, 0x27, 0xff, 0xff, 0x00, 0x00,
    0x75, 0x10, 0x95, 0x04, 0x81, 0x02,
    0x06, 0x01, 0xff, 0x15, 0x00, 0x26, 0xff, 0x00, 0x75, 0x08,
    VENDOR(0x21, INPUT, 48), VENDOR(0x30, INPUT, 48),
    VENDOR(0x01, OUTPUT, 48), VENDOR(0x10, OUTPUT, 48),
    0xc0,
};

static void pro_reset(void) {
    full = false;
    mode_switchpro.reset();
    mode_switchpro.out((const uint8_t[]){0x80, 0x04}, 2);  // no USB handshake here
}

static size_t pro_next(const struct pad_state *s, uint8_t out[PAD_PACKET_MAX]) {
    mode_switchpro.next(s, out);  // always: replies carry the controls too
    if (full) return 49;
    uint16_t b = PICK(s->buttons, XB_A, XB_B, XB_X, XB_Y, XB_LB, XB_RB, 0, 0,
                      XB_BACK, XB_START, XB_L3, XB_R3, XB_GUIDE, PAD_EXTRA);
    if (s->lt >= 128) b |= 1u << 6;
    if (s->rt >= 128) b |= 1u << 7;
    out[0] = 0x3f;
    put16(out + 1, b);
    out[3] = hat8(s->buttons);
    put16(out + 4, (uint16_t)(s->lx + 32768));
    put16(out + 6, (uint16_t)(32767 - s->ly));
    put16(out + 8, (uint16_t)(s->rx + 32768));
    put16(out + 10, (uint16_t)(32767 - s->ry));
    return 12;
}

static void pro_out(const uint8_t *p, size_t len) {
    if (len >= 12 && p[0] == 0x01 && p[10] == 0x03) full = p[11] == 0x30;
    if (p[0] != 0x80) mode_switchpro.out(p, len);
}

const struct pad_mode mode_switchprobt = {
    .name = "switchprobt",
    .bluetooth = &(const struct pad_bluetooth){0x057e, 0x2009, 0x0001, 49},
    .report_desc = pro_desc,
    .report_desc_len = sizeof pro_desc,
    .product = "Pro Controller",
    .period_ms = 15,
    .reset = pro_reset,
    .next = pro_next,
    .out = pro_out,
};

// ---- Xbox One S, with the firmware that sends the guide button along with the rest ----

static const uint8_t xbox_desc[] = {
    0x05, 0x01, 0x09, 0x05, 0xa1, 0x01, 0x85, 0x01,
    0x09, 0x01, 0xa1, 0x00, 0x09, 0x30, 0x09, 0x31, 0x15, 0x00, 0x27, 0xff, 0xff, 0x00, 0x00, 0x95, 0x02, 0x75, 0x10, 0x81, 0x02, 0xc0,
    0x09, 0x01, 0xa1, 0x00, 0x09, 0x32, 0x09, 0x35, 0x15, 0x00, 0x27, 0xff, 0xff, 0x00, 0x00, 0x95, 0x02, 0x75, 0x10, 0x81, 0x02, 0xc0,
    0x05, 0x02, 0x09, 0xc5, 0x15, 0x00, 0x26, 0xff, 0x03, 0x95, 0x01, 0x75, 0x0a, 0x81, 0x02,
    0x15, 0x00, 0x25, 0x00, 0x75, 0x06, 0x95, 0x01, 0x81, 0x03,
    0x05, 0x02, 0x09, 0xc4, 0x15, 0x00, 0x26, 0xff, 0x03, 0x95, 0x01, 0x75, 0x0a, 0x81, 0x02,
    0x15, 0x00, 0x25, 0x00, 0x75, 0x06, 0x95, 0x01, 0x81, 0x03,
    0x05, 0x01, 0x09, 0x39, 0x15, 0x01, 0x25, 0x08, 0x35, 0x00, 0x46, 0x3b, 0x01, 0x66, 0x14, 0x00, 0x75, 0x04, 0x95, 0x01, 0x81, 0x42,
    0x75, 0x04, 0x95, 0x01, 0x15, 0x00, 0x25, 0x00, 0x35, 0x00, 0x45, 0x00, 0x65, 0x00, 0x81, 0x03,
    0x05, 0x09, 0x19, 0x01, 0x29, 0x0f, 0x15, 0x00, 0x25, 0x01, 0x75, 0x01, 0x95, 0x0f, 0x81, 0x02,
    0x15, 0x00, 0x25, 0x00, 0x75, 0x01, 0x95, 0x01, 0x81, 0x03,
    0x05, 0x0c, 0x0a, 0x24, 0x02, 0x15, 0x00, 0x25, 0x01, 0x95, 0x01, 0x75, 0x01, 0x81, 0x02,
    0x15, 0x00, 0x25, 0x00, 0x75, 0x07, 0x95, 0x01, 0x81, 0x03,
    // Rumble: which motors, four strengths up to 100, duration, delay, repeats.
    0x05, 0x0f, 0x09, 0x21, 0x85, 0x03, 0xa1, 0x02,
    0x09, 0x97, 0x15, 0x00, 0x25, 0x01, 0x75, 0x04, 0x95, 0x01, 0x91, 0x02, 0x15, 0x00, 0x25, 0x00, 0x75, 0x04, 0x95, 0x01, 0x91, 0x03,
    0x09, 0x70, 0x15, 0x00, 0x25, 0x64, 0x75, 0x08, 0x95, 0x04, 0x91, 0x02,
    0x09, 0x50, 0x66, 0x01, 0x10, 0x55, 0x0e, 0x15, 0x00, 0x26, 0xff, 0x00, 0x75, 0x08, 0x95, 0x01, 0x91, 0x02,
    0x09, 0xa7, 0x15, 0x00, 0x26, 0xff, 0x00, 0x75, 0x08, 0x95, 0x01, 0x91, 0x02,
    0x65, 0x00, 0x55, 0x00, 0x09, 0x7c, 0x15, 0x00, 0x26, 0xff, 0x00, 0x75, 0x08, 0x95, 0x01, 0x91, 0x02, 0xc0,
    0x05, 0x06, 0x09, 0x20, 0x85, 0x04, 0x15, 0x00, 0x26, 0xff, 0x00, 0x75, 0x08, 0x95, 0x01, 0x81, 0x02,
    0xc0,
};

static size_t xbox_next(const struct pad_state *s, uint8_t out[PAD_PACKET_MAX]) {
    out[0] = 0x01;
    put16(out + 1, (uint16_t)(s->lx + 32768));
    put16(out + 3, (uint16_t)(32767 - s->ly));
    put16(out + 5, (uint16_t)(s->rx + 32768));
    put16(out + 7, (uint16_t)(32767 - s->ry));
    put16(out + 9, (uint16_t)(s->lt * 1023 / 255));
    put16(out + 11, (uint16_t)(s->rt * 1023 / 255));
    uint8_t hat = hat8(s->buttons);
    out[13] = hat == 8 ? 0 : (uint8_t)(hat + 1);
    // Numbered like Linux's gamepad buttons, holes included.
    put16(out + 14, PICK(s->buttons, XB_A, XB_B, 0, XB_X, XB_Y, 0, XB_LB, XB_RB,
                         0, 0, 0, XB_START, XB_GUIDE, XB_L3, XB_R3));
    out[16] = !!(s->buttons & XB_BACK);
    return 17;
}

static void xbox_out(const uint8_t *p, size_t len) {
    if (len < 6 || p[0] != 0x03) return;
    pad_on_rumble(p[1] & 2 ? p[4] : 0, p[1] & 1 ? p[5] : 0);  // 0..100
}

const struct pad_mode mode_xboxonebt = {
    .name = "xboxonebt",
    .bluetooth = &(const struct pad_bluetooth){0x045e, 0x02fd, 0x0903, 17},
    .report_desc = xbox_desc,
    .report_desc_len = sizeof xbox_desc,
    .product = "Xbox Wireless Controller",
    .period_ms = 0,
    .next = xbox_next,
    .out = xbox_out,
};
