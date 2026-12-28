/*
 * A GameSir's own HID channel. In its Xbox modes the back paddles are in no gamepad report, SDL's
 * included: they are bits of a report on a second interface, usage page 0xfff0, that its own software
 * reads. Measured by USB on a GameSir-Tegenaria Lite (3537:1093 and 3537:1094, 2026-12-28).
 */
#ifndef GAMESIR_H
#define GAMESIR_H

#include <linux/input.h>
#include <stddef.h>

#define GAMESIR_VENDOR 0x3537

/** The most events one report becomes. */
#define GAMESIR_EVENTS 3

/** The hidraw node of that channel on the USB device at `pad_syspath`. 0, or -1 if it has none. */
int gamesir_channel(const char *sysfs_root, const char *pad_syspath, char *out, size_t out_size);

/** The paddles that changed in one report, as SDL's codes for paddles. `held` is kept between calls. */
int gamesir_paddles(unsigned char *held, const unsigned char *report, size_t size, struct input_event *out);

#endif  // GAMESIR_H
