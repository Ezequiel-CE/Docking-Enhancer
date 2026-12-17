// SPDX-License-Identifier: GPL-2.0-or-later
/*
 * Which device SDL would open for the source the app named. The app names an evdev node or a USB
 * interface ("usb:BUS:DEV:IFACE"); SDL's HIDAPI drivers open the same physical pad through its hidraw
 * node or, for pads that are not HID (Xbox over USB), through libusb, whose path for an interface is
 * the interface's sysfs name ("1-1.2.1:1.0"). Matching is by those paths, never by vendor:product, so
 * two pads of the same model each resolve to themselves.
 */
#ifndef SDL_RESOLVE_H
#define SDL_RESOLVE_H

#include <stddef.h>

/** The hidraw node of the HID device behind evdev node `event_name` ("event9"). 0, or -1 if none. */
int sdl_resolve_evdev(const char *sysfs_root, const char *event_name, char *out, size_t out_size);

/**
 * Every evdev node ("/dev/input/event9") of the HID device behind hidraw node `hidraw_name`: a
 * DualShock has three (the pad, its touchpad, its motion sensors). Up to `max`; returns the count.
 */
int sdl_resolve_hidraw_evdevs(const char *sysfs_root, const char *hidraw_name, char (*out)[64], int max);

/** libusb's path for interface `iface` of device bus/dev ("1-1.2.1:1.0"). 0, or -1 if none. */
int sdl_resolve_usb(const char *sysfs_root, int bus, int dev, int iface, char *out, size_t out_size);

/** The bus, device and interface numbers behind a libusb path. 0, or -1 for anything else. */
int sdl_usb_numbers(const char *sysfs_root, const char *iface_name, int *bus, int *dev, int *iface);

/** The sysfs path of the HID device behind a hidraw path, or of the USB device behind a libusb path. */
int sdl_syspath(const char *sysfs_root, const char *sdl_path, char *out, size_t out_size);

#endif  // SDL_RESOLVE_H
