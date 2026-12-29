/*
 * Random runs against the daemon's own code, for the bugs nobody thought to write a test for. Built like
 * daemon_test.c, with the address and undefined-behaviour checkers on, over a clock the test moves.
 *
 *   play     a pad is played at random while options, tables, the menu, captures and mouse mode change under
 *            it, and the kernel drops events. When every control is let go and every mode is over, the game
 *            must see what a daemon that did nothing else would show it: nothing pressed, no axis off.
 *   inputs   the bytes other programs write (config, control fifo, state files, HID descriptors and
 *            reports, sysfs text) mutated at random: no crash, and never a value out of its range.
 *
 * Every case comes from a number, printed on failure: `fuzz_test play 1234 1` runs that one again.
 */
#define main input_mirror_main
#include "../../main/native/input_mirror.c"
#undef main
#include "../../main/native/battery.c"
#include "../../main/native/capture.c"
#include "../../main/native/combos.c"
#include "../../main/native/config.c"
#define now_ms clock_now_ms
#include "../../main/native/evdev.c"
#undef now_ms
#include "../../main/native/gamesir.c"
#include "../../main/native/hide_nodes.c"
#include "../../main/native/mapping.c"
#include "../../main/native/motor_out.c"
#include "../../main/native/mouse.c"
#include "../../main/native/pad_out.c"
#include "../../main/native/quick_menu.c"
#include "../../main/native/rumble_sink.c"
#include "../../main/native/sdl_map.c"
#include "../../main/native/sdl_resolve.c"
#include "../../main/native/sdl_scan.c"
#include "../../main/native/touchpad.c"
#include "../../main/native/usb_state.c"
#include "../../main/native/vibrate_setting.c"

#include <limits.h>

static long long fake_now = 1000;
long long now_ms(void) { return fake_now; }

static int no_start(const char *path, int index, int timeout_ms, struct sdl_info *info) {
    (void)path; (void)index; (void)timeout_ms; (void)info;
    return -1;
}
static int no_rumble(unsigned short strong, unsigned short weak, unsigned short duration_ms) {
    (void)strong; (void)weak; (void)duration_ms;
    return 0;
}
static void no_stop(void) {}
static int no_scan(int settle_ms, const char *skip, sdl_scan_emit emit, void *ctx) {
    (void)settle_ms; (void)skip; (void)emit; (void)ctx;
    return 0;
}
static struct battery no_battery(void) { return (struct battery){-1, 0}; }
static const struct sdl_ops no_sdl = {no_start, no_rumble, no_stop, no_scan, no_battery};
const struct sdl_ops *sdl = &no_sdl;

// ---- chance ----------------------------------------------------------------------------------------

static unsigned long long dice;
static void seed(unsigned n) { dice = 0x9e3779b97f4a7c15ull ^ ((unsigned long long)n * 0xbf58476d1ce4e5b9ull); }
static unsigned roll(unsigned sides) {
    dice ^= dice << 13;
    dice ^= dice >> 7;
    dice ^= dice << 17;
    return (unsigned)((dice >> 16) % sides);
}
#define PICK(list) ((list)[roll(sizeof(list) / sizeof((list)[0]))])

static int verbose = 0;
#define SAY(...) do { if (verbose) fprintf(stderr, __VA_ARGS__); } while (0)

// ---- play ------------------------------------------------------------------------------------------

static const unsigned short KEYS[] = {BTN_SOUTH, BTN_EAST, BTN_NORTH, BTN_WEST, 0x136, BTN_TR, BTN_SELECT, BTN_START,
                                      BTN_MODE, 0x13d, BTN_THUMBR, 0x220, 0x223, KEY_BACK, KEY_HOMEPAGE, 0x2c4,
                                      0x2c6, SDLM_CODE_TOUCHPAD};
static const unsigned short AXES[] = {ABS_X, ABS_Y, ABS_Z, ABS_RZ, ABS_RX, ABS_RY, ABS_GAS, ABS_BRAKE, ABS_HAT0X, ABS_HAT0Y};

// What a reader of a device node knows: what is down and where each axis is.
struct seen {
    int fd;
    const struct axis_range *has;  // the axes the node declares; the kernel drops an event for any other
    unsigned char keys[KEY_CNT];
    int axes[ABS_CNT];
};
static struct seen game, pointer;

static void watch(struct seen *who) {
    struct input_event ev[64];
    ssize_t got;
    while (who->fd >= 0 && (got = read(who->fd, ev, sizeof(ev))) > 0) {
        for (size_t i = 0; i < (size_t)got / sizeof(ev[0]); i++) {
            if (ev[i].type != EV_SYN) SAY("    %s %u:%x %d\n", who == &game ? "game" : "pointer", ev[i].type, ev[i].code, ev[i].value);
            if (ev[i].type == EV_KEY && ev[i].code < KEY_CNT) who->keys[ev[i].code] = ev[i].value != 0;
            if (ev[i].type == EV_ABS && ev[i].code < ABS_CNT && who->has != NULL && who->has[ev[i].code].present) who->axes[ev[i].code] = ev[i].value;
        }
    }
}

static int open_seen(struct seen *who) {
    int fds[2];
    if (who->fd >= 0) close(who->fd);
    if (pipe2(fds, O_NONBLOCK) != 0) { perror("pipe"); exit(2); }
    memset(who, 0, sizeof(*who));
    who->fd = fds[0];
    return fds[1];
}

// A pointer made again starts with nothing down: Android lets go of a device that leaves.
static int pointer_made(void) { return open_seen(&pointer); }

static int commands = 0;
static void count_command(const char *command) { (void)command; commands++; }

// The pad as the kernel holds it: it reports only what changes.
static unsigned char pad_keys[KEY_CNT];
static int pad_axes[ABS_CNT];
static int ask_pad(int fd, const struct axis_range *axes, unsigned char *down, int *values) {
    (void)fd;
    if (roll(8) == 0) return -1;
    memcpy(down, pad_keys, sizeof(pad_keys));
    for (int i = 0; i < ABS_CNT; i++) if (axes[i].present) values[i] = pad_axes[i];
    return 0;
}

static struct axis_range random_range(int code, int lies) {
    static const struct axis_range honest[] = {{1, -32768, 32767, 0}, {1, 0, 255, 128}, {1, 0, 1023, 0}, {1, 0, 255, 0}};
    static const struct axis_range lying[] = {{1, INT_MIN, INT_MAX, 0}, {1, INT_MIN, INT_MAX, INT_MIN}, {1, 0, INT_MAX, 0},
                                              {1, INT_MIN, 0, 0}, {1, INT_MAX - 1, INT_MAX, INT_MAX}, {1, 0, 1, 0}};
    if (code >= ABS_HAT0X && code <= ABS_HAT3Y) return (struct axis_range){1, -1, 1, 0};
    if (lies && roll(2) == 0) return PICK(lying);
    return PICK(honest);
}

static void start_state(struct mirror_state *s, const struct axis_range *source, const struct axis_range *target) {
    init_state(s);
    s->capture.first_axis = -1;
    s->has_touchpad = 1;
    s->target_fd = open_seen(&game);
    game.has = target;
    memcpy(s->source_axes, source, sizeof(s->source_axes));
    memcpy(s->target_axes, target, sizeof(s->target_axes));
    mouse_bind_axis_ranges(&s->mouse, source);
    for (int code = 0; code < ABS_CNT; code++) {
        s->abs_neutral[code] = source[code].rest;
        s->abs_last[code] = game.axes[code] = target[code].rest;
    }
    s->running = 1;
}

static struct binding random_binding(void) {
    struct binding b = {0};
    b.source_kind = (unsigned char)roll(3);
    b.source_code = b.source_kind == BIND_KEY ? PICK(KEYS) : PICK(AXES);
    b.source_dir = b.source_kind == BIND_KEY ? 0 : roll(2) ? 1 : -1;
    if (b.source_kind == BIND_KEY && roll(4) == 0) {
        b.target_kind = roll(2) ? BIND_NONE : BIND_SHORTCUT;
        b.target_code = b.target_kind == BIND_SHORTCUT ? (unsigned short)(1 + roll(SHORTCUT_COUNT - 1)) : 0;
        return b;
    }
    b.target_kind = (unsigned char)roll(3);
    b.target_code = b.target_kind == BIND_KEY ? PICK(KEYS) : PICK(AXES);
    b.target_dir = b.target_kind == BIND_KEY ? 0 : roll(2) ? 1 : -1;
    return b;
}

// A table as the app writes one: a control is named once, whole or by its halves.
static void random_config(const struct mirror_state *s, struct config *next) {
    running_config(s, next);
    next->generation++;
    if (roll(2)) next->virtual_mouse = (int)roll(2);
    if (roll(2)) next->touchpad_mouse = (int)roll(2);
    if (roll(2)) next->quick_menu = (int)roll(2);
    if (roll(2)) next->home_as_back = (int)roll(2);
    if (roll(2)) next->combo_hold_kill_app = (int)roll(2);
    if (roll(4) == 0) next->menu_trigger = (struct trigger){2, {BTN_SELECT, PICK(KEYS)}};
    if (roll(4) == 0) next->back_trigger = roll(2) ? TRIGGER_DEFAULT_BACK : (struct trigger){2, {BTN_SELECT, BTN_EAST}};
    if (roll(2)) {
        memcpy(next->bindings, s->mapping.entries, sizeof(next->bindings));
        next->binding_count = s->mapping.count;
        return;
    }
    int count = (int)roll(8);
    for (int i = 0; i < count; i++) {
        struct binding b = random_binding();
        int taken = 0;
        for (int j = 0; j < next->binding_count; j++) {
            const struct binding *o = &next->bindings[j];
            taken |= (o->source_kind == BIND_KEY) == (b.source_kind == BIND_KEY) && o->source_code == b.source_code &&
                     !(o->source_kind == BIND_HALF && b.source_kind == BIND_HALF && o->source_dir != b.source_dir);
        }
        if (!taken) next->bindings[next->binding_count++] = b;
    }
}

static void report(struct mirror_state *s, struct input_event *ev, int count) {
    ev[count++] = (struct input_event){.type = EV_SYN, .code = SYN_REPORT};
    if (process_events(s, ev, (size_t)count) != 0) { fprintf(stderr, "the target could not be written\n"); exit(1); }
}

static void set_key(struct mirror_state *s, unsigned short code, int down) {
    if (pad_keys[code] == down) return;
    pad_keys[code] = (unsigned char)down;
    SAY("key %x %d\n", code, down);
    struct input_event ev[2] = {{.type = EV_KEY, .code = code, .value = down}};
    report(s, ev, 1);
}

static void set_axis(struct mirror_state *s, unsigned short code, int value) {
    if (!s->source_axes[code].present || pad_axes[code] == value) return;
    pad_axes[code] = value;
    SAY("axis %x %d\n", code, value);
    struct input_event ev[2] = {{.type = EV_ABS, .code = code, .value = value}};
    report(s, ev, 1);
}

static int random_position(const struct axis_range *r) {
    switch (roll(4)) {
        case 0: return r->minimum;
        case 1: return r->maximum;
        case 2: return r->rest;
        default: return (int)(r->minimum + (long long)(((unsigned long long)roll(1u << 31) * 2 + 1) %
                                                       (unsigned long long)((long long)r->maximum - r->minimum + 1)));
    }
}

// One pass of the loop in main(), without the poll.
static void pass(struct mirror_state *s) {
    (void)compute_loop_timeout(s);
    if (capture_expired(&s->capture, now_ms())) {
        capture_end(&s->capture);
        reset_combos(s);
    }
    if (monitor_expired(&s->capture, now_ms())) monitor_end(&s->capture);
    if (s->mouse.mode && !s->menu.open) mouse_emit_frame(&s->mouse);
    maybe_toggle_mouse_mode(s);
    maybe_fire_kill_combo(s);
    maybe_fire_close_shortcut(s);
    maybe_toggle_menu(s);
    finish_menu_tap(s);
    if (quick_menu_expired(&s->menu, now_ms())) close_menu(s, 1);
}

static void play_step(struct mirror_state *s) {
    static const enum control_command orders[] = {CONTROL_CAPTURE_BUTTON, CONTROL_CAPTURE_STICK, CONTROL_CAPTURE_CHORD,
                                                  CONTROL_CAPTURE_OFF, CONTROL_MONITOR_ON, CONTROL_MONITOR_OFF,
                                                  CONTROL_RUMBLE_TEST, CONTROL_MENU_KEEP, CONTROL_MENU_CLOSE};
    static const int waits[] = {1, 12, 60, 300, 550, 900, 3100};
    unsigned what = roll(100);
    if (what < 45) {
        unsigned short code = PICK(KEYS);
        set_key(s, code, !pad_keys[code]);
    } else if (what < 65) {
        unsigned short code = PICK(AXES);
        if (s->source_axes[code].present) set_axis(s, code, random_position(&s->source_axes[code]));
    } else if (what < 68) {
        // The two of a combo, together.
        set_key(s, BTN_SELECT, 1);
        set_key(s, roll(2) ? BTN_THUMBR : BTN_TR, 1);
        fake_now += 550;
    } else if (what < 86) {
        fake_now += PICK(waits);
    } else if (what < 91) {
        enum control_command order = PICK(orders);
        SAY("order %d\n", order);
        run_control(s, order, NULL);
    } else if (what < 96) {
        struct config next;
        random_config(s, &next);
        SAY("config mouse %d touch %d menu %d rows %d\n", next.virtual_mouse, next.touchpad_mouse, next.quick_menu, next.binding_count);
        for (int i = 0; i < next.binding_count; i++) {
            const struct binding *b = &next.bindings[i];
            SAY("  %d %x %d -> %d %x %d\n", b->source_kind, b->source_code, b->source_dir, b->target_kind, b->target_code, b->target_dir);
        }
        apply_config(s, &next);
    } else if (what < 98) {
        // The daemon was too slow: these changes never reach it, only the news that some were lost.
        for (int i = 0; i < 3; i++) {
            unsigned short code = PICK(KEYS);
            pad_keys[code] = !pad_keys[code];
        }
        unsigned short axis = PICK(AXES);
        if (s->source_axes[axis].present) pad_axes[axis] = random_position(&s->source_axes[axis]);
        SAY("dropped\n");
        struct input_event ev[2] = {{.type = EV_SYN, .code = SYN_DROPPED}};
        report(s, ev, 1);
    } else {
        unsigned short code = PICK(KEYS);
        if (pad_keys[code]) {
            struct input_event ev[2] = {{.type = EV_KEY, .code = code, .value = 2}};
            report(s, ev, 1);
        }
    }
    pass(s);
    SAY("  mouse %d menu %d capture %d\n", s->mouse.mode, s->menu.open, s->capture.want);
    watch(&game);
    watch(&pointer);
}

static void let_go(struct mirror_state *s) {
    for (size_t i = 0; i < sizeof(KEYS) / sizeof(KEYS[0]); i++) set_key(s, KEYS[i], 0);
    for (size_t i = 0; i < sizeof(AXES) / sizeof(AXES[0]); i++) set_axis(s, AXES[i], s->source_axes[AXES[i]].rest);
}

static void end_modes(struct mirror_state *s) {
    for (int i = 0; i < 50; i++) {
        fake_now += 1000;
        pass(s);
    }
}

static int play(unsigned n) {
    seed(n);
    fake_now = 1000;
    memset(pad_keys, 0, sizeof(pad_keys));
    struct axis_range source[ABS_CNT], target[ABS_CNT];
    memset(source, 0, sizeof(source));
    memset(target, 0, sizeof(target));
    int lies = roll(4) == 0;
    for (size_t i = 0; i < sizeof(AXES) / sizeof(AXES[0]); i++) {
        if (roll(5)) source[AXES[i]] = random_range(AXES[i], lies);
        if (roll(5)) target[AXES[i]] = random_range(AXES[i], lies);
    }
    for (int i = 0; i < ABS_CNT; i++) pad_axes[i] = source[i].rest;

    struct mirror_state s;
    start_state(&s, source, target);
    s.sdl_active = (int)roll(2);
    s.swap_nintendo_layout = (int)roll(2);
    int steps = 20 + (int)roll(200);
    for (int i = 0; i < steps; i++) play_step(&s);
    for (int i = 0; i < ABS_CNT; i++) if (source[i].present) SAY("source %x %d..%d rest %d\n", i, source[i].minimum, source[i].maximum, source[i].rest);
    for (int i = 0; i < ABS_CNT; i++) if (target[i].present) SAY("target %x %d..%d rest %d\n", i, target[i].minimum, target[i].maximum, target[i].rest);
    SAY("-- letting go\n");
    if (roll(2)) end_modes(&s);
    let_go(&s);
    end_modes(&s);
    watch(&game);
    watch(&pointer);

    int bad = 0;
    for (int code = 0; code < KEY_CNT; code++) {
        if (game.keys[code]) { fprintf(stderr, "play %u: the game still has %x pressed\n", n, code); bad = 1; }
        if (pointer.keys[code]) { fprintf(stderr, "play %u: the pointer still has %x pressed\n", n, code); bad = 1; }
    }
    // Where a daemon that saw only the end of this could have left the axes: each source axis at rest writes
    // its own idea of rest to wherever it goes, and two may go to the same place.
    int left[ABS_CNT];
    memcpy(left, game.axes, sizeof(left));
    if (s.mouse.mode) leave_mouse_mode(&s);
    struct mirror_state calm;
    int old_target = s.target_fd;
    start_state(&calm, source, target);
    close(old_target);
    struct config last;
    running_config(&s, &last);
    memcpy(last.bindings, s.mapping.entries, sizeof(last.bindings));
    last.binding_count = s.mapping.count;
    apply_config(&calm, &last);
    unsigned char fine[ABS_CNT];
    // A mode that takes the pad puts the axis at the target's own rest, which is as let go as it gets.
    for (int code = 0; code < ABS_CNT; code++) fine[code] = left[code] == target[code].rest || !target[code].present;
    for (int code = 0; code < ABS_CNT; code++) {
        if (s.source_moved[code]) {
            struct input_event ev[2] = {{.type = EV_ABS, .code = (unsigned short)code, .value = source[code].rest}};
            report(&calm, ev, 1);
            watch(&game);
            for (int to = 0; to < ABS_CNT; to++) fine[to] |= left[to] == game.axes[to];
        }
    }
    for (int code = 0; code < ABS_CNT; code++) {
        if (!fine[code]) {
            fprintf(stderr, "play %u: axis %x is left at %d, not %d\n", n, code, left[code], target[code].rest);
            bad = 1;
        }
    }
    // And the pad still works: with every option off, a button goes through.
    struct config plain;
    running_config(&s, &plain);
    plain.virtual_mouse = plain.touchpad_mouse = plain.quick_menu = plain.home_as_back = plain.combo_hold_kill_app = 0;
    plain.binding_count = 0;
    s.target_fd = open_seen(&game);
    s.swap_nintendo_layout = 0;
    apply_config(&s, &plain);
    set_key(&s, BTN_START, 1);
    watch(&game);
    if (!game.keys[BTN_START]) { fprintf(stderr, "play %u: the pad is mute\n", n); bad = 1; }
    set_key(&s, BTN_START, 0);
    watch(&game);
    if (game.keys[BTN_START]) { fprintf(stderr, "play %u: Start stuck at the end\n", n); bad = 1; }
    close(calm.target_fd);
    if (calm.mouse.uinput_fd >= 0) close(calm.mouse.uinput_fd);
    if (s.mouse.uinput_fd >= 0) close(s.mouse.uinput_fd);
    close(s.target_fd);
    return bad;
}

// ---- inputs ----------------------------------------------------------------------------------------

static const char *const TOKENS[] = {
    "0", "-1", "1", "2147483647", "-2147483648", "4294967600", "99999999999999999999999", "1e9", "\"", "[", "]", "[[",
    "]]", ",", ":", "{", "}", "\n", "\r", "\t", " ", "\\", "$(id)", "`id`", "'", ";", "%s%n", "../", "/dev/input/event",
    "true", "false", "null", "\"generation\"", "\"bindings\"", "\"menu\"", "\"back\"", "capture button\n", "hide ",
    "usb:", "sdl:", "#", "#0", "\xff\xfe", "\xc3",
};

// Bytes to hand to a parser: a good example with some of it changed, or noise. Ends with a zero of its own,
// and sits on the heap, so the checkers see a read one byte past it.
static char *mangled(const char *const *good, unsigned kinds, size_t *size) {
    static char text[20000];
    size_t length = 0;
    if (roll(12) == 0) {
        length = roll(roll(4) == 0 ? 12000 : 200);
        for (size_t i = 0; i < length; i++) text[i] = (char)roll(256);
    } else {
        length = strlen(strcpy(text, good[roll(kinds)]));
        for (unsigned edits = roll(8); edits > 0; edits--) {
            size_t at = length == 0 ? 0 : roll((unsigned)length);
            size_t cut = roll(2) ? roll(12) : 0;
            const char *put = roll(4) == 0 ? "" : PICK(TOKENS);
            unsigned times = roll(30) == 0 ? 200 : 1;
            if (cut > length - at) cut = length - at;
            memmove(text + at, text + at + cut, length - at - cut);
            length -= cut;
            for (; times > 0 && length + strlen(put) < sizeof(text) - 1; times--) {
                memmove(text + at + strlen(put), text + at, length - at);
                memcpy(text + at, put, strlen(put));
                length += strlen(put);
            }
        }
        if (roll(6) == 0) length = length == 0 ? 0 : roll((unsigned)length);
    }
    char *out = malloc(length + 1);
    memcpy(out, text, length);
    out[length] = '\0';
    *size = length;
    return out;
}
#define MANGLED(list, size) mangled(list, sizeof(list) / sizeof((list)[0]), size)

static void put_file(const char *path, const char *bytes, size_t size) {
    FILE *f = fopen(path, "wb");
    if (f == NULL || fwrite(bytes, 1, size, f) != size || fclose(f) != 0) { perror(path); exit(2); }
}

#define MUST(what) do { if (!(what)) { fprintf(stderr, "inputs %u: %s\n", n, #what); bad = 1; } } while (0)

static int trigger_is_sane(const struct trigger *t, int least) {
    if (t->count < least || t->count > TRIGGER_MAX_KEYS) return 0;
    for (int i = 0; i < t->count; i++) if (t->codes[i] == 0 || t->codes[i] >= KEY_CNT) return 0;
    return 1;
}

static int reconnects_out_of_range = 0;
static void judge_reconnect(int bus, int dev, int iface) {
    if (bus < 1 || bus > 255 || dev < 1 || dev > 127 || iface < 0 || iface > 31) reconnects_out_of_range++;
}

// Only what the daemon itself would ever ask a shell for.
static int foreign_commands = 0;
static int judge_shell(const char *command, char *out, size_t size) {
    static const char put[] = "settings put system vibrate_input_devices ";
    if (strncmp(command, put, sizeof(put) - 1) == 0) {
        const char *value = command + sizeof(put) - 1;
        if (*value == '\0' || strspn(value, "0123456789") != strlen(value)) foreign_commands++;
    } else if (strcmp(command, "settings delete system vibrate_input_devices") != 0) {
        foreign_commands++;
    }
    if (out != NULL && size > 0) out[0] = '\0';
    return 0;
}

static int inputs(unsigned n) {
    static const char *const CONFIGS[] = {
        "{\"generation\": 7, \"home_as_back\": true, \"combo_hold_kill_app\": 1, \"virtual_mouse\": false, \"rumble\": true,"
        " \"rumble_strength\": 60, \"kill_app\": [314, 315], \"mouse\": [314, 318], \"back\": [316], \"quick_menu\": true,"
        " \"menu\": [314, 311], \"bindings\": [[0, 304, 0, 0, 305, 0], [2, 2, 1, 0, 311, 0], [0, 706, 0, 4, 1, 0],"
        " [1, 0, 1, 1, 3, -1], [0, 708, 0, 3, 0, 0]]}",
        "{\"generation\":1}",
    };
    static const char *const CONTROLS[] = {"reload\nmenu keep\nhide /dev/input/event12\ncapture stick\n", "monitor on\r\nmonitor off"};
    static const char *const HIDDEN[] = {"/dev/input/event900 13 2000 2020\n/dev/input/event901 13 2001 2020\n", "/dev/sda 8 0 0\n"};
    static const char *const USB[] = {"1 5 0\n"};
    static const char *const VALUES[] = {"1\n", "null\n", ""};
    static const char *const SOURCES[] = {"usb:1:5:0", "sdl:/dev/hidraw0#0", "sdl:1-1.2:1.0#3", "/dev/input/event4"};
    static const char *const BITS[] = {"107030000 0", "1 0 0 0\n"};
    static const char *const REPORTS[] = {"\x06\xf0\xff\x09\x01\xa1\x01\x85\x10\x09\x02\x81\x02\xc0", "\x10""aaaaaaaaaaaaaaaaaaaa"};
    static char dir[] = "/tmp/fuzzXXXXXX";
    static char file[64];
    if (file[0] == '\0') {
        if (mkdtemp(dir) == NULL) { perror("mkdtemp"); exit(2); }
        snprintf(file, sizeof(file), "%s/file", dir);
    }
    int bad = 0;
    size_t size;
    seed(n);

    char *text = MANGLED(CONFIGS, &size);
    put_file(file, text, size);
    free(text);
    struct mirror_state s;
    init_state(&s);
    struct config now, next;
    running_config(&s, &now);
    next = now;
    if (parse_config(file, &now, &next) == 0) {
        MUST(next.generation >= 0);
        MUST(next.rumble_strength >= 0 && next.rumble_strength <= 100);
        MUST(trigger_is_sane(&next.kill_app_trigger, 2) && trigger_is_sane(&next.mouse_trigger, 2));
        MUST(trigger_is_sane(&next.back_trigger, 1) && trigger_is_sane(&next.menu_trigger, 2));
        MUST(next.binding_count >= 0 && next.binding_count <= MAX_BINDINGS);
        for (int i = 0; i < next.binding_count; i++) {
            const struct binding *b = &next.bindings[i];
            MUST(b->source_code < (b->source_kind == BIND_KEY ? KEY_CNT : ABS_CNT));
            MUST(b->source_kind <= BIND_HALF && b->target_kind <= BIND_SHORTCUT);
            MUST(b->target_kind == BIND_NONE || b->target_code < (b->target_kind == BIND_KEY ? KEY_CNT : ABS_CNT));
        }
    } else {
        MUST(memcmp(&next, &now, sizeof(now)) == 0);
    }

    int fds[2];
    if (pipe2(fds, O_NONBLOCK) != 0) { perror("pipe"); exit(2); }
    text = MANGLED(CONTROLS, &size);
    if (write(fds[1], text, size) != (ssize_t)size) { perror("write"); exit(2); }
    free(text);
    struct control_queue queue;
    drain_control(fds[0], &queue);
    close(fds[0]);
    close(fds[1]);
    MUST(queue.count >= 0 && queue.count <= MAX_CONTROL_QUEUE && queue.late.count <= MAX_HIDE_NODES);
    for (int i = 0; i < queue.late.count; i++) MUST(strncmp(queue.late.paths[i], "/dev/input/event", 16) == 0);

    text = MANGLED(HIDDEN, &size);
    put_file(file, text, size);
    free(text);
    restore_from_state_file(file);

    text = MANGLED(USB, &size);
    put_file(file, text, size);
    free(text);
    usb_heal_from_state(file);
    MUST(reconnects_out_of_range == 0);
    MUST(access(file, F_OK) != 0);

    text = MANGLED(VALUES, &size);
    put_file(file, text, size);
    free(text);
    vibrate_setting_restore(file);
    MUST(foreign_commands == 0);
    MUST(access(file, F_OK) != 0);

    text = MANGLED(SOURCES, &size);
    int bus, dev, iface, index;
    char path[64];
    if (parse_usb_source(text, &bus, &dev, &iface) == 0) MUST(bus >= 1 && bus <= 255 && dev >= 1 && dev <= 127 && iface >= 0 && iface <= 31);
    if (parse_sdl_source(text, path, sizeof(path), &index) == 0) MUST(strlen(path) < sizeof(path) && index >= 0 && index <= 15);
    struct sdl_info info;
    memset(&info, 0, sizeof(info));
    snprintf(info.name, sizeof(info.name), "%s", text);
    snprintf(info.serial, sizeof(info.serial), "%s", text);
    char line[768];
    int length = sdl_scan_format(&info, text, 0, text, line, sizeof(line));
    if (length > 0) MUST(strchr(line, '\n') == line + length - 1);
    free(text);

    text = MANGLED(BITS, &size);
    ff_bitmap_has_bit(text, (int)roll(200));
    free(text);

    text = MANGLED(REPORTS, &size);
    gamesir_describes_channel((const unsigned char *)text, size);
    unsigned char held = (unsigned char)roll(256);
    struct input_event out[GAMESIR_EVENTS];
    MUST(size == 0 || gamesir_paddles(&held, (const unsigned char *)text, size, out) <= GAMESIR_EVENTS);
    free(text);
    return bad;
}

int main(int argc, char **argv) {
    static const struct { const char *name; int (*run)(unsigned); unsigned count; } kinds[] = {
        {"play", play, 5000},
        {"inputs", inputs, 20000},
    };
    // As root, a line of a state file that names a device that exists would make its node.
    if (geteuid() == 0 && setuid(65534) != 0) { perror("setuid"); return 2; }
    signal(SIGPIPE, SIG_IGN);
    run_command = count_command;
    make_pointer = pointer_made;
    read_source_state = ask_pad;
    usb_reconnect = judge_reconnect;
    vibrate_shell = judge_shell;
    game.fd = pointer.fd = -1;
    // The daemon's own messages would bury a failure.
    int failed = 0;
    for (size_t k = 0; k < sizeof(kinds) / sizeof(kinds[0]); k++) {
        if (argc > 1 && strcmp(argv[1], kinds[k].name) != 0) continue;
        unsigned first = argc > 2 ? (unsigned)strtoul(argv[2], NULL, 10) : 1;
        unsigned count = argc > 3 ? (unsigned)strtoul(argv[3], NULL, 10) : kinds[k].count;
        verbose = count == 1;
        unsigned bad = 0;
        for (unsigned n = first; n < first + count && bad < 10; n++) bad += (unsigned)kinds[k].run(n);
        printf("%s %s: %u random runs, %u failed\n", bad == 0 ? "ok  " : "FAIL", kinds[k].name, count, bad);
        failed += bad != 0;
    }
    return failed == 0 ? 0 : 1;
}
