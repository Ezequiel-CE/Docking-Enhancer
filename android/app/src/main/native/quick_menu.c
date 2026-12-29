#include "quick_menu.h"

#include <fcntl.h>
#include <stdio.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

#ifndef BTN_SOUTH
#define BTN_SOUTH 0x130
#endif
#ifndef BTN_EAST
#define BTN_EAST 0x131
#endif
#ifndef BTN_DPAD_UP
#define BTN_DPAD_UP 0x220
#define BTN_DPAD_RIGHT 0x223
#endif

enum menu_key { MENU_UP, MENU_DOWN, MENU_LEFT, MENU_RIGHT, MENU_A, MENU_B, MENU_KEYS };
static const char *const menu_key_names[MENU_KEYS] = {"up", "down", "left", "right", "a", "b"};

static void menu_say(const struct quick_menu *m, const char *line, int first) {
    if (m->log_path == NULL) {
        return;
    }
    int fd = open(m->log_path, O_WRONLY | O_CREAT | O_CLOEXEC | (first ? O_TRUNC : O_APPEND), 0644);
    if (fd < 0) {
        return;
    }
    // Before the write: the app reads it the moment that lands.
    fchmod(fd, 0644);
    (void)!write(fd, line, strlen(line));
    close(fd);
}

void quick_menu_open(struct quick_menu *m, const struct mapping_table *mapping, long long now_ms) {
    const char *log_path = m->log_path;
    memset(m, 0, sizeof(*m));
    m->log_path = log_path;
    m->open = 1;
    m->alive_ms = now_ms;
    mapping_load(&m->mapping, mapping->entries, mapping->count);
    char line[48];
    snprintf(line, sizeof(line), "open %lld\n", now_ms);
    menu_say(m, line, 1);
}

void quick_menu_close(struct quick_menu *m, int tell) {
    if (!m->open) {
        return;
    }
    m->open = 0;
    if (tell) {
        menu_say(m, "close\n", 0);
    }
}

void quick_menu_keep(struct quick_menu *m, long long now_ms) {
    if (m->open) {
        m->alive_ms = now_ms;
        m->answered = 1;
    }
}

int quick_menu_expired(const struct quick_menu *m, long long now_ms) {
    return m->open && now_ms - m->alive_ms > (m->answered ? QUICK_MENU_ALIVE_MS : QUICK_MENU_ANSWER_MS);
}

// Which way an axis is pushed, past half of its travel.
static int menu_direction(const struct axis_range *axis, int value) {
    const long long pushed = (long long)value - axis->rest;
    const long long up = (long long)axis->maximum - axis->rest;
    const long long down = (long long)axis->rest - axis->minimum;
    if (up > 0 && pushed * 2 > up) return 1;
    if (down > 0 && -pushed * 2 > down) return -1;
    return 0;
}

void quick_menu_feed(struct quick_menu *m, const struct input_event *ev, const struct axis_range *target) {
    unsigned keys = m->keys;
    if (ev->type == EV_KEY) {
        unsigned button = ev->code == BTN_SOUTH ? 1u << MENU_A : ev->code == BTN_EAST ? 1u << MENU_B : 0;
        if (button != 0) {
            keys = ev->value ? keys | button : keys & ~button;
        } else if (ev->code >= BTN_DPAD_UP && ev->code <= BTN_DPAD_RIGHT) {
            m->dpad[ev->code - BTN_DPAD_UP] = ev->value != 0;
        } else {
            return;
        }
    } else if (ev->type == EV_ABS && ev->code < ABS_CNT) {
        int way = menu_direction(&target[ev->code], ev->value);
        switch (ev->code) {
            case ABS_X: m->stick_x = way; break;
            case ABS_Y: m->stick_y = way; break;
            case ABS_HAT0X: m->hat_x = way; break;
            case ABS_HAT0Y: m->hat_y = way; break;
            default: return;
        }
    } else {
        return;
    }
    const int ways[4] = {m->stick_y < 0 || m->hat_y < 0 || m->dpad[0], m->stick_y > 0 || m->hat_y > 0 || m->dpad[1],
                         m->stick_x < 0 || m->hat_x < 0 || m->dpad[2], m->stick_x > 0 || m->hat_x > 0 || m->dpad[3]};
    for (int i = 0; i < 4; i++) {
        keys = ways[i] ? keys | 1u << i : keys & ~(1u << i);
    }
    for (int i = 0; i < MENU_KEYS; i++) {
        if ((keys ^ m->keys) >> i & 1u) {
            char line[16];
            snprintf(line, sizeof(line), "%s %u\n", menu_key_names[i], keys >> i & 1u);
            menu_say(m, line, 0);
        }
    }
    m->keys = keys;
}
