// An 8BitDo Ultimate 2C, over Bluetooth and over USB, for its two buttons beside the bumpers.
//
// Known, from docs/evdev/odin-8bitdo-2c-twin.txt and SDL's database: over Bluetooth its ids and name,
// that Linux gives it the keys 0x130 to 0x13f and the axes X Y Z RZ GAS BRAKE and hat, and which key
// each standard button is.
// SUPPOSED, to be replaced once the real pad is read:
//   - the descriptor and the packet: this is the plainest gamepad that yields those keys and axes. How
//     wide its axes are, the order of the fields and the report number are ours;
//   - L4 is button 3 (BTN_C) and R4 is button 6 (BTN_Z). SDL's database says paddle2, the left one, is
//     b2 and paddle1, the right one, is b5; nobody has pressed them on the real pad yet;
//   - nothing is said about button 16 (0x13f), the square and star buttons, rumble or battery;
//   - over USB, everything but the ids. SDL's database does not list 2dc8:301c, so the app knows no extra
//     buttons of it. The real receiver in X-input mode is another pad, 2dc8:310a.
#include "pad_mode.h"

static const uint8_t report_desc[] = {
    0x05, 0x01, 0x09, 0x05, 0xa1, 0x01, 0x85, 0x01,
    // 16 buttons, which Linux numbers from BTN_SOUTH: A B C X Y Z TL TR TL2 TR2 SELECT START MODE THUMBL THUMBR
    0x05, 0x09, 0x19, 0x01, 0x29, 0x10, 0x15, 0x00, 0x25, 0x01, 0x75, 0x01, 0x95, 0x10, 0x81, 0x02,
    // hat, and four bits of nothing
    0x05, 0x01, 0x09, 0x39, 0x15, 0x00, 0x25, 0x07, 0x35, 0x00, 0x46, 0x3b, 0x01, 0x65, 0x14,
    0x75, 0x04, 0x95, 0x01, 0x81, 0x42, 0x65, 0x00, 0x35, 0x00, 0x45, 0x00, 0x81, 0x01,
    // X Y Z RZ
    0x09, 0x30, 0x09, 0x31, 0x09, 0x32, 0x09, 0x35, 0x15, 0x00, 0x26, 0xff, 0x00, 0x75, 0x08, 0x95, 0x04, 0x81, 0x02,
    // accelerator (right trigger) and brake (left)
    0x05, 0x02, 0x09, 0xc4, 0x09, 0xc5, 0x95, 0x02, 0x81, 0x02,
    0xc0,
};

static size_t next(const struct pad_state *s, uint8_t out[PAD_PACKET_MAX]) {
    uint16_t b = PICK(s->buttons, XB_A, XB_B, PAD_L4, XB_X, XB_Y, PAD_R4, XB_LB, XB_RB,
                      0, 0, XB_BACK, XB_START, XB_GUIDE, XB_L3, XB_R3);
    if (s->lt >= 128) b |= 1u << 8;
    if (s->rt >= 128) b |= 1u << 9;
    out[0] = 0x01;
    put16(out + 1, b);
    out[3] = hat8(s->buttons);
    out[4] = axis8(s->lx);
    out[5] = axis8_down(s->ly);
    out[6] = axis8(s->rx);
    out[7] = axis8_down(s->ry);
    out[8] = s->rt;
    out[9] = s->lt;
    return 10;
}

const struct pad_mode mode_8bitdobt = {
    .name = "8bitdobt",
    .bluetooth = &(const struct pad_bluetooth){0x2dc8, 0x301b, 0x0001, 10},
    .report_desc = report_desc,
    .report_desc_len = sizeof report_desc,
    .product = "8BitDo Ultimate 2C Wireless",
    .next = next,
};

static const uint8_t device_desc[] = USB_DEVICE_DESC(0, 0, 0, 0x2dc8, 0x301c, 0x0111, 0);

static const uint8_t config_desc[] = {
    9, 0x02, 34, 0, 1, 1, 0, 0x80, 250,
    9, 0x04, 0, 0, 1, 0x03, 0, 0, 0,
    9, 0x21, 0x11, 0x01, 0, 1, 0x22, sizeof report_desc, 0,
    7, 0x05, 0x81, 0x03, 64, 0, 4,
};

const struct pad_mode mode_8bitdo = {
    .name = "8bitdo",
    .device_desc = device_desc,
    .config_desc = config_desc,
    .report_desc = report_desc,
    .report_desc_len = sizeof report_desc,
    .maker = "8BitDo",
    .product = "8BitDo Ultimate 2C Wireless",
    .next = next,
};
