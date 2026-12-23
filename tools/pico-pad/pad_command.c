#include "pad_command.h"

#include <ctype.h>
#include <errno.h>
#include <stdlib.h>
#include <string.h>

// Reads one number and moves *p past it; false when it is missing or out of range.
static bool number(const char **p, int base, long long min, long long max, long long *out) {
    char *end;
    errno = 0;
    long long v = strtoll(*p, &end, base);
    if (end == *p || errno != 0 || v < min || v > max) return false;
    if (*end != '\0' && !isspace((unsigned char)*end)) return false;
    *p = end;
    *out = v;
    return true;
}

static bool word(const char **p, const char *expected) {
    const char *s = *p;
    while (isspace((unsigned char)*s)) s++;
    size_t n = strlen(expected);
    if (strncmp(s, expected, n) != 0) return false;
    if (s[n] != '\0' && !isspace((unsigned char)s[n])) return false;
    *p = s + n;
    return true;
}

bool pad_command_parse(const char *text, struct pad_command *out) {
    long long v[7];
    if (!number(&text, 10, 0, UINT32_MAX, &v[0])) return false;
    out->seq = (uint32_t)v[0];

    if (word(&text, "state")) {
        out->order = ORDER_STATE;
        if (!number(&text, 16, 0, UINT16_MAX, &v[0])) return false;
        for (int i = 1; i < 3; i++) if (!number(&text, 10, 0, UINT8_MAX, &v[i])) return false;
        for (int i = 3; i < 7; i++) if (!number(&text, 10, INT16_MIN, INT16_MAX, &v[i])) return false;
        out->state = (struct pad_state){
            .buttons = (uint16_t)v[0], .lt = (uint8_t)v[1], .rt = (uint8_t)v[2],
            .lx = (int16_t)v[3], .ly = (int16_t)v[4], .rx = (int16_t)v[5], .ry = (int16_t)v[6],
        };
    } else if (word(&text, "unplug")) {
        out->order = ORDER_UNPLUG;
    } else if (word(&text, "plug")) {
        out->order = ORDER_PLUG;
    } else if (word(&text, "mode")) {
        out->order = ORDER_MODE;
        out->mode = NULL;
        for (size_t i = 0; pad_mode_at(i) && !out->mode; i++) {
            if (word(&text, pad_mode_at(i)->name)) out->mode = pad_mode_at(i);
        }
        if (!out->mode) return false;
    } else if (word(&text, "pair")) {
        out->order = ORDER_PAIR;
    } else if (word(&text, "bootsel")) {
        out->order = ORDER_BOOTSEL;
    } else if (word(&text, "status")) {
        out->order = ORDER_STATUS;
    } else {
        return false;
    }
    while (isspace((unsigned char)*text)) text++;
    return *text == '\0';
}

bool pad_command_is_newer(uint32_t seq, uint32_t last) {
    return (int32_t)(seq - last) > 0;
}
