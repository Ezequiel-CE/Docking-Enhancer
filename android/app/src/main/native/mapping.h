// Applying a custom controller mapping to forwarded events.
//
// The table comes from the config; this module knows nothing about where it was stored or how it was
// captured, and nothing about the mirror's state beyond both controllers' axis travel. It turns one
// incoming event into the events the target should see.
#ifndef MAPPING_H
#define MAPPING_H

#include <linux/input.h>

#include "config.h"

// One absolute axis's travel, as the kernel reports it. Both devices are described this way so a
// remapped axis can be rescaled between them without the user ever being asked for a number.
struct axis_range {
    int present;
    int minimum;
    int maximum;
    int rest;  // the value the axis sits at untouched: mid-travel on a stick, minimum on a trigger
};

// Most bindings produce one event; the ceiling exists because several bindings may name the same
// source, and a source event must never be able to overrun the caller's buffer.
#define MAX_MAPPED_EVENTS 8

/*
 * The mapping in force, plus the little state that applying it needs.
 *
 * The state is what lets analog and digital cross. A stick sends a stream of values where a button
 * target wants two transitions, and two sources may drive opposite ends of the same axis — neither is
 * decidable from the event in hand alone, so each binding remembers how hard it is currently being
 * driven.
 */
struct mapping_table {
    struct binding entries[MAX_BINDINGS];
    int count;
    float drive[MAX_BINDINGS];           // 0..1, how hard each binding is currently driven
    unsigned char pressed[MAX_BINDINGS]; // for button targets: the edge detector's last answer
};

/**
 * Whether `entries` is exactly the table already in force. A reload that only toggles an option
 * carries the same table again, and loading it would wipe the drive state for nothing.
 */
int mapping_same_table(const struct mapping_table *table, const struct binding *entries, int count);

/** Adopt a binding table, clearing the drive state so nothing carries over from the old mapping. */
void mapping_load(struct mapping_table *table, const struct binding *entries, int count);

/**
 * Resolve one event from the source controller into what the target should be told.
 *
 * Writes up to `max_out` events into `out` and returns how many. An event no binding names is copied
 * through (returns 1) — that is what makes an unmapped control keep working. An axis among those is
 * still moved into the target's layout and range (see mapping_unbound_axis_route), an identity when
 * the two devices agree, and returns 0 if the target has no counterpart for it. A bound event that
 * changes nothing returns 0 too: an analog source sends a stream of values, and a button target only
 * wants the two transitions in it.
 *
 * `bound` (optional) reports whether a binding claimed this event. Callers need it because a binding
 * is the user saying exactly where a control goes: a layout correction applied afterwards would be
 * second-guessing them, and in the face-button case would invert precisely what they just set.
 *
 * `rows` (optional, `max_out` long) gets the binding each event came from, -1 for one no binding
 * claimed. Two controls may press the same target button, and only that tells their releases apart.
 */
int mapping_apply(struct mapping_table *table,
                  const struct axis_range *source,
                  const struct axis_range *target,
                  const struct input_event *in,
                  struct input_event *out,
                  int max_out,
                  int *bound,
                  int *rows);

/** Forget how hard each binding is driven, keeping the table: the target was just put at rest. */
void mapping_forget_drives(struct mapping_table *table);

/**
 * Move `value` from `from`'s range onto `to`'s, end to end, optionally flipped. Returns `value`
 * unchanged when either side has no usable range, and exactly `value` when the two ranges are equal.
 */
int mapping_scale_axis(const struct axis_range *from, const struct axis_range *to, int value, int flip);

/**
 * Where an unbound source axis goes on the target: `code` itself when both devices use the same axis
 * layout, the matching code when one uses the kernel's gamepad layout (right stick on RX/RY, triggers
 * on Z/RZ) and the other the HID one (right stick on Z/RZ, triggers on BRAKE/GAS), or -1 when the
 * control has no counterpart on the target.
 */
int mapping_unbound_axis_route(const struct axis_range *source,
                               const struct axis_range *target,
                               unsigned short code);

#endif  // MAPPING_H
