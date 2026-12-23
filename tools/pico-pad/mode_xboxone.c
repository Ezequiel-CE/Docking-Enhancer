// A wired Xbox One S pad. It speaks GIP on a vendor interface: a header of command, flags, number and
// length, then the message. It says hello until the host turns it on, and only then sends its controls.
#include <string.h>

#include "mode_data.h"
#include "pad_mode.h"

enum {
    ACK = 0x01, HELLO = 0x02, METADATA = 0x04, POWER = 0x05, GUIDE = 0x07, RUMBLE = 0x09, INPUT = 0x20,
};
enum { FRAGMENT = 0x80, FIRST_FRAGMENT = 0x40, SYSTEM = 0x20, WANTS_ACK = 0x10 };
#define FRAGMENT_LEN 58

static const uint8_t device_desc[] = USB_DEVICE_DESC(0xff, 0x47, 0xd0, 0x045e, 0x02ea, 0x0301, 3);

static const uint8_t config_desc[32] = {
    9, 0x02, 32, 0, 1, 1, 0, 0xa0, 250,
    9, 0x04, 0, 0, 2, 0xff, 0x47, 0xd0, 0,
    7, 0x05, 0x01, 0x03, 64, 0, 4,
    7, 0x05, 0x81, 0x03, 64, 0, 4,
};

static bool on, owes_input;
static uint8_t input_seq, guide_seq, hello_seq;
static struct pad_state sent;

static void reset(void) {
    on = owes_input = false;
    input_seq = guide_seq = hello_seq = 0;
    sent = (struct pad_state){0};
}

static uint8_t after(uint8_t *seq) {
    if (++*seq == 0) *seq = 1;  // 0 is not a number here
    return *seq;
}

static size_t hello(uint8_t *out) {
    static const uint8_t message[28] = {
        0x55, 0x44, 0x33, 0x22, 0x11, 0x00, 0, 0,        // its address, made up
        0x5e, 0x04, 0xea, 0x02,
        0x03, 0, 0x01, 0, 0xc5, 0x04, 0, 0,              // firmware 3.1.1221
        0x01, 0x00, 0x01, 0x00, 0x01, 0x00, 0x01, 0x00,  // hardware, radio, security, GIP: 1.0
    };
    out[0] = HELLO;
    out[1] = SYSTEM;
    out[2] = after(&hello_seq);
    out[3] = sizeof message;
    memcpy(out + 4, message, sizeof message);
    return 4 + sizeof message;
}

static void trigger(uint8_t *p, uint8_t v) {
    put16(p, (uint16_t)(v << 2 | v >> 6));  // 10 bits
}

static size_t next(const struct pad_state *s, uint8_t out[PAD_PACKET_MAX]) {
    if (!on) return hello(out);
    if (!owes_input && memcmp(s, &sent, sizeof sent) == 0) return 0;
    if ((s->buttons ^ sent.buttons) & XB_GUIDE) {
        pad_reply((const uint8_t[]){GUIDE, SYSTEM | WANTS_ACK, after(&guide_seq), 2, !!(s->buttons & XB_GUIDE), 0x5b}, 6);
    }
    owes_input = false;
    sent = *s;

    memset(out, 0, 18);
    out[0] = INPUT;
    out[2] = after(&input_seq);
    out[3] = 14;
    put16(out + 4, PICK(s->buttons, 0, 0, XB_START, XB_BACK, XB_A, XB_B, XB_X, XB_Y,
                        XB_UP, XB_DOWN, XB_LEFT, XB_RIGHT, XB_LB, XB_RB, XB_L3, XB_R3));
    trigger(out + 6, s->lt);
    trigger(out + 8, s->rt);
    put16(out + 10, (uint16_t)s->lx);
    put16(out + 12, (uint16_t)s->ly);
    put16(out + 14, (uint16_t)s->rx);
    put16(out + 16, (uint16_t)s->ry);
    return 18;
}

// Lengths take 7 bits a byte, low first; a header is padded to an even size with an empty length byte.
static void send_metadata(uint8_t seq) {
    size_t total = sizeof xboxone_metadata;
    for (size_t at = 0;;) {
        size_t n = total - at < FRAGMENT_LEN ? total - at : FRAGMENT_LEN;
        size_t where = at == 0 ? total : at;  // the first piece gives the whole size instead
        uint8_t p[PAD_PACKET_MAX] = {METADATA, FRAGMENT | SYSTEM, seq, (uint8_t)n};
        if (at == 0) p[1] |= FIRST_FRAGMENT | WANTS_ACK;
        size_t h = 4;
        if (where < 0x80) {
            p[3] |= 0x80;
            p[h++] = 0;
            p[h++] = (uint8_t)where;
        } else {
            p[h++] = (uint8_t)(where | 0x80);
            p[h++] = (uint8_t)(where >> 7);
        }
        memcpy(p + h, xboxone_metadata + at, n);
        pad_reply(p, h + n);
        if (n == 0) return;  // an empty piece ends it
        at += n;
    }
}

static void out(const uint8_t *p, size_t len) {
    if (len < 4) return;
    if (p[1] & WANTS_ACK) {
        pad_reply((const uint8_t[]){ACK, SYSTEM, p[2], 9, 0, p[0], p[1] & SYSTEM, p[3], 0, 0, 0, 0, 0}, 13);
    }
    if (p[0] == METADATA) {
        send_metadata(p[2]);
    } else if (p[0] == POWER && len >= 5 && p[4] == 0) {
        on = owes_input = true;
    } else if (p[0] == RUMBLE && len >= 10) {
        pad_on_rumble(p[8], p[9]);  // 0..100
    }
}

const struct pad_mode mode_xboxone = {
    .name = "xboxone",
    .device_desc = device_desc,
    .config_desc = config_desc,
    .maker = "Microsoft",
    .product = "Controller",
    .has_serial = true,
    .period_ms = 500,
    .reset = reset,
    .next = next,
    .out = out,
};
