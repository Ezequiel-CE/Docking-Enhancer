// SPDX-License-Identifier: GPL-2.0-or-later
/*
 * `input_mirror --scan`: the pads SDL can drive, one tab-separated line each, for the app to list:
 *
 *   pad <source> <vid:pid> <guid> <serial> <driver> <rumble 0|1> <syspath> <name>
 *
 * <source> is "sdl:<path>#<n>": SDL's path for the device (a hidraw node, or a USB interface reached
 * through libusb) and n, the 0-based order among pads sharing that path (the ports of a GameCube
 * adapter). <syspath> is the HID/USB parent's sysfs path, for matching against the kernel's list.
 */
#ifndef SDL_SCAN_H
#define SDL_SCAN_H

#include <stddef.h>

#include "sdl_source.h"

/** One scan line, newline included. Its length, or -1 when it does not fit (nothing is left half-written). */
int sdl_scan_format(const struct sdl_info *info, const char *path, int n, const char *syspath, char *out,
                    size_t size);

/** Whether the scan lists this pad: a HIDAPI device (not SDL's evdev backend), not the handheld's own. */
int sdl_scan_wants(const struct sdl_info *info, const char *path);

#endif  // SDL_SCAN_H
