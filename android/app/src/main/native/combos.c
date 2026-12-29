#include "combos.h"

#include <string.h>

#ifndef BTN_SELECT
#define BTN_SELECT 0x13a
#endif
#ifndef BTN_START
#define BTN_START 0x13b
#endif
#ifndef BTN_MODE
#define BTN_MODE 0x13c
#endif
#ifndef BTN_TR
#define BTN_TR 0x137
#endif
#ifndef BTN_THUMBR
#define BTN_THUMBR 0x13e
#endif

const struct trigger TRIGGER_DEFAULT_KILL_APP = {2, {BTN_SELECT, BTN_START}};
const struct trigger TRIGGER_DEFAULT_MOUSE = {2, {BTN_SELECT, BTN_THUMBR}};
const struct trigger TRIGGER_DEFAULT_BACK = {1, {BTN_MODE}};
const struct trigger TRIGGER_DEFAULT_MENU = {2, {BTN_SELECT, BTN_TR}};

// The keyboard-style codes some pads send for Select, Start and Home, folded onto the gamepad ones.
static unsigned short canonical_key(unsigned short code) {
    switch (code) {
        case KEY_SELECT:
            return BTN_SELECT;
#ifdef KEY_START
        case KEY_START:
            return BTN_START;
#endif
        case KEY_HOMEPAGE:
        case KEY_HOME:
            return BTN_MODE;
        default:
            return code;
    }
}

int trigger_key_matches(unsigned short trigger_code, unsigned short event_code) {
    return canonical_key(trigger_code) == canonical_key(event_code);
}

int trigger_same(const struct trigger *a, const struct trigger *b) {
    if (a->count != b->count) {
        return 0;
    }
    for (int i = 0; i < a->count; i++) {
        if (a->codes[i] != b->codes[i]) {
            return 0;
        }
    }
    return 1;
}

static int trigger_slot(const struct trigger *t, unsigned short event_code) {
    for (int i = 0; i < t->count; i++) {
        if (trigger_key_matches(t->codes[i], event_code)) {
            return i;
        }
    }
    return -1;
}

void hold_combo_disarm(struct hold_combo *c) {
    c->triggered = 0;
    c->armed_at_ms = 0;
}

void hold_combo_reset(struct hold_combo *c) {
    memset(c, 0, sizeof(*c));
}

void hold_combo_feed(struct hold_combo *c, const struct trigger *t, const struct input_event *ev, long long now_ms) {
    if (ev->type != EV_KEY || t->count != TRIGGER_MAX_KEYS) {
        return;
    }
    int slot = trigger_slot(t, ev->code);
    if (slot < 0) {
        return;
    }
    if (ev->value == 1) {
        c->held[slot] = 1;
        if (c->held[0] && c->held[1]) {
            c->armed_at_ms = now_ms;
            c->triggered = 0;
        }
    } else if (ev->value == 0) {
        c->held[slot] = 0;
        hold_combo_disarm(c);
    }
}

int hold_combo_pending(const struct hold_combo *c) {
    // A zero timestamp means no hold was ever armed, and must never count as a very old one.
    return c->held[0] && c->held[1] && !c->triggered && c->armed_at_ms != 0;
}

int hold_combo_due(struct hold_combo *c, long long hold_ms, long long now_ms) {
    if (!hold_combo_pending(c) || now_ms - c->armed_at_ms < hold_ms) {
        return 0;
    }
    c->triggered = 1;
    return 1;
}

void tap_combo_reset(struct tap_combo *c) {
    memset(c, 0, sizeof(*c));
}

enum tap_result tap_combo_feed(struct tap_combo *c, const struct trigger *t, int enabled,
                               const struct input_event *ev, long long now_ms, long long max_press_ms) {
    if (ev->type != EV_KEY) {
        return TAP_PASS;
    }
    // The very button: a pad may have a second one that counts as the same, whose press the target saw.
    if (c->swallowing && c->swallowed_code == ev->code) {
        if (ev->value == 1) {
            c->pressed_at_ms = now_ms;
        } else if (ev->value == 0) {
            c->swallowing = 0;
            // A long hold is not a tap: holding Home is how many pads power off.
            return now_ms - c->pressed_at_ms < max_press_ms ? TAP_FIRE : TAP_SWALLOW;
        }
        return TAP_SWALLOW;
    }

    // Followed even while the action is off, so turning it on mid-hold knows the modifier is down.
    if (t->count == 2 && trigger_key_matches(t->codes[0], ev->code)) {
        if (ev->value == 1) c->first_held = 1;
        else if (ev->value == 0) c->first_held = 0;
        return TAP_PASS;
    }

    // Only a fresh press starts a tap: one the target already saw go down must reach its release.
    if (!enabled || c->swallowing || ev->value != 1 || t->count < 1 ||
        !trigger_key_matches(t->codes[t->count - 1], ev->code) || (t->count == 2 && !c->first_held)) {
        return TAP_PASS;
    }
    c->swallowing = 1;
    c->swallowed_code = ev->code;
    c->pressed_at_ms = now_ms;
    return TAP_SWALLOW;
}
