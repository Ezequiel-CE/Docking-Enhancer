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
    SDLM_BUTTON_TOUCHPAD = 20,
};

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
    unsigned char playstation;
};

void sdl_map_init(struct sdl_map_state *st);

/**
 * A PlayStation-layout pad (SDL's ps3/ps4/ps5 types): the button in Select's place is the touchpad
 * click, so it becomes BTN_SELECT, and Share (SDL's BACK) the capture button, KEY_RECORD. The
 * GameSir in PS4 mode prints them that way; elsewhere the touchpad click is dropped.
 */
void sdl_map_set_playstation(struct sdl_map_state *st, int playstation);

/** One button change. Returns the events written (0 for a button the mirror does not carry). */
int sdl_map_button(struct sdl_map_state *st, int sdl_button, int down, struct input_event *out, int max);

/** One axis change, SDL's value passed through (its Y grows downward, as evdev's does). */
int sdl_map_axis(int sdl_axis, int value, struct input_event *out, int max);

/** The travel of every axis an SDL pad reports. Leaves every other entry alone. */
void sdl_axis_ranges(struct axis_range *out);

#endif  // SDL_MAP_H
