// SPDX-License-Identifier: GPL-2.0-or-later
#include "sdl_resolve.h"

#include <dirent.h>
#include <limits.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

// The first line of a sysfs attribute as a number in `base`, or -1.
static long sysfs_number(const char *dir, const char *attr, int base) {
    char path[PATH_MAX];
    snprintf(path, sizeof(path), "%s/%s", dir, attr);
    FILE *f = fopen(path, "r");
    if (f == NULL) {
        return -1;
    }
    char line[32];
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

int sdl_resolve_evdev(const char *sysfs_root, const char *event_name, char *out, size_t out_size) {
    // eventN/device is the input device; its own `device` is the HID device that also owns hidrawM.
    char path[PATH_MAX], hid[PATH_MAX];
    snprintf(path, sizeof(path), "%s/class/input/%s/device/device", sysfs_root, event_name);
    if (realpath(path, hid) == NULL) {
        return -1;
    }
    char classdir[PATH_MAX];
    snprintf(classdir, sizeof(classdir), "%s/class/hidraw", sysfs_root);
    DIR *d = opendir(classdir);
    if (d == NULL) {
        return -1;
    }
    int found = -1;
    struct dirent *e;
    while ((e = readdir(d)) != NULL) {
        if (strncmp(e->d_name, "hidraw", 6) != 0) {
            continue;
        }
        char link[PATH_MAX], owner[PATH_MAX];
        if (snprintf(link, sizeof(link), "%s/%s/device", classdir, e->d_name) >= (int)sizeof(link)) {
            continue;
        }
        if (realpath(link, owner) != NULL && strcmp(owner, hid) == 0) {
            if ((size_t)snprintf(out, out_size, "/dev/%s", e->d_name) < out_size) {
                found = 0;
            }
            break;
        }
    }
    closedir(d);
    return found;
}

// "<port>:<config>.<iface>" split; the port is copied into `port`. 0, or -1.
static int split_iface_name(const char *name, char *port, size_t port_size, int *config, int *iface) {
    const char *colon = strchr(name, ':');
    if (colon == NULL || colon == name || strchr(name, '/') != NULL || (size_t)(colon - name) >= port_size) {
        return -1;
    }
    int c = 0, i = 0;
    char tail;
    if (sscanf(colon + 1, "%d.%d%c", &c, &i, &tail) != 2) {
        return -1;
    }
    memcpy(port, name, (size_t)(colon - name));
    port[colon - name] = '\0';
    *config = c;
    *iface = i;
    return 0;
}

int sdl_resolve_hidraw_evdevs(const char *sysfs_root, const char *hidraw_name, char (*out)[64], int max) {
    // The reverse of sdl_resolve_evdev: the event nodes whose HID device owns this hidraw node.
    char want[64];
    if ((size_t)snprintf(want, sizeof(want), "/dev/%s", hidraw_name) >= sizeof(want)) {
        return 0;
    }
    char classdir[PATH_MAX];
    snprintf(classdir, sizeof(classdir), "%s/class/input", sysfs_root);
    DIR *d = opendir(classdir);
    if (d == NULL) {
        return 0;
    }
    int count = 0;
    struct dirent *e;
    while (count < max && (e = readdir(d)) != NULL) {
        if (strncmp(e->d_name, "event", 5) != 0) {
            continue;
        }
        char hidraw[64];
        if (sdl_resolve_evdev(sysfs_root, e->d_name, hidraw, sizeof(hidraw)) == 0 && strcmp(hidraw, want) == 0 &&
            (size_t)snprintf(out[count], 64, "/dev/input/%s", e->d_name) < 64) {
            count++;
        }
    }
    closedir(d);
    return count;
}

int sdl_resolve_usb(const char *sysfs_root, int bus, int dev, int iface, char *out, size_t out_size) {
    char devices[PATH_MAX];
    snprintf(devices, sizeof(devices), "%s/bus/usb/devices", sysfs_root);
    DIR *d = opendir(devices);
    if (d == NULL) {
        return -1;
    }
    int found = -1;
    struct dirent *e;
    while (found != 0 && (e = readdir(d)) != NULL) {
        char port[64];
        int config = 0, number = 0;
        if (split_iface_name(e->d_name, port, sizeof(port), &config, &number) != 0 || number != iface) {
            continue;
        }
        char dev_dir[PATH_MAX];
        if (snprintf(dev_dir, sizeof(dev_dir), "%s/%s", devices, port) >= (int)sizeof(dev_dir)) {
            continue;
        }
        if (sysfs_number(dev_dir, "busnum", 10) == bus && sysfs_number(dev_dir, "devnum", 10) == dev &&
            (size_t)snprintf(out, out_size, "%s", e->d_name) < out_size) {
            found = 0;
        }
    }
    closedir(d);
    return found;
}

int sdl_usb_numbers(const char *sysfs_root, const char *iface_name, int *bus, int *dev, int *iface) {
    char port[64];
    int config = 0, number = 0;
    if (split_iface_name(iface_name, port, sizeof(port), &config, &number) != 0) {
        return -1;
    }
    char dev_dir[PATH_MAX];
    if (snprintf(dev_dir, sizeof(dev_dir), "%s/bus/usb/devices/%s", sysfs_root, port) >= (int)sizeof(dev_dir)) {
        return -1;
    }
    long b = sysfs_number(dev_dir, "busnum", 10);
    long n = sysfs_number(dev_dir, "devnum", 10);
    if (b < 0 || n < 0) {
        return -1;
    }
    *bus = (int)b;
    *dev = (int)n;
    *iface = number;
    return 0;
}

int sdl_syspath(const char *sysfs_root, const char *sdl_path, char *out, size_t out_size) {
    char link[PATH_MAX], real[PATH_MAX];
    if (strncmp(sdl_path, "/dev/hidraw", 11) == 0) {
        if (snprintf(link, sizeof(link), "%s/class/hidraw/%s/device", sysfs_root, sdl_path + 5) >= (int)sizeof(link)) {
            return -1;
        }
    } else {
        char port[64];
        int config = 0, iface = 0;
        if (split_iface_name(sdl_path, port, sizeof(port), &config, &iface) != 0 ||
            snprintf(link, sizeof(link), "%s/bus/usb/devices/%s", sysfs_root, port) >= (int)sizeof(link)) {
            return -1;
        }
    }
    if (realpath(link, real) == NULL || (size_t)snprintf(out, out_size, "%s", real) >= out_size) {
        return -1;
    }
    return 0;
}
