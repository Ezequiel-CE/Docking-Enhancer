// SPDX-License-Identifier: GPL-2.0-or-later
/*
 * What fingers on a pad's touchpad mean for a pointer: one moves it, two scroll. No device here, only
 * the arithmetic; mouse.c writes the result.
 *
 * Fed the multitouch events sdl_map_touch makes: ABS_MT_SLOT, ABS_MT_TRACKING_ID and the positions.
 */
#ifndef TOUCHPAD_H
#define TOUCHPAD_H

#include <linux/input.h>

#define TOUCHPAD_FINGERS 2

struct touchpad {
    struct {
        int down;
        int x, y;
        int has_x, has_y;  // where it was laid is known, so its next position is a movement
    } fingers[TOUCHPAD_FINGERS];
    int slot;
    int scrolling;  // two fingers were down; until every one lifts, the one left moves nothing
    int dx, dy;     // movement not taken yet
    int scroll;     // both fingers' vertical movement not turned into a detent yet
};

/** Whether `ev` is about a touch. Such an event is this module's and nobody else's. */
int touchpad_event(const struct input_event *ev);

/** Fold one touch event in. */
void touchpad_feed(struct touchpad *t, const struct input_event *ev);

/** The movement and wheel detents since the last call. Returns whether there is any. */
int touchpad_take(struct touchpad *t, int *dx, int *dy, int *wheel);

#endif  // TOUCHPAD_H
