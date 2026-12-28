#include "gamesir.h"

#include <dirent.h>
#include <limits.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

int gamesir_channel(const char *sysfs_root, const char *pad_syspath, char *out, size_t out_size) {
    size_t length = strlen(pad_syspath);
    char classdir[PATH_MAX];
    snprintf(classdir, sizeof(classdir), "%s/class/hidraw", sysfs_root);
    DIR *d = length > 0 ? opendir(classdir) : NULL;
    if (d == NULL) {
        return -1;
    }
    int found = -1;
    struct dirent *e;
    while (found != 0 && (e = readdir(d)) != NULL) {
        char path[PATH_MAX], owner[PATH_MAX];
        if (strncmp(e->d_name, "hidraw", 6) != 0 ||
            snprintf(path, sizeof(path), "%s/%s/device", classdir, e->d_name) >= (int)sizeof(path) ||
            realpath(path, owner) == NULL || strncmp(owner, pad_syspath, length) != 0 || owner[length] != '/' ||
            snprintf(path, sizeof(path), "%s/%s/device/report_descriptor", classdir, e->d_name) >= (int)sizeof(path)) {
            continue;
        }
        FILE *f = fopen(path, "rb");
        if (f == NULL) {
            continue;
        }
        // It opens with its usage page: item 0x06, 0xfff0.
        unsigned char start[3] = {0};
        size_t got = fread(start, 1, sizeof(start), f);
        fclose(f);
        if (got == sizeof(start) && start[0] == 0x06 && start[1] == 0xf0 && start[2] == 0xff &&
            (size_t)snprintf(out, out_size, "/dev/%s", e->d_name) < out_size) {
            found = 0;
        }
    }
    closedir(d);
    return found;
}

int gamesir_paddles(unsigned char *held, const unsigned char *report, size_t size, struct input_event *out) {
    static const struct {
        unsigned char bit;
        unsigned short code;
    } paddles[] = {{0x04, BTN_TRIGGER_HAPPY7}, {0x08, BTN_TRIGGER_HAPPY5}};  // left, right
    if (size < 15 || report[0] != 0x10) {
        return 0;
    }
    int count = 0;
    for (size_t i = 0; i < sizeof(paddles) / sizeof(paddles[0]); i++) {
        if ((report[14] ^ *held) & paddles[i].bit) {
            memset(&out[count], 0, sizeof(out[count]));
            out[count].type = EV_KEY;
            out[count].code = paddles[i].code;
            out[count++].value = (report[14] & paddles[i].bit) != 0;
        }
    }
    *held = report[14];
    if (count > 0) {
        memset(&out[count], 0, sizeof(out[count]));
        out[count].type = EV_SYN;
        out[count++].code = SYN_REPORT;
    }
    return count;
}
