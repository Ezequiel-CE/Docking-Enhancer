// SPDX-License-Identifier: GPL-2.0-or-later
/*
 * User-space stand-in for the Xbox 360 part of the Linux xpad driver.
 *
 * Derived from drivers/input/joystick/xpad.c, whose copyright notice follows:
 *
 * Copyright (c) 2002 Marko Friedemann <mfr@bmx-chemnitz.de>
 *               2004 Oliver Schwartz <Oliver.Schwartz@gmx.de>,
 *                    Steven Toth <steve@toth.demon.co.uk>,
 *                    Franz Lehner <franz@caos.at>,
 *                    Ivan Hawkes <blackhawk@ivanhawkes.com>
 *               2005 Dominic Cerquetti <binary1230@yahoo.com>
 *               2006 Adam Buchbinder <adam.buchbinder@gmail.com>
 *               2007 Jan Kratochvil <honza@jikos.cz>
 *               2010 Christoph Fritz <chf.fritz@googlemail.com>
 *
 * The device table below is xpad's XTYPE_XBOX360 entries as of Linux commit
 * db76e4b3b62c3466ba829ce49da26324be6ae1f2.
 */
#include "xinput_usb.h"

#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <linux/usbdevice_fs.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/stat.h>
#include <unistd.h>

static const struct xinput_id xinput_devices[] = {
    { 0x0079, 0x18d4, "GPD Win 2 X-Box Controller" },
    { 0x0351, 0x1000, "CRKD LP Blueberry Burst Pro Edition (Xbox)" },
    { 0x0351, 0x2000, "CRKD LP Black Tribal Edition (Xbox) " },
    { 0x03eb, 0xff01, "Wooting One (Legacy)" },
    { 0x03eb, 0xff02, "Wooting Two (Legacy)" },
    { 0x03f0, 0x038d, "HyperX Clutch" },
    { 0x03f0, 0x048d, "HyperX Clutch" },
    { 0x044f, 0xb326, "Thrustmaster Gamepad GP XID" },
    { 0x045e, 0x028e, "Microsoft X-Box 360 pad" },
    { 0x045e, 0x028f, "Microsoft X-Box 360 pad v2" },
    { 0x046d, 0xc21d, "Logitech Gamepad F310" },
    { 0x046d, 0xc21e, "Logitech Gamepad F510" },
    { 0x046d, 0xc21f, "Logitech Gamepad F710" },
    { 0x046d, 0xc242, "Logitech Chillstream Controller" },
    { 0x046d, 0xcaa3, "Logitech DriveFx Racing Wheel" },
    { 0x0502, 0x1305, "Acer NGR200" },
    { 0x056e, 0x2004, "Elecom JC-U3613M" },
    { 0x06a3, 0xf51a, "Saitek P3600" },
    { 0x0738, 0x4716, "Mad Catz Wired Xbox 360 Controller" },
    { 0x0738, 0x4718, "Mad Catz Street Fighter IV FightStick SE" },
    { 0x0738, 0x4726, "Mad Catz Xbox 360 Controller" },
    { 0x0738, 0x4728, "Mad Catz Street Fighter IV FightPad" },
    { 0x0738, 0x4736, "Mad Catz MicroCon Gamepad" },
    { 0x0738, 0x4738, "Mad Catz Wired Xbox 360 Controller (SFIV)" },
    { 0x0738, 0x4740, "Mad Catz Beat Pad" },
    { 0x0738, 0x4758, "Mad Catz Arcade Game Stick" },
    { 0x0738, 0x9871, "Mad Catz Portable Drum" },
    { 0x0738, 0xb726, "Mad Catz Xbox controller - MW2" },
    { 0x0738, 0xb738, "Mad Catz MVC2TE Stick 2" },
    { 0x0738, 0xbeef, "Mad Catz JOYTECH NEO SE Advanced GamePad" },
    { 0x0738, 0xcb02, "Saitek Cyborg Rumble Pad - PC/Xbox 360" },
    { 0x0738, 0xcb03, "Saitek P3200 Rumble Pad - PC/Xbox 360" },
    { 0x0738, 0xcb29, "Saitek Aviator Stick AV8R02" },
    { 0x0738, 0xf738, "Super SFIV FightStick TE S" },
    { 0x07ff, 0xffff, "Mad Catz GamePad" },
    { 0x0b05, 0x1c91, "ASUS ROG RAIKIRI II" },
    { 0x0b05, 0x1c92, "ASUS ROG RAIKIRI II WIRELESS" },
    { 0x0db0, 0x1901, "Micro Star International Xbox360 Controller for Windows" },
    { 0x0e6f, 0x0105, "HSM3 Xbox360 dancepad" },
    { 0x0e6f, 0x0113, "Afterglow AX.1 Gamepad for Xbox 360" },
    { 0x0e6f, 0x011f, "Rock Candy Gamepad Wired Controller" },
    { 0x0e6f, 0x0131, "PDP EA Sports Controller" },
    { 0x0e6f, 0x0133, "Xbox 360 Wired Controller" },
    { 0x0e6f, 0x0147, "PDP Marvel Xbox 360 Controller" },
    { 0x0e6f, 0x0201, "Pelican PL-3601 'TSZ' Wired Xbox 360 Controller" },
    { 0x0e6f, 0x0213, "Afterglow Gamepad for Xbox 360" },
    { 0x0e6f, 0x021f, "Rock Candy Gamepad for Xbox 360" },
    { 0x0e6f, 0x0301, "Logic3 Controller" },
    { 0x0e6f, 0x0401, "Logic3 Controller" },
    { 0x0e6f, 0x0413, "Afterglow AX.1 Gamepad for Xbox 360" },
    { 0x0e6f, 0x0501, "PDP Xbox 360 Controller" },
    { 0x0e6f, 0xf900, "PDP Afterglow AX.1" },
    { 0x0f0d, 0x000a, "Hori Co. DOA4 FightStick" },
    { 0x0f0d, 0x000c, "Hori PadEX Turbo" },
    { 0x0f0d, 0x000d, "Hori Fighting Stick EX2" },
    { 0x0f0d, 0x0016, "Hori Real Arcade Pro.EX" },
    { 0x0f0d, 0x001b, "Hori Real Arcade Pro VX" },
    { 0x0f0d, 0x008c, "Real Arcade Pro 4" },
    { 0x0f0d, 0x00dc, "HORIPAD FPS for Nintendo Switch" },
    { 0x0f0d, 0x01b1, "HORI Taiko Controller DX" },
    { 0x1038, 0x1430, "SteelSeries Stratus Duo" },
    { 0x1038, 0x1431, "SteelSeries Stratus Duo" },
    { 0x11c9, 0x55f0, "Nacon GC-100XF" },
    { 0x11ff, 0x0511, "PXN V900" },
    { 0x1209, 0x2882, "Ardwiino Controller" },
    { 0x12ab, 0x0004, "Honey Bee Xbox360 dancepad" },
    { 0x12ab, 0x0301, "PDP AFTERGLOW AX.1" },
    { 0x12ab, 0x0303, "Mortal Kombat Klassic FightStick" },
    { 0x1430, 0x4748, "RedOctane Guitar Hero X-plorer" },
    { 0x1430, 0xf801, "RedOctane Controller" },
    { 0x146b, 0x0601, "BigBen Interactive XBOX 360 Controller" },
    { 0x146b, 0x0604, "Bigben Interactive DAIJA Arcade Stick" },
    { 0x1532, 0x0a57, "Razer Wolverine V3 Pro (Wired)" },
    { 0x1532, 0x0a59, "Razer Wolverine V3 Pro (2.4 GHz Dongle)" },
    { 0x15e4, 0x3f00, "Power A Mini Pro Elite" },
    { 0x15e4, 0x3f0a, "Xbox Airflo wired controller" },
    { 0x15e4, 0x3f10, "Batarang Xbox 360 controller" },
    { 0x162e, 0xbeef, "Joytech Neo-Se Take2" },
    { 0x1689, 0xfd00, "Razer Onza Tournament Edition" },
    { 0x1689, 0xfd01, "Razer Onza Classic Edition" },
    { 0x1689, 0xfe00, "Razer Sabertooth" },
    { 0x16d0, 0x1103, "Azeron Cyro" },
    { 0x16d0, 0x113c, "Azeron Cyborg" },
    { 0x16d0, 0x1192, "Azeron Classic/Compact" },
    { 0x16d0, 0x1212, "Azeron Cyro Lefty" },
    { 0x16d0, 0x12f7, "Azeron Cyborg II" },
    { 0x16d0, 0x13ea, "Azeron Keyzen" },
    { 0x17ef, 0x6182, "Lenovo Legion Controller for Windows" },
    { 0x1949, 0x041a, "Amazon Game Controller" },
    { 0x1a86, 0xe310, "Legion Go S" },
    { 0x1b1c, 0x2b1f, "Corsair Novablade Pro (Wired)" },
    { 0x1b1c, 0x2b2b, "Corsair Novablade Pro (2.4 GHz Receiver)" },
    { 0x1bad, 0x0002, "Harmonix Rock Band Guitar" },
    { 0x1bad, 0x0003, "Harmonix Rock Band Drumkit" },
    { 0x1bad, 0x0130, "Ion Drum Rocker" },
    { 0x1bad, 0xf016, "Mad Catz Xbox 360 Controller" },
    { 0x1bad, 0xf018, "Mad Catz Street Fighter IV SE Fighting Stick" },
    { 0x1bad, 0xf019, "Mad Catz Brawlstick for Xbox 360" },
    { 0x1bad, 0xf021, "Mad Cats Ghost Recon FS GamePad" },
    { 0x1bad, 0xf023, "MLG Pro Circuit Controller (Xbox)" },
    { 0x1bad, 0xf025, "Mad Catz Call Of Duty" },
    { 0x1bad, 0xf027, "Mad Catz FPS Pro" },
    { 0x1bad, 0xf028, "Street Fighter IV FightPad" },
    { 0x1bad, 0xf02e, "Mad Catz Fightpad" },
    { 0x1bad, 0xf030, "Mad Catz Xbox 360 MC2 MicroCon Racing Wheel" },
    { 0x1bad, 0xf036, "Mad Catz MicroCon GamePad Pro" },
    { 0x1bad, 0xf038, "Street Fighter IV FightStick TE" },
    { 0x1bad, 0xf039, "Mad Catz MvC2 TE" },
    { 0x1bad, 0xf03a, "Mad Catz SFxT Fightstick Pro" },
    { 0x1bad, 0xf03d, "Street Fighter IV Arcade Stick TE - Chun Li" },
    { 0x1bad, 0xf03e, "Mad Catz MLG FightStick TE" },
    { 0x1bad, 0xf03f, "Mad Catz FightStick SoulCaliber" },
    { 0x1bad, 0xf042, "Mad Catz FightStick TES+" },
    { 0x1bad, 0xf080, "Mad Catz FightStick TE2" },
    { 0x1bad, 0xf501, "HoriPad EX2 Turbo" },
    { 0x1bad, 0xf502, "Hori Real Arcade Pro.VX SA" },
    { 0x1bad, 0xf503, "Hori Fighting Stick VX" },
    { 0x1bad, 0xf504, "Hori Real Arcade Pro. EX" },
    { 0x1bad, 0xf505, "Hori Fighting Stick EX2B" },
    { 0x1bad, 0xf506, "Hori Real Arcade Pro.EX Premium VLX" },
    { 0x1bad, 0xf900, "Harmonix Xbox 360 Controller" },
    { 0x1bad, 0xf901, "Gamestop Xbox 360 Controller" },
    { 0x1bad, 0xf903, "Tron Xbox 360 controller" },
    { 0x1bad, 0xf904, "PDP Versus Fighting Pad" },
    { 0x1bad, 0xf906, "MortalKombat FightStick" },
    { 0x1bad, 0xfa01, "MadCatz GamePad" },
    { 0x1bad, 0xfd00, "Razer Onza TE" },
    { 0x1bad, 0xfd01, "Razer Onza" },
    { 0x1ee9, 0x1590, "ZOTAC Gaming Zone" },
    { 0x20bc, 0x5134, "BETOP BTP-KP50B Xinput Dongle" },
    { 0x20bc, 0x514a, "BETOP BTP-KP50C Xinput Dongle" },
    { 0x20d6, 0x281f, "PowerA Wired Controller For Xbox 360" },
    { 0x2345, 0xe00b, "Machenike G5 Pro Controller" },
    { 0x24c6, 0x5000, "Razer Atrox Arcade Stick" },
    { 0x24c6, 0x5300, "PowerA MINI PROEX Controller" },
    { 0x24c6, 0x5303, "Xbox Airflo wired controller" },
    { 0x24c6, 0x530a, "Xbox 360 Pro EX Controller" },
    { 0x24c6, 0x531a, "PowerA Pro Ex" },
    { 0x24c6, 0x5397, "FUS1ON Tournament Controller" },
    { 0x24c6, 0x5500, "Hori XBOX 360 EX 2 with Turbo" },
    { 0x24c6, 0x5501, "Hori Real Arcade Pro VX-SA" },
    { 0x24c6, 0x5502, "Hori Fighting Stick VX Alt" },
    { 0x24c6, 0x5503, "Hori Fighting Edge" },
    { 0x24c6, 0x5506, "Hori SOULCALIBUR V Stick" },
    { 0x24c6, 0x550d, "Hori GEM Xbox controller" },
    { 0x24c6, 0x550e, "Hori Real Arcade Pro V Kai 360" },
    { 0x24c6, 0x5510, "Hori Fighting Commander ONE (Xbox 360/PC Mode)" },
    { 0x24c6, 0x5b00, "ThrustMaster Ferrari 458 Racing Wheel" },
    { 0x24c6, 0x5b02, "Thrustmaster, Inc. GPX Controller" },
    { 0x24c6, 0x5b03, "Thrustmaster Ferrari 458 Racing Wheel" },
    { 0x24c6, 0x5d04, "Razer Sabertooth" },
    { 0x24c6, 0xfafe, "Rock Candy Gamepad for Xbox 360" },
    { 0x2563, 0x058d, "OneXPlayer Gamepad" },
    { 0x2993, 0x2001, "TECNO Pocket Go" },
    { 0x2dc8, 0x3106, "8BitDo Ultimate Wireless / Pro 2 Wired Controller" },
    { 0x2dc8, 0x3109, "8BitDo Ultimate Wireless Bluetooth" },
    { 0x2dc8, 0x310a, "8BitDo Ultimate 2C Wireless Controller" },
    { 0x2dc8, 0x310b, "8BitDo Ultimate 2 Wireless Controller" },
    { 0x2dc8, 0x6001, "8BitDo SN30 Pro" },
    { 0x31e3, 0x1100, "Wooting One" },
    { 0x31e3, 0x1200, "Wooting Two" },
    { 0x31e3, 0x1210, "Wooting Lekker" },
    { 0x31e3, 0x1220, "Wooting Two HE" },
    { 0x31e3, 0x1230, "Wooting Two HE (ARM)" },
    { 0x31e3, 0x1300, "Wooting 60HE (AVR)" },
    { 0x31e3, 0x1310, "Wooting 60HE (ARM)" },
    { 0x3285, 0x0607, "Nacon GC-100" },
    { 0x3285, 0x0662, "Nacon Revolution5 Pro" },
    { 0x3507, 0x000b, "ZENAIM LEVERLESS" },
    { 0x3537, 0x1004, "GameSir T4 Kaleid" },
    { 0x3537, 0x100f, "GameSir Nova 2 Lite" },
    { 0x3537, 0x1040, "GameSir Nova Lite" },
    { 0x3651, 0x1000, "CRKD SG" },
    { 0x37d7, 0x2501, "Flydigi Apex 5" },
    { 0x413d, 0x2104, "Black Shark Green Ghost Gamepad" },
};

const struct xinput_id *xinput_lookup(unsigned short vendor, unsigned short product) {
    for (size_t i = 0; i < sizeof(xinput_devices) / sizeof(xinput_devices[0]); i++) {
        if (xinput_devices[i].vendor == vendor && xinput_devices[i].product == product) {
            return &xinput_devices[i];
        }
    }
    return NULL;
}

// xpad binds a 360 pad by its interface, not its ids (XPAD_XBOX360_VENDOR): vendor class 0xff,
// subclass 0x5d, protocol 0x01. Windows' XUSB driver does the same, which is why it takes any pad.
int xinput_iface_matches(int interface_class, int interface_subclass, int interface_protocol) {
    return interface_class == 0xff && interface_subclass == 0x5d && interface_protocol == 0x01;
}

// First line of a sysfs attribute, parsed as hex (or decimal). -1 when unreadable.
static long read_number(const char *dir, const char *name, int base) {
    char path[1024];
    int length = snprintf(path, sizeof(path), "%s/%s", dir, name);
    if (length < 0 || (size_t)length >= sizeof(path)) {
        return -1;
    }
    FILE *f = fopen(path, "r");
    if (f == NULL) {
        return -1;
    }
    char line[64];
    long value = -1;
    if (fgets(line, sizeof(line), f) != NULL) {
        char *end = NULL;
        value = strtol(line, &end, base);
        if (end == line) {
            value = -1;
        }
    }
    fclose(f);
    return value;
}

static void read_text(const char *dir, const char *name, char *out, size_t size) {
    char path[1024];
    out[0] = '\0';
    int length = snprintf(path, sizeof(path), "%s/%s", dir, name);
    if (length < 0 || (size_t)length >= sizeof(path)) {
        return;
    }
    FILE *f = fopen(path, "r");
    if (f == NULL) {
        return;
    }
    if (fgets(out, (int)size, f) == NULL) {
        out[0] = '\0';
    }
    fclose(f);
    out[strcspn(out, "\n")] = '\0';
}

// The interrupt endpoints of an interface, from its ep_XX directories.
static void read_endpoints(const char *iface_dir, struct xinput_usb_dev *d) {
    DIR *dir = opendir(iface_dir);
    if (dir == NULL) {
        return;
    }
    struct dirent *entry;
    while ((entry = readdir(dir)) != NULL) {
        if (strncmp(entry->d_name, "ep_", 3) != 0) {
            continue;
        }
        char ep_dir[512];
        int length = snprintf(ep_dir, sizeof(ep_dir), "%s/%s", iface_dir, entry->d_name);
        if (length < 0 || (size_t)length >= sizeof(ep_dir)) {
            continue;
        }
        long address = read_number(ep_dir, "bEndpointAddress", 16);
        long attributes = read_number(ep_dir, "bmAttributes", 16);
        if (address < 0 || attributes < 0 || (attributes & 0x03) != 0x03) {
            continue;  // interrupt endpoints only
        }
        if ((address & 0x80) != 0 && d->ep_in == 0) {
            d->ep_in = (unsigned char)address;
            long size = read_number(ep_dir, "wMaxPacketSize", 16);
            d->ep_in_size = size > 0 ? (int)size : 32;
        } else if ((address & 0x80) == 0 && d->ep_out == 0) {
            d->ep_out = (unsigned char)address;
        }
    }
    closedir(dir);
}

int xinput_usb_scan(const char *sysfs_root, struct xinput_usb_dev *out, int max) {
    char devices[256];
    snprintf(devices, sizeof(devices), "%s/bus/usb/devices", sysfs_root);
    DIR *dir = opendir(devices);
    if (dir == NULL) {
        return 0;
    }
    int count = 0;
    struct dirent *entry;
    while (count < max && (entry = readdir(dir)) != NULL) {
        const char *colon = strchr(entry->d_name, ':');
        if (colon == NULL) {
            continue;  // a device, not an interface
        }
        char iface_dir[512];
        snprintf(iface_dir, sizeof(iface_dir), "%s/%s", devices, entry->d_name);
        if (!xinput_iface_matches((int)read_number(iface_dir, "bInterfaceClass", 16),
                                  (int)read_number(iface_dir, "bInterfaceSubClass", 16),
                                  (int)read_number(iface_dir, "bInterfaceProtocol", 16))) {
            continue;
        }
        struct xinput_usb_dev *d = &out[count];
        memset(d, 0, sizeof(*d));
        size_t port_length = (size_t)(colon - entry->d_name);
        if (port_length == 0 || port_length >= sizeof(d->port)) {
            continue;
        }
        memcpy(d->port, entry->d_name, port_length);
        d->port[port_length] = '\0';
        char dev_dir[512];
        snprintf(dev_dir, sizeof(dev_dir), "%s/%s", devices, d->port);

        long bus = read_number(dev_dir, "busnum", 10);
        long dev = read_number(dev_dir, "devnum", 10);
        long iface = read_number(iface_dir, "bInterfaceNumber", 16);
        if (bus <= 0 || dev <= 0 || iface < 0) {
            continue;
        }
        d->bus = (int)bus;
        d->dev = (int)dev;
        d->iface = (int)iface;
        d->vendor = (unsigned short)read_number(dev_dir, "idVendor", 16);
        d->product = (unsigned short)read_number(dev_dir, "idProduct", 16);
        read_endpoints(iface_dir, d);
        if (d->ep_in == 0) {
            continue;
        }
        char driver[600];
        snprintf(driver, sizeof(driver), "%s/driver", iface_dir);
        struct stat st;
        d->driver_bound = lstat(driver, &st) == 0;

        const struct xinput_id *known = xinput_lookup(d->vendor, d->product);
        if (known != NULL) {
            snprintf(d->name, sizeof(d->name), "%s", known->name);
        } else {
            read_text(dev_dir, "product", d->name, sizeof(d->name));
            if (d->name[0] == '\0') {
                snprintf(d->name, sizeof(d->name), "Xbox 360 pad");
            }
        }
        count++;
    }
    closedir(dir);
    return count;
}

static int valid_address(int bus, int dev, int iface) {
    return bus >= 1 && bus <= 255 && dev >= 1 && dev <= 127 && iface >= 0 && iface <= 31;
}

int usb_state_write(const char *path, const struct xinput_usb_dev *d) {
    if (path == NULL) {
        return 0;
    }
    FILE *f = fopen(path, "w");
    if (f == NULL) {
        return -1;
    }
    fprintf(f, "%d %d %d\n", d->bus, d->dev, d->iface);
    if (fclose(f) != 0) {
        return -1;
    }
    chmod(path, 0644);
    return 0;
}

int usb_state_read(const char *path, int *bus, int *dev, int *iface) {
    if (path == NULL) {
        return -1;
    }
    FILE *f = fopen(path, "r");
    if (f == NULL) {
        return -1;
    }
    int b = 0, d = 0, i = 0;
    int parsed = fscanf(f, "%d %d %d", &b, &d, &i);
    fclose(f);
    if (parsed != 3 || !valid_address(b, d, i)) {
        return -1;
    }
    *bus = b;
    *dev = d;
    *iface = i;
    return 0;
}

static int usbfs_open(int bus, int dev) {
    char path[64];
    snprintf(path, sizeof(path), "/dev/bus/usb/%03d/%03d", bus, dev);
    return open(path, O_RDWR | O_CLOEXEC);
}

// Ask usbfs to (re)bind the kernel's own driver to an interface. Harmless when none wants it.
static void usbfs_connect(int fd, int iface) {
    struct usbdevfs_ioctl command = { .ifno = iface, .ioctl_code = USBDEVFS_CONNECT, .data = NULL };
    ioctl(fd, USBDEVFS_IOCTL, &command);
}

int xinput_usb_claim(const struct xinput_usb_dev *d, const char *state_path) {
    if (!valid_address(d->bus, d->dev, d->iface)) {
        return -1;
    }
    int fd = usbfs_open(d->bus, d->dev);
    if (fd < 0) {
        fprintf(stderr, "xinput: cannot open usb %03d/%03d: %s\n", d->bus, d->dev, strerror(errno));
        return -1;
    }
    // Written before the driver is detached: a crash after this point leaves a record --heal can use
    // to give the pad back to xpad.
    if (usb_state_write(state_path, d) != 0) {
        fprintf(stderr, "xinput: cannot record the claim; not taking the pad\n");
        close(fd);
        return -1;
    }
    if (d->driver_bound) {
        struct usbdevfs_ioctl command = { .ifno = d->iface, .ioctl_code = USBDEVFS_DISCONNECT, .data = NULL };
        if (ioctl(fd, USBDEVFS_IOCTL, &command) < 0 && errno != ENODATA) {
            fprintf(stderr, "xinput: cannot detach the kernel driver: %s\n", strerror(errno));
        }
    }
    unsigned int iface = (unsigned int)d->iface;
    if (ioctl(fd, USBDEVFS_CLAIMINTERFACE, &iface) < 0) {
        fprintf(stderr, "xinput: cannot claim interface %d: %s\n", d->iface, strerror(errno));
        usbfs_connect(fd, d->iface);
        close(fd);
        if (state_path != NULL) {
            unlink(state_path);
        }
        return -1;
    }

    // xpad's init for a 360 pad: a vendor control read some clones need before they stream (allowed
    // to fail), and the LED packet. The 8BitDo dongle only starts sending reports after the latter.
    unsigned char scratch[20];
    struct usbdevfs_ctrltransfer control = {
        .bRequestType = 0xc1, .bRequest = 0x01, .wValue = 0x0100, .wIndex = 0x0000,
        .wLength = sizeof(scratch), .timeout = 500, .data = scratch,
    };
    ioctl(fd, USBDEVFS_CONTROL, &control);
    if (d->ep_out != 0) {
        unsigned char led[3] = { 0x01, 0x03, 0x02 };  // player 1
        struct usbdevfs_bulktransfer transfer = {
            .ep = d->ep_out, .len = sizeof(led), .timeout = 500, .data = led,
        };
        if (ioctl(fd, USBDEVFS_BULK, &transfer) < 0) {
            fprintf(stderr, "xinput: LED packet failed: %s\n", strerror(errno));
        }
    }
    fprintf(stderr, "xinput: claimed %s on usb %03d/%03d interface %d\n", d->name, d->bus, d->dev, d->iface);
    return fd;
}

void xinput_usb_release(int fd, int iface, const char *state_path) {
    if (fd < 0) {
        return;
    }
    unsigned int number = (unsigned int)iface;
    ioctl(fd, USBDEVFS_RELEASEINTERFACE, &number);
    usbfs_connect(fd, iface);
    close(fd);
    if (state_path != NULL) {
        unlink(state_path);
    }
}

static void usbfs_reconnect(int bus, int dev, int iface) {
    int fd = usbfs_open(bus, dev);
    if (fd >= 0) {
        usbfs_connect(fd, iface);
        close(fd);
    }
}

// Swappable so the host tests can watch a heal without a USB bus.
static void (*usb_reconnect)(int bus, int dev, int iface) = usbfs_reconnect;

void usb_heal_from_state(const char *path) {
    int bus = 0, dev = 0, iface = 0;
    if (usb_state_read(path, &bus, &dev, &iface) != 0) {
        if (path != NULL) {
            unlink(path);  // unreadable or gone: nothing a heal can act on
        }
        return;
    }
    // Whoever took the interface (our usbfs claim, or SDL through libusb) is gone: give it back.
    usb_reconnect(bus, dev, iface);
    // A pad unplugged since has no interface to give back; either way the record is settled.
    unlink(path);
}
