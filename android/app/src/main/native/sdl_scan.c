// SPDX-License-Identifier: GPL-2.0-or-later
#include "sdl_scan.h"

#include <stdio.h>
#include <string.h>

// The vendor the handheld gives its own pad and every pad it republishes.
#define FIRMWARE_VENDOR 0x2020

// A field with no tab or newline in it, so a name cannot shift the columns or start a line.
static void scrub(char *out, size_t size, const char *in) {
    snprintf(out, size, "%s", in != NULL ? in : "");
    for (char *c = out; *c; c++) {
        if (*c == '\t' || *c == '\n' || *c == '\r') {
            *c = ' ';
        }
    }
}

int sdl_scan_format(const struct sdl_info *info, const char *path, int n, const char *syspath, char *out,
                    size_t size) {
    char p[256], guid[sizeof(info->guid)], serial[sizeof(info->serial)], driver[sizeof(info->driver)];
    char sys[256], name[sizeof(info->name)];
    scrub(p, sizeof(p), path);
    scrub(guid, sizeof(guid), info->guid);
    scrub(serial, sizeof(serial), info->serial);
    scrub(driver, sizeof(driver), info->driver);
    scrub(sys, sizeof(sys), syspath);
    scrub(name, sizeof(name), info->name);
    int length = snprintf(out, size, "pad\tsdl:%s#%d\t%04x:%04x\t%s\t%s\t%s\t%d\t%s\t%s\n", p, n, info->vendor,
                          info->product, guid, serial, driver, info->can_rumble ? 1 : 0, sys, name);
    if (length < 0 || (size_t)length >= size) {
        if (size > 0) {
            out[0] = '\0';
        }
        return -1;
    }
    return length;
}

int sdl_scan_wants(const struct sdl_info *info, const char *path) {
    if (path == NULL || path[0] == '\0' || strncmp(path, "/dev/input/", 11) == 0) {
        return 0;
    }
    return info->vendor != FIRMWARE_VENDOR;
}
