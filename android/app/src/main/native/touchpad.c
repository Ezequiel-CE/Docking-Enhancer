// SPDX-License-Identifier: GPL-2.0-or-later
#include "touchpad.h"

// Both fingers' travel added up for one wheel detent: 60 units each on a surface 1080 tall, so a swipe
// down the whole pad is some 18 detents.
static const int SCROLL_DETENT = 120;

int touchpad_event(const struct input_event *ev) {
    return ev->type == EV_ABS && (ev->code == ABS_MT_SLOT || ev->code == ABS_MT_TRACKING_ID ||
                                  ev->code == ABS_MT_POSITION_X || ev->code == ABS_MT_POSITION_Y);
}

static int fingers_down(const struct touchpad *t) {
    int count = 0;
    for (int i = 0; i < TOUCHPAD_FINGERS; i++) {
        count += t->fingers[i].down;
    }
    return count;
}

void touchpad_feed(struct touchpad *t, const struct input_event *ev) {
    if (ev->code == ABS_MT_SLOT) {
        t->slot = ev->value;
        return;
    }
    if (t->slot < 0 || t->slot >= TOUCHPAD_FINGERS) {
        return;
    }
    int at = t->slot;
    if (ev->code == ABS_MT_TRACKING_ID) {
        t->fingers[at].down = ev->value >= 0;
        t->fingers[at].has_x = t->fingers[at].has_y = 0;
        int down = fingers_down(t);
        if (down == TOUCHPAD_FINGERS) {
            t->scrolling = 1;
        } else if (down == 0) {
            t->scrolling = 0;
            t->scroll = 0;
        }
        return;
    }
    if (!t->fingers[at].down) {
        return;
    }
    if (ev->code == ABS_MT_POSITION_X) {
        if (t->fingers[at].has_x && !t->scrolling) {
            t->dx += ev->value - t->fingers[at].x;
        }
        t->fingers[at].x = ev->value;
        t->fingers[at].has_x = 1;
    } else if (ev->code == ABS_MT_POSITION_Y) {
        int moved = t->fingers[at].has_y ? ev->value - t->fingers[at].y : 0;
        if (!t->scrolling) {
            t->dy += moved;
        } else if (fingers_down(t) == TOUCHPAD_FINGERS) {
            t->scroll += moved;
        }
        t->fingers[at].y = ev->value;
        t->fingers[at].has_y = 1;
    }
}

int touchpad_take(struct touchpad *t, int *dx, int *dy, int *wheel) {
    *dx = t->dx;
    *dy = t->dy;
    // Down is positive on both: the content follows the fingers, as Android's own touchpads do it.
    *wheel = t->scroll / SCROLL_DETENT;
    t->dx = t->dy = 0;
    t->scroll -= *wheel * SCROLL_DETENT;
    return *dx != 0 || *dy != 0 || *wheel != 0;
}
