// SPDX-License-Identifier: GPL-2.0-or-later
/*
 * The record of a USB interface the daemon has taken from its kernel driver.
 *
 * SDL reads an XInput pad (the 8BitDo 2C's dongle, a 360 pad) through libusb, which detaches the
 * interface's kernel driver (xpad) for as long as SDL holds it. The daemon writes "bus dev iface"
 * before SDL starts and removes it on a clean stop, so a KILL leaves exactly what the next heal needs
 * to give the pad back to its driver.
 */
#ifndef USB_STATE_H
#define USB_STATE_H

/** Record "bus dev iface" (a NULL path records nothing). 0 on success. */
int usb_state_write(const char *path, int bus, int dev, int iface);

/** Read a record back. 0 on success; -1 when it is missing, malformed or out of range. */
int usb_state_read(const char *path, int *bus, int *dev, int *iface);

/** Give back an interface a crashed daemon still had detached, then drop the record. */
void usb_heal_from_state(const char *path);

#endif  // USB_STATE_H
