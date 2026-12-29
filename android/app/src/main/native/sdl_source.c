// SPDX-License-Identifier: GPL-2.0-or-later
/*
 * The SDL thread (see sdl_source.h). Every SDL call happens on it: SDL_Init, the open, the event loop,
 * rumble, the close and SDL_Quit. The rest of the daemon talks to it through three pipes: `ready`
 * (one byte when the open settled), `events` (input_event batches out) and `cmd` (rumble in).
 *
 * Device builds only: the host tests include every other .c and replace `sdl` with a fake.
 */
#include "sdl_source.h"

#include <SDL3/SDL.h>
#include <errno.h>
#include <fcntl.h>
#include <linux/input.h>
#include <poll.h>
#include <pthread.h>
#include <signal.h>
#include <stdatomic.h>
#include <stdio.h>
#include <string.h>
#include <time.h>
#include <unistd.h>

#include "evdev.h"
#include "sdl_map.h"

// sdl_map.h carries SDL's enum values as literals so it can be tested without SDL. Hold it to them.
_Static_assert((int)SDLM_BUTTON_SOUTH == (int)SDL_GAMEPAD_BUTTON_SOUTH, "sdl_map button values");
_Static_assert((int)SDLM_BUTTON_BACK == (int)SDL_GAMEPAD_BUTTON_BACK, "sdl_map button values");
_Static_assert((int)SDLM_BUTTON_GUIDE == (int)SDL_GAMEPAD_BUTTON_GUIDE, "sdl_map button values");
_Static_assert((int)SDLM_BUTTON_RIGHT_SHOULDER == (int)SDL_GAMEPAD_BUTTON_RIGHT_SHOULDER, "sdl_map button values");
_Static_assert((int)SDLM_BUTTON_DPAD_UP == (int)SDL_GAMEPAD_BUTTON_DPAD_UP, "sdl_map button values");
_Static_assert((int)SDLM_BUTTON_DPAD_RIGHT == (int)SDL_GAMEPAD_BUTTON_DPAD_RIGHT, "sdl_map button values");
_Static_assert((int)SDLM_BUTTON_MISC1 == (int)SDL_GAMEPAD_BUTTON_MISC1, "sdl_map button values");
_Static_assert((int)SDLM_BUTTON_RIGHT_PADDLE1 == (int)SDL_GAMEPAD_BUTTON_RIGHT_PADDLE1, "sdl_map button values");
_Static_assert((int)SDLM_BUTTON_LEFT_PADDLE1 == (int)SDL_GAMEPAD_BUTTON_LEFT_PADDLE1, "sdl_map button values");
_Static_assert((int)SDLM_BUTTON_RIGHT_PADDLE2 == (int)SDL_GAMEPAD_BUTTON_RIGHT_PADDLE2, "sdl_map button values");
_Static_assert((int)SDLM_BUTTON_LEFT_PADDLE2 == (int)SDL_GAMEPAD_BUTTON_LEFT_PADDLE2, "sdl_map button values");
_Static_assert((int)SDLM_BUTTON_TOUCHPAD == (int)SDL_GAMEPAD_BUTTON_TOUCHPAD, "sdl_map button values");
_Static_assert((int)SDLM_AXIS_LEFTX == (int)SDL_GAMEPAD_AXIS_LEFTX, "sdl_map axis values");
_Static_assert((int)SDLM_AXIS_RIGHTY == (int)SDL_GAMEPAD_AXIS_RIGHTY, "sdl_map axis values");
_Static_assert((int)SDLM_AXIS_LEFT_TRIGGER == (int)SDL_GAMEPAD_AXIS_LEFT_TRIGGER, "sdl_map axis values");
_Static_assert((int)SDLM_AXIS_RIGHT_TRIGGER == (int)SDL_GAMEPAD_AXIS_RIGHT_TRIGGER, "sdl_map axis values");

// A pipe write of at most PIPE_BUF bytes is atomic, so the loop never reads half a batch.
#define BATCH_MAX 64

// Added by our SDL patch: SDL has listed the device at `path` and none of its drivers takes it.
extern bool HIDAPI_IsPathWithoutDriver(const char *path);
// Also ours: the index-th Xbox pad SDL would drive, had the scan not left it to its kernel driver.
extern bool HIDAPI_GetHeldPad(int index, const char **path, const char **name, SDL_GUID *guid, Uint16 *vendor,
                              Uint16 *product, SDL_GamepadType *type);

struct rumble_cmd {
    unsigned short strong, weak, duration_ms;
};

static struct {
    pthread_t thread;
    int running;              // the thread exists and has not been joined
    volatile int quit;        // set by stop(), read by the thread
    char path[256];
    int index;
    long long deadline_ms;    // now_ms() bound for the open
    int ready_w;              // thread -> start(): one byte, 1 = opened, 0 = failed
    int events_w;             // thread -> loop: input_event batches; closed when the pad goes
    int cmd_r, cmd_w;         // stop()/rumble() -> thread
    atomic_int battery;       // thread -> battery(): battery_pack()ed
    struct sdl_info info;
} st = {.ready_w = -1, .events_w = -1, .cmd_r = -1, .cmd_w = -1, .battery = -1};

static void close_fd(int *fd) {
    if (*fd >= 0) {
        close(*fd);
        *fd = -1;
    }
}

static void log_out(void *userdata, int category, SDL_LogPriority priority, const char *message) {
    (void)userdata;
    (void)category;
    (void)priority;
    fprintf(stderr, "sdl: %s\n", message);
}

static void copy_str(char *out, size_t size, const char *in) {
    snprintf(out, size, "%s", in != NULL ? in : "");
}

// The pad the caller asked for, among the gamepads SDL has now: the `index`-th at `path` (the first
// one with index -1), matched by path alone, so a twin of the same model is never taken. 0 if none.
static SDL_JoystickID find_pad(int *order) {
    int count = 0;
    SDL_JoystickID *ids = SDL_GetGamepads(&count);
    if (ids == NULL) {
        return 0;
    }
    SDL_JoystickID found = 0;
    int seen = 0;
    for (int i = 0; i < count && found == 0; i++) {
        const char *path = SDL_GetGamepadPathForID(ids[i]);
        if (path == NULL || strcmp(path, st.path) != 0) {
            continue;
        }
        if (st.index < 0 || seen == st.index) {
            found = ids[i];
            *order = seen;
        }
        seen++;
    }
    SDL_free(ids);
    return found;
}

// The serial HIDAPI enumerated for a path, read without opening the pad. Spaces and control
// characters become '_': the scan line is tab-separated.
static void hid_serial_for_path(const char *path, char *out, size_t size) {
    out[0] = '\0';
    SDL_hid_device_info *all = SDL_hid_enumerate(0, 0);
    for (SDL_hid_device_info *d = all; d != NULL; d = d->next) {
        if (d->path != NULL && strcmp(d->path, path) == 0 && d->serial_number != NULL) {
            size_t i = 0;
            for (; d->serial_number[i] != 0 && i + 1 < size; i++) {
                wchar_t c = d->serial_number[i];
                out[i] = c > 0x20 && c < 0x7f ? (char)c : '_';
            }
            out[i] = '\0';
            break;
        }
    }
    SDL_hid_free_enumeration(all);
}

static void fill_info(SDL_Gamepad *pad, struct sdl_info *info) {
    memset(info, 0, sizeof(*info));
    SDL_GUIDToString(SDL_GetGamepadGUIDForID(SDL_GetGamepadID(pad)), info->guid, sizeof(info->guid));
    copy_str(info->driver, sizeof(info->driver), SDL_GetGamepadStringForType(SDL_GetGamepadType(pad)));
    if (info->driver[0] == '\0') {
        copy_str(info->driver, sizeof(info->driver), "standard");
    }
    sdl_map_display_name(info->guid, SDL_GetGamepadVendor(pad), info->driver, SDL_GetGamepadName(pad), info->name,
                         sizeof(info->name));
    // The serial the pad enumerates with (its USB serial, or its Bluetooth MAC), as a scan reads it
    // without opening the pad, and as the kernel reported it before SDL: a favourite saved from
    // either list is the same pad in the other. SDL's own serial (read during its handshake) is not.
    const char *path = SDL_GetGamepadPath(pad);
    if (path != NULL) {
        hid_serial_for_path(path, info->serial, sizeof(info->serial));
    }
    info->vendor = SDL_GetGamepadVendor(pad);
    info->product = SDL_GetGamepadProduct(pad);
    info->can_rumble = SDL_GetBooleanProperty(SDL_GetGamepadProperties(pad),
                                              SDL_PROP_GAMEPAD_CAP_RUMBLE_BOOLEAN, false);
    info->has_touchpad = SDL_GetNumGamepadTouchpads(pad) > 0;
    for (int button = 0; button <= SDL_GAMEPAD_BUTTON_TOUCHPAD; button++) {
        if (SDL_GamepadHasButton(pad, (SDL_GamepadButton)button)) {
            info->buttons |= 1u << button;
        }
    }
}

static void signal_ready(char ok) {
    if (st.ready_w >= 0) {
        ssize_t ignored = write(st.ready_w, &ok, 1);
        (void)ignored;
        close_fd(&st.ready_w);
    }
}

// Write one batch, ended by SYN_REPORT. A failed write means the loop is gone: nothing to do about it.
static void flush(struct input_event *batch, int *count) {
    if (*count == 0 || st.events_w < 0) {
        *count = 0;
        return;
    }
    memset(&batch[*count], 0, sizeof(batch[0]));
    batch[*count].type = EV_SYN;
    batch[*count].code = SYN_REPORT;
    size_t bytes = sizeof(batch[0]) * (size_t)(*count + 1);
    ssize_t ignored = write(st.events_w, batch, bytes);
    (void)ignored;
    *count = 0;
}

// 1 when the pad was asked to rumble or to stop.
static int drain_commands(SDL_Gamepad *pad) {
    struct rumble_cmd cmd;
    int any = 0;
    while (read(st.cmd_r, &cmd, sizeof(cmd)) == (ssize_t)sizeof(cmd)) {
        any = 1;
        if (pad != NULL && !SDL_RumbleGamepad(pad, cmd.strong, cmd.weak, cmd.duration_ms)) {
            fprintf(stderr, "sdl: rumble %u/%u for %u ms failed: %s\n", cmd.strong, cmd.weak, cmd.duration_ms,
                    SDL_GetError());
        }
    }
    return any;
}

// SDL sends a Switch pad one rumble packet every 30 ms at most and keeps a stop that comes sooner for
// a later update. Closing drops it, and the pad would go on shaking with nobody left to stop it.
static void end_rumble(SDL_Gamepad *pad) {
    SDL_RumbleGamepad(pad, 0, 0, 0);
    long long until = now_ms() + 50;
    while (now_ms() < until) {
        SDL_UpdateGamepads();
        SDL_Delay(5);
    }
}

static struct battery read_battery(SDL_Gamepad *pad) {
    int percent = -1;
    SDL_PowerState state = SDL_GetGamepadPowerInfo(pad, &percent);
    int charging = state == SDL_POWERSTATE_CHARGING || state == SDL_POWERSTATE_CHARGED;
    if ((!charging && state != SDL_POWERSTATE_ON_BATTERY) || percent < 0) {
        return (struct battery){-1, 0};
    }
    return (struct battery){percent > 100 ? 100 : percent, charging};
}

static void set_hints(void) {
    SDL_SetLogOutputFunction(log_out, NULL);
    SDL_SetHint(SDL_HINT_NO_SIGNAL_HANDLERS, "1");
    SDL_SetHint(SDL_HINT_JOYSTICK_HIDAPI, "1");
    // Xbox pads over USB are not HID: SDL reaches them through libusb, off by default on Linux.
    SDL_SetHint(SDL_HINT_HIDAPI_LIBUSB, "1");
    SDL_SetHint(SDL_HINT_HIDAPI_LIBUSB_WHITELIST, "0");
    SDL_SetHint(SDL_HINT_JOYSTICK_ALLOW_BACKGROUND_EVENTS, "1");
    SDL_SetHint(SDL_HINT_JOYSTICK_HIDAPI_XBOX, "1");
}

static void *thread_main(void *unused) {
    (void)unused;
    set_hints();
    // Our SDL patch: HIDAPI enumerates this one device and nothing else. Without it SDL opens every
    // pad it can reach, and a pad opened through libusb loses its kernel driver for the whole run,
    // so mirroring one pad would take every other USB pad away from Android.
    SDL_SetHint("SDL_HIDAPI_ONLY_PATH", st.path);
    if (!SDL_Init(SDL_INIT_GAMEPAD)) {
        fprintf(stderr, "sdl: init failed: %s\n", SDL_GetError());
        signal_ready(0);
        return NULL;
    }

    // The HIDAPI drivers finish their handshakes over the first event pumps: keep pumping until the
    // pad shows up, the bound runs out, or stop() is called.
    SDL_Gamepad *pad = NULL;
    SDL_JoystickID id = 0;
    int order = 0;
    while (!st.quit && now_ms() < st.deadline_ms) {
        SDL_PumpEvents();
        id = find_pad(&order);
        if (id != 0) {
            pad = SDL_OpenGamepad(id);
            if (pad == NULL) {
                fprintf(stderr, "sdl: open failed: %s\n", SDL_GetError());
            }
            break;
        }
        // SDL never offers a device to its drivers again, so waiting out the bound would only keep a
        // plain HID pad dead for its first seconds: the kernel can have it now.
        if (HIDAPI_IsPathWithoutDriver(st.path)) {
            break;
        }
        SDL_Delay(20);
    }
    if (pad == NULL) {
        if (id == 0) {
            fprintf(stderr, "sdl: no HIDAPI pad at %s\n", st.path);
        }
        SDL_Quit();
        signal_ready(0);
        return NULL;
    }
    fill_info(pad, &st.info);
    st.info.n = order;
    signal_ready(1);

    struct sdl_map_state map;
    sdl_map_init(&map);
    sdl_map_set_quirks(&map, sdl_map_quirks_for_guid(st.info.guid));
    struct input_event batch[BATCH_MAX + 1];
    int count = 0;
    int rumbled = 0;
    long long last_input = now_ms();
    struct battery_pace pace;
    battery_pace_init(&pace);
    long long battery_due = 0;
    while (!st.quit) {
        if (pad != NULL && now_ms() >= battery_due) {
            struct battery level = read_battery(pad);
            atomic_store(&st.battery, battery_pack(level));
            battery_due = now_ms() + battery_pace_next(&pace, level);
        }
        // SDL's own wait polls every millisecond while a pad is open, whatever the pad does. Pumped
        // here instead, on a cadence that slows down once the pad goes quiet; a rumble request
        // still wakes the thread at once.
        struct pollfd cmd = {.fd = st.cmd_r, .events = POLLIN};
        poll(&cmd, 1, sdl_pump_interval_ms(now_ms() - last_input));
        SDL_Event e;
        int have = SDL_PollEvent(&e);
        while (have) {
            struct input_event *slot = &batch[count];
            int room = BATCH_MAX - count;
            switch (e.type) {
            case SDL_EVENT_GAMEPAD_BUTTON_DOWN:
            case SDL_EVENT_GAMEPAD_BUTTON_UP:
                if (e.gbutton.which == id) {
                    last_input = now_ms();
                    count += sdl_map_button(&map, e.gbutton.button, e.gbutton.down, slot, room);
                }
                break;
            case SDL_EVENT_GAMEPAD_AXIS_MOTION:
                if (e.gaxis.which == id) {
                    last_input = now_ms();
                    count += sdl_map_axis(e.gaxis.axis, e.gaxis.value, slot, room);
                }
                break;
            case SDL_EVENT_GAMEPAD_TOUCHPAD_DOWN:
            case SDL_EVENT_GAMEPAD_TOUCHPAD_MOTION:
            case SDL_EVENT_GAMEPAD_TOUCHPAD_UP:
                if (e.gtouchpad.which == id && e.gtouchpad.touchpad == 0) {
                    last_input = now_ms();
                    count += sdl_map_pad_touch(&map, e.gtouchpad.finger,
                                           e.type == SDL_EVENT_GAMEPAD_TOUCHPAD_DOWN ? SDLM_TOUCH_DOWN
                                           : e.type == SDL_EVENT_GAMEPAD_TOUCHPAD_UP ? SDLM_TOUCH_UP
                                                                                     : SDLM_TOUCH_MOVE,
                                           e.gtouchpad.x, e.gtouchpad.y, slot, room);
                }
                break;
            case SDL_EVENT_GAMEPAD_REMOVED:
                if (e.gdevice.which == id && pad != NULL) {
                    // EOF on the pipe: the loop ends the run the way a dead evdev node does.
                    flush(batch, &count);
                    close_fd(&st.events_w);
                    SDL_CloseGamepad(pad);
                    pad = NULL;
                }
                break;
            default:
                break;
            }
            // Room for the largest thing one event becomes, so a touch is never cut in half.
            if (count > BATCH_MAX - SDLM_TOUCH_EVENTS) {
                flush(batch, &count);
            }
            have = SDL_PollEvent(&e);
        }
        flush(batch, &count);
        rumbled |= drain_commands(pad);
    }

    if (pad != NULL) {
        if (rumbled) {
            end_rumble(pad);
        }
        SDL_CloseGamepad(pad);  // a libusb pad gets its kernel driver back here
    }
    SDL_Quit();
    close_fd(&st.events_w);
    return NULL;
}

static void sdl_stop(void) {
    if (st.running) {
        st.quit = 1;
        pthread_join(st.thread, NULL);
        st.running = 0;
    }
    close_fd(&st.ready_w);
    close_fd(&st.events_w);
    close_fd(&st.cmd_r);
    close_fd(&st.cmd_w);
}

static int sdl_start(const char *path, int index, int timeout_ms, struct sdl_info *info) {
    sdl_stop();
    int ready[2], events[2], cmd[2];
    if (pipe2(ready, O_CLOEXEC) != 0) {
        return -1;
    }
    if (pipe2(events, O_CLOEXEC) != 0) {
        close(ready[0]);
        close(ready[1]);
        return -1;
    }
    if (pipe2(cmd, O_CLOEXEC | O_NONBLOCK) != 0) {
        close(ready[0]);
        close(ready[1]);
        close(events[0]);
        close(events[1]);
        return -1;
    }
    copy_str(st.path, sizeof(st.path), path);
    st.index = index;
    st.quit = 0;
    atomic_store(&st.battery, -1);
    st.ready_w = ready[1];
    st.events_w = events[1];
    st.cmd_r = cmd[0];
    st.cmd_w = cmd[1];
    st.deadline_ms = now_ms() + timeout_ms;
    // The thread takes no signals: TERM must interrupt the main loop's poll, not land here, and a
    // write to a pipe whose reader is gone must fail with EPIPE instead of killing the daemon before
    // it has put the hidden nodes back. It inherits this mask; the caller's is restored at once.
    sigset_t all, saved;
    sigfillset(&all);
    pthread_sigmask(SIG_SETMASK, &all, &saved);
    int created = pthread_create(&st.thread, NULL, thread_main, NULL);
    pthread_sigmask(SIG_SETMASK, &saved, NULL);
    if (created != 0) {
        close(ready[0]);
        close(events[0]);
        st.ready_w = st.events_w = -1;
        close(ready[1]);
        close(events[1]);
        close_fd(&st.cmd_r);
        close_fd(&st.cmd_w);
        return -1;
    }
    st.running = 1;

    // The thread bounds its own search; the extra second covers SDL_Init itself.
    struct pollfd p = {.fd = ready[0], .events = POLLIN};
    char ok = 0;
    int polled;
    // A signal (the app's TERM) must not restart the whole wait: only what is left of it.
    struct timespec start;
    clock_gettime(CLOCK_MONOTONIC, &start);
    int left = timeout_ms + 1000;
    do {
        polled = poll(&p, 1, left);
        struct timespec now;
        clock_gettime(CLOCK_MONOTONIC, &now);
        long spent = (now.tv_sec - start.tv_sec) * 1000L + (now.tv_nsec - start.tv_nsec) / 1000000L;
        left = spent >= timeout_ms + 1000 ? 0 : timeout_ms + 1000 - (int)spent;
    } while (polled < 0 && errno == EINTR && left > 0);
    if (polled != 1 || read(ready[0], &ok, 1) != 1 || ok != 1) {
        close(ready[0]);
        close(events[0]);
        sdl_stop();
        return -1;
    }
    close(ready[0]);
    *info = st.info;
    return events[0];
}

static int sdl_rumble(unsigned short strong, unsigned short weak, unsigned short duration_ms) {
    if (!st.running || st.cmd_w < 0) {
        return -1;
    }
    struct rumble_cmd cmd = {strong, weak, duration_ms};
    return write(st.cmd_w, &cmd, sizeof(cmd)) == (ssize_t)sizeof(cmd) ? 0 : -1;
}

static struct battery sdl_battery(void) {
    return battery_unpack(atomic_load(&st.battery));
}

#define SCAN_MAX 16

// Every pad these drivers handle has motors; the mirror learns the truth when it opens the pad.
static int type_can_rumble(SDL_GamepadType type) {
    return type != SDL_GAMEPAD_TYPE_UNKNOWN && type != SDL_GAMEPAD_TYPE_STANDARD;
}

static void emit_scanned(const char *path, int n, SDL_GamepadType type, SDL_GUID guid, Uint16 vendor, Uint16 product,
                         const char *name, sdl_scan_emit emit, void *ctx) {
    struct sdl_info info;
    memset(&info, 0, sizeof(info));
    SDL_GUIDToString(guid, info.guid, sizeof(info.guid));
    copy_str(info.driver, sizeof(info.driver), SDL_GetGamepadStringForType(type));
    if (info.driver[0] == '\0') {
        copy_str(info.driver, sizeof(info.driver), "standard");
    }
    info.vendor = vendor;
    info.product = product;
    sdl_map_display_name(info.guid, info.vendor, info.driver, name, info.name, sizeof(info.name));
    hid_serial_for_path(path, info.serial, sizeof(info.serial));
    info.can_rumble = type_can_rumble(type);
    info.n = n;
    emit(&info, path, n, ctx);
}

static int sdl_scan(int settle_ms, const char *skip, sdl_scan_emit emit, void *ctx) {
    if (st.running) {
        return -1;
    }
    set_hints();
    // Our SDL patch's hints. A scan lists everything, except the pad the running mirror reads, and
    // opens no USB pad its kernel driver holds.
    SDL_SetHint("SDL_HIDAPI_ONLY_PATH", "");
    SDL_SetHint("SDL_HIDAPI_SKIP_PATH", skip != NULL ? skip : "");
    SDL_SetHint("SDL_HIDAPI_LIBUSB_KEEP_DRIVERS", "1");
    if (!SDL_Init(SDL_INIT_GAMEPAD)) {
        fprintf(stderr, "sdl: init failed: %s\n", SDL_GetError());
        return -1;
    }
    // The HIDAPI drivers finish their handshakes over the first event pumps.
    long long until = now_ms() + settle_ms;
    while (now_ms() < until) {
        SDL_PumpEvents();
        SDL_Delay(20);
    }
    int count = 0;
    SDL_JoystickID *ids = SDL_GetGamepads(&count);
    char seen[SCAN_MAX][256];
    int seen_count[SCAN_MAX];
    int paths = 0;
    for (int i = 0; ids != NULL && i < count; i++) {
        const char *path = SDL_GetGamepadPathForID(ids[i]);
        if (path == NULL) {
            continue;
        }
        int slot = 0;
        while (slot < paths && strcmp(seen[slot], path) != 0) {
            slot++;
        }
        if (slot == paths) {
            if (paths == SCAN_MAX) {
                continue;
            }
            copy_str(seen[slot], sizeof(seen[slot]), path);
            seen_count[slot] = 0;
            paths++;
        }
        int n = seen_count[slot]++;

        // Listed without opening: opening a pad runs its driver's setup (report mode, lights, player
        // LED), and a pad Android is using directly must come out of a scan the way it went in.
        emit_scanned(path, n, SDL_GetGamepadTypeForID(ids[i]), SDL_GetGamepadGUIDForID(ids[i]),
                     SDL_GetGamepadVendorForID(ids[i]), SDL_GetGamepadProductForID(ids[i]),
                     SDL_GetGamepadNameForID(ids[i]), emit, ctx);
    }
    SDL_free(ids);
    // The USB Xbox pads left to their kernel driver never became gamepads, but the mirror can take
    // them: listed under the very source and guid it reports once it has, so its start changes nothing.
    const char *path, *name;
    SDL_GUID guid;
    Uint16 vendor, product;
    SDL_GamepadType type;
    for (int i = 0; HIDAPI_GetHeldPad(i, &path, &name, &guid, &vendor, &product, &type); i++) {
        emit_scanned(path, 0, type, guid, vendor, product, name, emit, ctx);
    }
    SDL_Quit();
    return 0;
}

static const struct sdl_ops real_ops = {sdl_start, sdl_rumble, sdl_stop, sdl_scan, sdl_battery};
const struct sdl_ops *sdl = &real_ops;
