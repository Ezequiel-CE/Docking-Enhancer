// SPDX-License-Identifier: GPL-2.0-or-later
/*
 * SDL gamepad events to the evdev events the rest of the mirror speaks. SDL has already put every
 * control in its canonical place (SOUTH is the bottom face button on any pad), so this is a fixed
 * table: the standard Linux gamepad codes, as xpad reports them.
 *
 * No SDL header here: the enums below carry SDL3's values, and sdl_source.c (the one file that sees
 * SDL) checks them against SDL's own with static asserts. That keeps this file testable on a host with
 * no SDL.
 */
#ifndef SDL_MAP_H
#define SDL_MAP_H

#include <linux/input.h>

#include "mapping.h"

enum sdl_map_button_id {
    SDLM_BUTTON_SOUTH = 0,
    SDLM_BUTTON_EAST = 1,
    SDLM_BUTTON_WEST = 2,
    SDLM_BUTTON_NORTH = 3,
    SDLM_BUTTON_BACK = 4,
    SDLM_BUTTON_GUIDE = 5,
    SDLM_BUTTON_START = 6,
    SDLM_BUTTON_LEFT_STICK = 7,
    SDLM_BUTTON_RIGHT_STICK = 8,
    SDLM_BUTTON_LEFT_SHOULDER = 9,
    SDLM_BUTTON_RIGHT_SHOULDER = 10,
    SDLM_BUTTON_DPAD_UP = 11,
    SDLM_BUTTON_DPAD_DOWN = 12,
    SDLM_BUTTON_DPAD_LEFT = 13,
    SDLM_BUTTON_DPAD_RIGHT = 14,
    SDLM_BUTTON_MISC1 = 15,
    SDLM_BUTTON_RIGHT_PADDLE1 = 16,
    SDLM_BUTTON_LEFT_PADDLE1 = 17,
    SDLM_BUTTON_RIGHT_PADDLE2 = 18,
    SDLM_BUTTON_LEFT_PADDLE2 = 19,
    SDLM_BUTTON_TOUCHPAD = 20,
};

// The touchpad's click. No pad has this code of its own: it is only ever ours.
#define SDLM_CODE_TOUCHPAD BTN_TRIGGER_HAPPY9

enum sdl_map_axis_id {
    SDLM_AXIS_LEFTX = 0,
    SDLM_AXIS_LEFTY = 1,
    SDLM_AXIS_RIGHTX = 2,
    SDLM_AXIS_RIGHTY = 3,
    SDLM_AXIS_LEFT_TRIGGER = 4,
    SDLM_AXIS_RIGHT_TRIGGER = 5,
};

// Which d-pad directions are held: a hat axis has one value, so releasing one direction while its
// opposite is still down must leave the hat on the opposite, not centre it.
struct sdl_map_state {
    unsigned char dpad[4];  // up, down, left, right
    int quirks;
    int touch_is_down;  // the touch standing for a button
};

/** The pad's button in Select's place sends the touchpad click, and its Capture sends Share. */
#define SDLM_QUIRK_TOUCHPAD_IS_SELECT 1

/**
 * It has no touchpad, and its right paddle sends a touch at one fixed point. Seen with a macro saved on
 * the other paddle: whether it leaves the factory like this, or was assigned on the pad, is unknown.
 */
#define SDLM_QUIRK_TOUCH_IS_R4 2

void sdl_map_init(struct sdl_map_state *st);

/**
 * The quirks of the pad with this SDL GUID (32 hex digits), for pads that pass as another and print
 * their buttons otherwise. Told apart by the CRC of their own name, which SDL keeps in the GUID.
 */
int sdl_map_quirks_for_guid(const char *guid);

void sdl_map_set_quirks(struct sdl_map_state *st, int quirks);

/**
 * How long the SDL thread sleeps between pumps, given how long ago the pad last sent input. SDL
 * cannot block until a pad reports, so it is polled: fast while the pad is in use, slow once idle.
 */
int sdl_pump_interval_ms(long long since_input_ms);


/** The pad an SDL type string ("ps4", "xbox360", "switchpro") passes as, for a name; NULL if none. */
const char *sdl_map_mode_label(const char *type);

/**
 * The name the list shows: "<brand> (<mode>)" when the brand is known (a known GUID, or SDL's name
 * for a pad under its maker's own vendor id), else SDL's name as it is.
 */
void sdl_map_display_name(const char *guid, unsigned vendor, const char *type, const char *sdl_name, char *out,
                          size_t size);

/** One button change. Returns the events written (0 for a button the mirror does not carry). */
int sdl_map_button(struct sdl_map_state *st, int sdl_button, int down, struct input_event *out, int max);

enum sdl_map_touch_phase { SDLM_TOUCH_DOWN, SDLM_TOUCH_MOVE, SDLM_TOUCH_UP };

/** The most events one touch becomes. */
#define SDLM_TOUCH_EVENTS 4

/**
 * One finger on the touchpad, `x` and `y` in 0..1 as SDL gives them, as the kernel's multitouch events
 * on a surface of 1920 by 1080. All of them or, short of room, none.
 */
int sdl_map_touch(int finger, enum sdl_map_touch_phase phase, float x, float y, struct input_event *out, int max);

/** The same, for a pad whose touches may stand for something else. */
int sdl_map_pad_touch(struct sdl_map_state *st, int finger, enum sdl_map_touch_phase phase, float x, float y,
                      struct input_event *out, int max);

/**
 * Whether `code` is one of the buttons no standard gamepad has: Share/Capture, the paddles, the
 * touchpad's click. They do nothing until the user says what.
 */
int sdl_map_is_extra(unsigned short code);

/**
 * The heartbeat's line on the extras of a pad: "extras" and the codes they arrive as. `buttons` has bit
 * n set for each SDL button the pad has.
 */
void sdl_map_extras_line(int quirks, unsigned buttons, char *out, size_t size);

/** One axis change, SDL's value passed through (its Y grows downward, as evdev's does). */
int sdl_map_axis(int sdl_axis, int value, struct input_event *out, int max);

/** The travel of every axis an SDL pad reports. Leaves every other entry alone. */
void sdl_axis_ranges(struct axis_range *out);

#endif  // SDL_MAP_H
