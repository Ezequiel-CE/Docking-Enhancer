#include "xinput_proto.h"

#include <string.h>

const uint8_t xinput_device_desc[18] = {
    18, 0x01, 0x00, 0x02,    // USB 2.0
    0xff, 0xff, 0xff, 8,     // vendor class, 8-byte control packets
    0x5e, 0x04, 0x8e, 0x02,  // 045e:028e, wired Xbox 360 pad
    0x14, 0x01, 1, 2, 3, 1,  // version 1.14, strings 1-3, one configuration
};

const uint8_t xinput_config_desc[49] = {
    9, 0x02, 49, 0, 1, 1, 0, 0xa0, 250,  // one interface, bus powered, remote wakeup, 500 mA
    9, 0x04, 0, 0, 2, 0xff, 0x5d, 0x01, 0,
    // Undocumented; hosts only skip it, but the real pad carries it.
    17, 0x21, 0x00, 0x01, 0x01, 0x25, XINPUT_EP_IN, 0x14, 0, 0, 0, 0, 0x13, XINPUT_EP_OUT, 0x08, 0, 0,
    7, 0x05, XINPUT_EP_IN, 0x03, XINPUT_EP_SIZE, 0, 4,
    7, 0x05, XINPUT_EP_OUT, 0x03, XINPUT_EP_SIZE, 0, 8,
};

static void put16(uint8_t *p, uint16_t v) {
    p[0] = (uint8_t)v;
    p[1] = (uint8_t)(v >> 8);
}

void xinput_encode(const struct xinput_state *s, uint8_t out[XINPUT_REPORT_LEN]) {
    memset(out, 0, XINPUT_REPORT_LEN);
    out[1] = XINPUT_REPORT_LEN;
    put16(out + 2, s->buttons);
    out[4] = s->lt;
    out[5] = s->rt;
    put16(out + 6, (uint16_t)s->lx);
    put16(out + 8, (uint16_t)s->ly);
    put16(out + 10, (uint16_t)s->rx);
    put16(out + 12, (uint16_t)s->ry);
}

int xinput_parse_rumble(const uint8_t *p, size_t len, uint8_t *strong, uint8_t *weak) {
    if (len < 8 || p[0] != 0x00 || p[1] != 0x08) return 0;
    *strong = p[3];
    *weak = p[4];
    return 1;
}
