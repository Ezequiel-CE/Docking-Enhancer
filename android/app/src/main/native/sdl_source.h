// SPDX-License-Identifier: GPL-2.0-or-later
/*
 * A pad driven by SDL3's controller drivers instead of the kernel's. SDL runs on a thread of its own
 * that owns every SDL call; the mirror loop sees only a pipe of struct input_event batches (each ending
 * in SYN_REPORT, already in the standard Linux gamepad layout, see sdl_map.h) and sends rumble through
 * `rumble`. Only pads SDL has a HIDAPI driver for are opened: a hidraw node, or a USB interface SDL
 * reaches through libusb (an Xbox pad). SDL's own evdev backend is never used for the source.
 *
 * This header is free of SDL so the host tests can swap `sdl` for a fake; sdl_source.c, which includes
 * SDL, is built for the device only.
 */
#ifndef SDL_SOURCE_H
#define SDL_SOURCE_H

#include "battery.h"

struct sdl_info {
    char driver[32];   // SDL's name for the pad type ("ps4", "xbox360", "gamecube", ...)
    char name[128];
    char serial[64];
    char guid[33];     // SDL's joystick GUID, 32 hex digits
    unsigned short vendor, product;
    int can_rumble;
    int has_touchpad;
    unsigned buttons;  // bit n: the pad has SDL button n
    int n;             // its order among the pads sharing its path (start fills it in)
};

// One pad found by a scan: `n` is its order among the pads sharing `path`.
typedef void (*sdl_scan_emit)(const struct sdl_info *info, const char *path, int n, void *ctx);

struct sdl_ops {
    // Starts SDL on its own thread and opens the pad at `path` (hidraw path or libusb name);
    // `index` picks among pads sharing a path (GameCube adapter ports), -1 = the first one there.
    // Blocks at most `timeout_ms`. Returns a readable fd carrying struct input_event batches (EOF =
    // pad gone), owned by the caller, or -1.
    int (*start)(const char *path, int index, int timeout_ms, struct sdl_info *info);
    // Queues a rumble for the SDL thread (0/0 stops it). 0, or -1 when SDL is not running.
    int (*rumble)(unsigned short strong, unsigned short weak, unsigned short duration_ms);
    // Closes the pad (SDL reattaches a kernel driver it detached), SDL_Quit, joins the thread.
    // Safe to call when nothing was started.
    void (*stop)(void);
    // Starts SDL, lets its drivers settle for `settle_ms`, and reports every gamepad it has. A USB pad
    // a kernel driver holds is left to it (never detached: Android would see it unplugged) and still
    // reported when SDL has a driver for it, and
    // `skip` (NULL for none) is a device path another process reads and the scan must not open.
    // 0, or -1 when SDL could not start. Not while start() holds SDL.
    int (*scan)(int settle_ms, const char *skip, sdl_scan_emit emit, void *ctx);
    // The open pad's battery as the SDL thread last read it; percent -1 when the pad does not say.
    struct battery (*battery)(void);
};

extern const struct sdl_ops *sdl;  // points at the real ops; host tests swap in a fake

#endif  // SDL_SOURCE_H
