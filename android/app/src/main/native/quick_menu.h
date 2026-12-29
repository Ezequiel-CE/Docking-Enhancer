/*
 * The quick menu: while it is open the controller drives the app's panel and the game gets nothing.
 *
 * The daemon decides when it opens and closes, because it is what sees the buttons; the app draws it.
 * What happens is written to a file the app watches: "open <time>" as its first line, then "<key> 1" and
 * "<key> 0" for up, down, left, right, a and b, and "close" if the controller closed it.
 */
#ifndef QUICK_MENU_H
#define QUICK_MENU_H

#include <linux/input.h>

#include "mapping.h"

// The app says it is still there more often than this, or the controller goes back to the game.
#define QUICK_MENU_ALIVE_MS 5000
// How long it has to say so the first time, which it does before it draws anything.
#define QUICK_MENU_ANSWER_MS 1500

struct quick_menu {
    int open;
    long long alive_ms;
    int answered;  // the app has said it is there
    const char *log_path;
    // The table in force when it opened: a swap made from the menu must not move the button under the
    // thumb that made it.
    struct mapping_table mapping;
    unsigned keys;  // which of the six are down
    int hat_x, hat_y, stick_x, stick_y;
    unsigned char dpad[4];  // up, down, left, right, for a pad whose d-pad is buttons
};

void quick_menu_open(struct quick_menu *m, const struct mapping_table *mapping, long long now_ms);

/** End it. `tell`: say so to the app, which does not know yet. */
void quick_menu_close(struct quick_menu *m, int tell);

/** The app is still showing it. */
void quick_menu_keep(struct quick_menu *m, long long now_ms);

int quick_menu_expired(const struct quick_menu *m, long long now_ms);

/** One event as the game would have got it, `target` being the travel of its axes. */
void quick_menu_feed(struct quick_menu *m, const struct input_event *ev, const struct axis_range *target);

#endif  // QUICK_MENU_H
