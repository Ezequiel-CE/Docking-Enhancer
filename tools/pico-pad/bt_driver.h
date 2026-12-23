// The modes that go over Bluetooth, on BTstack's HID device. Each has an address and a pairing of its
// own, so the host takes them for different pads and remembers all of them.
#pragma once

#include "pad_mode.h"

// Once, after pad_net_init(), which brings the radio up.
void bt_driver_init(void);

// Become this pad and look for its host, or with NULL turn Bluetooth off.
void bt_driver_use(const struct pad_mode *mode);
void bt_driver_poll(void);

// Out of reach, as if switched off; or back.
void bt_driver_plug(bool plugged);

// Forget the host and wait for a new one to pair.
void bt_driver_pair(void);

// "ready", "pairing" (visible, no host yet) or "waiting".
const char *bt_driver_status(void);

bool bt_driver_ready(void);
bool bt_driver_send(const uint8_t *p, size_t len);

// Implemented by main.c.
void bt_driver_on_connect(void);
void bt_driver_on_out(void);
