#include "../xinput_proto.h"

#include <stdio.h>
#include <string.h>

static int failures;
#define CHECK(cond) \
    do { if (!(cond)) { printf("FAIL line %d: %s\n", __LINE__, #cond); failures++; } } while (0)

static void test_report(void) {
    uint8_t r[XINPUT_REPORT_LEN];
    uint8_t rest[XINPUT_REPORT_LEN] = {0x00, 0x14};
    memset(r, 0xcc, sizeof r);
    xinput_encode(&(struct xinput_state){0}, r);
    CHECK(memcmp(r, rest, sizeof r) == 0);

    xinput_encode(&(struct xinput_state){.buttons = XB_A}, r);
    CHECK(r[2] == 0x00 && r[3] == 0x10);

    xinput_encode(&(struct xinput_state){.lt = 1, .rt = 255, .lx = -32768, .ly = 32767, .rx = 0x0102, .ry = -2}, r);
    const uint8_t axes[] = {1, 0xff, 0x00, 0x80, 0xff, 0x7f, 0x02, 0x01, 0xfe, 0xff};
    CHECK(memcmp(r + 4, axes, sizeof axes) == 0);
}

static void test_rumble(void) {
    uint8_t strong = 0, weak = 0;
    const uint8_t rumble[] = {0x00, 0x08, 0x00, 0x80, 0x40, 0, 0, 0};
    const uint8_t led[] = {0x01, 0x03, 0x02};
    CHECK(xinput_parse_rumble(rumble, sizeof rumble, &strong, &weak) == 1);
    CHECK(strong == 0x80 && weak == 0x40);
    CHECK(xinput_parse_rumble(led, sizeof led, &strong, &weak) == 0);
    CHECK(xinput_parse_rumble(rumble, 4, &strong, &weak) == 0);
    CHECK(xinput_parse_rumble(rumble, 0, &strong, &weak) == 0);
    CHECK(strong == 0x80 && weak == 0x40);
}

static void test_descriptors(void) {
    const uint8_t *d = xinput_device_desc, *c = xinput_config_desc;
    CHECK(d[0] == 18 && d[1] == 1);
    CHECK(d[4] == 0xff && d[5] == 0xff && d[6] == 0xff);
    CHECK(memcmp(d + 8, "\x5e\x04\x8e\x02", 4) == 0);

    CHECK((c[2] | c[3] << 8) == 49);
    int endpoints = 0;
    size_t at = 0;
    while (at < sizeof xinput_config_desc && c[at] != 0) {
        if (c[at + 1] == 4) CHECK(c[at + 5] == 0xff && c[at + 6] == 0x5d && c[at + 7] == 0x01);
        if (c[at + 1] == 5) {
            CHECK(c[at + 2] == (endpoints ? XINPUT_EP_OUT : XINPUT_EP_IN));
            CHECK(c[at + 4] == XINPUT_EP_SIZE);
            endpoints++;
        }
        at += c[at];
    }
    CHECK(at == sizeof xinput_config_desc);
    CHECK(endpoints == 2);
}

int main(void) {
    test_report();
    test_rumble();
    test_descriptors();
    printf(failures ? "%d failed\n" : "pico-pad protocol: all passed\n", failures);
    return failures != 0;
}
