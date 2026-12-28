#include "../pad_mode.h"

#include <stdio.h>
#include <string.h>

static int failures;
#define CHECK(cond) \
    do { if (!(cond)) { printf("FAIL line %d: %s\n", __LINE__, #cond); failures++; } } while (0)
#define LEN(a) (sizeof(a) / sizeof *(a))

static int strong, weak;
static uint8_t p[PAD_PACKET_MAX];
static size_t len;

void pad_on_rumble(uint8_t s, uint8_t w) {
    strong = s;
    weak = w;
}

static void start(const struct pad_mode *m) {
    pad_reply_clear();
    strong = weak = -1;
    if (m->reset) m->reset();
}

static void next(const struct pad_mode *m, struct pad_state s) {
    memset(p, 0xcc, sizeof p);
    len = m->next(&s, p);
}

static bool reply(void) {
    memset(p, 0xcc, sizeof p);
    return pad_reply_take(p, &len);
}

#define SAY(m, ...) (m).out((const uint8_t[]){__VA_ARGS__}, sizeof((const uint8_t[]){__VA_ARGS__}))
#define IS(at, ...) (memcmp(p + (at), (const uint8_t[]){__VA_ARGS__}, sizeof((const uint8_t[]){__VA_ARGS__})) == 0)

static size_t report_size(const struct pad_mode *m, uint8_t want_id, uint8_t want_item) {
    size_t bits = 0, size = 0, count = 0;
    uint8_t id = 0;
    for (size_t i = 0; i < m->report_desc_len;) {
        uint8_t item = m->report_desc[i];
        size_t n = (item & 3) == 3 ? 4 : item & 3;
        CHECK(i + 1 + n <= m->report_desc_len);
        uint32_t v = 0;
        for (size_t k = 0; k < n; k++) v |= (uint32_t)m->report_desc[i + 1 + k] << 8 * k;
        if ((item & 0xfc) == 0x74) size = v;
        if ((item & 0xfc) == 0x94) count = v;
        if ((item & 0xfc) == 0x84) id = (uint8_t)v;
        if ((item & 0xfc) == want_item && id == want_id) bits += size * count;
        i += 1 + n;
    }
    CHECK(bits % 8 == 0);
    return bits / 8 + (want_id != 0);
}

// The position in the list, or -1. Pairings are kept by it, so a mode may never move.
static int place(const char *name) {
    for (size_t i = 0; pad_mode_at(i); i++) if (strcmp(pad_mode_at(i)->name, name) == 0) return (int)i;
    return -1;
}

static void test_descriptors(void) {
    static const struct { const char *name; uint16_t vid, pid; } want[] = {
        {"xbox360", 0x045e, 0x028e}, {"xboxone", 0x045e, 0x02ea}, {"ps3", 0x054c, 0x0268},
        {"ps4", 0x054c, 0x09cc}, {"ps5", 0x054c, 0x0ce6}, {"switch", 0x0f0d, 0x0092},
        {"switchpro", 0x057e, 0x2009}, {"generic", 0x1209, 0xe2e1},
        {"ps5edge", 0x054c, 0x0df2}, {"8bitdo", 0x2dc8, 0x301c},
    };
    for (size_t i = 0; i < LEN(want); i++) {
        const struct pad_mode *m = pad_mode_find(want[i].name);
        CHECK(m && (i >= 8 || m == pad_mode_at(i)));
        if (!m) continue;
        const uint8_t *d = m->device_desc, *c = m->config_desc;
        CHECK(d[0] == 18 && d[1] == 1 && d[7] == 64 && d[17] == 1);
        CHECK((d[8] | d[9] << 8) == want[i].vid && (d[10] | d[11] << 8) == want[i].pid);
        CHECK((d[16] != 0) == m->has_serial);

        size_t total = c[2] | c[3] << 8, at = 0;
        int in = 0, out = 0, hid = 0;
        while (at < total && c[at] != 0) {
            if (c[at + 1] == 5) {
                CHECK(c[at + 3] == 3 && c[at + 4] <= 64);
                if (c[at + 2] & 0x80) in++;
                else out++;
            }
            if (c[at + 1] == 0x21 && m->report_desc) {
                hid++;
                CHECK((c[at + 7] | c[at + 8] << 8) == m->report_desc_len);
            }
            at += c[at];
        }
        CHECK(at == total && in == 1 && out == (m->out != NULL));
        CHECK(hid == (m->report_desc != NULL));
    }
    static const char *const bluetooth[] = {"xboxonebt", "ps4bt", "ps5bt", "switchprobt"};
    for (int i = 0; i < 4; i++) CHECK(place(bluetooth[i]) == 8 + i);
    size_t count = 0;
    for (; pad_mode_at(count); count++) {
        const struct pad_mode *m = pad_mode_at(count);
        CHECK(m->bluetooth ? m->report_desc && !m->device_desc : m->device_desc != NULL);
    }
    CHECK(count <= 16);  // bt_driver.c gives each one an address by its last four bits
    CHECK(pad_mode_find("ps") == NULL && pad_mode_find("") == NULL);

    // Every packet is as long as its report descriptor says: Linux drops the ones that are not.
    static const struct { const struct pad_mode *m; uint8_t id; } hid[] = {
        {&mode_ps3, 1}, {&mode_ps4, 1}, {&mode_ps5, 1}, {&mode_switch, 0}, {&mode_generic, 0},
        {&mode_ps5edge, 1}, {&mode_8bitdo, 1},
    };
    for (size_t i = 0; i < LEN(hid); i++) {
        start(hid[i].m);
        next(hid[i].m, (struct pad_state){0});
        CHECK(len == report_size(hid[i].m, hid[i].id, 0x80));
        if (hid[i].id) CHECK(p[0] == hid[i].id);
    }
}

static void test_shared(void) {
    CHECK(axis8(0) == 0x80 && axis8(32767) == 255 && axis8(-32768) == 0);
    CHECK(axis8_down(0) == 0x80 && axis8_down(32767) == 0 && axis8_down(-32768) == 255);
    CHECK(hat8(0) == 8 && hat8(XB_UP) == 0 && hat8(XB_UP | XB_RIGHT) == 1 && hat8(XB_RIGHT) == 2);
    CHECK(hat8(XB_DOWN | XB_RIGHT) == 3 && hat8(XB_DOWN) == 4 && hat8(XB_DOWN | XB_LEFT) == 5);
    CHECK(hat8(XB_LEFT) == 6 && hat8(XB_LEFT | XB_UP) == 7);
    CHECK(hat8(XB_LEFT | XB_RIGHT) == 8 && hat8(XB_UP | XB_DOWN | XB_LEFT) == 6);

    pad_reply_clear();
    CHECK(!reply());
    for (uint8_t i = 0; i < 100; i++) pad_reply(&i, 1);
    for (uint8_t i = 0; i < 8; i++) CHECK(reply() && len == 1 && p[0] == i);
    pad_reply_clear();
    CHECK(!reply());
}

static void test_xbox360(void) {
    start(&mode_xbox360);
    uint8_t rest[20] = {0x00, 0x14};
    next(&mode_xbox360, (struct pad_state){0});
    CHECK(len == 20 && memcmp(p, rest, 20) == 0);
    next(&mode_xbox360, (struct pad_state){.buttons = XB_A | PAD_EXTRA});
    CHECK(IS(2, 0x00, 0x10));
    next(&mode_xbox360, (struct pad_state){.lt = 1, .rt = 255, .lx = -32768, .ly = 32767, .rx = 0x0102, .ry = -2});
    CHECK(IS(4, 1, 0xff, 0x00, 0x80, 0xff, 0x7f, 0x02, 0x01, 0xfe, 0xff));

    SAY(mode_xbox360, 0x00, 0x08, 0x00, 0x80, 0x40, 0, 0, 0);
    CHECK(strong == 0x80 && weak == 0x40);
    SAY(mode_xbox360, 0x01, 0x03, 0x02);  // LED
    SAY(mode_xbox360, 0x00, 0x08, 0x00, 0x10);
    CHECK(strong == 0x80 && weak == 0x40);
}

static void test_xboxone(void) {
    const struct pad_mode *m = &mode_xboxone;
    start(m);
    next(m, (struct pad_state){.buttons = XB_A});  // off: it only says hello
    CHECK(len == 32 && IS(0, 0x02, 0x20) && p[3] == 28 && IS(12, 0x5e, 0x04, 0xea, 0x02));

    // What Linux's xpad sends first turns it on.
    SAY(*m, 0x05, 0x20, 0x00, 0x01, 0x00);
    next(m, (struct pad_state){.buttons = XB_A});
    CHECK(len == 18 && IS(0, 0x20, 0x00) && p[3] == 14 && IS(4, 0x10, 0x00));
    next(m, (struct pad_state){.buttons = XB_A});
    CHECK(len == 0);  // it talks only when something changes
    next(m, (struct pad_state){.buttons = XB_START | XB_BACK | XB_Y | XB_UP | XB_RIGHT | XB_LB | XB_R3,
                               .lt = 255, .rt = 1, .lx = -32768, .ly = 32767, .rx = 1, .ry = -2});
    CHECK(IS(4, 0x8c, 0x99, 0xff, 0x03, 0x04, 0x00, 0x00, 0x80, 0xff, 0x7f, 0x01, 0x00, 0xfe, 0xff));

    // Guide travels alone.
    next(m, (struct pad_state){0});
    CHECK(!reply());
    next(m, (struct pad_state){.buttons = XB_GUIDE});
    CHECK(reply() && len == 6 && IS(0, 0x07, 0x30) && IS(3, 0x02, 0x01, 0x5b));
    next(m, (struct pad_state){0});
    CHECK(reply() && len == 6 && IS(4, 0x00, 0x5b));

    SAY(*m, 0x09, 0x00, 0x00, 0x09, 0x00, 0x0f, 1, 2, 0x64, 0x32, 0xff, 0x00, 0xeb);
    CHECK(strong == 0x64 && weak == 0x32);

    // A message that wants an answer gets one, with its number.
    SAY(*m, 0x05, 0x30, 0x07, 0x01, 0x00);
    CHECK(reply() && len == 13 && IS(0, 0x01, 0x20, 0x07, 0x09, 0x00, 0x05, 0x20, 0x01, 0x00));

    // The metadata comes in pieces, each starting where the last one ended.
    SAY(*m, 0x04, 0x20, 0x05, 0x00);
    uint8_t whole[256];
    size_t got = 0;
    int pieces = 0;
    while (reply()) {
        CHECK(p[0] == 0x04 && p[2] == 0x05 && len <= 64);
        size_t size = p[3] & 0x7f, at = 4;
        if (p[3] & 0x80) CHECK(p[at++] == 0);
        size_t where = p[at] & 0x7f;
        if (p[at++] & 0x80) where |= (size_t)p[at++] << 7;
        CHECK(at % 2 == 0 && at + size == len);
        CHECK(p[1] == (pieces == 0 ? 0xf0 : 0xa0));
        CHECK(where == (pieces == 0 ? 202 : got));
        CHECK(got + size <= sizeof whole);
        memcpy(whole + got, p + at, size);
        got += size;
        pieces++;
        if (size == 0) break;
    }
    CHECK(got == 202 && pieces == 5 && !reply());
    CHECK(whole[14] == 202 && memcmp(whole + 64, "Windows.Xbox.Input.Gamepad", 26) == 0);

    start(m);
    next(m, (struct pad_state){0});
    CHECK(p[0] == 0x02);  // a new connection starts turned off
}

static void test_ps3(void) {
    const struct pad_mode *m = &mode_ps3;
    start(m);
    next(m, (struct pad_state){0});
    CHECK(len == 49 && IS(0, 1, 0, 0, 0, 0, 0, 0x80, 0x80, 0x80, 0x80));
    next(m, (struct pad_state){.buttons = XB_BACK | XB_START | XB_UP | XB_LEFT | XB_LB | XB_A | XB_Y | XB_GUIDE,
                               .rt = 7, .lx = 32767, .ly = 32767});
    CHECK(IS(2, 0x99, 0x56, 0x01, 0x00, 0xff, 0x00));
    CHECK(IS(14, 0xff, 0, 0, 0xff, 0, 7, 0xff, 0, 0xff, 0, 0xff, 0));

    size_t n = 0;
    const uint8_t *f = m->feature(0xf2, &n);
    CHECK(f && n == 17 && f[0] == 0xf2);
    f = m->feature(0xf5, &n);
    CHECK(f && n == 8 && f[0] == 0xf5);
    CHECK(m->feature(0x81, &n) == NULL);

    SAY(*m, 0xf5);  // SDL and Linux both start the pad with this one byte
    CHECK(strong == -1);
    SAY(*m, 0x01, 0x00, 0xff, 0x01, 0xff, 0x90, 0, 0, 0, 0, 2);
    CHECK(strong == 0x90 && weak == 1);
    // Linux leaves the report id out for this pad alone.
    SAY(*m, 0x01, 0xff, 0x00, 0xff, 0x70, 0, 0, 0, 0, 2);
    CHECK(strong == 0x70 && weak == 0);
}

static void test_ps4(void) {
    const struct pad_mode *m = &mode_ps4;
    start(m);
    next(m, (struct pad_state){0});
    CHECK(len == 64 && IS(0, 1, 0x80, 0x80, 0x80, 0x80, 0x08, 0, 0, 0, 0) && p[35] == 0x80 && p[39] == 0x80);
    next(m, (struct pad_state){.buttons = XB_A | XB_Y | XB_DOWN | XB_RB | XB_BACK | XB_L3 | XB_GUIDE | PAD_EXTRA,
                               .lt = 9, .rx = -32768, .ry = -32768});
    CHECK(IS(1, 0x80, 0x80, 0x00, 0xff, 0xa4, 0x56) && (p[7] & 3) == 3 && IS(8, 9, 0));
    CHECK(p[7] >> 2 == 1);  // the counter moves

    // Without 0x81, seven bytes long, Linux's hid-sony refuses the pad.
    static const struct { uint8_t id, len; } features[] = {{0x02, 37}, {0x12, 16}, {0x81, 7}, {0xa3, 49}};
    for (size_t i = 0; i < LEN(features); i++) {
        size_t n = 0;
        const uint8_t *f = m->feature(features[i].id, &n);
        CHECK(f && n == features[i].len && f[0] == features[i].id);
        CHECK(n == report_size(m, features[i].id, 0xb0));
    }
    size_t n;
    CHECK(m->feature(0xf2, &n) == NULL);

    SAY(*m, 0x05, 0x07, 0x04, 0x00, 0x11, 0x22, 0, 0, 0);
    CHECK(strong == 0x22 && weak == 0x11);
    SAY(*m, 0x05, 0x02, 0x04, 0x00, 0x00, 0x00, 0, 0, 0xff);  // only the light
    CHECK(strong == 0x22 && weak == 0x11);
}

static void test_ps5(void) {
    const struct pad_mode *m = &mode_ps5;
    start(m);
    next(m, (struct pad_state){0});
    CHECK(len == 64 && IS(0, 1, 0x80, 0x80, 0x80, 0x80, 0, 0) && IS(8, 0x08, 0, 0, 0));
    CHECK(p[33] == 0x80 && p[37] == 0x80);
    next(m, (struct pad_state){.buttons = XB_B | XB_X | XB_LEFT | XB_LB | XB_START | XB_R3 | XB_GUIDE, .rt = 200});
    CHECK(IS(5, 0, 200) && IS(8, 0x56, 0xa9, 0x01));

    static const struct { uint8_t id, len; } features[] = {{0x05, 41}, {0x09, 20}, {0x20, 64}};
    for (size_t i = 0; i < LEN(features); i++) {
        size_t n = 0;
        const uint8_t *f = m->feature(features[i].id, &n);
        CHECK(f && n == features[i].len && f[0] == features[i].id);
        CHECK(n == report_size(m, features[i].id, 0xb0));
    }

    SAY(*m, 0x02, 0x03, 0x00, 0x33, 0x44);
    CHECK(strong == 0x44 && weak == 0x33);
    // SDL stops a rumble by leaving its bits out; Linux keeps them and sends zeros.
    SAY(*m, 0x02, 0x00, 0x04, 0x33, 0x44);
    CHECK(strong == 0 && weak == 0);
    SAY(*m, 0x02, 0x03, 0x00, 0x33, 0x44);
    SAY(*m, 0x02, 0x03, 0x00, 0x00, 0x00);
    CHECK(strong == 0 && weak == 0);
}

// What SDL 3.4.0 makes of the four bytes of a finger, in SDL_hidapi_ps4.c and SDL_hidapi_ps5.c.
static bool finger_is(size_t at, uint16_t x, uint16_t y) {
    return (p[at] & 0x80) == 0 && (p[at + 1] | (p[at + 2] & 0x0f) << 8) == x && (p[at + 2] >> 4 | p[at + 3] << 4) == y;
}

static const struct pad_state one = {.finger = {{1, 1919, 700}}},
                              two = {.finger = {{1, 0x123, 0x2ab}, {1, 7, 941}}};

static void check_touch(const char *name, size_t at, bool short_first) {
    const struct pad_mode *m = pad_mode_find(name);
    CHECK(m);
    if (!m) return;
    start(m);
    size_t n;
    if (short_first) m->feature(0x05, &n);  // the long packet, the only one with fingers
    next(m, (struct pad_state){0});
    CHECK(p[at] == 0x80 && p[at + 4] == 0x80);
    next(m, one);
    CHECK(finger_is(at, 1919, 700) && (p[at + 4] & 0x80));
    uint8_t first = p[at];
    next(m, one);
    CHECK(p[at] == first);  // the same touch
    next(m, two);
    CHECK(p[at] == first && finger_is(at, 0x123, 0x2ab) && finger_is(at + 4, 7, 941));
    CHECK(p[at + 4] != first);  // each touch has its number
    next(m, (struct pad_state){0});
    CHECK(p[at] == (first | 0x80) && (p[at + 4] & 0x80));
    next(m, one);
    CHECK(finger_is(at, 1919, 700) && p[at] != first);
    for (int i = 0; i < 300; i++) {  // the number goes round without lifting the finger
        next(m, (struct pad_state){0});
        next(m, one);
        CHECK(finger_is(at, 1919, 700));
    }
    start(m);
    if (short_first) m->feature(0x05, &n);
    next(m, (struct pad_state){0});
    CHECK(p[at] == 0x80);
}

static void test_touchpad(void) {
    check_touch("ps4", 35, false);
    check_touch("ps5", 33, false);
    check_touch("ps5edge", 33, false);
    check_touch("ps4bt", 37, true);
    check_touch("ps5bt", 34, true);
    check_touch("ps5edgebt", 34, true);

    // Linux reads as many touch records as the pad says it sent.
    start(&mode_ps4);
    next(&mode_ps4, one);
    CHECK(p[33] == 1);
    next(&mode_ps4, (struct pad_state){.finger = {{1, 0, 1079}}});
    CHECK(finger_is(35, 0, 941));  // the touchpad is shorter here
    next(&mode_ps5, (struct pad_state){.finger = {{1, 0, 1079}}});
    CHECK(finger_is(33, 0, 1079));

    // The checksum covers the fingers, and the click goes with them.
    start(&mode_ps5bt);
    size_t n;
    mode_ps5bt.feature(0x05, &n);
    struct pad_state click = one;
    click.buttons = PAD_EXTRA;
    next(&mode_ps5bt, click);
    CHECK(p[11] == 0x02 && finger_is(34, 1919, 700));
}

static uint8_t battery_byte(const char *name, size_t at, bool short_first, uint8_t battery, uint8_t level) {
    const struct pad_mode *m = pad_mode_find(name);
    CHECK(m);
    if (!m) return 0xee;
    start(m);
    size_t n;
    if (short_first) m->feature(0x05, &n);
    next(m, (struct pad_state){.battery = battery, .level = level});
    return p[at];
}

static void test_battery(void) {
    static const struct { const char *name; size_t at; bool bt, ps4; uint8_t own; } pads[] = {
        {"ps4", 30, false, true, 0x1b}, {"ps4bt", 32, true, true, 0x0b}, {"ps5", 53, false, false, 0x2a},
        {"ps5bt", 54, true, false, 0x2a}, {"ps5edge", 53, false, false, 0x2a}, {"ps5edgebt", 54, true, false, 0x2a},
    };
    for (size_t i = 0; i < LEN(pads); i++) {
        CHECK(battery_byte(pads[i].name, pads[i].at, pads[i].bt, BATTERY_AUTO, 0) == pads[i].own);
        CHECK(battery_byte(pads[i].name, pads[i].at, pads[i].bt, BATTERY_USED, 1) == 0x01);
        CHECK(battery_byte(pads[i].name, pads[i].at, pads[i].bt, BATTERY_USED, 0) == 0x00);
        CHECK(battery_byte(pads[i].name, pads[i].at, pads[i].bt, BATTERY_CHARGING, 2) == 0x12);
        CHECK(battery_byte(pads[i].name, pads[i].at, pads[i].bt, BATTERY_FULL, 10) == (pads[i].ps4 ? 0x1b : 0x2a));
    }
}

static void test_ps5edge(void) {
    const struct pad_mode *usb = pad_mode_find("ps5edge"), *bt = pad_mode_find("ps5edgebt");
    CHECK(usb && bt);
    if (!usb || !bt) return;
    CHECK(bt->bluetooth && bt->bluetooth->vid == 0x054c && bt->bluetooth->pid == 0x0df2);
    // SDL_hidapi_ps5.c: 0x10 and 0x20 the function buttons, 0x40 and 0x80 the paddles.
    static const struct { uint32_t button; uint8_t bit; } want[] = {
        {XB_GUIDE, 0x01}, {PAD_EXTRA, 0x02}, {PAD_FNL, 0x10}, {PAD_FNR, 0x20}, {PAD_L4, 0x40}, {PAD_R4, 0x80},
    };
    start(usb);
    for (size_t i = 0; i < LEN(want); i++) {
        next(usb, (struct pad_state){.buttons = want[i].button});
        CHECK(IS(8, 0x08, 0x00) && p[10] == want[i].bit);
    }
    // The plain one has none of them.
    start(&mode_ps5);
    next(&mode_ps5, (struct pad_state){.buttons = PAD_L4 | PAD_R4 | PAD_FNL | PAD_FNR});
    CHECK(IS(8, 0x08, 0, 0));
    start(&mode_ps4);
    next(&mode_ps4, (struct pad_state){.buttons = PAD_L4 | PAD_R4 | PAD_FNL | PAD_FNR});
    CHECK(IS(5, 0x08, 0, 0));

    size_t n;
    start(bt);
    next(bt, (struct pad_state){.buttons = PAD_L4});
    CHECK(len == 10 && p[0] == 0x01);  // the short packet has no room for them
    bt->feature(0x05, &n);
    next(bt, (struct pad_state){.buttons = PAD_L4 | PAD_FNR});
    CHECK(len == 78 && p[0] == 0x31 && p[11] == 0x60);
}

// The 2C over Bluetooth. Button n of the report is Linux's code 0x130 + n.
static void test_8bitdo(void) {
    const struct pad_mode *m = pad_mode_find("8bitdobt");
    CHECK(m);
    if (!m) return;
    CHECK(m->bluetooth && m->bluetooth->vid == 0x2dc8 && m->bluetooth->pid == 0x301b && m->bluetooth->version == 1);
    CHECK(strcmp(m->product, "8BitDo Ultimate 2C Wireless") == 0);
    // gamecontrollerdb.txt: a:b0 b:b1 x:b3 y:b4 LB:b6 RB:b7 back:b10 start:b11 guide:b12 L3:b13 R3:b14,
    // paddle1 (right) b5, paddle2 (left) b2.
    static const struct { uint32_t button; int n; } want[] = {
        {XB_A, 0}, {XB_B, 1}, {PAD_L4, 2}, {XB_X, 3}, {XB_Y, 4}, {PAD_R4, 5}, {XB_LB, 6}, {XB_RB, 7},
        {XB_BACK, 10}, {XB_START, 11}, {XB_GUIDE, 12}, {XB_L3, 13}, {XB_R3, 14},
    };
    start(m);
    for (size_t i = 0; i < LEN(want); i++) {
        next(m, (struct pad_state){.buttons = want[i].button});
        CHECK(p[0] == 0x01 && (p[1] | p[2] << 8) == 1 << want[i].n);
    }
    next(m, (struct pad_state){.buttons = XB_RIGHT, .lt = 255, .rt = 3, .lx = 32767, .ry = 32767});
    CHECK(len == 10 && IS(1, 0x00, 0x01, 2, 0xff, 0x80, 0x80, 0x00, 3, 255));
    const struct pad_mode *usb = pad_mode_find("8bitdo");
    CHECK(usb && usb->next == m->next && usb->report_desc == m->report_desc);
}

static void test_switch(void) {
    start(&mode_switch);
    next(&mode_switch, (struct pad_state){0});
    CHECK(len == 8 && IS(0, 0, 0, 8, 0x80, 0x80, 0x80, 0x80, 0));
    // By position: the bottom button is B on this pad, and the right one A.
    next(&mode_switch, (struct pad_state){.buttons = XB_A | XB_LB | XB_BACK | XB_GUIDE | PAD_EXTRA | XB_UP,
                                          .rt = 255, .ly = 32767});
    CHECK(IS(0, 0x92, 0x31, 0, 0x80, 0x00));
}

static uint16_t stick(size_t at, int axis) {
    return axis == 0 ? p[at] | (p[at + 1] & 15) << 8 : p[at + 1] >> 4 | p[at + 2] << 4;
}

static void test_switchpro(void) {
    const struct pad_mode *m = &mode_switchpro;
    start(m);
    next(m, (struct pad_state){0});
    CHECK(len == 0);  // quiet until the host asks

    SAY(*m, 0x80, 0x01);
    CHECK(reply() && len == 64 && IS(0, 0x81, 0x01, 0x00, 0x03));
    uint8_t mac[6];
    for (int i = 0; i < 6; i++) mac[i] = p[9 - i];
    SAY(*m, 0x80, 0x02);
    CHECK(reply() && len == 64 && IS(0, 0x81, 0x02));
    SAY(*m, 0x80, 0x03);
    CHECK(reply() && IS(0, 0x81, 0x03));
    SAY(*m, 0x80, 0x04);
    CHECK(!reply());

    next(m, (struct pad_state){0});
    CHECK(len == 64 && p[0] == 0x30 && IS(3, 0, 0, 0));
    CHECK(stick(6, 0) == 2048 && stick(6, 1) == 2048 && stick(9, 0) == 2048 && stick(9, 1) == 2048);
    next(m, (struct pad_state){.buttons = XB_A | XB_Y | XB_RB | XB_START | XB_L3 | XB_GUIDE | PAD_EXTRA | XB_UP | XB_LEFT,
                               .lt = 255, .lx = 32767, .ly = 32767, .rx = -32768, .ry = -32768});
    CHECK(IS(3, 0x46, 0x3a, 0x8a));
    // The ends are the ones its own calibration gives, so the host reads a full throw.
    CHECK(stick(6, 0) == 2048 + 1700 && stick(6, 1) == 2048 + 1700);
    CHECK(stick(9, 0) == 2048 - 1700 && stick(9, 1) == 2048 - 1700);

#define SUB(...) SAY(*m, 0x01, 0, 0x00, 0x01, 0x40, 0x40, 0x00, 0x01, 0x40, 0x40, __VA_ARGS__)
    SUB(0x02);
    CHECK(reply() && len == 64 && p[0] == 0x21 && IS(13, 0x82, 0x02) && p[17] == 3);
    CHECK(memcmp(p + 19, mac, 6) == 0);
    CHECK(stick(6, 0) == 2048 + 1700);  // a reply carries the controls too
    CHECK(strong == 0 && weak == 0);
    SUB(0x10, 0x3d, 0x60, 0, 0, 18);
    CHECK(reply() && IS(13, 0x90, 0x10, 0x3d, 0x60, 0, 0, 18));
    CHECK(stick(20, 0) == 1700 && stick(20, 1) == 1700 && stick(23, 0) == 2048 && stick(29, 1) == 2048);
    SUB(0x10, 0x10, 0x80, 0, 0, 22);
    CHECK(reply() && IS(20, 0xff, 0xff));  // no calibration of the user's
    SUB(0x10, 0xf0, 0xff, 0xff, 0xff, 0xff);  // past the end of the flash and of the packet
    CHECK(reply() && len == 64 && p[63] == 0xff);
    SUB(0x03, 0x30);
    CHECK(reply() && IS(13, 0x80, 0x03));
    SUB(0x48, 0x01);
    CHECK(reply() && IS(13, 0x80, 0x48));
    SAY(*m, 0x01, 0, 0);
    CHECK(!reply());

    SAY(*m, 0x10, 1, 0x00, 0xc9, 0x40, 0x72, 0x00, 0x01, 0x40, 0x40);
    CHECK(strong == 100 && weak == 100);
    SAY(*m, 0x10, 2, 0x00, 0x01, 0x40, 0x40, 0x00, 0x01, 0x40, 0x40);
    CHECK(strong == 0 && weak == 0);
}

static void test_generic(void) {
    start(&mode_generic);
    next(&mode_generic, (struct pad_state){0});
    CHECK(len == 7 && IS(0, 0, 0, 8, 0x80, 0x80, 0x80, 0x80));
    next(&mode_generic, (struct pad_state){.buttons = XB_A | XB_X | XB_START | XB_DOWN, .lt = 255, .ry = -32768});
    CHECK(IS(0, 0x09, 0x09, 4, 0x80, 0x80, 0x80, 0xff));
}

// Whatever length the host sends, no mode reads past it; the address sanitizer watches.
static void test_short_packets(void) {
    static const uint8_t first[] = {0x00, 0x01, 0x02, 0x04, 0x05, 0x06, 0x09, 0x10, 0x20, 0x80, 0xf5};
    for (size_t i = 0; pad_mode_at(i); i++) {
        const struct pad_mode *m = pad_mode_at(i);
        if (!m->out) continue;
        for (size_t f = 0; f < LEN(first); f++) {
            for (size_t n = 0; n <= 64; n++) {
                uint8_t packet[n + 1];
                memset(packet, 0xff, n + 1);
                packet[0] = first[f];
                start(m);
                uint8_t exact[n ? n : 1];
                memcpy(exact, packet, n);
                m->out(exact, n);
                while (reply()) CHECK(len <= PAD_USB_MAX);
            }
        }
    }
}

// The checksum the hosts compute, written another way than the pad's.
static uint32_t crc(uint8_t transaction, const uint8_t *data, size_t n) {
    uint32_t c = ~0u;
    for (size_t bit = 0; bit < 8 * (n + 1); bit++) {
        uint8_t byte = bit < 8 ? transaction : data[bit / 8 - 1];
        uint32_t in = (c ^ (uint32_t)(byte >> bit % 8)) & 1;
        c = c >> 1 ^ (in ? 0xedb88320u : 0);
    }
    return ~c;
}

static bool is_signed(uint8_t transaction, const uint8_t *data, size_t n) {
    uint32_t c = crc(transaction, data, n - 4);
    const uint8_t *e = data + n - 4;
    return (e[0] | e[1] << 8 | e[2] << 16 | (uint32_t)e[3] << 24) == c;
}

static void test_bluetooth(void) {
    CHECK(crc('1', (const uint8_t *)"23456789", 8) == 0xcbf43926);  // the published check value
    size_t n;
    for (size_t i = 0; pad_mode_at(i); i++) {
        const struct pad_mode *m = pad_mode_at(i);
        if (!m->bluetooth) continue;
        start(m);
        next(m, (struct pad_state){0});
        CHECK(len == report_size(m, p[0], 0x80) && len <= m->bluetooth->longest);
    }

    // Sony's: the short packet first, the signed one once the host asked for a feature.
    struct pad_state s = {.buttons = XB_A | XB_UP, .lt = 7, .rt = 9, .lx = 32767, .ry = 32767};
    start(&mode_ps4bt);
    next(&mode_ps4bt, s);
    CHECK(len == 10 && IS(0, 0x01, 0xff, 0x80, 0x80, 0x00, 0x20) && p[8] == 7 && p[9] == 9);
    const uint8_t *f = mode_ps4bt.feature(0x05, &n);
    CHECK(n == 41 && f[0] == 0x05 && is_signed(0xa3, f, n) && n == report_size(&mode_ps4bt, 0x05, 0xb0));
    next(&mode_ps4bt, s);
    CHECK(len == 78 && IS(0, 0x11, 0xc0, 0x00, 0xff, 0x80, 0x80, 0x00, 0x20) && p[10] == 7 && p[11] == 9);
    CHECK(is_signed(0xa1, p, 78));
    uint8_t o[78] = {0x11, 0xc0, 0, 0x03, 0, 0, 40, 200};
    mode_ps4bt.out(o, sizeof o);
    CHECK(strong == 200 && weak == 40);

    start(&mode_ps5bt);
    next(&mode_ps5bt, s);
    CHECK(len == 10 && p[0] == 0x01 && p[8] == 7);
    static const uint8_t ids[] = {0x05, 0x09, 0x20};
    for (size_t i = 0; i < LEN(ids); i++) {
        f = mode_ps5bt.feature(ids[i], &n);
        CHECK(f[0] == ids[i] && is_signed(0xa3, f, n) && n == report_size(&mode_ps5bt, ids[i], 0xb0));
    }
    next(&mode_ps5bt, s);
    CHECK(len == 78 && p[0] == 0x31 && IS(2, 0xff, 0x80, 0x80, 0x00, 7, 9) && (p[9] & 0x0f) == 0 && is_signed(0xa1, p, 78));
    uint8_t sdl[78] = {0x31, 0x02, 0x03, 0, 40, 200}, linux_[78] = {0x31, 0x10, 0x10, 0x03, 0, 41, 201};
    mode_ps5bt.out(sdl, 78);
    CHECK(strong == 200 && weak == 40);
    mode_ps5bt.out(linux_, 78);
    CHECK(strong == 201 && weak == 41);
    sdl[2] = 0;
    mode_ps5bt.out(sdl, 78);
    CHECK(strong == 0 && weak == 0);

    // Short until told, and it answers without the cable's handshake.
    start(&mode_switchprobt);
    next(&mode_switchprobt, (struct pad_state){.buttons = XB_A | XB_START | XB_LEFT, .rt = 255, .ly = 32767});
    CHECK(len == 12 && IS(0, 0x3f, 0x81, 0x02, 6, 0x00, 0x80, 0x00, 0x00));
    uint8_t set[49] = {0x01, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0x03, 0x30};
    mode_switchprobt.out(set, sizeof set);
    CHECK(reply() && p[0] == 0x21 && p[13] == 0x80 && p[14] == 0x03);
    next(&mode_switchprobt, s);
    CHECK(len == 49 && p[0] == 0x30 && p[3] == 0x04);

    start(&mode_xboxonebt);
    next(&mode_xboxonebt, (struct pad_state){.buttons = XB_X | XB_BACK | XB_START | XB_DOWN, .lt = 255, .lx = -32768});
    CHECK(len == 17 && IS(0, 0x01, 0x00, 0x00, 0xff, 0x7f) && IS(9, 0xff, 0x03, 0, 0, 5, 0x08, 0x08, 1));
    SAY(mode_xboxonebt, 0x03, 0x0f, 0, 0, 60, 30, 0xff, 0, 0xeb);
    CHECK(strong == 60 && weak == 30);
}

int main(void) {
    test_shared();
    test_descriptors();
    test_xbox360();
    test_xboxone();
    test_ps3();
    test_ps4();
    test_ps5();
    test_touchpad();
    test_battery();
    test_ps5edge();
    test_8bitdo();
    test_switch();
    test_switchpro();
    test_generic();
    test_bluetooth();
    test_short_packets();
    printf(failures ? "%d failed\n" : "pico-pad modes: all passed\n", failures);
    return failures != 0;
}
