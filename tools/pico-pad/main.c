// A Pico 2 W that poses as a controller, wired or over Bluetooth, to test the app with a real pad.
// The PC drives it over WiFi with pad.py, which also picks the controller; it starts as an Xbox 360 pad.
// BOOTSEL is the bottom face button, for a check without a PC.
#include <stdio.h>
#include <string.h>

#include "bootsel_button.h"
#include "bt_driver.h"
#include "pad_command.h"
#include "pad_net.h"
#include "pico/bootrom.h"
#include "pico/stdlib.h"
#include "pico/unique_id.h"
#include "tusb.h"
#include "usb_driver.h"

#define BUTTON_POLL_US 10000
#define MODE_CHANGE_US 500000  // off the bus long enough for the host to forget the last controller
#define BOOTSEL_DELAY_US 200000  // the answer leaves first

static const struct pad_mode *mode = &mode_xbox360;
static bool owes_rest;  // a new connection starts with every control at rest
static bool host_spoke;
static bool unplugged;
static uint64_t reconnect_at, bootsel_at;  // 0 when not pending
static struct pad_state ordered, sent;
static uint8_t battery, battery_level;  // apart from `ordered`: they outlive a new connection
static uint32_t last_seq;
static bool any_order;
static struct { uint8_t strong, weak; unsigned long orders; } rumble;

static void on_connect(void) {
    owes_rest = true;
    ordered = (struct pad_state){0};
    rumble.strong = rumble.weak = 0;
    pad_reply_clear();
    if (mode->reset) mode->reset();
}

void tud_mount_cb(void) {
    on_connect();
}

void bt_driver_on_connect(void) {
    on_connect();
}

void pad_on_rumble(uint8_t strong, uint8_t weak) {
    rumble.strong = strong;
    rumble.weak = weak;
    rumble.orders++;
}

void usb_driver_on_out(void) {
    host_spoke = true;
}

void bt_driver_on_out(void) {
    host_spoke = true;
}

static void obey(const struct pad_command *c) {
    switch (c->order) {
        case ORDER_STATE:
            ordered = c->state;
            break;
        case ORDER_BATTERY:
            battery = c->state.battery;
            battery_level = c->state.level;
            break;
        case ORDER_UNPLUG:
            unplugged = true;
            reconnect_at = 0;
            tud_disconnect();
            bt_driver_plug(false);
            break;
        case ORDER_PLUG:
            unplugged = false;
            bt_driver_plug(true);
            if (reconnect_at == 0 && !mode->bluetooth) tud_connect();
            break;
        case ORDER_MODE:
            if (c->mode == mode) break;
            tud_disconnect();
            mode = c->mode;
            bt_driver_use(mode->bluetooth ? mode : NULL);
            if (mode->bluetooth) {
                reconnect_at = 0;
                break;
            }
            usb_driver_use(mode);
            if (!unplugged) reconnect_at = time_us_64() + MODE_CHANGE_US;
            break;
        case ORDER_PAIR:
            if (mode->bluetooth) bt_driver_pair();
            break;
        case ORDER_BOOTSEL:
            bootsel_at = time_us_64() + BOOTSEL_DELAY_US;
            break;
        case ORDER_STATUS:
            break;
    }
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
        obey(&c);
    }
    const char *usb = unplugged ? "unplugged" : mode->bluetooth ? bt_driver_status() : reconnect_at == 0 && tud_ready() ? "ready" : "waiting";
    snprintf(answer, size, "%lu ok usb=%s rumble=%u,%u orders=%lu mode=%s", (unsigned long)c.seq, usb,
             rumble.strong, rumble.weak, rumble.orders, mode->name);
}

static bool ready(void) {
    return mode->bluetooth ? bt_driver_ready() : usb_driver_ready();
}

static bool send(const uint8_t *p, size_t len) {
    return mode->bluetooth ? bt_driver_send(p, len) : usb_driver_send(p, len);
}

static void talk(bool button, uint64_t now) {
    static uint64_t last_report;
    uint8_t packet[PAD_PACKET_MAX];
    size_t len;
    if (!ready()) return;
    if (pad_reply_take(packet, &len)) {
        send(packet, len);
        return;
    }
    struct pad_state want = {0};
    if (!owes_rest) {
        want = ordered;
        if (button) want.buttons |= XB_A;
    }
    want.battery = battery;
    want.level = battery_level;
    bool due = mode->period_ms != 0 && now - last_report >= mode->period_ms * 1000u;
    if (!due && !owes_rest && !host_spoke && memcmp(&want, &sent, sizeof want) == 0) return;
    // Before next(): the packets it queues must find this cleared.
    host_spoke = false;
    len = mode->next(&want, packet);
    if (len != 0 && !send(packet, len)) return;
    last_report = now;
    sent = want;
    owes_rest = false;
}

int main(void) {
    if (pad_net_init()) bt_driver_init();
    usb_driver_use(mode);
    tusb_init();
    bool button = false;
    uint64_t next_poll = 0;
    while (true) {
        tud_task();
        pad_net_poll();
        bt_driver_poll();
        uint64_t now = time_us_64();
        if (bootsel_at != 0 && now >= bootsel_at) reset_usb_boot(0, 0);
        if (reconnect_at != 0 && now >= reconnect_at) {
            reconnect_at = 0;
            tud_connect();
        }
        if (now >= next_poll) {
            next_poll = now + BUTTON_POLL_US;
            button = get_bootsel_button();
            if (button && !unplugged && tud_suspended()) tud_remote_wakeup();
        }
        if (!unplugged && reconnect_at == 0) talk(button, now);
    }
}

uint8_t const *tud_descriptor_device_cb(void) {
    return mode->device_desc;
}

uint8_t const *tud_descriptor_configuration_cb(uint8_t index) {
    (void)index;
    return mode->config_desc;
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
        case 1: text = mode->maker; break;  // Latin-1, widened below
        case 2: text = mode->product; break;
        case 3:
            if (!mode->has_serial) return NULL;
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
