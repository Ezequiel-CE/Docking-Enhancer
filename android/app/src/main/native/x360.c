// SPDX-License-Identifier: GPL-2.0-or-later
/*
 * Xbox 360 report parsing and rumble, ported from the Linux xpad driver
 * (drivers/input/joystick/xpad.c: xpad360_process_packet and the XTYPE_XBOX360 case of
 * xpad_play_effect), whose copyright notice follows:
 *
 * Copyright (c) 2002 Marko Friedemann <mfr@bmx-chemnitz.de>
 *               2004 Oliver Schwartz <Oliver.Schwartz@gmx.de>,
 *                    Steven Toth <steve@toth.demon.co.uk>,
 *                    Franz Lehner <franz@caos.at>,
 *                    Ivan Hawkes <blackhawk@ivanhawkes.com>
 *               2005 Dominic Cerquetti <binary1230@yahoo.com>
 *               2006 Adam Buchbinder <adam.buchbinder@gmail.com>
 *               2007 Jan Kratochvil <honza@jikos.cz>
 *               2010 Christoph Fritz <chf.fritz@googlemail.com>
 */
#include "x360.h"

#include <errno.h>
#include <linux/usbdevice_fs.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>

#include "evdev.h"

// An input report is type 0x00, 20 bytes; the sticks end at byte 13, which is all we read.
#define X360_INPUT_MIN_LENGTH 14

// Button order in x360_state.buttons, with the report byte and bit xpad reads each from.
static const struct {
    unsigned short code;
    unsigned char byte;
    unsigned char bit;
} BUTTONS[X360_BUTTON_COUNT] = {
    { BTN_START, 2, 4 },  { BTN_SELECT, 2, 5 }, { BTN_THUMBL, 2, 6 }, { BTN_THUMBR, 2, 7 },
    { BTN_SOUTH, 3, 4 },  { BTN_EAST, 3, 5 },   { BTN_NORTH, 3, 6 },  { BTN_WEST, 3, 7 },
    { BTN_TL, 3, 0 },     { BTN_TR, 3, 1 },     { BTN_MODE, 3, 2 },
};

static const unsigned short AXES[X360_AXIS_COUNT] = {
    ABS_HAT0X, ABS_HAT0Y, ABS_X, ABS_Y, ABS_RX, ABS_RY, ABS_Z, ABS_RZ,
};

// What a pad at rest reports: every control released, and the inverted Y axes at ~0, i.e. -1. Starting
// from there keeps a resting pad's first report from turning into a burst of "changes".
void x360_state_init(struct x360_state *s) {
    memset(s, 0, sizeof(*s));
    s->axes[3] = ~0;
    s->axes[5] = ~0;
}

static int le16(const unsigned char *at) {
    return (short)(unsigned short)(at[0] | (at[1] << 8));
}

int x360_parse(const unsigned char *report, int length, const struct x360_state *prev,
               struct input_event *out, int max, struct x360_state *next) {
    *next = *prev;
    // xpad: "valid pad data" is report type 0x00. Anything else (0x01 LED, 0x03 rumble, 0x08
    // connection status) carries no controls.
    if (report == NULL || length < X360_INPUT_MIN_LENGTH || report[0] != 0x00) {
        return 0;
    }
    for (int i = 0; i < X360_BUTTON_COUNT; i++) {
        next->buttons[i] = (report[BUTTONS[i].byte] >> BUTTONS[i].bit) & 1;
    }
    const unsigned char dpad = report[2];
    next->axes[0] = !!(dpad & 0x08) - !!(dpad & 0x04);
    next->axes[1] = !!(dpad & 0x02) - !!(dpad & 0x01);
    // Y axes inverted as xpad does (~value), so up is negative like every other evdev pad.
    next->axes[2] = le16(report + 6);
    next->axes[3] = ~le16(report + 8);
    next->axes[4] = le16(report + 10);
    next->axes[5] = ~le16(report + 12);
    next->axes[6] = report[4];
    next->axes[7] = report[5];

    int count = 0;
    for (int i = 0; i < X360_BUTTON_COUNT && count < max - 1; i++) {
        if (next->buttons[i] != prev->buttons[i]) {
            memset(&out[count], 0, sizeof(out[count]));
            out[count].type = EV_KEY;
            out[count].code = BUTTONS[i].code;
            out[count].value = next->buttons[i];
            count++;
        }
    }
    for (int i = 0; i < X360_AXIS_COUNT && count < max - 1; i++) {
        if (next->axes[i] != prev->axes[i]) {
            memset(&out[count], 0, sizeof(out[count]));
            out[count].type = EV_ABS;
            out[count].code = AXES[i];
            out[count].value = next->axes[i];
            count++;
        }
    }
    if (count == 0) {
        return 0;
    }
    memset(&out[count], 0, sizeof(out[count]));
    out[count].type = EV_SYN;
    out[count].code = SYN_REPORT;
    return count + 1;
}

static void set_range(struct axis_range *a, int minimum, int maximum) {
    a->present = 1;
    a->minimum = minimum;
    a->maximum = maximum;
    a->rest = minimum < 0 ? 0 : minimum;
}

void x360_axis_ranges(struct axis_range *out) {
    set_range(&out[ABS_X], -32768, 32767);
    set_range(&out[ABS_Y], -32768, 32767);
    set_range(&out[ABS_RX], -32768, 32767);
    set_range(&out[ABS_RY], -32768, 32767);
    set_range(&out[ABS_Z], 0, 255);
    set_range(&out[ABS_RZ], 0, 255);
    set_range(&out[ABS_HAT0X], -1, 1);
    set_range(&out[ABS_HAT0Y], -1, 1);
}

int x360_rumble_packet(unsigned short strong, unsigned short weak, unsigned char out[8]) {
    out[0] = 0x00;
    out[1] = 0x08;
    out[2] = 0x00;
    out[3] = (unsigned char)(strong / 256);  // left, big motor
    out[4] = (unsigned char)(weak / 256);    // right, small motor
    out[5] = 0x00;
    out[6] = 0x00;
    out[7] = 0x00;
    return 8;
}

int x360_usbfs_send(int fd, unsigned char endpoint, const unsigned char *data, int length) {
    struct usbdevfs_bulktransfer transfer = {
        .ep = endpoint, .len = (unsigned)length, .timeout = 100, .data = (void *)data,
    };
    return ioctl(fd, USBDEVFS_BULK, &transfer) == length ? 0 : -1;
}

#define X360_EFFECTS 16

struct x360_out {
    int fd;
    unsigned char endpoint;
    x360_send_fn send;
    struct ff_effect effects[X360_EFFECTS];
    unsigned char used[X360_EFFECTS];
    int playing;          // the effect the motors are running, or -1
    long long stop_at_ms; // when it ends on its own, 0 = not timed
};

static int x360_send_rumble(struct x360_out *x, unsigned short strong, unsigned short weak) {
    unsigned char packet[8];
    x360_rumble_packet(strong, weak, packet);
    return x->send(x->fd, x->endpoint, packet, 8);
}

static int x360_upload(struct pad_out *o, struct ff_effect *effect) {
    struct x360_out *x = o->context;
    if (effect->type != FF_RUMBLE) {
        return -EINVAL;
    }
    int id = effect->id;
    if (id < 0) {
        for (id = 0; id < X360_EFFECTS && x->used[id]; id++) {
        }
        if (id == X360_EFFECTS) {
            return -ENOSPC;
        }
    } else if (id >= X360_EFFECTS || !x->used[id]) {
        return -EINVAL;
    }
    effect->id = (short)id;
    x->effects[id] = *effect;
    x->used[id] = 1;
    return 0;
}

static int x360_stop(struct x360_out *x) {
    x->playing = -1;
    x->stop_at_ms = 0;
    return x360_send_rumble(x, 0, 0) == 0 ? 0 : -EIO;
}

static int x360_play(struct pad_out *o, int id, int count) {
    struct x360_out *x = o->context;
    if (id < 0 || id >= X360_EFFECTS || !x->used[id]) {
        return -EINVAL;
    }
    if (count <= 0) {
        return x->playing == id || x->playing < 0 ? x360_stop(x) : 0;
    }
    const struct ff_effect *e = &x->effects[id];
    if (x360_send_rumble(x, e->u.rumble.strong_magnitude, e->u.rumble.weak_magnitude) != 0) {
        return -EIO;
    }
    x->playing = id;
    // A length of 0 plays until stopped, as in ff-memless.
    x->stop_at_ms = e->replay.length > 0 ? now_ms() + e->replay.delay + e->replay.length : 0;
    return 0;
}

static int x360_erase(struct pad_out *o, int id) {
    struct x360_out *x = o->context;
    if (id < 0 || id >= X360_EFFECTS || !x->used[id]) {
        return -EINVAL;
    }
    if (x->playing == id) {
        x360_stop(x);
    }
    x->used[id] = 0;
    return 0;
}

static void x360_release(struct pad_out *o) {
    struct x360_out *x = o->context;
    if (x != NULL) {
        if (x->playing >= 0) {
            x360_stop(x);
        }
        free(x);
    }
    o->context = NULL;
    o->fd = -1;
}

int x360_out_open(struct pad_out *o, int fd, unsigned char endpoint, x360_send_fn send) {
    memset(o, 0, sizeof(*o));
    o->fd = -1;
    o->buzz_id = -1;
    if (send == NULL) {
        return -1;
    }
    struct x360_out *x = calloc(1, sizeof(*x));
    if (x == NULL) {
        return -1;
    }
    x->fd = fd;
    x->endpoint = endpoint;
    x->send = send;
    x->playing = -1;
    o->context = x;
    o->upload = x360_upload;
    o->play = x360_play;
    o->erase = x360_erase;
    o->release = x360_release;
    return 0;
}

long long x360_out_due(const struct pad_out *o) {
    const struct x360_out *x = o != NULL && o->release == x360_release ? o->context : NULL;
    return x != NULL && x->playing >= 0 ? x->stop_at_ms : 0;
}

void x360_out_tick(struct pad_out *o, long long now) {
    struct x360_out *x = o != NULL && o->release == x360_release ? o->context : NULL;
    if (x != NULL && x->playing >= 0 && x->stop_at_ms != 0 && now >= x->stop_at_ms) {
        x360_stop(x);
    }
}
