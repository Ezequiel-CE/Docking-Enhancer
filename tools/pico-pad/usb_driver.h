// One TinyUSB class driver for every mode: it opens the mode's only interface, vendor or HID.
#pragma once

#include "pad_mode.h"

// Whose descriptors and answers to use. Change it only while off the bus.
void usb_driver_use(const struct pad_mode *mode);

// Whether a packet can go now: connected, configured, and the last one already read.
bool usb_driver_ready(void);
bool usb_driver_send(const uint8_t *p, size_t len);

// Implemented by main.c; called from tud_task() when the host sent the mode something.
void usb_driver_on_out(void);
