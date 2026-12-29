#include "gamesir.h"

#include <dirent.h>
#include <limits.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

int gamesir_describes_channel(const unsigned char *descriptor, size_t size) {
    unsigned page = 0, collection_page = 0;
    int depth = 0;
    for (size_t i = 0; i < size;) {
        static const size_t sizes[] = {0, 1, 2, 4};
        size_t length = sizes[descriptor[i] & 3];
        if (descriptor[i] == 0xfe || i + 1 + length > size) {
            return 0;  // a long item, which no gamepad has, or a cut one
        }
        unsigned value = 0;
        for (size_t b = 0; b < length; b++) {
            value |= (unsigned)descriptor[i + 1 + b] << (8 * b);
        }
        switch (descriptor[i] & 0xfc) {
            case 0x04:  // usage page
                page = value;
                break;
            case 0xa0:  // collection
                if (depth++ == 0) {
                    collection_page = page;
                }
                break;
            case 0xc0:  // end of one
                depth--;
                break;
            case 0x84:  // report id
                if (depth > 0 && collection_page == 0xfff0 && value == GAMESIR_REPORT) {
                    return 1;
                }
                break;
            default:
                break;
        }
        i += 1 + length;
    }
    return 0;
}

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
        unsigned char descriptor[4096];  // the most the kernel takes
        size_t got = fread(descriptor, 1, sizeof(descriptor), f);
        fclose(f);
        if (gamesir_describes_channel(descriptor, got) &&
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
    if (size < 15 || report[0] != GAMESIR_REPORT) {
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
