#include "mapping.h"

#include <string.h>

// How far an analog source must travel before a button target counts as pressed, and how far it must
// fall back before it counts as released, as a fraction of the travel available in that direction.
// The gap between them is deliberate: a trigger resting exactly on a single threshold would chatter
// the button open and shut on sensor noise alone.
#define PRESS_ENTER 0.55f
#define PRESS_LEAVE 0.45f

// Field by field rather than memcmp: the struct has padding, and nothing promises it is zeroed.
static int binding_equal(const struct binding *a, const struct binding *b) {
    return a->source_kind == b->source_kind && a->source_code == b->source_code &&
           a->source_dir == b->source_dir && a->target_kind == b->target_kind &&
           a->target_code == b->target_code && a->target_dir == b->target_dir;
}

int mapping_same_table(const struct mapping_table *table, const struct binding *entries, int count) {
    if (count != table->count) {
        return 0;
    }
    for (int i = 0; i < count; i++) {
        if (!binding_equal(&table->entries[i], &entries[i])) {
            return 0;
        }
    }
    return 1;
}

void mapping_load(struct mapping_table *table, const struct binding *entries, int count) {
    if (count < 0) {
        count = 0;
    }
    if (count > MAX_BINDINGS) {
        count = MAX_BINDINGS;
    }
    if (count > 0) {
        memcpy(table->entries, entries, (size_t)count * sizeof(struct binding));
    }
    table->count = count;
    // Deliberately cleared rather than carried over: the new table's row 3 has nothing to do with the
    // old one's, so keeping the drives would leave a target held by a binding that no longer exists.
    mapping_forget_drives(table);
}

void mapping_forget_drives(struct mapping_table *table) {
    memset(table->drive, 0, sizeof(table->drive));
    memset(table->pressed, 0, sizeof(table->pressed));
}

static int binding_matches(const struct binding *b, const struct input_event *in) {
    if (b->source_kind == BIND_KEY) {
        return in->type == EV_KEY && b->source_code == in->code;
    }
    return in->type == EV_ABS && b->source_code == in->code;
}

/*
 * How hard this binding is being driven, 0..1.
 *
 * Measured from the axis's resting value toward the end the binding names, so one rule covers a stick
 * that rests centred and a trigger that rests at its minimum: both read 0 untouched and 1 at the
 * limit. Movement the other way is not this binding's business and reads 0.
 */
static float source_drive(const struct binding *b,
                          const struct axis_range *source,
                          const struct input_event *in) {
    if (b->source_kind == BIND_KEY) {
        return in->value != 0 ? 1.0f : 0.0f;
    }

    const struct axis_range *r = &source[b->source_code];
    if (!r->present) {
        return 0.0f;
    }
    int dir = b->source_dir < 0 ? -1 : 1;
    long available = dir > 0 ? (long)r->maximum - (long)r->rest : (long)r->rest - (long)r->minimum;
    if (available <= 0) {
        return 0.0f;
    }
    long travelled = ((long)in->value - (long)r->rest) * dir;
    if (travelled <= 0) {
        return 0.0f;
    }
    if (travelled >= available) {
        return 1.0f;
    }
    return (float)((double)travelled / (double)available);
}

/*
 * What an analog target should now read, given every binding pointing at it.
 *
 * Combining rather than overwriting is what makes opposite halves usable: bind L2 to "left stick
 * left" and R2 to "left stick right" and the two have to meet in the middle, which they cannot do if
 * whichever moved last simply wins. Whole-axis bindings are excluded because they carry a position
 * rather than a one-directional push, and are written straight through by the caller.
 */
static int combined_axis_value(const struct mapping_table *table,
                               const struct axis_range *target,
                               unsigned short code) {
    const struct axis_range *r = &target[code];
    float positive = 0.0f;
    float negative = 0.0f;

    for (int i = 0; i < table->count; i++) {
        const struct binding *b = &table->entries[i];
        if (b->target_kind == BIND_KEY || b->target_kind == BIND_NONE || b->target_kind == BIND_SHORTCUT ||
            b->target_code != code) {
            continue;
        }
        if (b->source_kind == BIND_AXIS && b->target_kind == BIND_AXIS) {
            continue;
        }
        if (b->target_dir < 0) {
            if (table->drive[i] > negative) {
                negative = table->drive[i];
            }
        } else if (table->drive[i] > positive) {
            positive = table->drive[i];
        }
    }

    // In 64 bits: a node may declare a range as wide as an int, and its half does not fit in one.
    double net = (double)positive - (double)negative;
    if (net >= 0.0) {
        return (int)(r->rest + (long long)(net * (double)((long long)r->maximum - r->rest) + 0.5));
    }
    return (int)(r->rest - (long long)(-net * (double)((long long)r->rest - r->minimum) + 0.5));
}

int mapping_scale_axis(const struct axis_range *from, const struct axis_range *to, int value, int flip) {
    // Without a usable range on both sides there is nothing to scale against. Forwarding the raw
    // value is the honest fallback: the control reaches the right place, just without the
    // correction we could not compute.
    if (!from->present || !to->present) {
        return value;
    }
    long long source_span = (long long)from->maximum - (long long)from->minimum;
    long long target_span = (long long)to->maximum - (long long)to->minimum;
    if (source_span <= 0 || target_span <= 0) {
        return value;
    }

    // Worked in "distance from the source's minimum" so the arithmetic holds for a trigger resting at
    // its minimum as well as a stick resting in the middle; flipping is then simply measuring that
    // distance from the other end.
    long long travelled = (long long)value - (long long)from->minimum;
    if (travelled < 0) {
        travelled = 0;
    }
    if (travelled > source_span) {
        travelled = source_span;
    }
    if (flip) {
        travelled = source_span - travelled;
    }
    // The product of two spans as wide as an int needs more than 63 bits.
    return (int)((long long)to->minimum +
                 (long long)((unsigned long long)travelled * (unsigned long long)target_span / (unsigned long long)source_span));
}

// Whole axis onto whole axis: rescale between two controllers that disagree about their ranges (a
// trigger reporting 0..255 into one expecting -32767..32767, say), orientation applied.
static int rescale_axis(const struct binding *b,
                        const struct axis_range *source,
                        const struct axis_range *target,
                        int value) {
    return mapping_scale_axis(&source[b->source_code], &target[b->target_code], value,
                              b->source_dir * b->target_dir < 0);
}

/*
 * Which of the two gamepad axis layouts a device speaks.
 *
 * The kernel's own gamepad convention (xpad, hid-playstation, hid-nintendo, ...) puts the right stick
 * on ABS_RX/ABS_RY and the triggers on ABS_Z/ABS_RZ. Plain HID pads, and the Odin's built-in pad,
 * put the right stick on ABS_Z/ABS_RZ and the triggers on ABS_BRAKE/ABS_GAS. Both declare ABS_Z and
 * ABS_RZ, so the same code means a trigger on one and a stick on the other.
 */
enum axis_layout { LAYOUT_OTHER = 0, LAYOUT_KERNEL, LAYOUT_HID };

static enum axis_layout axis_layout_of(const struct axis_range *axes) {
    if (axes[ABS_RX].present && axes[ABS_RY].present) {
        return LAYOUT_KERNEL;
    }
    if (axes[ABS_Z].present && axes[ABS_RZ].present) {
        return LAYOUT_HID;
    }
    return LAYOUT_OTHER;
}

int mapping_unbound_axis_route(const struct axis_range *source,
                               const struct axis_range *target,
                               unsigned short code) {
    if (code >= ABS_CNT) {
        return code;
    }
    enum axis_layout from = axis_layout_of(source);
    enum axis_layout to = axis_layout_of(target);
    int routed = code;
    if (from == LAYOUT_KERNEL && to == LAYOUT_HID) {
        switch (code) {
            case ABS_RX: routed = ABS_Z; break;
            case ABS_RY: routed = ABS_RZ; break;
            case ABS_Z: routed = ABS_BRAKE; break;  // left trigger
            case ABS_RZ: routed = ABS_GAS; break;   // right trigger
            default: break;
        }
    } else if (from == LAYOUT_HID && to == LAYOUT_KERNEL) {
        switch (code) {
            case ABS_Z: routed = ABS_RX; break;
            case ABS_RZ: routed = ABS_RY; break;
            case ABS_BRAKE: routed = ABS_Z; break;
            case ABS_GAS: routed = ABS_RZ; break;
            default: break;
        }
    }
    if (routed != code && !target[routed].present) {
        // The control has no home on the target. Dropping it beats the identity, which in a
        // crossed layout would land a trigger on a stick.
        return -1;
    }
    return routed;
}

/*
 * An event no binding claims: same control, moved into the target's layout and units.
 *
 * Copying the raw value used to be enough because the source was nearly always the firmware's own
 * republished copy of the pad, which already speaks the internal controller's layout and ranges. A
 * pad the firmware does not republish is read from its real node instead, and that one reports
 * whatever its driver chose — 0..255 sticks into a target expecting -32768..32767, or (for an xpad
 * or a DualShock) the right stick on RX/RY, which the built-in pad does not even have, and the
 * triggers on Z/RZ, which the built-in pad reads as its right stick. Written raw, the buttons worked
 * and the sticks and triggers looked dead or crossed. When source and target agree, this is an exact
 * identity, so the republished case is untouched. Returns 0 when the event has nowhere to go.
 */
static int forward_unbound(const struct axis_range *source,
                           const struct axis_range *target,
                           const struct input_event *in,
                           struct input_event *out) {
    *out = *in;
    if (in->type == EV_ABS && in->code < ABS_CNT) {
        int code = mapping_unbound_axis_route(source, target, in->code);
        if (code < 0) {
            return 0;
        }
        out->code = (unsigned short)code;
        out->value = mapping_scale_axis(&source[in->code], &target[code], in->value, 0);
    }
    return 1;
}

// Resolve one binding. Returns how many events it produced (0 or 1). `out` has room for at least one.
static int apply_binding(struct mapping_table *table,
                         int index,
                         const struct axis_range *source,
                         const struct axis_range *target,
                         const struct input_event *in,
                         struct input_event *out) {
    const struct binding *b = &table->entries[index];

    if (b->target_kind == BIND_NONE || b->target_kind == BIND_SHORTCUT) {
        return 0;
    }

    // Button straight onto button: the value passes through untouched, which matters because the
    // kernel's autorepeat (value 2) is neither a press nor a release and thresholding would lose it.
    if (b->source_kind == BIND_KEY && b->target_kind == BIND_KEY) {
        *out = *in;
        out->code = b->target_code;
        return 1;
    }

    if (b->source_kind == BIND_AXIS && b->target_kind == BIND_AXIS) {
        *out = *in;
        out->code = b->target_code;
        out->value = rescale_axis(b, source, target, in->value);
        return 1;
    }

    float drive = source_drive(b, source, in);

    if (b->target_kind == BIND_KEY) {
        int held = table->pressed[index]
                       ? (drive > PRESS_LEAVE)
                       : (drive >= PRESS_ENTER);
        if (held == table->pressed[index]) {
            return 0;
        }
        table->pressed[index] = (unsigned char)held;
        *out = *in;
        out->type = EV_KEY;
        out->code = b->target_code;
        out->value = held;
        return 1;
    }

    // Analog target driven by something that only pushes one way — a button, a trigger, or one half
    // of a stick. A digital source gives full deflection; an analog one stays proportional.
    if (!target[b->target_code].present) {
        return 0;
    }
    table->drive[index] = drive;
    int value = combined_axis_value(table, target, b->target_code);
    *out = *in;
    out->type = EV_ABS;
    out->code = b->target_code;
    out->value = value;
    return 1;
}

int mapping_apply(struct mapping_table *table,
                  const struct axis_range *source,
                  const struct axis_range *target,
                  const struct input_event *in,
                  struct input_event *out,
                  int max_out,
                  int *bound,
                  int *rows) {
    if (bound != NULL) {
        *bound = 0;
    }
    if (max_out < 1) {
        return 0;
    }
    if (rows != NULL) {
        rows[0] = -1;
    }
    if (table->count == 0 || (in->type != EV_KEY && in->type != EV_ABS)) {
        return forward_unbound(source, target, in, &out[0]);
    }

    int matched = 0;
    int written = 0;
    for (int i = 0; i < table->count && written < max_out; i++) {
        if (!binding_matches(&table->entries[i], in)) {
            continue;
        }
        matched = 1;
        int produced = apply_binding(table, i, source, target, in, &out[written]);
        if (produced > 0 && rows != NULL) {
            rows[written] = i;
        }
        written += produced;
    }

    // Untouched is the default on purpose: it is what makes a control the user skipped in the wizard
    // go on working exactly as it did, instead of going dead because nobody named it.
    if (!matched) {
        return forward_unbound(source, target, in, &out[0]);
    }
    if (bound != NULL) {
        *bound = 1;
    }
    return written;
}
