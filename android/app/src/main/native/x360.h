// SPDX-License-Identifier: GPL-2.0-or-later
/*
 * Xbox 360 input reports to evdev events, and the 360 rumble packet: what the Linux xpad driver
 * does for an XTYPE_XBOX360 pad (xpad360_process_packet, xpad_play_effect), in user space. See
 * x360.c and NOTICE.md.
 */
#ifndef X360_H
#define X360_H

#include <linux/input.h>

#include "mapping.h"
#include "pad_out.h"

#define X360_BUTTON_COUNT 11
#define X360_AXIS_COUNT 8

// What the pad last reported, so only changes become events.
struct x360_state {
    unsigned char buttons[X360_BUTTON_COUNT];
    int axes[X360_AXIS_COUNT];
};

void x360_state_init(struct x360_state *s);

/**
 * Turn one report into events: one per control that changed, then SYN_REPORT. Reports that are not
 * a full input report (status, LED, rumble acks, short reads) give nothing and leave `next` equal to
 * `prev`. Returns how many events were written to `out`.
 */
int x360_parse(const unsigned char *report, int length, const struct x360_state *prev,
               struct input_event *out, int max, struct x360_state *next);

/** The axes a 360 pad has, with xpad's travel. Leaves every other entry alone. */
void x360_axis_ranges(struct axis_range *out);

/** The 8-byte rumble packet for these magnitudes (0..65535, as in ff_effect). Returns 8. */
int x360_rumble_packet(unsigned short strong, unsigned short weak, unsigned char out[8]);

/** Writes `length` bytes to an interrupt OUT endpoint. Returns 0 or -1. */
typedef int (*x360_send_fn)(int fd, unsigned char endpoint, const unsigned char *data, int length);

/** usbfs interrupt OUT write, the real x360_send_fn. */
int x360_usbfs_send(int fd, unsigned char endpoint, const unsigned char *data, int length);

/**
 * A pad_out that drives a 360 pad's motors over usbfs. It keeps its own effect table (FF_RUMBLE
 * only); play sends the packet, and the stop at the end of the effect is due at x360_out_due().
 * `fd` is not owned: the caller closes it. Returns 0, or -1.
 */
int x360_out_open(struct pad_out *o, int fd, unsigned char endpoint, x360_send_fn send);

/** When the playing effect must be stopped (now_ms() clock), or 0 when nothing is timed. */
long long x360_out_due(const struct pad_out *o);

/** Send the stop once it is due. */
void x360_out_tick(struct pad_out *o, long long now);

#endif  // X360_H
