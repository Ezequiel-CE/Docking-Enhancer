/*
 * The rumble sink: a uinput device that only knows how to vibrate.
 *
 * With Settings.System vibrate_input_devices at 1, Android sends the vibrations games ask for to
 * input devices that have force feedback instead of the handheld's own motor. This device is the one
 * it finds. Every effect uploaded to it, played on it or erased from it is replayed onto the external
 * pad through pad_out, with the sink's effect ids mapped to the ones the pad's driver hands out.
 *
 * It declares a single key, KEY_F24, and no buttons or axes: Android then classes it as a keyboard
 * with a vibrator, never as a gamepad, so no game takes it for a controller.
 */
#ifndef RUMBLE_SINK_H
#define RUMBLE_SINK_H

#include <linux/input.h>

#include "pad_out.h"

#define FF_MAP_SIZE 16  // the sink's ff_effects_max: the kernel hands out ids 0..15

// Sink effect id -> the pad's id for the same effect.
struct ff_map {
    int real_id[FF_MAP_SIZE];
};

void ff_map_init(struct ff_map *m);
/** The pad's id for `sink_id`, or -1 when unmapped or out of range. */
int ff_map_get(const struct ff_map *m, int sink_id);
/** Map `sink_id` to `real_id`. Returns 0, or -1 when sink_id is not 0..15. */
int ff_map_set(struct ff_map *m, int sink_id, int real_id);
/** Forget `sink_id`. Out of range is a no-op. */
void ff_map_clear(struct ff_map *m, int sink_id);

struct rumble_sink {
    int fd;  // the uinput device, or -1
    struct ff_map map;
    unsigned char playing[FF_MAP_SIZE];
    struct pad_out *out;
};

/** Create the uinput device. Returns 0, or -1 (nothing left open). */
int rumble_sink_create(struct rumble_sink *sink, struct pad_out *out);

/** Whether the sink exists. */
int rumble_sink_active(const struct rumble_sink *sink);

/**
 * Handle everything the sink has queued (call on POLLIN). Returns 0, or -1 when the device is gone
 * and should be destroyed.
 */
int rumble_sink_handle(struct rumble_sink *sink);

/**
 * The three operations behind rumble_sink_handle, without the uinput protocol around them.
 * upload/erase return what goes back to the kernel as the request's retval: 0 or a negative errno.
 */
int rumble_sink_upload(struct rumble_sink *sink, const struct ff_effect *effect);
int rumble_sink_erase(struct rumble_sink *sink, int sink_id);
void rumble_sink_play(struct rumble_sink *sink, int sink_id, int count);

/** Stop and erase every replicated effect, then destroy the device. Safe on a sink never created. */
void rumble_sink_destroy(struct rumble_sink *sink);

#endif  // RUMBLE_SINK_H
