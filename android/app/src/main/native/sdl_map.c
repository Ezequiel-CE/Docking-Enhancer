// SPDX-License-Identifier: GPL-2.0-or-later
#include "sdl_map.h"

#include <stdio.h>
#include <string.h>

static const unsigned short button_codes[] = {
    [SDLM_BUTTON_SOUTH] = BTN_SOUTH,
    [SDLM_BUTTON_EAST] = BTN_EAST,
    // Xbox-style, as the Odin's pad and its Android layout have them: X (west) on 0x133, Y (north)
    // on 0x134. The kernel's BTN_NORTH/BTN_WEST names for those codes are the other way round.
    [SDLM_BUTTON_WEST] = BTN_X,
    [SDLM_BUTTON_NORTH] = BTN_Y,
    [SDLM_BUTTON_BACK] = BTN_SELECT,
    [SDLM_BUTTON_GUIDE] = BTN_MODE,
    [SDLM_BUTTON_START] = BTN_START,
    [SDLM_BUTTON_LEFT_STICK] = BTN_THUMBL,
    [SDLM_BUTTON_RIGHT_STICK] = BTN_THUMBR,
    [SDLM_BUTTON_LEFT_SHOULDER] = BTN_TL,
    [SDLM_BUTTON_RIGHT_SHOULDER] = BTN_TR,
    [SDLM_BUTTON_MISC1] = KEY_RECORD,
    // As xpad numbers an Elite's: right upper and lower, left upper and lower.
    [SDLM_BUTTON_RIGHT_PADDLE1] = BTN_TRIGGER_HAPPY5,
    [SDLM_BUTTON_RIGHT_PADDLE2] = BTN_TRIGGER_HAPPY6,
    [SDLM_BUTTON_LEFT_PADDLE1] = BTN_TRIGGER_HAPPY7,
    [SDLM_BUTTON_LEFT_PADDLE2] = BTN_TRIGGER_HAPPY8,
    [SDLM_BUTTON_TOUCHPAD] = SDLM_CODE_TOUCHPAD,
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

// Pads known by their GUID: vendor and product, plus the device version that tells them from the pad
// they pass as (NULL: any). As the GUID spells them, little-endian hex. The GUID's name CRC is no help:
// SDL renames every pad with a known vendor and product, so a copy and the real one share it.
static const struct {
    const char *vendor, *product, *version;
    int quirks;
    const char *brand;
} known_pads[] = {
    // GameSir in PS4 mode, as a DualShock 4 (054c:09cc) of version 0x0179, where the real one says
    // 0x0100: its Select-place button is the touchpad click and its Capture is Share.
    {"4c05", "cc09", "7901", SDLM_QUIRK_TOUCHPAD_IS_SELECT | SDLM_QUIRK_TOUCH_IS_R4, "GameSir"},
    // GameSir in Switch mode, as a Pro Controller: the same version sets it apart.
    {"7e05", "0920", "7901", 0, "GameSir"},
    // GameSir under its own vendor id (Xbox mode): a bare "Controller" by name, whatever the model.
    {"3735", NULL, NULL, 0, "GameSir"},
};

static int known_pad(const char *guid) {
    if (guid == NULL || strlen(guid) < 28) {
        return -1;
    }
    for (size_t i = 0; i < sizeof(known_pads) / sizeof(known_pads[0]); i++) {
        if (strncmp(guid + 8, known_pads[i].vendor, 4) == 0 &&
            (known_pads[i].product == NULL || strncmp(guid + 16, known_pads[i].product, 4) == 0) &&
            (known_pads[i].version == NULL || strncmp(guid + 24, known_pads[i].version, 4) == 0)) {
            return (int)i;
        }
    }
    return -1;
}

int sdl_map_quirks_for_guid(const char *guid) {
    int i = known_pad(guid);
    return i < 0 ? 0 : known_pads[i].quirks;
}

const char *sdl_map_mode_label(const char *type) {
    static const struct {
        const char *type, *label;
    } labels[] = {
        {"xbox360", "Xbox"}, {"xboxone", "Xbox"}, {"ps3", "PS3"}, {"ps4", "PS4"}, {"ps5", "PS5"},
        {"switchpro", "Switch"},
    };
    for (size_t i = 0; type != NULL && i < sizeof(labels) / sizeof(labels[0]); i++) {
        if (strcmp(type, labels[i].type) == 0) {
            return labels[i].label;
        }
    }
    return NULL;
}

void sdl_map_display_name(const char *guid, unsigned vendor, const char *type, const char *sdl_name, char *out,
                          size_t size) {
    const char *mode = sdl_map_mode_label(type);
    int known = known_pad(guid);
    // Microsoft, Sony and Nintendo: a pad under their id is theirs or a copy, so the brand is unknown.
    int platform_vendor = vendor == 0x045e || vendor == 0x054c || vendor == 0x057e;
    const char *brand = known >= 0 ? known_pads[known].brand : (platform_vendor ? NULL : sdl_name);
    if (brand == NULL || mode == NULL) {
        snprintf(out, size, "%s", brand != NULL ? brand : (sdl_name != NULL ? sdl_name : ""));
        return;
    }
    // A variant tag ending SDL's name, "8BitDo Ultimate 2C Wireless (WUKONG)", gives way to the mode.
    size_t len = strlen(brand);
    const char *open = strrchr(brand, '(');
    if (open != NULL && open > brand && len > 0 && brand[len - 1] == ')') {
        len = (size_t)(open - brand);
        while (len > 0 && brand[len - 1] == ' ') {
            len--;
        }
    }
    snprintf(out, size, "%.*s (%s)", (int)len, brand, mode);
}

void sdl_map_set_quirks(struct sdl_map_state *st, int quirks) {
    st->quirks = quirks;
}

int sdl_pump_interval_ms(long long since_input_ms) {
    // 1 ms in use: as quick as SDL's own wait was. 8 ms idle: an eighth of the wake-ups, and the first
    // press after a pause waits at most 8 ms more.
    return since_input_ms < 1000 ? 1 : 8;
}

int sdl_map_button(struct sdl_map_state *st, int sdl_button, int down, struct input_event *out, int max) {
    if ((st->quirks & SDLM_QUIRK_TOUCHPAD_IS_SELECT) && sdl_button == SDLM_BUTTON_TOUCHPAD) {
        return sdlm_put(out, max, EV_KEY, BTN_SELECT, down ? 1 : 0);
    }
    if ((st->quirks & SDLM_QUIRK_TOUCHPAD_IS_SELECT) && sdl_button == SDLM_BUTTON_BACK) {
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

int sdl_map_is_extra(unsigned short code) {
    return code == KEY_RECORD || (code >= BTN_TRIGGER_HAPPY5 && code <= SDLM_CODE_TOUCHPAD);
}

void sdl_map_extras_line(int quirks, unsigned buttons, char *out, size_t size) {
    struct sdl_map_state st;
    sdl_map_init(&st);
    sdl_map_set_quirks(&st, quirks);
    size_t length = (size_t)snprintf(out, size, "extras");
    if (quirks & SDLM_QUIRK_TOUCH_IS_R4) {
        buttons |= 1u << SDLM_BUTTON_RIGHT_PADDLE1;
    }
    // Through the same translation a press takes, so a pad's quirks count here too.
    for (int button = 0; button <= SDLM_BUTTON_TOUCHPAD; button++) {
        struct input_event ev;
        if ((buttons >> button & 1u) && sdl_map_button(&st, button, 1, &ev, 1) == 1 && ev.type == EV_KEY &&
            sdl_map_is_extra(ev.code) && length < size) {
            length += (size_t)snprintf(out + length, size - length, " %u", (unsigned)ev.code);
        }
    }
    if (length < size) {
        snprintf(out + length, size - length, "\n");
    }
}

int sdl_map_touch(int finger, enum sdl_map_touch_phase phase, float x, float y, struct input_event *out, int max) {
    if (max < SDLM_TOUCH_EVENTS) {
        return 0;
    }
    int count = sdlm_put(out, max, EV_ABS, ABS_MT_SLOT, finger);
    if (phase != SDLM_TOUCH_MOVE) {
        count += sdlm_put(out + count, max - count, EV_ABS, ABS_MT_TRACKING_ID, phase == SDLM_TOUCH_DOWN ? finger : -1);
    }
    if (phase != SDLM_TOUCH_UP) {
        count += sdlm_put(out + count, max - count, EV_ABS, ABS_MT_POSITION_X, (int)(x * 1920.0f + 0.5f));
        count += sdlm_put(out + count, max - count, EV_ABS, ABS_MT_POSITION_Y, (int)(y * 1080.0f + 0.5f));
    }
    return count;
}

int sdl_map_pad_touch(struct sdl_map_state *st, int finger, enum sdl_map_touch_phase phase, float x, float y,
                      struct input_event *out, int max) {
    if (!(st->quirks & SDLM_QUIRK_TOUCH_IS_R4)) {
        return sdl_map_touch(finger, phase, x, y, out, max);
    }
    int there = x > 0.23f && x < 0.27f && y > 0.46f && y < 0.54f;
    if (phase == SDLM_TOUCH_MOVE || (phase == SDLM_TOUCH_DOWN ? !there : !st->touch_is_down)) {
        return 0;
    }
    st->touch_is_down = phase == SDLM_TOUCH_DOWN;
    return sdlm_put(out, max, EV_KEY, BTN_TRIGGER_HAPPY5, st->touch_is_down);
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
