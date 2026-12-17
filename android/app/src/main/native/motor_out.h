// SPDX-License-Identifier: GPL-2.0-or-later
/*
 * A pad_out for a device driven by motor magnitudes rather than kernel force-feedback effects: a 360
 * pad written over usbfs, or a pad SDL drives. It keeps its own small FF_RUMBLE effect table, sends
 * the magnitudes when an effect plays, and owes a stop when the effect's length runs out, which the
 * mirror loop delivers through motor_out_due/motor_out_tick.
 */
#ifndef MOTOR_OUT_H
#define MOTOR_OUT_H

#include "pad_out.h"

/** Drive the motors. duration_ms is the effect's length (0 = until stopped); 0/0/0 stops them. */
typedef int (*motor_send_fn)(void *ctx, unsigned short strong, unsigned short weak, unsigned short duration_ms);

/**
 * Make `o` a motor output. `ctx` is handed to `send` and, when `ctx_free` is not NULL, freed with it
 * on release. Returns 0, or -1 (nothing to send with, out of memory).
 */
int motor_out_open(struct pad_out *o, motor_send_fn send, void *ctx, void (*ctx_free)(void *));

/** When the playing effect must be stopped (now_ms() clock), or 0 when nothing is timed. */
long long motor_out_due(const struct pad_out *o);

/** Send the stop once it is due. */
void motor_out_tick(struct pad_out *o, long long now);

#endif  // MOTOR_OUT_H
