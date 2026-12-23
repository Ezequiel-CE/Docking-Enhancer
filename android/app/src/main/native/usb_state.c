// SPDX-License-Identifier: GPL-2.0-or-later
#include "usb_state.h"

#include <fcntl.h>
#include <linux/usbdevice_fs.h>
#include <stdio.h>
#include <sys/ioctl.h>
#include <sys/stat.h>
#include <unistd.h>

static int valid_address(int bus, int dev, int iface) {
    return bus >= 1 && bus <= 255 && dev >= 1 && dev <= 127 && iface >= 0 && iface <= 31;
}

int usb_state_write(const char *path, int bus, int dev, int iface) {
    if (path == NULL) {
        return 0;
    }
    if (!valid_address(bus, dev, iface)) {
        return -1;
    }
    FILE *f = fopen(path, "w");
    if (f == NULL) {
        return -1;
    }
    fprintf(f, "%d %d %d\n", bus, dev, iface);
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
    // Whoever took the interface (SDL, through libusb) is gone: give it back.
    usb_reconnect(bus, dev, iface);
    // A pad unplugged since has no interface to give back; either way the record is settled.
    unlink(path);
}
