#include "pad_mode.h"

#include <string.h>

// Only add at the end: bt_driver.c keeps each pairing by its place here. It has room for 16.
static const struct pad_mode *const modes[] = {
    &mode_xbox360, &mode_xboxone, &mode_ps3, &mode_ps4, &mode_ps5, &mode_switch, &mode_switchpro, &mode_generic,
    &mode_xboxonebt, &mode_ps4bt, &mode_ps5bt, &mode_switchprobt,
    &mode_ps5edge, &mode_ps5edgebt, &mode_8bitdobt, &mode_8bitdo,
};

const struct pad_mode *pad_mode_at(size_t i) {
    return i < sizeof modes / sizeof *modes ? modes[i] : NULL;
}

const struct pad_mode *pad_mode_find(const char *name) {
    for (size_t i = 0; pad_mode_at(i); i++) {
        if (strcmp(modes[i]->name, name) == 0) return modes[i];
    }
    return NULL;
}

static struct { uint8_t data[PAD_PACKET_MAX]; size_t len; } queue[8];
static size_t first, waiting;
#define QUEUE_SIZE (sizeof queue / sizeof *queue)

void pad_reply(const uint8_t *p, size_t len) {
    if (waiting == QUEUE_SIZE || len > PAD_PACKET_MAX) return;
    size_t at = (first + waiting++) % QUEUE_SIZE;
    memcpy(queue[at].data, p, len);
    queue[at].len = len;
}

bool pad_reply_take(uint8_t out[PAD_PACKET_MAX], size_t *len) {
    if (waiting == 0) return false;
    *len = queue[first].len;
    memcpy(out, queue[first].data, *len);
    first = (first + 1) % QUEUE_SIZE;
    waiting--;
    return true;
}

void pad_reply_clear(void) {
    waiting = 0;
}

void put16(uint8_t *p, uint16_t v) {
    p[0] = (uint8_t)v;
    p[1] = (uint8_t)(v >> 8);
}

uint8_t axis8(int16_t v) {
    return (uint8_t)((v + 32768) >> 8);
}

uint8_t axis8_down(int16_t v) {
    int down = (32768 - v) >> 8;
    return (uint8_t)(down > 255 ? 255 : down);
}

uint8_t hat8(uint32_t buttons) {
    int x = !!(buttons & XB_RIGHT) - !!(buttons & XB_LEFT);
    int y = !!(buttons & XB_DOWN) - !!(buttons & XB_UP);
    static const uint8_t hat[3][3] = {{7, 0, 1}, {6, 8, 2}, {5, 4, 3}};
    return hat[y + 1][x + 1];
}

uint16_t pick_buttons(uint32_t buttons, const uint32_t *from, size_t n) {
    uint16_t bits = 0;
    for (size_t i = 0; i < n; i++) {
        if (buttons & from[i]) bits |= (uint16_t)(1u << i);
    }
    return bits;
}
