// A Pico 2 W that poses as a wired Xbox 360 pad, to test the app with a real USB pad.
// The PC drives it over WiFi with pad.py. BOOTSEL is button A, for a check without a PC.
#include <stdio.h>
#include <string.h>

#include "bootsel_button.h"
#include "pad_command.h"
#include "pad_net.h"
#include "pico/stdlib.h"
#include "pico/unique_id.h"
#include "tusb.h"
#include "xinput_driver.h"

#define BUTTON_POLL_US 10000

static bool owes_rest;  // a new connection starts with every control at rest
static bool unplugged;
static struct xinput_state ordered, sent;
static uint32_t last_seq;
static bool any_order;
static struct { uint8_t strong, weak; unsigned long orders; } rumble;

void tud_mount_cb(void) {
    owes_rest = true;
    ordered = (struct xinput_state){0};
    rumble.strong = rumble.weak = 0;
}

void xinput_on_rumble(uint8_t strong, uint8_t weak) {
    rumble.strong = strong;
    rumble.weak = weak;
    rumble.orders++;
}

void pad_net_on_order(const char *text, char *answer, size_t size) {
    struct pad_command c;
    if (!pad_command_parse(text, &c)) {
        snprintf(answer, size, "0 error");
        return;
    }
    if (!any_order || pad_command_is_newer(c.seq, last_seq)) {
        any_order = true;
        last_seq = c.seq;
        if (c.order == ORDER_STATE) {
            ordered = c.state;
        } else if (c.order == ORDER_UNPLUG) {
            unplugged = true;
            tud_disconnect();
        } else if (c.order == ORDER_PLUG) {
            unplugged = false;
            tud_connect();
        }
    }
    const char *usb = unplugged ? "unplugged" : tud_ready() ? "ready" : "waiting";
    snprintf(answer, size, "%lu ok usb=%s rumble=%u,%u orders=%lu", (unsigned long)c.seq, usb,
             rumble.strong, rumble.weak, rumble.orders);
}

int main(void) {
    pad_net_init();
    tusb_init();
    bool button = false;
    uint64_t next_poll = 0;
    while (true) {
        tud_task();
        pad_net_poll();
        uint64_t now = time_us_64();
        if (now >= next_poll) {
            next_poll = now + BUTTON_POLL_US;
            button = get_bootsel_button();
            if (button && !unplugged && tud_suspended()) tud_remote_wakeup();
        }
        if (unplugged) continue;
        struct xinput_state want = {0};
        if (!owes_rest) {
            want = ordered;
            if (button) want.buttons |= XB_A;
        }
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
