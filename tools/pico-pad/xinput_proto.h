// What a wired Xbox 360 pad says on the wire. No SDK includes: the host tests build this file.
#pragma once

#include <stddef.h>
#include <stdint.h>

#define XINPUT_EP_IN 0x81
#define XINPUT_EP_OUT 0x01
#define XINPUT_REPORT_LEN 20
#define XINPUT_EP_SIZE 32

enum { XB_A = 0x1000 };

struct xinput_state {
    uint16_t buttons;
    uint8_t lt, rt;
    int16_t lx, ly, rx, ry;
};

extern const uint8_t xinput_device_desc[18];
extern const uint8_t xinput_config_desc[49];

void xinput_encode(const struct xinput_state *s, uint8_t out[XINPUT_REPORT_LEN]);

// 1 and both motors when `p` is a rumble packet, else 0 (the host also sends LED commands here).
int xinput_parse_rumble(const uint8_t *p, size_t len, uint8_t *strong, uint8_t *weak);
