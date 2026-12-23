// A plain HID gamepad no driver knows, the same one as mirror-e2e/profiles/generic.hid.
#include "mode_data.h"
#include "pad_mode.h"

static const uint8_t device_desc[] = USB_DEVICE_DESC(0, 0, 0, 0x1209, 0xe2e1, 0x0100, 0);

static const uint8_t config_desc[] = {
    9, 0x02, 34, 0, 1, 1, 0, 0x80, 250,
    9, 0x04, 0, 0, 1, 0x03, 0, 0, 0,
    9, 0x21, 0x11, 0x01, 0, 1, 0x22, sizeof generic_report_desc, 0,
    7, 0x05, 0x81, 0x03, 64, 0, 4,
};

static size_t next(const struct pad_state *s, uint8_t out[PAD_PACKET_MAX]) {
    // Linux numbers a gamepad's buttons A B C X Y Z TL TR TL2 TR2 SELECT START MODE THUMBL THUMBR.
    uint16_t b = PICK(s->buttons, XB_A, XB_B, 0, XB_X, XB_Y, 0, XB_LB, XB_RB,
                      0, 0, XB_BACK, XB_START, XB_GUIDE, XB_L3, XB_R3, PAD_EXTRA);
    if (s->lt >= 128) b |= 1u << 8;
    if (s->rt >= 128) b |= 1u << 9;
    put16(out, b);
    out[2] = hat8(s->buttons);
    out[3] = axis8(s->lx);
    out[4] = axis8_down(s->ly);
    out[5] = axis8(s->rx);
    out[6] = axis8_down(s->ry);
    return 7;
}

const struct pad_mode mode_generic = {
    .name = "generic",
    .device_desc = device_desc,
    .config_desc = config_desc,
    .report_desc = generic_report_desc,
    .report_desc_len = sizeof generic_report_desc,
    .maker = "E2E",
    .product = "Generic Pad",
    .next = next,
};
