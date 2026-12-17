// SPDX-License-Identifier: GPL-2.0-or-later
#include "sdl_map.h"

#include <string.h>

static const unsigned short button_codes[] = {
    [SDLM_BUTTON_SOUTH] = BTN_SOUTH,
    [SDLM_BUTTON_EAST] = BTN_EAST,
    [SDLM_BUTTON_WEST] = BTN_WEST,
    [SDLM_BUTTON_NORTH] = BTN_NORTH,
    [SDLM_BUTTON_BACK] = BTN_SELECT,
    [SDLM_BUTTON_GUIDE] = BTN_MODE,
    [SDLM_BUTTON_START] = BTN_START,
    [SDLM_BUTTON_LEFT_STICK] = BTN_THUMBL,
    [SDLM_BUTTON_RIGHT_STICK] = BTN_THUMBR,
    [SDLM_BUTTON_LEFT_SHOULDER] = BTN_TL,
    [SDLM_BUTTON_RIGHT_SHOULDER] = BTN_TR,
    [SDLM_BUTTON_MISC1] = KEY_RECORD,
};

static const unsigned short axis_codes[] = {
    [SDLM_AXIS_LEFTX] = ABS_X,
    [SDLM_AXIS_LEFTY] = ABS_Y,
    [SDLM_AXIS_RIGHTX] = ABS_RX,
    [SDLM_AXIS_RIGHTY] = ABS_RY,
    [SDLM_AXIS_LEFT_TRIGGER] = ABS_Z,
    [SDLM_AXIS_RIGHT_TRIGGER] = ABS_RZ,
};

static int sdlm_put(struct input_event *out, int max, unsigned short type, unsigned short code, int value) {
    if (max < 1) {
        return 0;
    }
    memset(out, 0, sizeof(*out));
    out->type = type;
    out->code = code;
    out->value = value;
    return 1;
}

void sdl_map_init(struct sdl_map_state *st) {
    memset(st, 0, sizeof(*st));
}

void sdl_map_set_playstation(struct sdl_map_state *st, int playstation) {
    st->playstation = playstation ? 1 : 0;
}

int sdl_map_button(struct sdl_map_state *st, int sdl_button, int down, struct input_event *out, int max) {
    if (st->playstation && sdl_button == SDLM_BUTTON_TOUCHPAD) {
        return sdlm_put(out, max, EV_KEY, BTN_SELECT, down ? 1 : 0);
    }
    if (st->playstation && sdl_button == SDLM_BUTTON_BACK) {
        return sdlm_put(out, max, EV_KEY, KEY_RECORD, down ? 1 : 0);
    }
    if (sdl_button >= SDLM_BUTTON_DPAD_UP && sdl_button <= SDLM_BUTTON_DPAD_RIGHT) {
        int dir = sdl_button - SDLM_BUTTON_DPAD_UP;  // 0 up, 1 down, 2 left, 3 right
        st->dpad[dir] = down ? 1 : 0;
        int vertical = dir < 2;
        int negative = vertical ? st->dpad[0] : st->dpad[2];
        int positive = vertical ? st->dpad[1] : st->dpad[3];
        // The newest press wins; a release falls back to whichever of the pair is still held.
        int value;
        if (down) {
            value = (dir % 2 == 0) ? -1 : 1;
        } else {
            value = positive ? 1 : (negative ? -1 : 0);
        }
        return sdlm_put(out, max, EV_ABS, vertical ? ABS_HAT0Y : ABS_HAT0X, value);
    }
    if (sdl_button < 0 || sdl_button >= (int)(sizeof(button_codes) / sizeof(button_codes[0])) ||
        button_codes[sdl_button] == 0) {
        return 0;
    }
    return sdlm_put(out, max, EV_KEY, button_codes[sdl_button], down ? 1 : 0);
}

int sdl_map_axis(int sdl_axis, int value, struct input_event *out, int max) {
    if (sdl_axis < 0 || sdl_axis >= (int)(sizeof(axis_codes) / sizeof(axis_codes[0]))) {
        return 0;
    }
    return sdlm_put(out, max, EV_ABS, axis_codes[sdl_axis], value);
}

static void sdlm_range(struct axis_range *r, int minimum, int maximum) {
    r->present = 1;
    r->minimum = minimum;
    r->maximum = maximum;
    r->rest = minimum < 0 ? 0 : minimum;
}

void sdl_axis_ranges(struct axis_range *out) {
    sdlm_range(&out[ABS_X], -32768, 32767);
    sdlm_range(&out[ABS_Y], -32768, 32767);
    sdlm_range(&out[ABS_RX], -32768, 32767);
    sdlm_range(&out[ABS_RY], -32768, 32767);
    sdlm_range(&out[ABS_Z], 0, 32767);
    sdlm_range(&out[ABS_RZ], 0, 32767);
    sdlm_range(&out[ABS_HAT0X], -1, 1);
    sdlm_range(&out[ABS_HAT0Y], -1, 1);
}
