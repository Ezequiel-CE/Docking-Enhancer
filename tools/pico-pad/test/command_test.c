#include "../pad_command.h"

#include <stdio.h>

void pad_on_rumble(uint8_t strong, uint8_t weak) {
    (void)strong;
    (void)weak;
}

static int failures;
#define CHECK(cond) \
    do { if (!(cond)) { printf("FAIL line %d: %s\n", __LINE__, #cond); failures++; } } while (0)

int main(void) {
    struct pad_command c;

    CHECK(pad_command_parse("7 state 9001 1 255 -32768 32767 0 -2", &c));
    CHECK(c.seq == 7 && c.order == ORDER_STATE && c.state.buttons == 0x9001);
    CHECK(c.state.lt == 1 && c.state.rt == 255);
    CHECK(c.state.lx == -32768 && c.state.ly == 32767 && c.state.rx == 0 && c.state.ry == -2);

    CHECK(!c.state.finger[0].down && !c.state.finger[1].down);

    CHECK(pad_command_parse("7 state f0800 0 0 0 0 0 0 1919 1079 -1 -1", &c));
    CHECK(c.state.buttons == (PAD_EXTRA | PAD_L4 | PAD_R4 | PAD_FNL | PAD_FNR));
    CHECK(c.state.finger[0].down && c.state.finger[0].x == 1919 && c.state.finger[0].y == 1079);
    CHECK(!c.state.finger[1].down);
    CHECK(pad_command_parse("7 state 0 0 0 0 0 0 0 0 0 5 6", &c));
    CHECK(c.state.finger[0].down && c.state.finger[1].down && c.state.finger[1].x == 5 && c.state.finger[1].y == 6);

    CHECK(pad_command_parse("8 battery 1 used", &c) && c.order == ORDER_BATTERY);
    CHECK(c.state.battery == BATTERY_USED && c.state.level == 1);
    CHECK(pad_command_parse("8 battery 0 charging", &c) && c.state.battery == BATTERY_CHARGING && c.state.level == 0);
    CHECK(pad_command_parse("8 battery 10 full", &c) && c.state.battery == BATTERY_FULL);
    CHECK(pad_command_parse("8 battery auto", &c) && c.order == ORDER_BATTERY && c.state.battery == BATTERY_AUTO);

    CHECK(pad_command_parse("4294967295 unplug", &c) && c.seq == 4294967295u && c.order == ORDER_UNPLUG);
    CHECK(pad_command_parse("1 plug\n", &c) && c.order == ORDER_PLUG);
    CHECK(pad_command_parse("1 status", &c) && c.order == ORDER_STATUS);

    for (size_t i = 0; pad_mode_at(i); i++) {
        char text[32];
        snprintf(text, sizeof text, "1 mode %s", pad_mode_at(i)->name);
        CHECK(pad_command_parse(text, &c) && c.order == ORDER_MODE && c.mode == pad_mode_at(i));
    }
    CHECK(pad_command_parse("1 bootsel", &c) && c.order == ORDER_BOOTSEL);

    const char *bad[] = {
        "", "7", "status", "x status", "1 dance", "1 plugs", "1 status now", "-1 status",
        "4294967296 status",
        "1 mode", "1 mode ps6", "1 mode ps", "1 mode ps44", "1 mode ps4 ps5", "1 bootsel now",
        "1 state", "1 state 0 0 0 0 0 0", "1 state 0 0 0 0 0 0 0 0",
        "1 state 100000 0 0 0 0 0 0", "1 state -1 0 0 0 0 0 0", "1 state 0 256 0 0 0 0 0",
        "1 state 0 0 -1 0 0 0 0", "1 state 0 0 0 32768 0 0 0", "1 state 0 0 0 0 0 0 -32769",
        "1 state 0 0 0 0 0 0 99999999999999999999",
        "1 state 0 0 0 0 0 0 0 5 5", "1 state 0 0 0 0 0 0 0 5 5 5", "1 state 0 0 0 0 0 0 0 5 5 5 5 5",
        "1 state 0 0 0 0 0 0 0 1920 0 -1 -1", "1 state 0 0 0 0 0 0 0 0 1080 -1 -1",
        "1 state 0 0 0 0 0 0 0 5 -1 -1 -1", "1 state 0 0 0 0 0 0 0 -1 5 -1 -1",
        "1 battery", "1 battery 5", "1 battery 11 used", "1 battery -1 used", "1 battery used", "1 battery 5 empty",
        "1 battery auto 5",
    };
    for (size_t i = 0; i < sizeof bad / sizeof *bad; i++) {
        if (pad_command_parse(bad[i], &c)) {
            printf("FAIL accepted \"%s\"\n", bad[i]);
            failures++;
        }
    }

    CHECK(pad_command_is_newer(2, 1));
    CHECK(!pad_command_is_newer(1, 1));
    CHECK(!pad_command_is_newer(1, 2));
    CHECK(pad_command_is_newer(3, 0xfffffff0u));
    CHECK(!pad_command_is_newer(0xfffffff0u, 3));

    printf(failures ? "%d failed\n" : "pico-pad commands: all passed\n", failures);
    return failures != 0;
}
