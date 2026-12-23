// Recording which control the user pressed, for the mapping wizard.
//
// The app cannot do this itself: the mirror holds an exclusive grab on the controller and has
// unlinked its /dev/input node, so not one of its events reaches the framework. While a capture step
// is open the daemon stops forwarding and writes what it sees to a log the app reads.
#ifndef CAPTURE_H
#define CAPTURE_H

#include <linux/input.h>

#include "mapping.h"

// What the wizard is asking for. The same physical event means different things depending on this:
// an axis is a button when a button was asked for, and half of a stick when a stick was.
enum capture_want {
    CAPTURE_OFF = 0,
    CAPTURE_BUTTON,
    CAPTURE_STICK,
    CAPTURE_CHORD,  // one or two buttons held together, reported once everything is let go
};

// Buttons a chord step follows at once. Two are reported; the rest only delay the report.
#define CAPTURE_MAX_HELD 8

struct capture {
    enum capture_want want;
    int latched;           // this step already produced a result; ignore input until the next one
    int first_axis;        // stick capture: the axis seen first, waiting for a different second
    int first_axis_sign;
    unsigned short chord_codes[2];  // chord capture: the first two buttons, in press order
    int chord_count;
    unsigned short chord_held[CAPTURE_MAX_HELD];  // pressed during this step and still down
    int chord_held_count;
    long long last_command_ms;
    const char *log_path;
    // Monitor mode: echo every event forwarded to the target into the same log, for the app's live
    // test view. Unlike capture it forwards normally. Exclusive with capture.
    int monitoring;
    long long monitor_command_ms;
};

/** Open a capture step, clearing the latch and any half-captured stick. */
void capture_begin(struct capture *c, enum capture_want want, long long now_ms);

/** Close capture and resume normal forwarding. */
void capture_end(struct capture *c);

/**
 * Feed one event from the grabbed controller.
 *
 * Returns 1 when the event was consumed and must NOT be forwarded — which is every event while a
 * step is open, so mapping the A button does not also press A in whatever is on screen.
 *
 * `neutral` is each axis's resting value, sampled before the controller was grabbed. Deflection is
 * measured from there rather than from the middle of the range, which is what lets one rule cover a
 * stick that rests centred and a trigger that rests at its minimum.
 */
int capture_feed(struct capture *c,
                 const struct input_event *event,
                 const struct axis_range *axes,
                 const int *neutral,
                 long long now_ms);

/**
 * True once capture has been idle long enough that its owner is presumably gone. A daemon left
 * capturing forwards nothing, so the controller would go dead with no way to revive it from the
 * controller itself.
 */
int capture_expired(const struct capture *c, long long now_ms);

/** Start (or keep alive) echoing forwarded events. Ends any open capture step. */
void monitor_begin(struct capture *c, long long now_ms);

void monitor_end(struct capture *c);

/** Append one forwarded event as `out <type> <code> <value>`; SYN is skipped. No-op when off. */
void monitor_note(const struct capture *c, const struct input_event *event);

/**
 * Append each axis of the target as `range <code> <min> <max> <rest>` and where it is now as an `out`
 * line, so the reader can place a stick exactly. `current` is indexed by axis code. No-op when off.
 */
void monitor_ranges(const struct capture *c, const struct axis_range *target, const int *current);

/** True once monitor mode has gone 30 s without a command: its owner is presumably gone. */
int monitor_expired(const struct capture *c, long long now_ms);

#endif  // CAPTURE_H
