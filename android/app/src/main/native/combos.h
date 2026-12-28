/*
 * The controller shortcuts: which buttons fire each action, and when.
 *
 * Two shapes. A HOLD fires once after its two buttons have been held together long enough, and lets
 * both through to the game meanwhile, except the quick menu's: input_mirror.c keeps the press that
 * completes it back until it knows whether it was held. A TAP (Back) swallows the button that completes it, so the game
 * never sees it, and fires on the release of a short press.
 *
 * Codes are the SOURCE pad's, before any mapping.
 */
#ifndef COMBOS_H
#define COMBOS_H

#include <linux/input.h>

#define TRIGGER_MAX_KEYS 2

// One or two buttons, in the order they are pressed. For a two-button tap the first is the modifier,
// which keeps reaching the game, and the second is the one swallowed.
struct trigger {
    int count;
    unsigned short codes[TRIGGER_MAX_KEYS];
};

extern const struct trigger TRIGGER_DEFAULT_KILL_APP;  // Select + Start
extern const struct trigger TRIGGER_DEFAULT_MOUSE;     // Select + R3
extern const struct trigger TRIGGER_DEFAULT_BACK;      // Home
extern const struct trigger TRIGGER_DEFAULT_MENU;      // Select + R1

/** Whether two codes are the same button: pads disagree on which code Select, Start and Home send. */
int trigger_key_matches(unsigned short trigger_code, unsigned short event_code);

/** Whether both triggers name the same buttons in the same order. */
int trigger_same(const struct trigger *a, const struct trigger *b);

struct hold_combo {
    int held[TRIGGER_MAX_KEYS];
    int triggered;          // already fired for this hold
    long long armed_at_ms;  // when the press completing the pair came; 0 = no hold to time
};

/** Track one key event. Only a press of the combo's own buttons arms the hold. */
void hold_combo_feed(struct hold_combo *c, const struct trigger *t, const struct input_event *ev, long long now_ms);

/** True while a hold is being timed and has not fired. */
int hold_combo_pending(const struct hold_combo *c);

/** True once per hold, when it has lasted `hold_ms`. */
int hold_combo_due(struct hold_combo *c, long long hold_ms, long long now_ms);

/** Drop a hold in progress but remember which buttons are down. */
void hold_combo_disarm(struct hold_combo *c);

/** Forget everything, buttons included. */
void hold_combo_reset(struct hold_combo *c);

struct tap_combo {
    int first_held;
    // A press already swallowed, whose release is still owed. It finishes under the rules it started
    // with, whatever the settings become meanwhile: the target never saw that button go down.
    int swallowing;
    unsigned short swallowed_code;
    long long pressed_at_ms;
};

enum tap_result {
    TAP_PASS = 0,  // not ours: forward it
    TAP_SWALLOW,   // ours: do not forward
    TAP_FIRE,      // ours, and the tap is complete
};

enum tap_result tap_combo_feed(struct tap_combo *c, const struct trigger *t, int enabled,
                               const struct input_event *ev, long long now_ms, long long max_press_ms);

void tap_combo_reset(struct tap_combo *c);

#endif  // COMBOS_H
