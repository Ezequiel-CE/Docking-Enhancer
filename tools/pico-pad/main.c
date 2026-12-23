// A Pico 2 W that poses as a wired Xbox 360 pad, to test the app with a real USB pad.
// BOOTSEL is button A. A rumble order is answered with a short press of A, so a test needs nobody
// at the board.
#include <string.h>

#include "bootsel_button.h"
#include "pico/stdlib.h"
#include "pico/unique_id.h"
#include "tusb.h"
#include "xinput_driver.h"

#define BUTTON_POLL_US 10000
#define ECHO_DELAY_US 500000
#define ECHO_PRESS_US 100000

static bool owes_rest;      // a new connection starts with every control at rest
static uint64_t echo_from;  // 0 when no echo is pending
static struct xinput_state sent;

void tud_mount_cb(void) {
    owes_rest = true;
    echo_from = 0;
}

void xinput_on_rumble(uint8_t strong, uint8_t weak) {
    if ((strong || weak) && echo_from == 0) echo_from = time_us_64() + ECHO_DELAY_US;
}

static bool echo_pressed(uint64_t now) {
    if (echo_from == 0 || now < echo_from) return false;
    if (now < echo_from + ECHO_PRESS_US) return true;
    echo_from = 0;
    return false;
}

int main(void) {
    tusb_init();
    bool button = false;
    uint64_t next_poll = 0;
    while (true) {
        tud_task();
        uint64_t now = time_us_64();
        if (now >= next_poll) {
            next_poll = now + BUTTON_POLL_US;
            button = get_bootsel_button();
            if (button && tud_suspended()) tud_remote_wakeup();
        }
        struct xinput_state want = {0};
        bool echo = echo_pressed(now);
        if (!owes_rest && (button || echo)) want.buttons = XB_A;
        if ((owes_rest || memcmp(&want, &sent, sizeof want) != 0) && xinput_send(&want)) {
            sent = want;
            owes_rest = false;
        }
    }
}

uint8_t const *tud_descriptor_device_cb(void) {
    return xinput_device_desc;
}

uint8_t const *tud_descriptor_configuration_cb(uint8_t index) {
    (void)index;
    return xinput_config_desc;
}

uint16_t const *tud_descriptor_string_cb(uint8_t index, uint16_t langid) {
    (void)langid;
    static uint16_t desc[32];
    char serial[2 * PICO_UNIQUE_BOARD_ID_SIZE_BYTES + 1];
    const char *text;
    switch (index) {
        case 0:
            desc[0] = (TUSB_DESC_STRING << 8) | 4;
            desc[1] = 0x0409;
            return desc;
        case 1: text = "\xa9Microsoft Corporation"; break;  // Latin-1, widened below
        case 2: text = "Controller"; break;
        case 3:
            pico_get_unique_board_id_string(serial, sizeof serial);
            text = serial;
            break;
        default: return NULL;
    }
    size_t n = strlen(text);
    if (n > TU_ARRAY_SIZE(desc) - 1) n = TU_ARRAY_SIZE(desc) - 1;
    for (size_t i = 0; i < n; i++) desc[1 + i] = (uint8_t)text[i];
    desc[0] = (uint16_t)((TUSB_DESC_STRING << 8) | (2 * n + 2));
    return desc;
}
