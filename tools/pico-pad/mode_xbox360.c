// A wired Xbox 360 pad. Not HID: a vendor interface, driven by Linux's xpad.
#include <string.h>

#include "pad_mode.h"

#define REPORT_LEN 20

static const uint8_t device_desc[] = USB_DEVICE_DESC(0xff, 0xff, 0xff, 0x045e, 0x028e, 0x0114, 3);

static const uint8_t config_desc[49] = {
    9, 0x02, 49, 0, 1, 1, 0, 0xa0, 250,  // one interface, bus powered, remote wakeup, 500 mA
    9, 0x04, 0, 0, 2, 0xff, 0x5d, 0x01, 0,
    // Undocumented; hosts only skip it, but the real pad carries it.
    17, 0x21, 0x00, 0x01, 0x01, 0x25, 0x81, 0x14, 0, 0, 0, 0, 0x13, 0x01, 0x08, 0, 0,
    7, 0x05, 0x81, 0x03, 32, 0, 4,
    7, 0x05, 0x01, 0x03, 32, 0, 8,
};

static size_t next(const struct pad_state *s, uint8_t out[PAD_PACKET_MAX]) {
    memset(out, 0, REPORT_LEN);
    out[1] = REPORT_LEN;
    put16(out + 2, s->buttons & (uint16_t)~PAD_EXTRA);
    out[4] = s->lt;
    out[5] = s->rt;
    put16(out + 6, (uint16_t)s->lx);
    put16(out + 8, (uint16_t)s->ly);
    put16(out + 10, (uint16_t)s->rx);
    put16(out + 12, (uint16_t)s->ry);
    return REPORT_LEN;
}

static void out(const uint8_t *p, size_t len) {
    if (len >= 8 && p[0] == 0x00 && p[1] == 0x08) pad_on_rumble(p[3], p[4]);
}

const struct pad_mode mode_xbox360 = {
    .name = "xbox360",
    .device_desc = device_desc,
    .config_desc = config_desc,
    .maker = "\xa9Microsoft Corporation",
    .product = "Controller",
    .has_serial = true,
    .next = next,
    .out = out,
};
