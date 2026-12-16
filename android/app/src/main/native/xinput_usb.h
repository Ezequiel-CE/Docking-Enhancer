// SPDX-License-Identifier: GPL-2.0-or-later
/*
 * Xbox 360 (XInput) pads read straight from usbfs.
 *
 * Some XInput pads have no working kernel driver on the handheld: the 8BitDo Ultimate 2C's 2.4G
 * dongle (2dc8:310a) is not bound at all, and a knock-off 360 dongle (045e:028e) binds to an xpad
 * built without force feedback. The daemon stands in for the driver instead: it claims the pad's
 * XInput interface through /dev/bus/usb, reads its input reports, and writes rumble packets.
 *
 * The device table and the meaning of the interface class come from the Linux xpad driver (see
 * xinput_usb.c and NOTICE.md).
 */
#ifndef XINPUT_USB_H
#define XINPUT_USB_H

struct xinput_id {
    unsigned short vendor;
    unsigned short product;
    const char *name;
};

/** The XTYPE_XBOX360 entry for vendor:product, or NULL. */
const struct xinput_id *xinput_lookup(unsigned short vendor, unsigned short product);

/** Whether an interface's class/subclass/protocol is the 360 gamepad's (ff/5d/01). */
int xinput_iface_matches(int interface_class, int interface_subclass, int interface_protocol);

struct xinput_usb_dev {
    int bus;
    int dev;
    int iface;
    unsigned char ep_in;   // interrupt IN endpoint address (0x8N)
    unsigned char ep_out;  // interrupt OUT endpoint address, 0 when absent
    int ep_in_size;
    int driver_bound;      // a kernel driver holds the interface (xpad)
    unsigned short vendor;
    unsigned short product;
    char port[32];         // the USB port path, e.g. "1-1.2.1": stable while the pad stays plugged in
    char name[128];
};

/** Every XInput 360 interface under <sysfs_root>/bus/usb/devices, up to `max`. */
int xinput_usb_scan(const char *sysfs_root, struct xinput_usb_dev *out, int max);

/**
 * Take the interface: open /dev/bus/usb/BBB/DDD, detach the kernel driver if one holds it, claim it,
 * and send the init a 360 pad expects (the 8BitDo only starts streaming after the LED packet).
 * Records the claim in `state_path` (when not NULL) before detaching, so a crash can be healed.
 * Returns the usbfs fd, or -1.
 */
int xinput_usb_claim(const struct xinput_usb_dev *d, const char *state_path);

/** Release the interface, hand it back to the kernel driver, close `fd` and drop the record. */
void xinput_usb_release(int fd, int iface, const char *state_path);

/** Record / read back "bus dev iface". 0 on success. */
int usb_state_write(const char *path, const struct xinput_usb_dev *d);
int usb_state_read(const char *path, int *bus, int *dev, int *iface);

/** Give back an interface a crashed daemon still had detached, then drop the record. */
void usb_heal_from_state(const char *path);

#endif  // XINPUT_USB_H
