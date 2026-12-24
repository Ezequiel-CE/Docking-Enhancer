// SPDX-License-Identifier: GPL-2.0-or-later
#include "motor_out.h"

#include <errno.h>
#include <stdlib.h>
#include <string.h>

#include "evdev.h"

#define MOTOR_EFFECTS 16

struct motor_out {
    motor_send_fn send;
    void *ctx;
    void (*ctx_free)(void *);
    struct ff_effect effects[MOTOR_EFFECTS];
    unsigned char used[MOTOR_EFFECTS];
    int playing;           // the effect the motors are running or about to, or -1
    long long start_at_ms; // when its delay ends, 0 = already running
    long long stop_at_ms;  // when it ends on its own, 0 = not timed
};

static int motor_upload(struct pad_out *o, struct ff_effect *effect) {
    struct motor_out *m = o->context;
    if (effect->type != FF_RUMBLE) {
        return -EINVAL;
    }
    int id = effect->id;
    if (id < 0) {
        for (id = 0; id < MOTOR_EFFECTS && m->used[id]; id++) {
        }
        if (id == MOTOR_EFFECTS) {
            return -ENOSPC;
        }
    } else if (id >= MOTOR_EFFECTS || !m->used[id]) {
        return -EINVAL;
    }
    effect->id = (short)id;
    m->effects[id] = *effect;
    m->used[id] = 1;
    return 0;
}

static int motor_stop(struct motor_out *m) {
    m->playing = -1;
    m->start_at_ms = 0;
    m->stop_at_ms = 0;
    return m->send(m->ctx, 0, 0, 0) == 0 ? 0 : -EIO;
}

// Runs the motors for m->playing, whose delay is over. A length of 0 plays until stopped, as in
// ff-memless.
static int motor_start(struct motor_out *m, long long now) {
    const struct ff_effect *e = &m->effects[m->playing];
    m->start_at_ms = 0;
    m->stop_at_ms = e->replay.length > 0 ? now + e->replay.length : 0;
    if (m->send(m->ctx, e->u.rumble.strong_magnitude, e->u.rumble.weak_magnitude, e->replay.length) != 0) {
        m->playing = -1;
        m->stop_at_ms = 0;
        return -EIO;
    }
    return 0;
}

static int motor_play(struct pad_out *o, int id, int count) {
    struct motor_out *m = o->context;
    if (id < 0 || id >= MOTOR_EFFECTS || !m->used[id]) {
        return -EINVAL;
    }
    if (count <= 0) {
        return m->playing == id || m->playing < 0 ? motor_stop(m) : 0;
    }
    const long long now = now_ms();
    const int delay = m->effects[id].replay.delay;
    if (delay > 0) {
        if (m->playing >= 0 && m->start_at_ms == 0) {
            motor_stop(m);  // one pair of motors: the effect on them ends where this one takes over
        }
        m->playing = id;
        m->start_at_ms = now + delay;
        m->stop_at_ms = 0;
        return 0;
    }
    m->playing = id;
    return motor_start(m, now);
}

static int motor_erase(struct pad_out *o, int id) {
    struct motor_out *m = o->context;
    if (id < 0 || id >= MOTOR_EFFECTS || !m->used[id]) {
        return -EINVAL;
    }
    if (m->playing == id) {
        motor_stop(m);
    }
    m->used[id] = 0;
    return 0;
}

static void motor_release(struct pad_out *o) {
    struct motor_out *m = o->context;
    if (m != NULL) {
        if (m->playing >= 0) {
            motor_stop(m);
        }
        if (m->ctx_free != NULL) {
            m->ctx_free(m->ctx);
        }
        free(m);
    }
    o->context = NULL;
    o->fd = -1;
}

int motor_out_open(struct pad_out *o, motor_send_fn send, void *ctx, void (*ctx_free)(void *)) {
    memset(o, 0, sizeof(*o));
    o->fd = -1;
    o->buzz_id = -1;
    if (send == NULL) {
        return -1;
    }
    struct motor_out *m = calloc(1, sizeof(*m));
    if (m == NULL) {
        return -1;
    }
    m->send = send;
    m->ctx = ctx;
    m->ctx_free = ctx_free;
    m->playing = -1;
    o->context = m;
    o->upload = motor_upload;
    o->play = motor_play;
    o->erase = motor_erase;
    o->release = motor_release;
    return 0;
}

long long motor_out_due(const struct pad_out *o) {
    const struct motor_out *m = o != NULL && o->release == motor_release ? o->context : NULL;
    if (m == NULL || m->playing < 0) {
        return 0;
    }
    return m->start_at_ms != 0 ? m->start_at_ms : m->stop_at_ms;
}

void motor_out_tick(struct pad_out *o, long long now) {
    struct motor_out *m = o != NULL && o->release == motor_release ? o->context : NULL;
    if (m == NULL || m->playing < 0) {
        return;
    }
    if (m->start_at_ms != 0) {
        if (now >= m->start_at_ms) {
            motor_start(m, now);
        }
    } else if (m->stop_at_ms != 0 && now >= m->stop_at_ms) {
        motor_stop(m);
    }
}
