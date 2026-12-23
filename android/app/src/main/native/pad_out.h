/*
 * Force feedback on the external controller.
 *
 * The node the mirror reads is often not the one that can rumble: the handheld's firmware republishes
 * an external pad under its own vendor, with no FF bits, and deletes the real pad's /dev entry. The
 * real input device still lives in sysfs, though, with its name, uniq and device number. So the
 * output side finds it there, makes a private node for it, and drives its effects with EVIOCSFF.
 *
 * Every operation goes through function pointers so the host tests can stand in for the device, and
 * so a pad read over usbfs (no evdev node at all) can plug in its own.
 */
#ifndef PAD_OUT_H
#define PAD_OUT_H

#include <linux/input.h>
#include <sys/types.h>

struct pad_candidate {
    char event_dir[64];  // /sys/class/input/eventN
    char name[128];
    char uniq[64];
    unsigned vendor;
    int has_ff_rumble;
    dev_t rdev;
};

/**
 * Which candidate drives the source's rumble. Pure. The source itself when it has FF_RUMBLE; else the
 * only FF candidate sharing its non-empty uniq; else the only FF candidate sharing its name. Returns
 * an index into `all`, or -1 when there is none or more than one would fit: rumbling the wrong pad
 * is worse than not rumbling at all.
 */
int pad_out_pick(const struct pad_candidate *source, const struct pad_candidate *all, int count);

/** Every evdev device in /sys/class/input, up to `max`. Returns how many were read. */
int pad_out_scan(struct pad_candidate *out, int max);
/** pad_out_scan against another sysfs root (host tests). */
int pad_out_scan_root(const char *root, struct pad_candidate *out, int max);

/** Whether a sysfs capability bitmap ("107030000 0", most significant word first) has `bit`. */
int ff_bitmap_has_bit(const char *hex, int bit);

struct pad_out {
    int fd;       // the private node, or -1
    int buzz_id;  // the device's id for the activation buzz effect, or -1
    int cut_percent;  // how much to take off every effect's magnitude; 0 plays them as they come
    // Each returns 0, or a negative errno. upload fills effect->id when it was -1.
    int (*upload)(struct pad_out *o, struct ff_effect *effect);
    int (*play)(struct pad_out *o, int id, int count);
    int (*erase)(struct pad_out *o, int id);
    void (*release)(struct pad_out *o);  // closes whatever backs it; may be NULL
    void *context;
};

/**
 * Find the pad behind the open source node and open it for output. Returns 0, or -1 when no pad
 * with FF_RUMBLE can be tied to the source (the caller then simply has no rumble).
 */
int pad_out_open(struct pad_out *o, int source_fd);

/** Whether `o` is open for output. */
int pad_out_ready(const struct pad_out *o);

/**
 * Play every effect uploaded from now on at `percent` (0 to 100) of its magnitude. Opening a pad puts
 * it back at 100.
 */
void pad_out_set_strength(struct pad_out *o, int percent);

/** Upload `effect` under the device id `real_id` (-1 = new). Returns the device's id, or -1 with errno. */
int pad_out_upload(struct pad_out *o, const struct ff_effect *effect, int real_id);
/** Start (count > 0) or stop (count 0) an uploaded effect. Returns 0, or -1. */
int pad_out_play(struct pad_out *o, int real_id, int count);
/** Remove an uploaded effect. Returns 0, or -1. */
int pad_out_erase(struct pad_out *o, int real_id);

/** One rumble of `duration_ms`. Returns 0, or -1. */
int pad_out_rumble(struct pad_out *o, unsigned short strong, unsigned short weak, unsigned short duration_ms);

/** Drop every effect this side uploaded and close the device. Safe on a pad that never opened. */
void pad_out_close(struct pad_out *o);

#endif  // PAD_OUT_H
