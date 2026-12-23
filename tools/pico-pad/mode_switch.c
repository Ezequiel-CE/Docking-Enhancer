// The two Switch pads. Face buttons go by position: state A, the bottom one, is this pad's B.
#include <string.h>

#include "mode_data.h"
#include "pad_mode.h"

#define TRIGGER_ON 128  // ZL and ZR are plain buttons

// ---- A licensed wired pad: HID and nothing else ----

static const uint8_t wired_device[] = USB_DEVICE_DESC(0, 0, 0, 0x0f0d, 0x0092, 0x0100, 0);
static const uint8_t wired_config[] = HID_CONFIG_DESC(sizeof switch_report_desc, 0x02, 5);

static size_t wired_next(const struct pad_state *s, uint8_t out[PAD_PACKET_MAX]) {
    uint16_t b = PICK(s->buttons, XB_X, XB_A, XB_B, XB_Y, XB_LB, XB_RB, 0, 0,
                      XB_BACK, XB_START, XB_L3, XB_R3, XB_GUIDE, PAD_EXTRA);
    if (s->lt >= TRIGGER_ON) b |= 1u << 6;
    if (s->rt >= TRIGGER_ON) b |= 1u << 7;
    put16(out, b);
    out[2] = hat8(s->buttons);
    out[3] = axis8(s->lx);
    out[4] = axis8_down(s->ly);
    out[5] = axis8(s->rx);
    out[6] = axis8_down(s->ry);
    out[7] = 0;
    return 8;
}

static void wired_out(const uint8_t *p, size_t len) {
    (void)p;
    (void)len;
}

const struct pad_mode mode_switch = {
    .name = "switch",
    .device_desc = wired_device,
    .config_desc = wired_config,
    .report_desc = switch_report_desc,
    .report_desc_len = sizeof switch_report_desc,
    .maker = "HORI CO.,LTD.",
    .product = "POKKEN CONTROLLER",
    .next = wired_next,
    .out = wired_out,
};

// ---- Pro Controller: quiet until the host sets it up over the same pipe ----

static const uint8_t pro_device[] = USB_DEVICE_DESC(0, 0, 0, 0x057e, 0x2009, 0x0210, 3);
static const uint8_t pro_config[] = HID_CONFIG_DESC(sizeof switchpro_report_desc, 0x01, 8);
static const uint8_t pro_address[6] = {0x00, 0x11, 0x22, 0x33, 0x44, 0x55};  // made up

#define PRO_THROW 1700  // from the centre to each end, in the calibration below too
static struct pad_state last;
static bool talking;
static uint8_t timer;

static void pro_reset(void) {
    talking = false;
    timer = 0;
    last = (struct pad_state){0};
}

static uint16_t pro_axis(int16_t v) {
    return (uint16_t)(2048 + (v > 0 ? v * PRO_THROW / 32767 : v * PRO_THROW / 32768));
}

static void pro_stick(uint8_t *p, int16_t x16, int16_t y16) {
    uint16_t x = pro_axis(x16), y = pro_axis(y16);
    p[0] = (uint8_t)x;
    p[1] = (uint8_t)(x >> 8 | y << 4);
    p[2] = (uint8_t)(y >> 4);
}

// The first 13 bytes of a report and of a reply.
static void pro_controls(uint8_t id, uint8_t *out) {
    uint16_t b = last.buttons;
    memset(out, 0, 64);
    out[0] = id;
    out[1] = timer++;
    out[2] = 0x91;  // full, charging, on USB
    out[3] = (uint8_t)(PICK(b, XB_X, XB_Y, XB_A, XB_B, 0, 0, XB_RB) | (last.rt >= TRIGGER_ON) << 7);
    out[4] = (uint8_t)PICK(b, XB_BACK, XB_START, XB_R3, XB_L3, XB_GUIDE, PAD_EXTRA);
    out[5] = (uint8_t)(PICK(b, XB_DOWN, XB_UP, XB_RIGHT, XB_LEFT, 0, 0, XB_LB) | (last.lt >= TRIGGER_ON) << 7);
    pro_stick(out + 6, last.lx, last.ly);
    pro_stick(out + 9, last.rx, last.ry);
    out[12] = 0x09;
}

static size_t pro_next(const struct pad_state *s, uint8_t out[PAD_PACKET_MAX]) {
    last = *s;
    if (!talking) return 0;
    pro_controls(0x30, out);
    return 64;
}

// What the pad's flash holds where hosts look; the rest reads as erased.
static uint8_t flash(uint32_t at) {
    static const uint8_t motion[24] = {
        0, 0, 0, 0, 0, 0, 0x00, 0x40, 0x00, 0x40, 0x00, 0x40,        // accelerometer: zero, scale
        0, 0, 0, 0, 0, 0, 0x3b, 0x34, 0x3b, 0x34, 0x3b, 0x34,        // gyroscope: zero, scale
    };
    static const uint8_t calibration[18] = {
        0xa4, 0x46, 0x6a, 0x00, 0x08, 0x80, 0xa4, 0x46, 0x6a,        // left: above, centre, below
        0x00, 0x08, 0x80, 0xa4, 0x46, 0x6a, 0xa4, 0x46, 0x6a,        // right: centre, below, above
    };
    static const uint8_t colours[12] = {0x32, 0x32, 0x32, 0xff, 0xff, 0xff, 0x32, 0x32, 0x32, 0x32, 0x32, 0x32};
    if (at == 0x6012) return 0x03;
    if (at == 0x601b) return 0x02;
    if (at >= 0x6020 && at < 0x6020 + sizeof motion) return motion[at - 0x6020];
    if (at >= 0x603d && at < 0x603d + sizeof calibration) return calibration[at - 0x603d];
    if (at >= 0x6050 && at < 0x6050 + sizeof colours) return colours[at - 0x6050];
    return 0xff;
}

static void pro_usb_command(uint8_t command) {
    uint8_t p[64] = {0x81, command};
    if (command == 0x01) {
        p[3] = 0x03;  // Pro Controller
        for (int i = 0; i < 6; i++) p[4 + i] = pro_address[5 - i];
    } else if (command == 0x04) {
        talking = true;  // this one has no answer
        return;
    } else if (command == 0x05) {
        talking = false;
        return;
    } else if (command != 0x02 && command != 0x03) {
        return;
    }
    pad_reply(p, sizeof p);
}

static void pro_subcommand(uint8_t command, const uint8_t *args, size_t len) {
    uint8_t p[64];
    pro_controls(0x21, p);
    p[13] = 0x80;
    p[14] = command;
    if (command == 0x02) {
        p[13] = 0x82;
        p[15] = 0x04;  // firmware 4.33
        p[16] = 0x21;
        p[17] = 0x03;
        p[18] = 0x02;
        memcpy(p + 19, pro_address, 6);
        p[25] = 0x01;
        p[26] = 0x01;
    } else if (command == 0x10) {
        if (len < 5) return;
        uint32_t at = args[0] | args[1] << 8 | args[2] << 16 | (uint32_t)args[3] << 24;
        p[13] = 0x90;
        memcpy(p + 15, args, 5);
        for (size_t i = 0; i < args[4] && 20 + i < sizeof p; i++) p[20 + i] = flash(at + (uint32_t)i);
    }
    pad_reply(p, sizeof p);
}

// Each half carries a high and a low vibration; the left one stands for both. 0..100.
static void pro_rumble(const uint8_t *p) {
    int low = ((p[3] & 0x7f) - 0x40) * 2 + (p[2] >> 7);
    pad_on_rumble((uint8_t)(low < 0 ? 0 : low), p[1] >> 1);
}

static void pro_out(const uint8_t *p, size_t len) {
    if (len < 2) return;
    if (p[0] == 0x80) {
        pro_usb_command(p[1]);
    } else if ((p[0] == 0x01 || p[0] == 0x10) && len >= 10) {
        pro_rumble(p + 2);
        if (p[0] == 0x01 && len >= 11) pro_subcommand(p[10], p + 11, len - 11);
    }
}

const struct pad_mode mode_switchpro = {
    .name = "switchpro",
    .device_desc = pro_device,
    .config_desc = pro_config,
    .report_desc = switchpro_report_desc,
    .report_desc_len = sizeof switchpro_report_desc,
    .maker = "Nintendo Co., Ltd.",
    .product = "Pro Controller",
    .has_serial = true,
    .period_ms = 8,
    .reset = pro_reset,
    .next = pro_next,
    .out = pro_out,
};
