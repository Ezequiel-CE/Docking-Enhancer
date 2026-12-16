#include "rumble_sink.h"

#include <errno.h>
#include <fcntl.h>
#include <linux/uinput.h>
#include <stdio.h>
#include <string.h>
#include <sys/ioctl.h>
#include <unistd.h>

void ff_map_init(struct ff_map *m) {
    for (int i = 0; i < FF_MAP_SIZE; i++) {
        m->real_id[i] = -1;
    }
}

int ff_map_get(const struct ff_map *m, int sink_id) {
    if (sink_id < 0 || sink_id >= FF_MAP_SIZE) {
        return -1;
    }
    return m->real_id[sink_id];
}

int ff_map_set(struct ff_map *m, int sink_id, int real_id) {
    if (sink_id < 0 || sink_id >= FF_MAP_SIZE) {
        return -1;
    }
    m->real_id[sink_id] = real_id;
    return 0;
}

void ff_map_clear(struct ff_map *m, int sink_id) {
    if (sink_id >= 0 && sink_id < FF_MAP_SIZE) {
        m->real_id[sink_id] = -1;
    }
}

int rumble_sink_create(struct rumble_sink *sink, struct pad_out *out) {
    memset(sink, 0, sizeof(*sink));
    ff_map_init(&sink->map);
    sink->out = out;
    sink->fd = open("/dev/uinput", O_RDWR | O_NONBLOCK | O_CLOEXEC);
    if (sink->fd < 0) {
        fprintf(stderr, "rumble: cannot open /dev/uinput: %s\n", strerror(errno));
        return -1;
    }
    struct uinput_setup setup;
    memset(&setup, 0, sizeof(setup));
    setup.id.bustype = BUS_VIRTUAL;
    setup.id.vendor = 0x1209;
    setup.id.product = 0xde01;
    setup.id.version = 1;
    snprintf(setup.name, sizeof(setup.name), "Docking Enhancer Rumble");
    setup.ff_effects_max = FF_MAP_SIZE;
    if (ioctl(sink->fd, UI_SET_EVBIT, EV_KEY) < 0 || ioctl(sink->fd, UI_SET_KEYBIT, KEY_F24) < 0 ||
        ioctl(sink->fd, UI_SET_EVBIT, EV_FF) < 0 || ioctl(sink->fd, UI_SET_FFBIT, FF_RUMBLE) < 0 ||
        ioctl(sink->fd, UI_DEV_SETUP, &setup) < 0 || ioctl(sink->fd, UI_DEV_CREATE) < 0) {
        fprintf(stderr, "rumble: cannot create the sink: %s\n", strerror(errno));
        close(sink->fd);
        sink->fd = -1;
        return -1;
    }
    fprintf(stderr, "rumble: sink created\n");
    return 0;
}

int rumble_sink_active(const struct rumble_sink *sink) {
    return sink != NULL && sink->fd >= 0;
}

int rumble_sink_upload(struct rumble_sink *sink, const struct ff_effect *effect) {
    if (effect->id < 0 || effect->id >= FF_MAP_SIZE) {
        return -EINVAL;
    }
    int real_id = pad_out_upload(sink->out, effect, ff_map_get(&sink->map, effect->id));
    if (real_id < 0) {
        // Answer the sink with the pad's own reason, so Android sees exactly what a real pad
        // refusing the effect would have told it.
        return errno > 0 ? -errno : -EIO;
    }
    ff_map_set(&sink->map, effect->id, real_id);
    return 0;
}

int rumble_sink_erase(struct rumble_sink *sink, int sink_id) {
    int real_id = ff_map_get(&sink->map, sink_id);
    if (real_id < 0) {
        return -EINVAL;
    }
    pad_out_erase(sink->out, real_id);  // the pad forgetting it on its own is not the sink's problem
    ff_map_clear(&sink->map, sink_id);
    sink->playing[sink_id] = 0;
    return 0;
}

void rumble_sink_play(struct rumble_sink *sink, int sink_id, int count) {
    int real_id = ff_map_get(&sink->map, sink_id);
    if (real_id < 0) {
        return;
    }
    if (pad_out_play(sink->out, real_id, count) == 0) {
        sink->playing[sink_id] = count > 0;
    }
}

int rumble_sink_handle(struct rumble_sink *sink) {
    if (!rumble_sink_active(sink)) {
        return -1;
    }
    for (;;) {
        struct input_event ev;
        ssize_t got = read(sink->fd, &ev, sizeof(ev));
        if (got < 0 && errno == EINTR) {
            continue;
        }
        if (got < 0 && errno == EAGAIN) {
            return 0;
        }
        if (got != (ssize_t)sizeof(ev)) {
            fprintf(stderr, "rumble: sink read failed: %s\n", got < 0 ? strerror(errno) : "short read");
            return -1;
        }
        if (ev.type == EV_UINPUT && ev.code == UI_FF_UPLOAD) {
            struct uinput_ff_upload up;
            memset(&up, 0, sizeof(up));
            up.request_id = (unsigned)ev.value;
            if (ioctl(sink->fd, UI_BEGIN_FF_UPLOAD, &up) < 0) {
                continue;
            }
            up.retval = rumble_sink_upload(sink, &up.effect);
            ioctl(sink->fd, UI_END_FF_UPLOAD, &up);
        } else if (ev.type == EV_UINPUT && ev.code == UI_FF_ERASE) {
            struct uinput_ff_erase er;
            memset(&er, 0, sizeof(er));
            er.request_id = (unsigned)ev.value;
            if (ioctl(sink->fd, UI_BEGIN_FF_ERASE, &er) < 0) {
                continue;
            }
            er.retval = rumble_sink_erase(sink, (int)er.effect_id);
            ioctl(sink->fd, UI_END_FF_ERASE, &er);
        } else if (ev.type == EV_FF) {
            rumble_sink_play(sink, ev.code, ev.value);
        }
    }
}

void rumble_sink_destroy(struct rumble_sink *sink) {
    if (sink == NULL) {
        return;
    }
    for (int i = 0; i < FF_MAP_SIZE; i++) {
        int real_id = ff_map_get(&sink->map, i);
        if (real_id < 0) {
            continue;
        }
        if (sink->playing[i]) {
            pad_out_play(sink->out, real_id, 0);
        }
        pad_out_erase(sink->out, real_id);
        ff_map_clear(&sink->map, i);
        sink->playing[i] = 0;
    }
    if (sink->fd >= 0) {
        ioctl(sink->fd, UI_DEV_DESTROY);
        close(sink->fd);
        fprintf(stderr, "rumble: sink destroyed\n");
    }
    sink->fd = -1;
}
