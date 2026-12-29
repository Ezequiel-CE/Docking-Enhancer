/*
 * Host tests for the mirror daemon's pure logic.
 *
 * Everything that needs a real handheld — grabs, node lifetimes, SELinux labels — belongs to the
 * on-device e2e suite (.claude/skills/mirror-e2e). What is here is the decision logic in between,
 * which a desktop compiler can check in a second: the combos, what is released on the way into mouse
 * mode, when a reload may keep the mapping state, and which files a daemon may delete on exit.
 *
 * Built as ONE translation unit that includes the daemon's sources, so the tests can reach its static
 * helpers without the daemon exporting anything for them. Run it with ./run.sh (Linux/macOS clang
 * or gcc); it needs no device and no NDK.
 */
#define main input_mirror_main
#include "../../main/native/input_mirror.c"
#undef main
#include "../../main/native/battery.c"
#include "../../main/native/capture.c"
#include "../../main/native/combos.c"
#include "../../main/native/config.c"
#include "../../main/native/evdev.c"
#include "../../main/native/hide_nodes.c"
#include "../../main/native/mapping.c"
#include "../../main/native/motor_out.c"
#include "../../main/native/mouse.c"
#include "../../main/native/pad_out.c"
#include "../../main/native/quick_menu.c"
#include "../../main/native/gamesir.c"
#include "../../main/native/rumble_sink.c"
#include "../../main/native/sdl_map.c"
#include "../../main/native/sdl_resolve.c"
#include "../../main/native/sdl_scan.c"
#include "../../main/native/touchpad.c"
#include "../../main/native/usb_state.c"
#include "../../main/native/vibrate_setting.c"

#include <limits.h>
#include <sys/sysmacros.h>

static int failures = 0;
#define CHECK(cond)                                                              \
    do {                                                                         \
        if (!(cond)) {                                                           \
            fprintf(stderr, "  FAIL %s:%d: %s\n", __FILE__, __LINE__, #cond);    \
            failures++;                                                          \
        }                                                                        \
    } while (0)

static int commands_run = 0;
static void record_command(const char *command) {
    (void)command;
    commands_run++;
}

static void key(struct mirror_state *s, unsigned short code, int value) {
    struct input_event ev;
    memset(&ev, 0, sizeof(ev));
    ev.type = EV_KEY;
    ev.code = code;
    ev.value = value;
    feed_hold_combos(s, &ev);
}

// A fresh state whose target writes land in a pipe the test can read back.
static int target_read_fd = -1;
static void fresh_state(struct mirror_state *s) {
    memset(s, 0, sizeof(*s));
    mouse_init(&s->mouse);
    s->kill_app_trigger = TRIGGER_DEFAULT_KILL_APP;
    s->mouse_trigger = TRIGGER_DEFAULT_MOUSE;
    s->back_trigger = TRIGGER_DEFAULT_BACK;
    s->paddles_fd = -1;
    int fds[2];
    if (pipe(fds) != 0) {
        perror("pipe");
        exit(2);
    }
    fcntl(fds[0], F_SETFL, O_NONBLOCK);
    if (target_read_fd >= 0) close(target_read_fd);
    target_read_fd = fds[0];
    s->target_fd = fds[1];
}

static int read_target(struct input_event *out, int max) {
    ssize_t got = read(target_read_fd, out, sizeof(*out) * (size_t)max);
    return got <= 0 ? 0 : (int)(got / (ssize_t)sizeof(*out));
}

static void kill_combo_fires_once_held_long_enough(void) {
    struct mirror_state s;
    fresh_state(&s);
    s.combo_hold_kill_app = 1;
    commands_run = 0;

    key(&s, BTN_SELECT, 1);
    key(&s, BTN_START, 1);
    maybe_fire_kill_combo(&s);
    CHECK(commands_run == 0);  // just pressed

    // Held past the threshold. The main loop checks this on every pass, events or not.
    s.kill_combo.armed_at_ms -= COMBO_HOLD_KILL_APP_MS + 1;
    maybe_fire_kill_combo(&s);
    CHECK(commands_run == 1);
    maybe_fire_kill_combo(&s);
    CHECK(commands_run == 1);  // once per hold
}

static void kill_combo_never_fires_without_an_armed_hold(void) {
    struct mirror_state s;
    fresh_state(&s);
    commands_run = 0;

    // Both held while the combo is OFF: tracked, but no timer armed.
    key(&s, BTN_SELECT, 1);
    key(&s, BTN_START, 1);
    struct config next = {.kill_app_trigger = {2, {BTN_SELECT, BTN_START}}, .mouse_trigger = {2, {BTN_SELECT, BTN_THUMBR}},
                          .back_trigger = {1, {BTN_MODE}},
                          .combo_hold_kill_app = 1, .generation = 1};
    apply_config(&s, &next);
    maybe_fire_kill_combo(&s);
    CHECK(commands_run == 0);
}

static void a_capture_does_not_leave_combo_keys_held(void) {
    struct mirror_state s;
    fresh_state(&s);
    s.combo_hold_kill_app = 1;
    commands_run = 0;

    key(&s, BTN_SELECT, 1);
    // The capture step opens: the app's handler resets the combos (its release is never seen).
    reset_combos(&s);
    // Later, Start alone, held well past the threshold.
    key(&s, BTN_START, 1);
    s.kill_combo.armed_at_ms = now_ms() - COMBO_HOLD_KILL_APP_MS - 1;
    maybe_fire_kill_combo(&s);
    CHECK(commands_run == 0);
}

static void mouse_entry_releases_axes_to_the_targets_rest(void) {
    struct mirror_state s;
    fresh_state(&s);
    // The target's ABS_Z rests at 0 (a trigger); the mapping last drove it to 900.
    s.target_axes[ABS_Z] = (struct axis_range){.present = 1, .minimum = 0, .maximum = 1023, .rest = 0};
    s.abs_last[ABS_Z] = 900;
    // A source axis the target lacks must not be "released" onto the target.
    s.abs_neutral[ABS_RX] = 128;
    s.abs_last[ABS_RX] = 200;

    release_target_holds(&s);

    struct input_event out[8];
    int n = read_target(out, 8);
    CHECK(n == 2);
    CHECK(out[0].type == EV_ABS && out[0].code == ABS_Z && out[0].value == 0);
    CHECK(out[1].type == EV_SYN);
    CHECK(s.abs_last[ABS_Z] == 0);
}

// The target is the handheld's own pad node, and the kernel keeps whatever value was last written
// to it: a mirror that died with a trigger held, or a pad pulled out mid-press, leaves it there. A
// new run writes every axis back to rest, even ones it believes are there already, or Android sees
// L2/R2 held until the first press of each.
static void a_start_puts_the_target_at_rest(void) {
    struct mirror_state s;
    fresh_state(&s);
    s.target_axes[ABS_GAS] = (struct axis_range){.present = 1, .minimum = 0, .maximum = 32767, .rest = 0};
    s.target_axes[ABS_HAT0Y] = (struct axis_range){.present = 1, .minimum = -1, .maximum = 1, .rest = 0};
    s.abs_last[ABS_GAS] = 0;
    s.abs_last[ABS_HAT0Y] = 0;

    reset_target(&s);

    struct input_event out[8];
    int n = read_target(out, 8);
    CHECK(n == 3);
    CHECK(out[0].type == EV_ABS && out[0].code == ABS_GAS && out[0].value == 0);
    CHECK(out[1].type == EV_ABS && out[1].code == ABS_HAT0Y && out[1].value == 0);
    CHECK(out[2].type == EV_SYN);
}

// The target's rest is read from the node, and a node left with a trigger or the d-pad held reads
// "held": taken as rest, it stayed held through every reset. An axis sitting at its far end is not at
// rest; anything in between (a stick off by a hair) is believed.
static void a_target_axis_held_at_its_end_is_not_its_rest(void) {
    struct axis_range axes[ABS_CNT];
    memset(axes, 0, sizeof(axes));
    axes[ABS_GAS] = (struct axis_range){.present = 1, .minimum = 0, .maximum = 32767, .rest = 32767};
    axes[ABS_HAT0Y] = (struct axis_range){.present = 1, .minimum = -1, .maximum = 1, .rest = 1};
    axes[ABS_HAT0X] = (struct axis_range){.present = 1, .minimum = -1, .maximum = 1, .rest = -1};
    axes[ABS_Y] = (struct axis_range){.present = 1, .minimum = -32767, .maximum = 32767, .rest = -1};
    axes[ABS_X] = (struct axis_range){.present = 1, .minimum = 0, .maximum = 255, .rest = 128};

    settle_target_rest(axes);

    CHECK(axes[ABS_GAS].rest == 0);
    CHECK(axes[ABS_HAT0Y].rest == 0);
    CHECK(axes[ABS_HAT0X].rest == 0);
    CHECK(axes[ABS_Y].rest == 0);
    CHECK(axes[ABS_X].rest == 128);  // unsigned: a stick or a trigger, so its value is believed

    // A trigger has one rest, its minimum. A value a few percent in is the last one written to the
    // node, and a run that took it for the rest would write it back on every exit.
    axes[ABS_GAS] = (struct axis_range){.present = 1, .minimum = 0, .maximum = 32767, .rest = 899};
    axes[ABS_BRAKE] = (struct axis_range){.present = 1, .minimum = 0, .maximum = 32767, .rest = 642};
    settle_target_rest(axes);
    CHECK(axes[ABS_GAS].rest == 0);
    CHECK(axes[ABS_BRAKE].rest == 0);

    // A signed stick rests at its centre. One read off centre is the last value a run wrote (a pad
    // pulled out mid-tilt, a run killed with the stick held), and believed it stayed tilted for good.
    axes[ABS_RX] = (struct axis_range){.present = 1, .minimum = -32767, .maximum = 32767, .rest = 20000};
    axes[ABS_RY] = (struct axis_range){.present = 1, .minimum = -32768, .maximum = 32767, .rest = -9000};
    settle_target_rest(axes);
    CHECK(axes[ABS_RX].rest == 0);
    CHECK(axes[ABS_RY].rest == 0);
}

static struct binding trigger_to_button(void) {
    return (struct binding){.source_kind = BIND_HALF, .source_code = ABS_Z, .source_dir = 1,
                            .target_kind = BIND_KEY, .target_code = BTN_TR, .target_dir = 0};
}

static void a_reload_with_the_same_table_keeps_a_held_trigger(void) {
    struct mirror_state s;
    fresh_state(&s);
    struct binding b = trigger_to_button();
    mapping_load(&s.mapping, &b, 1);
    s.mapping.pressed[0] = 1;  // the trigger is holding the button down

    struct config next = {.kill_app_trigger = {2, {BTN_SELECT, BTN_START}}, .mouse_trigger = {2, {BTN_SELECT, BTN_THUMBR}},
                          .back_trigger = {1, {BTN_MODE}},
                          .home_as_back = 1, .generation = 2, .binding_count = 1};
    next.bindings[0] = b;
    apply_config(&s, &next);

    CHECK(s.mapping.pressed[0] == 1);
    struct input_event out[4];
    CHECK(read_target(out, 4) == 0);
}

static void a_new_table_releases_what_the_old_one_held(void) {
    struct mirror_state s;
    fresh_state(&s);
    struct binding b = trigger_to_button();
    mapping_load(&s.mapping, &b, 1);
    s.mapping.pressed[0] = 1;
    s.key_down[BTN_TR] = 1;

    struct config next = {.kill_app_trigger = {2, {BTN_SELECT, BTN_START}}, .mouse_trigger = {2, {BTN_SELECT, BTN_THUMBR}},
                          .back_trigger = {1, {BTN_MODE}},
                          .generation = 2, .binding_count = 0};
    apply_config(&s, &next);

    struct input_event out[4];
    int n = read_target(out, 4);
    CHECK(n == 2);
    CHECK(out[0].type == EV_KEY && out[0].code == BTN_TR && out[0].value == 0);
    CHECK(s.key_down[BTN_TR] == 0);
    CHECK(s.mapping.count == 0);
}

// A stick held while its remap changes: where it used to go hears nothing more of it.
static void a_new_table_lets_go_of_a_held_stick(void) {
    struct mirror_state s;
    fresh_state(&s);
    const struct axis_range stick = {.present = 1, .minimum = -100, .maximum = 100, .rest = 0};
    s.source_axes[ABS_X] = s.source_axes[ABS_Y] = s.target_axes[ABS_X] = s.target_axes[ABS_Y] = stick;
    struct input_event push = {.type = EV_ABS, .code = ABS_X, .value = 100};
    process_event(&s, &push);

    struct config next;
    running_config(&s, &next);
    next.bindings[0] = (struct binding){BIND_AXIS, ABS_X, 1, BIND_AXIS, ABS_Y, 1};
    next.binding_count = 1;
    apply_config(&s, &next);
    CHECK(s.abs_last[ABS_X] == 0);
    CHECK(s.abs_last[ABS_Y] == 100);

    // Back while the pointer has the controller: the game must not hear of the stick.
    s.mouse.mode = 1;
    next.binding_count = 0;
    apply_config(&s, &next);
    CHECK(s.abs_last[ABS_X] == 0);
    CHECK(s.abs_last[ABS_Y] == 0);
}

static void the_pointer_tracks_sticks_while_it_is_down(void) {
    struct mouse_state m;
    mouse_init(&m);
    m.right_y = (struct axis){.code = ABS_RY, .present = 1, .center = 0, .half_range = 32767, .raw = 0};

    struct input_event ev = {.type = EV_ABS, .code = ABS_RY, .value = 30000};
    mouse_observe(&m, &ev);  // deflected while mouse mode is off
    ev.value = 0;
    mouse_observe(&m, &ev);  // and back to centre, still off

    m.mode = 1;
    m.cursor_nudge_until_ms = 0;
    CHECK(m.right_y.raw == 0);
    CHECK(!mouse_wants_frames(&m, now_ms()));  // at rest: the loop may idle

    ev.value = 30000;
    mouse_observe(&m, &ev);
    CHECK(mouse_wants_frames(&m, now_ms()));
}

static void exit_removes_only_its_own_files(void) {
    char dir[] = "/tmp/daemon_test.XXXXXX";
    if (mkdtemp(dir) == NULL) {
        perror("mkdtemp");
        exit(2);
    }
    char pid_path[64];
    char beat_path[64];
    snprintf(pid_path, sizeof(pid_path), "%s/pid", dir);
    snprintf(beat_path, sizeof(beat_path), "%s/beat", dir);

    write_pid_file(pid_path);
    CHECK(pid_file_is_ours(pid_path));
    FILE *f = fopen(pid_path, "w");
    fprintf(f, "%ld\n", (long)getpid() + 1);  // a replacement daemon wrote its own
    fclose(f);
    CHECK(!pid_file_is_ours(pid_path));

    int fd = open(beat_path, O_WRONLY | O_CREAT, 0644);
    CHECK(same_file(fd, beat_path));
    unlink(beat_path);
    int replacement = open(beat_path, O_WRONLY | O_CREAT, 0644);  // same path, new file
    CHECK(!same_file(fd, beat_path));

    close(fd);
    close(replacement);
    unlink(beat_path);
    unlink(pid_path);
    rmdir(dir);
}

static void heal_restores_only_evdev_nodes(void) {
    CHECK(is_restorable_input_node("/dev/input/event12", 13));
    CHECK(!is_restorable_input_node("/dev/input/event12", 1));
    CHECK(!is_restorable_input_node("/dev/mem", 13));
    CHECK(!is_restorable_input_node("/dev/input/event", 13));
    CHECK(!is_restorable_input_node("/dev/input/event1/../../x", 13));
}

// A pad read from its raw HID node reports the vendor's ranges. Copied raw into the internal pad,
// full deflection landed under 1% of its travel: buttons worked, sticks and triggers looked dead.
static void unbound_axes_are_rescaled_to_the_target(void) {
    struct axis_range src[ABS_CNT];
    struct axis_range tgt[ABS_CNT];
    memset(src, 0, sizeof(src));
    memset(tgt, 0, sizeof(tgt));
    src[ABS_X] = (struct axis_range){1, 0, 255, 128};
    tgt[ABS_X] = (struct axis_range){1, -32768, 32767, 0};
    src[ABS_GAS] = (struct axis_range){1, 0, 255, 0};
    tgt[ABS_GAS] = (struct axis_range){1, 0, 1023, 0};
    src[ABS_HAT0X] = (struct axis_range){1, -1, 1, 0};
    tgt[ABS_HAT0X] = (struct axis_range){1, -1, 1, 0};
    src[ABS_Y] = (struct axis_range){1, -32768, 32767, 0};
    tgt[ABS_Y] = (struct axis_range){1, -32768, 32767, 0};

    struct mapping_table table;
    memset(&table, 0, sizeof(table));
    mapping_load(&table, NULL, 0);
    struct input_event in;
    struct input_event out[MAX_MAPPED_EVENTS];
    int bound = 0;
    memset(&in, 0, sizeof(in));
    in.type = EV_ABS;

#define APPLY(code_, value_) \
    (in.code = (code_), in.value = (value_), \
     mapping_apply(&table, src, tgt, &in, out, MAX_MAPPED_EVENTS, &bound, NULL))

    CHECK(APPLY(ABS_X, 255) == 1 && out[0].code == ABS_X && out[0].value == 32767);
    CHECK(APPLY(ABS_X, 0) == 1 && out[0].value == -32768);
    APPLY(ABS_X, 128);
    CHECK(out[0].value > -300 && out[0].value < 300);
    CHECK(APPLY(ABS_GAS, 255) == 1 && out[0].value == 1023);
    CHECK(APPLY(ABS_GAS, 0) == 1 && out[0].value == 0);
    // Equal ranges are an exact identity: the firmware's republished twin behaves as before.
    for (int v = -1; v <= 1; v++) {
        APPLY(ABS_HAT0X, v);
        CHECK(out[0].value == v);
    }
    APPLY(ABS_Y, 12345);
    CHECK(out[0].value == 12345);
    // An axis neither side declares has nothing to scale against and goes through raw.
    CHECK(APPLY(ABS_RX, 77) == 1 && out[0].value == 77);

    // A loaded table that does not name the axis must not change that.
    struct binding swap = {BIND_KEY, BTN_SOUTH, 0, BIND_KEY, BTN_EAST, 0};
    mapping_load(&table, &swap, 1);
    CHECK(APPLY(ABS_X, 255) == 1 && out[0].value == 32767 && bound == 0);
#undef APPLY
}

// An xpad or a DualShock read from its own node uses the kernel layout (right stick RX/RY, triggers
// Z/RZ); the built-in pad uses the HID one (right stick Z/RZ, triggers BRAKE/GAS). Copied code for
// code, the right stick went nowhere and the triggers drove the right stick.
static void a_kernel_layout_pad_is_bridged_to_a_hid_target(void) {
    struct axis_range src[ABS_CNT];
    struct axis_range tgt[ABS_CNT];
    memset(src, 0, sizeof(src));
    memset(tgt, 0, sizeof(tgt));
    src[ABS_X] = (struct axis_range){1, -32768, 32767, 0};
    src[ABS_RX] = (struct axis_range){1, -32768, 32767, 0};
    src[ABS_RY] = (struct axis_range){1, -32768, 32767, 0};
    src[ABS_Z] = (struct axis_range){1, 0, 255, 0};
    src[ABS_RZ] = (struct axis_range){1, 0, 255, 0};
    tgt[ABS_X] = (struct axis_range){1, -32767, 32767, 0};
    tgt[ABS_Z] = (struct axis_range){1, -32767, 32767, 0};
    tgt[ABS_RZ] = (struct axis_range){1, -32767, 32767, 0};
    tgt[ABS_BRAKE] = (struct axis_range){1, 0, 32767, 0};
    tgt[ABS_GAS] = (struct axis_range){1, 0, 32767, 0};

    struct mapping_table table;
    memset(&table, 0, sizeof(table));
    struct input_event in;
    struct input_event out[MAX_MAPPED_EVENTS];
    int bound = 0;
    memset(&in, 0, sizeof(in));
    in.type = EV_ABS;
#define APPLY(code_, value_) \
    (in.code = (code_), in.value = (value_), \
     mapping_apply(&table, src, tgt, &in, out, MAX_MAPPED_EVENTS, &bound, NULL))

    CHECK(APPLY(ABS_RX, 32767) == 1 && out[0].code == ABS_Z && out[0].value == 32767);
    CHECK(APPLY(ABS_RY, -32768) == 1 && out[0].code == ABS_RZ && out[0].value == -32767);
    CHECK(APPLY(ABS_Z, 255) == 1 && out[0].code == ABS_BRAKE && out[0].value == 32767);
    CHECK(APPLY(ABS_RZ, 255) == 1 && out[0].code == ABS_GAS && out[0].value == 32767);
    CHECK(APPLY(ABS_X, 1000) == 1 && out[0].code == ABS_X);

    // The other way round: a HID pad into a kernel-layout target.
    CHECK(mapping_unbound_axis_route(tgt, src, ABS_Z) == ABS_RX);
    CHECK(mapping_unbound_axis_route(tgt, src, ABS_GAS) == ABS_RZ);
    // Same layout on both sides: identity, which is the republished twin's case.
    CHECK(mapping_unbound_axis_route(tgt, tgt, ABS_Z) == ABS_Z);
    CHECK(mapping_unbound_axis_route(src, src, ABS_RX) == ABS_RX);
    // A trigger with no home on the target is dropped, never landed on the right stick.
    tgt[ABS_BRAKE].present = 0;
    CHECK(APPLY(ABS_Z, 255) == 0);
#undef APPLY
}

// A HID pad that has not sent a report yet reads 0 on every axis: the far end of a 0..255 stick.
static void a_stick_sampled_at_its_limit_rests_in_the_middle(void) {
    struct axis_range hid[ABS_CNT];
    memset(hid, 0, sizeof(hid));
    hid[ABS_X] = (struct axis_range){1, 0, 255, 0};
    hid[ABS_Y] = (struct axis_range){1, 0, 255, 128};
    hid[ABS_Z] = (struct axis_range){1, 0, 255, 0};     // right stick on a HID pad
    hid[ABS_RZ] = (struct axis_range){1, 0, 255, 0};
    hid[ABS_GAS] = (struct axis_range){1, 0, 255, 0};   // trigger: its minimum IS its rest
    settle_stick_rests(hid);
    CHECK(hid[ABS_X].rest == 127);
    CHECK(hid[ABS_Y].rest == 128);
    CHECK(hid[ABS_Z].rest == 127 && hid[ABS_RZ].rest == 127);
    CHECK(hid[ABS_GAS].rest == 0);

    struct axis_range xpad[ABS_CNT];
    memset(xpad, 0, sizeof(xpad));
    xpad[ABS_RX] = (struct axis_range){1, -32768, 32767, -32768};
    xpad[ABS_RY] = (struct axis_range){1, -32768, 32767, 0};
    xpad[ABS_Z] = (struct axis_range){1, 0, 255, 0};    // trigger on a kernel-layout pad
    settle_stick_rests(xpad);
    CHECK(xpad[ABS_RX].rest == 0);
    CHECK(xpad[ABS_Z].rest == 0);
}

static char monitor_path[64];
static void monitored_state(struct mirror_state *s) {
    fresh_state(s);
    strcpy(monitor_path, "/tmp/monitor_test_XXXXXX");
    int fd = mkstemp(monitor_path);
    close(fd);
    s->capture.log_path = monitor_path;
    s->capture.first_axis = -1;
}

static void read_monitor(char *out, size_t size) {
    memset(out, 0, size);
    int fd = open(monitor_path, O_RDONLY);
    if (fd >= 0) {
        (void)!read(fd, out, size - 1);
        close(fd);
    }
}

static void forward(struct mirror_state *s, unsigned short type, unsigned short code, int value) {
    struct input_event ev;
    memset(&ev, 0, sizeof(ev));
    ev.type = type;
    ev.code = code;
    ev.value = value;
    forward_event(s, &ev);
}

static void monitor_echoes_forwarded_events(void) {
    struct mirror_state s;
    monitored_state(&s);
    char log[512];

    forward(&s, EV_KEY, BTN_SOUTH, 1);
    read_monitor(log, sizeof(log));
    CHECK(log[0] == '\0');  // off: nothing echoed

    monitor_begin(&s.capture, now_ms());
    forward(&s, EV_KEY, BTN_EAST, 1);
    forward(&s, EV_SYN, SYN_REPORT, 0);
    forward(&s, EV_ABS, ABS_X, 42);
    read_monitor(log, sizeof(log));
    CHECK(strcmp(log, "out 1 305 1\nout 3 0 42\n") == 0);  // SYN is not echoed

    struct input_event sent[8];
    CHECK(read_target(sent, 8) == 4);  // forwarding went on as normal

    monitor_end(&s.capture);
    forward(&s, EV_KEY, BTN_EAST, 0);
    read_monitor(log, sizeof(log));
    CHECK(strcmp(log, "out 1 305 1\nout 3 0 42\n") == 0);
    unlink(monitor_path);
}

static void monitor_tells_the_target_ranges(void) {
    struct mirror_state s;
    monitored_state(&s);
    memset(s.target_axes, 0, sizeof(s.target_axes));
    s.target_axes[ABS_X] = (struct axis_range){.present = 1, .minimum = -32768, .maximum = 32767, .rest = 0};
    s.abs_last[ABS_X] = 1200;
    char log[256];

    monitor_ranges(&s.capture, s.target_axes, s.abs_last);
    read_monitor(log, sizeof(log));
    CHECK(strcmp(log, "") == 0);

    monitor_begin(&s.capture, now_ms());
    monitor_ranges(&s.capture, s.target_axes, s.abs_last);
    read_monitor(log, sizeof(log));
    CHECK(strcmp(log, "range 0 -32768 32767 0\nout 3 0 1200\n") == 0);
    unlink(monitor_path);
}

static void monitor_expires_and_yields_to_capture(void) {
    struct capture c;
    memset(&c, 0, sizeof(c));
    c.first_axis = -1;
    monitor_begin(&c, 1000);
    CHECK(!monitor_expired(&c, 1000 + 29999));
    CHECK(monitor_expired(&c, 1000 + 30000));
    capture_begin(&c, CAPTURE_BUTTON, 2000);
    CHECK(!c.monitoring);
}

// The one command waiting on the fifo, or CONTROL_NONE.
static enum control_command drain_one(int fd) {
    struct control_queue queue;
    drain_control(fd, &queue);
    CHECK(queue.count <= 1);
    return queue.count == 1 ? queue.items[0] : CONTROL_NONE;
}

static void control_parses_monitor_commands(void) {
    int fds[2];
    CHECK(pipe(fds) == 0);
    fcntl(fds[0], F_SETFL, O_NONBLOCK);
    (void)!write(fds[1], "monitor on\n", 11);
    CHECK(drain_one(fds[0]) == CONTROL_MONITOR_ON);
    (void)!write(fds[1], "monitor off\n", 12);
    CHECK(drain_one(fds[0]) == CONTROL_MONITOR_OFF);
    close(fds[0]);
    close(fds[1]);
}

static void control_parses_rumble_test(void) {
    int fds[2];
    CHECK(pipe(fds) == 0);
    fcntl(fds[0], F_SETFL, O_NONBLOCK);
    (void)!write(fds[1], "rumble test\n", 12);
    CHECK(drain_one(fds[0]) == CONTROL_RUMBLE_TEST);
    // A new config that arrived with it must not be lost to it.
    (void)!write(fds[1], "reload\nrumble test\n", 19);
    struct control_queue queue;
    drain_control(fds[0], &queue);
    CHECK(queue.count == 2 && queue.items[0] == CONTROL_RELOAD && queue.items[1] == CONTROL_RUMBLE_TEST);
    close(fds[0]);
    close(fds[1]);
}

// A twin the firmware publishes after the start is hidden live. The path travels beside the command, so
// a setting pushed at the same moment is not lost to it.
static void control_parses_hide(void) {
    int fds[2];
    CHECK(pipe(fds) == 0);
    fcntl(fds[0], F_SETFL, O_NONBLOCK);
    struct control_queue queue;
    const struct late_hides *late = &queue.late;
    (void)!write(fds[1], "hide /dev/input/event12\nreload\nhide /dev/input/event3\n", 54);
    drain_control(fds[0], &queue);
    CHECK(queue.count == 1 && queue.items[0] == CONTROL_RELOAD);
    CHECK(late->count == 2);
    CHECK(strcmp(late->paths[0], "/dev/input/event12") == 0 && strcmp(late->paths[1], "/dev/input/event3") == 0);
    drain_control(fds[0], &queue);
    CHECK(queue.count == 0 && late->count == 0);
    // Only an evdev node can be asked for.
    (void)!write(fds[1], "hide /data/x\nhide \n", 19);
    drain_control(fds[0], &queue);
    CHECK(queue.count == 0 && late->count == 0);
    close(fds[0]);
    close(fds[1]);
}

// Where a late hide is recorded: over the same path's own record, else in a settled slot, else at the end.
static void late_hide_picks_its_slot(void) {
    struct hidden_node nodes[MAX_HIDE_NODES];
    memset(nodes, 0, sizeof(nodes));
    int count = 0;
    CHECK(hide_slot_for(nodes, &count, "/dev/input/event5") == 0 && count == 1);
    snprintf(nodes[0].path, sizeof(nodes[0].path), "/dev/input/event5");
    nodes[0].active = 1;
    CHECK(hide_slot_for(nodes, &count, "/dev/input/event5") == 0 && count == 1);
    CHECK(hide_slot_for(nodes, &count, "/dev/input/event6") == 1 && count == 2);
    CHECK(hide_slot_for(nodes, &count, "/dev/input/event7") == 1 && count == 2);  // the last one never took
    for (int i = 0; i < MAX_HIDE_NODES; i++) {
        snprintf(nodes[i].path, sizeof(nodes[i].path), "/dev/input/event%d", 20 + i);
        nodes[i].active = 1;
    }
    count = MAX_HIDE_NODES;
    CHECK(hide_slot_for(nodes, &count, "/dev/input/event7") == -1);
}

static int home(struct mirror_state *s, int value) {
    struct input_event ev;
    memset(&ev, 0, sizeof(ev));
    ev.type = EV_KEY;
    ev.code = BTN_MODE;
    ev.value = value;
    return handle_back(s, &ev);
}

static void a_short_home_press_sends_back(void) {
    struct mirror_state s;
    fresh_state(&s);
    s.home_as_back = 1;
    commands_run = 0;

    CHECK(home(&s, 1) == 1);
    CHECK(commands_run == 0);  // nothing on the way down
    CHECK(home(&s, 0) == 1);
    CHECK(commands_run == 1);
}

// Holding Home is how many pads power off (8BitDo: ~3 s). The release that ends that hold, or the one
// the kernel synthesises when the pad drops off, must not turn into a Back.
static void a_long_home_hold_sends_nothing(void) {
    struct mirror_state s;
    fresh_state(&s);
    s.home_as_back = 1;
    commands_run = 0;

    CHECK(home(&s, 1) == 1);
    s.back_combo.pressed_at_ms -= HOME_AS_BACK_MAX_PRESS_MS + 1;
    CHECK(home(&s, 2) == 1);  // autorepeat while held is swallowed too
    CHECK(home(&s, 0) == 1);
    CHECK(commands_run == 0);
    CHECK(s.back_combo.swallowing == 0);

    // The next tap is a fresh press, not tainted by the hold before it.
    CHECK(home(&s, 1) == 1);
    CHECK(home(&s, 0) == 1);
    CHECK(commands_run == 1);
}

static void tell(struct mirror_state *s, unsigned short code, int value) {
    struct input_event ev = {.type = EV_KEY, .code = code, .value = value};
    CHECK(process_event(s, &ev) == 0);
}

// Some pads have two buttons Android takes for Home.
static void a_second_home_button_keeps_its_own_release(void) {
    struct mirror_state s;
    fresh_state(&s);
    tell(&s, BTN_MODE, 1);  // before the setting: the target has it
    s.home_as_back = 1;
    tell(&s, KEY_HOMEPAGE, 1);
    tell(&s, BTN_MODE, 0);
    tell(&s, KEY_HOMEPAGE, 0);
    CHECK(s.key_down[BTN_MODE] == 0);
}

static void home_passes_through_when_the_setting_is_off(void) {
    struct mirror_state s;
    fresh_state(&s);
    commands_run = 0;

    CHECK(home(&s, 1) == 0);
    CHECK(home(&s, 0) == 0);
    CHECK(commands_run == 0);
}

// Turned on mid-hold: the target saw Home go down, so it must see it come up, and no Back follows.
static void a_home_press_the_target_saw_is_released_there(void) {
    struct mirror_state s;
    fresh_state(&s);
    commands_run = 0;

    CHECK(home(&s, 1) == 0);
    s.home_as_back = 1;
    CHECK(home(&s, 2) == 0);
    CHECK(home(&s, 0) == 0);
    CHECK(commands_run == 0);
}


// ---- pad output -------------------------------------------------------------------------------

static struct pad_candidate candidate(const char *dir, const char *name, const char *uniq, unsigned vendor,
                                      int ff, unsigned minor_number) {
    struct pad_candidate c;
    memset(&c, 0, sizeof(c));
    snprintf(c.event_dir, sizeof(c.event_dir), "%s", dir);
    snprintf(c.name, sizeof(c.name), "%s", name);
    snprintf(c.uniq, sizeof(c.uniq), "%s", uniq);
    c.vendor = vendor;
    c.has_ff_rumble = ff;
    c.rdev = makedev(13, minor_number);
    return c;
}

static void test_pick_ff_node_source_has_ff(void) {
    struct pad_candidate all[2] = {
        candidate("/sys/class/input/event5", "Odin Controller", "", 0x2020, 0, 69),
        candidate("/sys/class/input/event7", "Wireless Controller", "aa:bb", 0x054c, 1, 71),
    };
    CHECK(pad_out_pick(&all[1], all, 2) == 1);
}

// The firmware twin is what the mirror reads; the real pad, still in sysfs with its node deleted,
// is the one that can rumble.
static void test_pick_ff_node_prefers_real_pad(void) {
    struct pad_candidate all[3] = {
        candidate("/sys/class/input/event5", "Odin Controller", "", 0x2020, 0, 69),
        candidate("/sys/class/input/event8", "Wireless Controller", "aa:bb", 0x054c, 1, 72),
        candidate("/sys/class/input/event9", "Wireless Controller", "aa:bb", 0x2020, 0, 73),
    };
    CHECK(pad_out_pick(&all[2], all, 3) == 1);
}

static void test_pick_ff_node_by_name_without_uniq(void) {
    struct pad_candidate all[3] = {
        candidate("/sys/class/input/event8", "Wireless Controller", "", 0x054c, 1, 72),
        candidate("/sys/class/input/event9", "Wireless Controller", "", 0x2020, 0, 73),
        candidate("/sys/class/input/event4", "Some Other Pad", "", 0x045e, 1, 68),
    };
    CHECK(pad_out_pick(&all[1], all, 3) == 0);
}

// Two pads of the same model and no uniq to tell them apart: better no rumble than the wrong pad.
static void test_pick_ff_node_ambiguous_returns_none(void) {
    struct pad_candidate all[3] = {
        candidate("/sys/class/input/event8", "Wireless Controller", "", 0x054c, 1, 72),
        candidate("/sys/class/input/event10", "Wireless Controller", "", 0x054c, 1, 74),
        candidate("/sys/class/input/event9", "Wireless Controller", "", 0x2020, 0, 73),
    };
    CHECK(pad_out_pick(&all[2], all, 3) == -1);

    // Same with a uniq shared by two FF candidates.
    struct pad_candidate twins[3] = {
        candidate("/sys/class/input/event8", "Pad", "aa:bb", 0x054c, 1, 72),
        candidate("/sys/class/input/event10", "Pad", "aa:bb", 0x054c, 1, 74),
        candidate("/sys/class/input/event9", "Pad", "aa:bb", 0x2020, 0, 73),
    };
    CHECK(pad_out_pick(&twins[2], twins, 3) == -1);
}

// The source's uniq names its real pad, and that pad has no FF: a same-name pad with FF is a
// different controller, and better no rumble than the wrong pad.
static void test_pick_uniq_disagrees_returns_none(void) {
    struct pad_candidate all[3] = {
        candidate("/sys/class/input/event8", "Wireless Controller", "aa:bb", 0x2dc8, 0, 72),
        candidate("/sys/class/input/event9", "Wireless Controller", "aa:bb", 0x2020, 0, 73),
        candidate("/sys/class/input/event10", "Wireless Controller", "cc:dd", 0x2dc8, 1, 74),
    };
    CHECK(pad_out_pick(&all[1], all, 3) == -1);
    // Same with an FF pad that reports no uniq at all.
    all[2] = candidate("/sys/class/input/event10", "Wireless Controller", "", 0x2dc8, 1, 74);
    CHECK(pad_out_pick(&all[1], all, 3) == -1);
}

static void test_pick_ff_node_none(void) {
    struct pad_candidate all[2] = {
        candidate("/sys/class/input/event8", "Wireless Controller", "aa:bb", 0x054c, 0, 72),
        candidate("/sys/class/input/event9", "Wireless Controller", "aa:bb", 0x2020, 0, 73),
    };
    CHECK(pad_out_pick(&all[1], all, 2) == -1);
    CHECK(pad_out_pick(&all[1], all, 0) == -1);
}

// A fake sysfs tree: the bitmap parse and the dev number are what matter.
static void write_text(const char *path, const char *text) {
    FILE *f = fopen(path, "w");
    if (f == NULL) {
        perror(path);
        exit(2);
    }
    fputs(text, f);
    fclose(f);
}

static void test_pad_out_scan_reads_sysfs(void) {
    char root[] = "/tmp/pad_out_scanXXXXXX";
    CHECK(mkdtemp(root) != NULL);
    char path[512];
    const char *events[] = {"event3", "event7"};
    const char *names[] = {"Odin Controller\n", "Wireless Controller\n"};
    const char *uniqs[] = {"\n", "aa:bb\n"};
    const char *vendors[] = {"2020\n", "054c\n"};
    const char *ffs[] = {"0\n", "107030000 0\n"};
    const char *devs[] = {"13:67\n", "13:71\n"};
    for (int i = 0; i < 2; i++) {
        snprintf(path, sizeof(path), "%s/%s", root, events[i]); mkdir(path, 0755);
        snprintf(path, sizeof(path), "%s/%s/device", root, events[i]); mkdir(path, 0755);
        snprintf(path, sizeof(path), "%s/%s/device/id", root, events[i]); mkdir(path, 0755);
        snprintf(path, sizeof(path), "%s/%s/device/capabilities", root, events[i]); mkdir(path, 0755);
        snprintf(path, sizeof(path), "%s/%s/device/name", root, events[i]); write_text(path, names[i]);
        snprintf(path, sizeof(path), "%s/%s/device/uniq", root, events[i]); write_text(path, uniqs[i]);
        snprintf(path, sizeof(path), "%s/%s/device/id/vendor", root, events[i]); write_text(path, vendors[i]);
        snprintf(path, sizeof(path), "%s/%s/device/capabilities/ff", root, events[i]); write_text(path, ffs[i]);
        snprintf(path, sizeof(path), "%s/%s/dev", root, events[i]); write_text(path, devs[i]);
    }
    snprintf(path, sizeof(path), "%s/mouse0", root); mkdir(path, 0755);  // not an event dir

    struct pad_candidate found[8];
    int count = pad_out_scan_root(root, found, 8);
    CHECK(count == 2);
    int pad = -1;
    for (int i = 0; i < count; i++) {
        if (found[i].vendor == 0x054c) pad = i;
    }
    CHECK(pad >= 0);
    if (pad >= 0) {
        CHECK(found[pad].has_ff_rumble == 1);
        CHECK(strcmp(found[pad].name, "Wireless Controller") == 0);
        CHECK(strcmp(found[pad].uniq, "aa:bb") == 0);
        CHECK(found[pad].rdev == makedev(13, 71));
        CHECK(found[1 - pad].has_ff_rumble == 0);
    }
    CHECK(ff_bitmap_has_bit("10000 0", FF_RUMBLE) == 1);
    CHECK(ff_bitmap_has_bit("0", FF_RUMBLE) == 0);
    CHECK(ff_bitmap_has_bit("", FF_RUMBLE) == 0);
}

// Records what the pad was asked to do instead of touching a device.
static struct ff_effect fake_uploaded;
static int fake_uploads = 0, fake_plays = 0, fake_erases = 0, fake_last_play_id = -1, fake_last_count = -1;
static int fake_next_id = 5;
static int fake_upload_result = 0;
static int fake_upload(struct pad_out *o, struct ff_effect *effect) {
    (void)o;
    fake_uploads++;
    fake_uploaded = *effect;
    if (fake_upload_result != 0) return fake_upload_result;
    if (effect->id < 0) effect->id = (short)fake_next_id;
    return 0;
}
static int fake_play(struct pad_out *o, int id, int count) {
    (void)o;
    fake_plays++;
    fake_last_play_id = id;
    fake_last_count = count;
    return 0;
}
static int fake_erase(struct pad_out *o, int id) {
    (void)o; (void)id;
    fake_erases++;
    return 0;
}
static void fake_pad(struct pad_out *o) {
    memset(o, 0, sizeof(*o));
    o->fd = -1;
    o->buzz_id = -1;
    o->upload = fake_upload;
    o->play = fake_play;
    o->erase = fake_erase;
    fake_uploads = fake_plays = fake_erases = 0;
    fake_last_play_id = fake_last_count = -1;
    fake_next_id = 5;
    fake_upload_result = 0;
}

static void test_pad_out_rumble_uploads_and_plays(void) {
    struct pad_out o;
    fake_pad(&o);
    CHECK(pad_out_rumble(&o, 0x8000, 0x8000, 150) == 0);
    CHECK(fake_uploads == 1);
    CHECK(fake_uploaded.type == FF_RUMBLE);
    CHECK(fake_uploaded.id == -1);
    CHECK(fake_uploaded.u.rumble.strong_magnitude == 0x8000);
    CHECK(fake_uploaded.replay.length == 150);
    CHECK(fake_plays == 1 && fake_last_play_id == 5 && fake_last_count == 1);
    pad_out_close(&o);
    CHECK(fake_erases == 1);
}

static void write_config(const char *path, const char *text) { write_text(path, text); }

static void test_config_activation_buzz_default_on(void) {
    struct mirror_state s;
    init_state(&s);
    CHECK(s.activation_buzz == 1);
    struct config running;
    running_config(&s, &running);
    char path[] = "/tmp/config_buzzXXXXXX";
    int fd = mkstemp(path);
    CHECK(fd >= 0);
    close(fd);
    write_config(path, "{\"generation\": 3}");
    struct config next = running;
    CHECK(parse_config(path, &running, &next) == 0);
    CHECK(next.activation_buzz == 1);
    write_config(path, "{\"generation\": 4, \"activation_buzz\": false}");
    CHECK(parse_config(path, &running, &next) == 0);
    CHECK(next.activation_buzz == 0);
    unlink(path);
}

// The user's strength scales every effect the pad gets; an untouched pad plays them as they came.
static void test_pad_out_strength_scales_effects(void) {
    struct pad_out o;
    fake_pad(&o);
    pad_out_set_strength(&o, 50);
    CHECK(pad_out_rumble(&o, 0xffff, 0x8000, 150) == 0);
    CHECK(fake_uploaded.u.rumble.strong_magnitude == 0x7fff);
    CHECK(fake_uploaded.u.rumble.weak_magnitude == 0x4000);
    pad_out_set_strength(&o, 0);
    CHECK(pad_out_rumble(&o, 0xffff, 0x8000, 150) == 0);
    CHECK(fake_uploaded.u.rumble.strong_magnitude == 0);
    CHECK(fake_uploaded.u.rumble.weak_magnitude == 0);
    pad_out_set_strength(&o, 100);
    CHECK(pad_out_rumble(&o, 0xffff, 0x8000, 150) == 0);
    CHECK(fake_uploaded.u.rumble.strong_magnitude == 0xffff);
}

static void test_config_rumble_strength(void) {
    struct mirror_state s;
    init_state(&s);
    CHECK(s.rumble_strength == 100);
    struct config running;
    running_config(&s, &running);
    char path[] = "/tmp/config_strengthXXXXXX";
    int fd = mkstemp(path);
    CHECK(fd >= 0);
    close(fd);
    struct config next = running;
    write_config(path, "{\"generation\": 3, \"rumble\": true}");
    CHECK(parse_config(path, &running, &next) == 0);
    CHECK(next.rumble_strength == 100);
    write_config(path, "{\"generation\": 4, \"rumble_strength\": 40}");
    CHECK(parse_config(path, &running, &next) == 0);
    CHECK(next.rumble_strength == 40);
    write_config(path, "{\"generation\": 5, \"rumble_strength\": 900}");
    CHECK(parse_config(path, &running, &next) == 0);
    CHECK(next.rumble_strength == 100);
    write_config(path, "{\"generation\": 6, \"rumble_strength\": -5}");
    CHECK(parse_config(path, &running, &next) == 0);
    CHECK(next.rumble_strength == 0);
    unlink(path);
}

// A new strength is felt at once: the pad plays a sample of it. Any other change stays silent.
static void test_config_new_strength_plays_a_sample(void) {
    struct mirror_state s;
    init_state(&s);
    fake_pad(&s.pad);
    struct config next;
    running_config(&s, &next);
    next.rumble_strength = 50;
    apply_config(&s, &next);
    CHECK(fake_plays == 0);  // the mirror is not up yet

    s.rumble_started = 1;
    running_config(&s, &next);
    next.home_as_back = 1;
    apply_config(&s, &next);
    CHECK(fake_plays == 0);

    next.rumble_strength = 20;
    apply_config(&s, &next);
    CHECK(fake_plays == 1);
    CHECK(fake_uploaded.u.rumble.strong_magnitude == 0xffff * 20 / 100);

    next.rumble = 0;  // no sink to take down, and nothing to play while rumble is off
    apply_config(&s, &next);
    next.rumble_strength = 80;
    apply_config(&s, &next);
    CHECK(fake_plays == 1);
}

// ---- rumble sink ------------------------------------------------------------------------------

static void test_ff_map_roundtrip(void) {
    struct ff_map m;
    ff_map_init(&m);
    CHECK(ff_map_get(&m, 0) == -1);
    CHECK(ff_map_set(&m, 0, 5) == 0);
    CHECK(ff_map_set(&m, 15, 2) == 0);
    CHECK(ff_map_get(&m, 0) == 5);
    CHECK(ff_map_get(&m, 15) == 2);
    ff_map_clear(&m, 0);
    CHECK(ff_map_get(&m, 0) == -1);
    CHECK(ff_map_get(&m, 15) == 2);
}

static void test_ff_map_out_of_range(void) {
    struct ff_map m;
    ff_map_init(&m);
    CHECK(ff_map_set(&m, 16, 1) == -1);
    CHECK(ff_map_set(&m, -1, 1) == -1);
    CHECK(ff_map_get(&m, 16) == -1);
    CHECK(ff_map_get(&m, -1) == -1);
    ff_map_clear(&m, 99);  // harmless
    for (int i = 0; i < FF_MAP_SIZE; i++) CHECK(ff_map_get(&m, i) == -1);
}

static struct ff_effect rumble_effect(int id, unsigned short strong, unsigned short length) {
    struct ff_effect e;
    memset(&e, 0, sizeof(e));
    e.type = FF_RUMBLE;
    e.id = (short)id;
    e.u.rumble.strong_magnitude = strong;
    e.replay.length = length;
    return e;
}

static void fake_sink(struct rumble_sink *sink, struct pad_out *pad) {
    fake_pad(pad);
    memset(sink, 0, sizeof(*sink));
    sink->fd = -1;
    ff_map_init(&sink->map);
    sink->out = pad;
}

// A pad with every slot taken refuses the upload; the sink says so and remembers nothing.
static void test_ff_map_full_rejects_upload(void) {
    struct pad_out pad;
    struct rumble_sink sink;
    fake_sink(&sink, &pad);
    for (int i = 0; i < FF_MAP_SIZE; i++) {
        fake_next_id = i;
        struct ff_effect e = rumble_effect(i, 100, 50);
        CHECK(rumble_sink_upload(&sink, &e) == 0);
    }
    struct ff_map before = sink.map;
    fake_upload_result = -ENOSPC;
    struct ff_effect e = rumble_effect(3, 100, 50);
    e.id = 3;
    ff_map_clear(&sink.map, 3);
    before = sink.map;
    CHECK(rumble_sink_upload(&sink, &e) == -ENOSPC);
    CHECK(memcmp(&before, &sink.map, sizeof(before)) == 0);

    // An id the uinput side could never hand out (the 17th) is refused outright.
    fake_upload_result = 0;
    int uploads = fake_uploads;
    struct ff_effect extra = rumble_effect(16, 100, 50);
    CHECK(rumble_sink_upload(&sink, &extra) < 0);
    CHECK(fake_uploads == uploads);
    CHECK(memcmp(&before, &sink.map, sizeof(before)) == 0);

    // Erasing an id we never mapped is an error and changes nothing.
    CHECK(rumble_sink_erase(&sink, 3) < 0);
    CHECK(rumble_sink_erase(&sink, 40) < 0);
    CHECK(fake_erases == 0);
    CHECK(memcmp(&before, &sink.map, sizeof(before)) == 0);
}

static void test_sink_upload_replicates(void) {
    struct pad_out pad;
    struct rumble_sink sink;
    fake_sink(&sink, &pad);
    struct ff_effect e = rumble_effect(0, 0x4000, 300);
    e.u.rumble.weak_magnitude = 0x2000;
    CHECK(rumble_sink_upload(&sink, &e) == 0);
    CHECK(fake_uploads == 1);
    CHECK(fake_uploaded.id == -1);  // new on the pad
    CHECK(fake_uploaded.type == FF_RUMBLE);
    CHECK(fake_uploaded.u.rumble.strong_magnitude == 0x4000);
    CHECK(fake_uploaded.u.rumble.weak_magnitude == 0x2000);
    CHECK(fake_uploaded.replay.length == 300);
    CHECK(ff_map_get(&sink.map, 0) == 5);
    CHECK(e.id == 0);  // the sink's own id is left as the kernel gave it

    // Updating the same sink effect reuses the pad's id.
    struct ff_effect again = rumble_effect(0, 0x1000, 100);
    CHECK(rumble_sink_upload(&sink, &again) == 0);
    CHECK(fake_uploaded.id == 5);
}

static void test_sink_play_stop_maps_ids(void) {
    struct pad_out pad;
    struct rumble_sink sink;
    fake_sink(&sink, &pad);
    struct ff_effect e = rumble_effect(0, 0x4000, 300);
    CHECK(rumble_sink_upload(&sink, &e) == 0);
    rumble_sink_play(&sink, 0, 1);
    CHECK(fake_plays == 1 && fake_last_play_id == 5 && fake_last_count == 1);
    rumble_sink_play(&sink, 0, 0);
    CHECK(fake_plays == 2 && fake_last_play_id == 5 && fake_last_count == 0);
    rumble_sink_play(&sink, 7, 1);  // never uploaded: nothing reaches the pad
    CHECK(fake_plays == 2);
    CHECK(rumble_sink_erase(&sink, 0) == 0);
    CHECK(fake_erases == 1);
    CHECK(ff_map_get(&sink.map, 0) == -1);
}

// ---- vibrate_input_devices ----------------------------------------------------------------------

// Stands in for the `settings` binary: remembers what was run and answers `get` with a set value.
static char shell_log[8][128];
static int shell_count = 0;
static const char *settings_value = "null";
static int fake_shell(const char *command, char *out, size_t size) {
    if (shell_count < 8) snprintf(shell_log[shell_count], sizeof(shell_log[0]), "%s", command);
    shell_count++;
    if (out != NULL && size > 0) {
        snprintf(out, size, "%s\n", strstr(command, " get ") != NULL ? settings_value : "");
    }
    return 0;
}
static void fake_settings(const char *value) {
    vibrate_shell = fake_shell;
    shell_count = 0;
    settings_value = value;
    memset(shell_log, 0, sizeof(shell_log));
}

static void test_restore_command_null(void) {
    char cmd[128];
    CHECK(vibrate_setting_restore_command(NULL, cmd, sizeof(cmd)) == 0);
    CHECK(strcmp(cmd, "settings delete system vibrate_input_devices") == 0);
    CHECK(vibrate_setting_restore_command("null", cmd, sizeof(cmd)) == 0);
    CHECK(strcmp(cmd, "settings delete system vibrate_input_devices") == 0);
}

static void test_restore_command_keeps_previous_value(void) {
    char cmd[128];
    CHECK(vibrate_setting_restore_command("1", cmd, sizeof(cmd)) == 0);
    CHECK(strcmp(cmd, "settings put system vibrate_input_devices 1") == 0);
    CHECK(vibrate_setting_restore_command("0", cmd, sizeof(cmd)) == 0);
    CHECK(strcmp(cmd, "settings put system vibrate_input_devices 0") == 0);
}

static void test_restore_command_rejects_garbage(void) {
    char cmd[128];
    CHECK(vibrate_setting_restore_command("1; reboot", cmd, sizeof(cmd)) == 0);
    CHECK(strcmp(cmd, "settings delete system vibrate_input_devices") == 0);
    CHECK(vibrate_setting_restore_command("", cmd, sizeof(cmd)) == 0);
    CHECK(strcmp(cmd, "settings delete system vibrate_input_devices") == 0);
    CHECK(vibrate_setting_restore_command("12345678901234567890123", cmd, sizeof(cmd)) == 0);
    CHECK(strcmp(cmd, "settings delete system vibrate_input_devices") == 0);
}

static void temp_path(char *out, size_t size, const char *stem) {
    snprintf(out, size, "/tmp/%sXXXXXX", stem);
    int fd = mkstemp(out);
    if (fd >= 0) close(fd);
    unlink(out);
}

static void test_vibrate_setting_save_keeps_the_first_value(void) {
    char state[64];
    temp_path(state, sizeof(state), "rumble_state");
    fake_settings("0");
    CHECK(vibrate_setting_save(state) == 0);
    CHECK(shell_count == 2);
    CHECK(strcmp(shell_log[1], "settings put system vibrate_input_devices 1") == 0);
    // A second save (the first daemon crashed; the setting now reads 1) must not overwrite the
    // original value.
    fake_settings("1");
    CHECK(vibrate_setting_save(state) == 0);
    fake_settings("1");
    CHECK(vibrate_setting_restore(state) == 0);
    CHECK(shell_count == 1);
    CHECK(strcmp(shell_log[0], "settings put system vibrate_input_devices 0") == 0);
    CHECK(access(state, F_OK) != 0);
    // Nothing recorded: nothing to restore, and the setting is left alone.
    fake_settings("1");
    CHECK(vibrate_setting_restore(state) == 0);
    CHECK(shell_count == 0);
}

static void test_heal_restores_vibrate_setting_alone(void) {
    char state[64];
    temp_path(state, sizeof(state), "rumble_heal");
    write_text(state, "null\n");
    fake_settings("1");
    CHECK(heal(NULL, state, NULL) == 0);
    CHECK(shell_count == 1);
    CHECK(strcmp(shell_log[0], "settings delete system vibrate_input_devices") == 0);
    CHECK(access(state, F_OK) != 0);
}

static void test_heartbeat_reports_rumble(void) {
    struct mirror_state s;
    init_state(&s);
    char path[64];
    temp_path(path, sizeof(path), "heartbeat");
    s.heartbeat_file_path = path;
    s.config_generation = 7;
    s.rumble_state = RUMBLE_NO_FF;
    write_heartbeat(&s);
    char text[256] = "";
    FILE *f = fopen(path, "r");
    CHECK(f != NULL);
    if (f != NULL) {
        size_t got = fread(text, 1, sizeof(text) - 1, f);
        text[got] = '\0';
        fclose(f);
    }
    CHECK(strstr(text, "\ngeneration 7\n") != NULL);
    CHECK(strstr(text, "\nrumble no_ff\n") != NULL);
    s.rumble_state = RUMBLE_OK;
    write_heartbeat(&s);
    f = fopen(path, "r");
    if (f != NULL) {
        size_t got = fread(text, 1, sizeof(text) - 1, f);
        text[got] = '\0';
        fclose(f);
    }
    CHECK(strstr(text, "\nrumble ok\n") != NULL);
    if (s.heartbeat_fd >= 0) close(s.heartbeat_fd);
    unlink(path);
}

// Turning rumble off live takes the sink down and gives the setting back, without a restart.
static void test_config_rumble_off_destroys_sink(void) {
    struct mirror_state s;
    init_state(&s);
    struct pad_out pad;
    fake_pad(&pad);
    s.pad = pad;
    char state[64];
    temp_path(state, sizeof(state), "rumble_live");
    write_text(state, "0\n");
    s.rumble_state_path = state;
    s.rumble_started = 1;
    s.sink.fd = open("/dev/null", O_RDWR);
    ff_map_init(&s.sink.map);
    s.sink.out = &s.pad;
    s.rumble_state = RUMBLE_OK;
    fake_settings("1");

    struct config next;
    running_config(&s, &next);
    CHECK(next.rumble == 1);
    next.rumble = 0;
    next.generation = 9;
    apply_config(&s, &next);
    CHECK(!rumble_sink_active(&s.sink));
    CHECK(s.rumble_state == RUMBLE_OFF);
    CHECK(s.config_generation == 9);
    CHECK(shell_count == 1);
    CHECK(strcmp(shell_log[0], "settings put system vibrate_input_devices 0") == 0);
    CHECK(access(state, F_OK) != 0);
}

// The exit path frees the pad (and a claimed USB interface) BEFORE the slow `settings` restore: the
// stop command sends KILL half a second after TERM, and a restore that spawns a JVM can eat all of it.
static struct mirror_state *exiting = NULL;
static int pad_was_free_at_restore = -1;
static int sink_was_gone_at_restore = -1;
static int shell_watching_exit(const char *command, char *out, size_t size) {
    pad_was_free_at_restore = exiting->pad.upload == NULL;
    sink_was_gone_at_restore = !rumble_sink_active(&exiting->sink);
    return fake_shell(command, out, size);
}
static void test_exit_frees_the_pad_before_the_restore(void) {
    struct mirror_state s;
    init_state(&s);
    fake_pad(&s.pad);
    char state[64];
    temp_path(state, sizeof(state), "rumble_exit");
    write_text(state, "0\n");
    s.rumble_state_path = state;
    s.rumble_started = 1;
    s.sink.fd = open("/dev/null", O_RDWR);
    ff_map_init(&s.sink.map);
    s.sink.out = &s.pad;
    fake_settings("1");
    vibrate_shell = shell_watching_exit;
    exiting = &s;

    shutdown_outputs(&s);

    CHECK(shell_count == 1);
    CHECK(pad_was_free_at_restore == 1);
    CHECK(sink_was_gone_at_restore == 1);
    CHECK(strcmp(shell_log[0], "settings put system vibrate_input_devices 0") == 0);
    CHECK(access(state, F_OK) != 0);
}

static void make_dir(const char *root, const char *rel) {
    char path[512];
    snprintf(path, sizeof(path), "%s/%s", root, rel);
    mkdir(path, 0755);
}
static void put(const char *root, const char *rel, const char *text) {
    char path[512];
    snprintf(path, sizeof(path), "%s/%s", root, rel);
    write_text(path, text);
}

static void test_usb_state_roundtrip(void) {
    char path[64];
    temp_path(path, sizeof(path), "usb_state");
    CHECK(usb_state_write(path, 1, 12, 0) == 0);
    int bus = -1, dev = -1, iface = -1;
    CHECK(usb_state_read(path, &bus, &dev, &iface) == 0);
    CHECK(bus == 1 && dev == 12 && iface == 0);
    write_text(path, "1 12\n");
    CHECK(usb_state_read(path, &bus, &dev, &iface) != 0);
    write_text(path, "1 999 0\n");
    CHECK(usb_state_read(path, &bus, &dev, &iface) != 0);  // no such usbfs node name
    unlink(path);
    CHECK(usb_state_read(path, &bus, &dev, &iface) != 0);
    CHECK(usb_state_write(path, 1, 999, 0) != 0);  // refused, so a heal never reads it back
}

// Whether `ev` holds the event type/code/value.
static int find_event(const struct input_event *ev, int count, unsigned short type, unsigned short code, int value) {
    for (int i = 0; i < count; i++) {
        if (ev[i].type == type && ev[i].code == code && ev[i].value == value) return 1;
    }
    return 0;
}

// The timed motor output a rumble-by-magnitude device (SDL) sits on.
static unsigned short motor_sent[8][3];
static int motor_sent_count = 0;
static int record_motor(void *ctx, unsigned short strong, unsigned short weak, unsigned short duration_ms) {
    (void)ctx;
    if (motor_sent_count < 8) {
        motor_sent[motor_sent_count][0] = strong;
        motor_sent[motor_sent_count][1] = weak;
        motor_sent[motor_sent_count][2] = duration_ms;
    }
    motor_sent_count++;
    return 0;
}

static void test_motor_out_plays_and_stops_by_duration(void) {
    struct pad_out o;
    motor_sent_count = 0;
    CHECK(motor_out_open(&o, record_motor, NULL, NULL) == 0);
    struct ff_effect e = rumble_effect(-1, 0x8000, 300);
    e.u.rumble.weak_magnitude = 0x4000;
    int id = pad_out_upload(&o, &e, -1);
    CHECK(id >= 0);
    long long before = now_ms();
    CHECK(pad_out_play(&o, id, 1) == 0);
    CHECK(motor_sent_count == 1);
    CHECK(motor_sent[0][0] == 0x8000 && motor_sent[0][1] == 0x4000 && motor_sent[0][2] == 300);
    long long due = motor_out_due(&o);
    CHECK(due >= before + 300 && due <= now_ms() + 300);
    motor_out_tick(&o, due - 1);
    CHECK(motor_sent_count == 1);
    motor_out_tick(&o, due);
    CHECK(motor_sent_count == 2 && motor_sent[1][0] == 0 && motor_sent[1][1] == 0 && motor_sent[1][2] == 0);
    CHECK(motor_out_due(&o) == 0);
    pad_out_close(&o);
}

static void test_motor_out_rejects_non_rumble(void) {
    struct pad_out o;
    CHECK(motor_out_open(&o, record_motor, NULL, NULL) == 0);
    struct ff_effect periodic;
    memset(&periodic, 0, sizeof(periodic));
    periodic.type = FF_PERIODIC;
    periodic.id = -1;
    CHECK(o.upload(&o, &periodic) == -EINVAL);
    pad_out_close(&o);
}

// ---- SDL gamepad events to evdev ------------------------------------------------------------------
// SDL3's enum values written as literals: sdl_map must not need SDL's headers (host tests have none).

static void test_sdl_map_south_is_btn_south(void) {
    struct sdl_map_state st;
    sdl_map_init(&st);
    struct input_event out[4];
    CHECK(sdl_map_button(&st, 0, 1, out, 4) == 1);
    CHECK(out[0].type == EV_KEY && out[0].code == BTN_SOUTH && out[0].value == 1);
    CHECK(sdl_map_button(&st, 5, 1, out, 4) == 1 && out[0].code == BTN_MODE);   // GUIDE
    CHECK(sdl_map_button(&st, 4, 0, out, 4) == 1 && out[0].code == BTN_SELECT && out[0].value == 0);  // BACK
    CHECK(sdl_map_button(&st, 15, 1, out, 4) == 1 && out[0].code == KEY_RECORD);  // MISC1
}

static void test_sdl_map_dpad_to_hat(void) {
    struct sdl_map_state st;
    sdl_map_init(&st);
    struct input_event out[4];
    CHECK(sdl_map_button(&st, 11, 1, out, 4) == 1);  // DPAD_UP
    CHECK(out[0].type == EV_ABS && out[0].code == ABS_HAT0Y && out[0].value == -1);
    CHECK(sdl_map_button(&st, 12, 1, out, 4) == 1 && out[0].code == ABS_HAT0Y && out[0].value == 1);
    CHECK(sdl_map_button(&st, 11, 0, out, 4) == 1 && out[0].code == ABS_HAT0Y && out[0].value == 1);
    CHECK(sdl_map_button(&st, 12, 0, out, 4) == 1 && out[0].value == 0);
    CHECK(sdl_map_button(&st, 13, 1, out, 4) == 1 && out[0].code == ABS_HAT0X && out[0].value == -1);  // LEFT
    CHECK(sdl_map_button(&st, 14, 1, out, 4) == 1 && out[0].code == ABS_HAT0X && out[0].value == 1);   // RIGHT
}

static void test_sdl_map_trigger_range(void) {
    struct input_event out[4];
    CHECK(sdl_map_axis(4, 32767, out, 4) == 1);  // LEFT_TRIGGER
    CHECK(out[0].type == EV_ABS && out[0].code == ABS_Z && out[0].value == 32767);
    CHECK(sdl_map_axis(1, -32768, out, 4) == 1 && out[0].code == ABS_Y && out[0].value == -32768);  // LEFTY
    CHECK(sdl_map_axis(3, 100, out, 4) == 1 && out[0].code == ABS_RY);
}

// The Odin's own pad (and Android's layout for it) puts X, the left face button, on 0x133 and Y, the
// top one, on 0x134. SDL's west and north land there, so a pad read by SDL matches it.
static void test_sdl_map_face_buttons_match_the_odin(void) {
    struct sdl_map_state st;
    sdl_map_init(&st);
    struct input_event out[4];
    CHECK(sdl_map_button(&st, 0, 1, out, 4) == 1 && out[0].code == 0x130);  // south: A
    CHECK(sdl_map_button(&st, 1, 1, out, 4) == 1 && out[0].code == 0x131);  // east: B
    CHECK(sdl_map_button(&st, 2, 1, out, 4) == 1 && out[0].code == 0x133);  // west: X
    CHECK(sdl_map_button(&st, 3, 1, out, 4) == 1 && out[0].code == 0x134);  // north: Y
}

// SDL cannot sleep until a pad reports: it is pumped on a timer. Every 1 ms while the pad is in use,
// so input is as quick as before; after a second without input, every 8 ms, so an idle pad no longer
// wakes the handheld a thousand times a second.
static void test_sdl_pump_interval_backs_off_when_idle(void) {
    CHECK(sdl_pump_interval_ms(0) == 1);
    CHECK(sdl_pump_interval_ms(999) == 1);
    CHECK(sdl_pump_interval_ms(1000) == 8);
    CHECK(sdl_pump_interval_ms(600000) == 8);
}

static void test_sdl_map_drops_what_it_does_not_carry(void) {
    struct sdl_map_state st;
    sdl_map_init(&st);
    struct input_event out[4];
    CHECK(sdl_map_button(&st, 21, 1, out, 4) == 0);  // MISC2
    CHECK(sdl_map_axis(9, 5, out, 4) == 0);
}

// The GameSir in PS4 mode passes as a DualShock 4 (054c:09cc) but prints its buttons otherwise: the
// one in Select's place sends the touchpad click, and Capture sends Share. Only that pad is swapped,
// told apart by the device version in its GUID (0x0179): SDL names every pad with these ids "PS4
// Controller", so the name CRC is the same for all. A real DualShock (measured: 0x0100) keeps Share as
// Select and its touchpad click apart.
static void test_sdl_map_gamesir_ps4_swaps_select_and_capture(void) {
    CHECK(sdl_map_quirks_for_guid("03008fe54c050000cc09000079016800") & SDLM_QUIRK_TOUCHPAD_IS_SELECT);
    CHECK(sdl_map_quirks_for_guid("03008fe54c050000cc09000000016800") == 0);  // a real DualShock 4
    CHECK(sdl_map_quirks_for_guid("05008fe54c050000cc09000000016800") == 0);  // ... over Bluetooth
    CHECK(sdl_map_quirks_for_guid("03008fe55e0400008e02000014010000") == 0);  // same CRC, other ids
    CHECK(sdl_map_quirks_for_guid("") == 0 && sdl_map_quirks_for_guid(NULL) == 0);

    struct sdl_map_state st;
    sdl_map_init(&st);
    struct input_event out[4];
    CHECK(sdl_map_button(&st, 4, 1, out, 4) == 1 && out[0].code == BTN_SELECT);  // BACK, a real DualShock
    CHECK(sdl_map_button(&st, 20, 1, out, 4) == 1 && out[0].code == SDLM_CODE_TOUCHPAD);

    sdl_map_set_quirks(&st, SDLM_QUIRK_TOUCHPAD_IS_SELECT);
    CHECK(sdl_map_button(&st, 20, 1, out, 4) == 1 && out[0].type == EV_KEY && out[0].code == BTN_SELECT && out[0].value == 1);
    CHECK(sdl_map_button(&st, 20, 0, out, 4) == 1 && out[0].code == BTN_SELECT && out[0].value == 0);
    CHECK(sdl_map_button(&st, 4, 1, out, 4) == 1 && out[0].code == KEY_RECORD);
    CHECK(sdl_map_button(&st, 6, 1, out, 4) == 1 && out[0].code == BTN_START);
}

// Measured by USB (2026-12-28): its right paddle is a touch of a touchpad it does not have, always at
// (480, 466) of 1920 by 942. As a touch it would move the pointer.
static void a_gamesirs_paddle_is_no_finger(void) {
    const char *gamesir = "03008fe54c050000cc09000079016800";
    int quirks = sdl_map_quirks_for_guid(gamesir);
    CHECK(quirks & SDLM_QUIRK_TOUCH_IS_R4);
    struct sdl_map_state st;
    struct input_event out[SDLM_TOUCH_EVENTS];
    sdl_map_init(&st);
    CHECK(sdl_map_pad_touch(&st, 0, SDLM_TOUCH_DOWN, 0.25f, 0.5f, out, SDLM_TOUCH_EVENTS) == 4 && out[0].type == EV_ABS);
    sdl_map_set_quirks(&st, quirks);
    CHECK(sdl_map_pad_touch(&st, 0, SDLM_TOUCH_DOWN, 0.25f, 466 / 920.0f, out, SDLM_TOUCH_EVENTS) == 1);
    CHECK(out[0].type == EV_KEY && out[0].code == BTN_TRIGGER_HAPPY5 && out[0].value == 1);
    CHECK(sdl_map_pad_touch(&st, 0, SDLM_TOUCH_MOVE, 0.25f, 466 / 920.0f, out, SDLM_TOUCH_EVENTS) == 0);
    CHECK(sdl_map_pad_touch(&st, 0, SDLM_TOUCH_UP, 0.25f, 466 / 920.0f, out, SDLM_TOUCH_EVENTS) == 1 && out[0].value == 0);
    // Anywhere else nobody knows what it is, and it is still no finger.
    CHECK(sdl_map_pad_touch(&st, 0, SDLM_TOUCH_DOWN, 0.75f, 0.5f, out, SDLM_TOUCH_EVENTS) == 0);
    CHECK(sdl_map_pad_touch(&st, 0, SDLM_TOUCH_UP, 0.75f, 0.5f, out, SDLM_TOUCH_EVENTS) == 0);
    char line[64];
    sdl_map_extras_line(quirks, 1u << 4, line, sizeof(line));
    CHECK(strcmp(line, "extras 167 708\n") == 0);
}

// Reports captured from the pad (GameSir-Tegenaria Lite, 3537:1093, 2026-12-28), cut to what is read.
static void a_gamesirs_own_channel_gives_its_paddles(void) {
    unsigned char report[64] = {0x10, 0x14, 0, 0, 0x06, 0x09};
    struct input_event out[4];
    unsigned char held = 0;
    CHECK(gamesir_paddles(&held, report, sizeof(report), out) == 0);
    report[14] = 0x04;
    CHECK(gamesir_paddles(&held, report, sizeof(report), out) == 2);
    CHECK(out[0].type == EV_KEY && out[0].code == BTN_TRIGGER_HAPPY7 && out[0].value == 1 && out[1].type == EV_SYN);
    CHECK(gamesir_paddles(&held, report, sizeof(report), out) == 0);  // still held
    report[14] = 0x08;
    CHECK(gamesir_paddles(&held, report, sizeof(report), out) == 3);
    CHECK(out[0].code == BTN_TRIGGER_HAPPY7 && out[0].value == 0 && out[1].code == BTN_TRIGGER_HAPPY5 && out[1].value == 1);
    report[14] = 0x01;  // its M key, which is the pad's own
    CHECK(gamesir_paddles(&held, report, sizeof(report), out) == 2 && out[0].value == 0);
    CHECK(gamesir_paddles(&held, report, sizeof(report), out) == 0);
    report[0] = 0x81;
    report[14] = 0x04;
    CHECK(gamesir_paddles(&held, report, sizeof(report), out) == 0);
    report[0] = 0x10;
    CHECK(gamesir_paddles(&held, report, 14, out) == 0);
}

// The list shows the brand and, in parentheses, the pad it passes as: "GameSir (PS4)" for a pad
// known by its GUID, "<SDL's name> (Xbox)" for one under its own maker's vendor id. A pad under
// Microsoft's, Sony's or Nintendo's id with no known GUID keeps SDL's name: the brand is unknown.
static void test_sdl_map_display_name(void) {
    char name[96];
    sdl_map_display_name("03008fe54c050000cc09000079016800", 0x054c, "ps4", "PS4 Controller", name, sizeof(name));
    CHECK(strcmp(name, "GameSir (PS4)") == 0);
    // In Switch mode it is a "Pro Controller" by name too, so only its device version (0x0179, the
    // same in both modes) tells it from a real one.
    sdl_map_display_name("0300d71f7e0500000920000079016803", 0x057e, "switchpro", "Nintendo Switch Pro Controller", name,
                         sizeof(name));
    CHECK(strcmp(name, "GameSir (Switch)") == 0);
    // In Xbox mode it is a bare "Controller" under GameSir's own vendor id, 0x3537.
    sdl_map_display_name("03000069373500009310000079016800", 0x3537, "xbox360", "Controller", name, sizeof(name));
    CHECK(strcmp(name, "GameSir (Xbox)") == 0);
    CHECK(sdl_map_quirks_for_guid("0300d71f7e0500000920000079016803") == 0);
    sdl_map_display_name("0300d71f7e0500000920000010020000", 0x057e, "switchpro", "Nintendo Switch Pro Controller", name,
                         sizeof(name));
    CHECK(strcmp(name, "Nintendo Switch Pro Controller") == 0);
    sdl_map_display_name("03008fe54c050000cc09000000016800", 0x054c, "ps4", "PS4 Controller", name, sizeof(name));
    CHECK(strcmp(name, "PS4 Controller") == 0);
    sdl_map_display_name("030000005e0400008e02000014010000", 0x045e, "xbox360", "Xbox 360 Controller", name, sizeof(name));
    CHECK(strcmp(name, "Xbox 360 Controller") == 0);
    sdl_map_display_name("03006594c82d00000a31000014016800", 0x2dc8, "xbox360", "8BitDo Ultimate 2C", name, sizeof(name));
    CHECK(strcmp(name, "8BitDo Ultimate 2C (Xbox)") == 0);
    sdl_map_display_name("03006594c82d00000a31000014016800", 0x2dc8, "standard", "8BitDo Ultimate 2C", name, sizeof(name));
    CHECK(strcmp(name, "8BitDo Ultimate 2C") == 0);
    // A variant tag SDL's name ends with gives way to the mode, so the name stays short.
    sdl_map_display_name("03006594c82d00000a31000014016800", 0x2dc8, "xbox360", "8BitDo Ultimate 2C Wireless (WUKONG)",
                         name, sizeof(name));
    CHECK(strcmp(name, "8BitDo Ultimate 2C Wireless (Xbox)") == 0);
    CHECK(strcmp(sdl_map_mode_label("xboxone"), "Xbox") == 0 && strcmp(sdl_map_mode_label("switchpro"), "Switch") == 0);
    CHECK(strcmp(sdl_map_mode_label("ps5"), "PS5") == 0 && sdl_map_mode_label(NULL) == NULL);
}

static void test_sdl_axis_ranges_cover_sticks_and_triggers(void) {
    struct axis_range r[ABS_CNT];
    memset(r, 0, sizeof(r));
    sdl_axis_ranges(r);
    CHECK(r[ABS_X].present && r[ABS_X].minimum == -32768 && r[ABS_X].maximum == 32767 && r[ABS_X].rest == 0);
    CHECK(r[ABS_RY].present && r[ABS_RY].minimum == -32768);
    CHECK(r[ABS_Z].present && r[ABS_Z].minimum == 0 && r[ABS_Z].maximum == 32767 && r[ABS_Z].rest == 0);
    CHECK(r[ABS_HAT0Y].present && r[ABS_HAT0Y].minimum == -1 && r[ABS_HAT0Y].maximum == 1);
    CHECK(!r[ABS_THROTTLE].present);
}

// ---- which SDL device is the source the app gave -------------------------------------------------

static void link_to(const char *root, const char *rel_link, const char *rel_target) {
    char link[512], target[512];
    snprintf(link, sizeof(link), "%s/%s", root, rel_link);
    snprintf(target, sizeof(target), "%s/%s", root, rel_target);
    CHECK(symlink(target, link) == 0);
}

// A DS4-mode pad as the kernel lays it out: the HID device owns an input device (with its event
// node) and a hidraw node. A uinput pad has the input device alone.
static void make_hid_sysfs(char *root) {
    CHECK(mkdtemp(root) != NULL);
    make_dir(root, "devices");
    make_dir(root, "devices/hid0");
    make_dir(root, "devices/hid0/input");
    make_dir(root, "devices/hid0/input/input9");
    make_dir(root, "devices/virtual");
    make_dir(root, "devices/virtual/input30");
    make_dir(root, "class");
    make_dir(root, "class/input");
    make_dir(root, "class/input/event9");
    link_to(root, "class/input/event9/device", "devices/hid0/input/input9");
    link_to(root, "devices/hid0/input/input9/device", "devices/hid0");
    make_dir(root, "class/input/event30");
    link_to(root, "class/input/event30/device", "devices/virtual/input30");
    make_dir(root, "class/hidraw");
    make_dir(root, "class/hidraw/hidraw0");
    link_to(root, "class/hidraw/hidraw0/device", "devices/hid0");
}

static void test_resolve_evdev_finds_sibling_hidraw(void) {
    char root[] = "/tmp/sdl_resolveXXXXXX";
    make_hid_sysfs(root);
    char out[64];
    CHECK(sdl_resolve_evdev(root, "event9", out, sizeof(out)) == 0);
    CHECK(strcmp(out, "/dev/hidraw0") == 0);
}

static void test_resolve_evdev_without_hidraw_fails(void) {
    char root[] = "/tmp/sdl_resolveXXXXXX";
    make_hid_sysfs(root);
    char out[64];
    CHECK(sdl_resolve_evdev(root, "event30", out, sizeof(out)) == -1);
    CHECK(sdl_resolve_evdev(root, "event99", out, sizeof(out)) == -1);
}

static void make_usb_pad(const char *root, const char *port, const char *busnum, const char *devnum) {
    char rel[128];
    snprintf(rel, sizeof(rel), "bus/usb/devices/%s", port);
    make_dir(root, rel);
    snprintf(rel, sizeof(rel), "bus/usb/devices/%s/busnum", port);
    put(root, rel, busnum);
    snprintf(rel, sizeof(rel), "bus/usb/devices/%s/devnum", port);
    put(root, rel, devnum);
    snprintf(rel, sizeof(rel), "bus/usb/devices/%s:1.0", port);
    make_dir(root, rel);
    snprintf(rel, sizeof(rel), "bus/usb/devices/%s:1.0/bInterfaceNumber", port);
    put(root, rel, "00\n");
    snprintf(rel, sizeof(rel), "bus/usb/devices/%s:1.1", port);
    make_dir(root, rel);
    snprintf(rel, sizeof(rel), "bus/usb/devices/%s:1.1/bInterfaceNumber", port);
    put(root, rel, "01\n");
}

static void make_usb_sysfs(char *root) {
    CHECK(mkdtemp(root) != NULL);
    make_dir(root, "bus");
    make_dir(root, "bus/usb");
    make_dir(root, "bus/usb/devices");
}

static void test_resolve_usb_gives_libusb_path(void) {
    char root[] = "/tmp/sdl_usbXXXXXX";
    make_usb_sysfs(root);
    make_usb_pad(root, "1-1.2.1", "1\n", "7\n");
    char out[64];
    CHECK(sdl_resolve_usb(root, 1, 7, 0, out, sizeof(out)) == 0);
    CHECK(strcmp(out, "1-1.2.1:1.0") == 0);
    CHECK(sdl_resolve_usb(root, 1, 7, 1, out, sizeof(out)) == 0 && strcmp(out, "1-1.2.1:1.1") == 0);
    CHECK(sdl_resolve_usb(root, 1, 8, 0, out, sizeof(out)) == -1);
}

static void test_usb_numbers_roundtrip(void) {
    char root[] = "/tmp/sdl_usbXXXXXX";
    make_usb_sysfs(root);
    make_usb_pad(root, "1-1.2.1", "1\n", "7\n");
    int bus = 0, dev = 0, iface = -1;
    CHECK(sdl_usb_numbers(root, "1-1.2.1:1.1", &bus, &dev, &iface) == 0);
    CHECK(bus == 1 && dev == 7 && iface == 1);
    CHECK(sdl_usb_numbers(root, "1-9:1.0", &bus, &dev, &iface) == -1);
    CHECK(sdl_usb_numbers(root, "/dev/hidraw0", &bus, &dev, &iface) == -1);
}

static void two_identical_pads_resolve_by_path(void) {
    char root[] = "/tmp/sdl_usbXXXXXX";
    make_usb_sysfs(root);
    make_usb_pad(root, "1-1.2.1", "1\n", "7\n");
    make_usb_pad(root, "1-1.2.2", "1\n", "9\n");
    char out[64];
    CHECK(sdl_resolve_usb(root, 1, 9, 0, out, sizeof(out)) == 0 && strcmp(out, "1-1.2.2:1.0") == 0);
    CHECK(sdl_resolve_usb(root, 1, 7, 0, out, sizeof(out)) == 0 && strcmp(out, "1-1.2.1:1.0") == 0);
}

// ---- the SDL source, through fake ops ----------------------------------------------------------
// sdl_source.c is the one file that includes SDL and is built for the device only; the loop reaches
// it through `sdl`, which here points at a fake that hands back a pipe the test writes into.

static int fake_sdl_write_fd = -1;
static int fake_sdl_rumbles = 0;
static unsigned short fake_sdl_last[3];
static int fake_sdl_stops = 0;
static int fake_sdl_fail = 0;
static int fake_sdl_starts = 0;
static char fake_sdl_path[64];
static char exit_order[8][16];
static int exit_steps = 0;
static void note_exit_step(const char *step) {
    if (exit_steps < 8) snprintf(exit_order[exit_steps], sizeof(exit_order[0]), "%s", step);
    exit_steps++;
}
static int fake_sdl_index = -9;
static int fake_sdl_read_fd = -1;
static int fake_sdl_read_open_at_stop = -1;
static int fake_sdl_start(const char *path, int index, int timeout_ms, struct sdl_info *info) {
    (void)timeout_ms;
    fake_sdl_starts++;
    fake_sdl_index = index;
    snprintf(fake_sdl_path, sizeof(fake_sdl_path), "%s", path);
    if (fake_sdl_fail) {
        return -1;
    }
    int fds[2];
    if (pipe(fds) != 0) {
        return -1;
    }
    fake_sdl_write_fd = fds[1];
    fake_sdl_read_fd = fds[0];
    memset(info, 0, sizeof(*info));
    snprintf(info->driver, sizeof(info->driver), "ps4");
    snprintf(info->name, sizeof(info->name), "Fake Pad");
    snprintf(info->guid, sizeof(info->guid), "0300c1ce4c050000cc09000000016800");
    info->vendor = 0x054c;
    info->product = 0x09cc;
    info->can_rumble = 1;
    return fds[0];
}
static int fake_sdl_rumble(unsigned short strong, unsigned short weak, unsigned short duration_ms) {
    fake_sdl_rumbles++;
    fake_sdl_last[0] = strong;
    fake_sdl_last[1] = weak;
    fake_sdl_last[2] = duration_ms;
    return 0;
}
static void fake_sdl_stop(void) {
    fake_sdl_stops++;
    fake_sdl_read_open_at_stop = fake_sdl_read_fd >= 0 && fcntl(fake_sdl_read_fd, F_GETFD) != -1;
    note_exit_step("sdl stop");
}
static int fake_sdl_scans = 0;
static char fake_sdl_skip[64];
static int fake_sdl_scan(int settle_ms, const char *skip, sdl_scan_emit emit, void *ctx) {
    (void)settle_ms; (void)emit; (void)ctx;
    fake_sdl_scans++;
    snprintf(fake_sdl_skip, sizeof(fake_sdl_skip), "%s", skip != NULL ? skip : "");
    return 0;
}
static struct battery fake_sdl_battery = {-1, 0};
static struct battery fake_sdl_read_battery(void) {
    return fake_sdl_battery;
}
static const struct sdl_ops fake_sdl_ops = {fake_sdl_start, fake_sdl_rumble, fake_sdl_stop, fake_sdl_scan,
                                            fake_sdl_read_battery};
const struct sdl_ops *sdl = &fake_sdl_ops;

static void sdl_events_reach_the_target(void) {
    struct mirror_state s;
    fresh_state(&s);
    struct sdl_info info;
    s.source_fd = sdl->start("/dev/hidraw0", -1, 3000, &info);
    CHECK(s.source_fd >= 0);
    struct input_event batch[2];
    memset(batch, 0, sizeof(batch));
    batch[0].type = EV_KEY;
    batch[0].code = BTN_SOUTH;
    batch[0].value = 1;
    batch[1].type = EV_SYN;
    batch[1].code = SYN_REPORT;
    CHECK(write(fake_sdl_write_fd, batch, sizeof(batch)) == (ssize_t)sizeof(batch));
    CHECK(source_read(&s) == 0);
    struct input_event got[8];
    int n = read_target(got, 8);
    CHECK(find_event(got, n, EV_KEY, BTN_SOUTH, 1));
    close(fake_sdl_write_fd);
    close(s.source_fd);
}

static void sdl_removed_ends_the_run(void) {
    struct mirror_state s;
    fresh_state(&s);
    struct sdl_info info;
    s.source_fd = sdl->start("/dev/hidraw0", -1, 3000, &info);
    // The SDL thread closes its end when the pad is removed: the same EOF a dead evdev node gives.
    close(fake_sdl_write_fd);
    struct pollfd p = {.fd = s.source_fd, .events = POLLIN};
    CHECK(poll(&p, 1, 0) == 1);
    CHECK(source_read(&s) < 0);
    close(s.source_fd);
}

static void sdl_rumble_goes_to_sdl(void) {
    struct pad_out o;
    fake_sdl_rumbles = 0;
    CHECK(sdl_out_open(&o) == 0);
    struct ff_effect e = rumble_effect(-1, 0x8000, 250);
    e.u.rumble.weak_magnitude = 0x2000;
    int id = pad_out_upload(&o, &e, -1);
    CHECK(id >= 0);
    CHECK(pad_out_play(&o, id, 1) == 0);
    CHECK(fake_sdl_rumbles == 1);
    CHECK(fake_sdl_last[0] == 0x8000 && fake_sdl_last[1] == 0x2000 && fake_sdl_last[2] == 250);
    CHECK(pad_out_play(&o, id, 0) == 0);
    CHECK(fake_sdl_rumbles == 2 && fake_sdl_last[0] == 0 && fake_sdl_last[1] == 0);
    pad_out_close(&o);
}

// ---- choosing SDL or the kernel for a source -------------------------------------------------------

static int reconnects = 0, reconnect_bus = 0, reconnect_dev = 0, reconnect_iface = -1;
static void fake_reconnect(int bus, int dev, int iface) {
    reconnects++;
    reconnect_bus = bus;
    reconnect_dev = dev;
    reconnect_iface = iface;
}

// --scan --skip PATH: the pad the running mirror reads is left alone by the scan.
static void scan_passes_the_skip_path(void) {
    char *with_skip[] = {"input_mirror", "--scan", "--skip", "/dev/hidraw2"};
    fake_sdl_scans = 0;
    CHECK(run_scan(4, with_skip) == EXIT_SUCCESS);
    CHECK(fake_sdl_scans == 1 && strcmp(fake_sdl_skip, "/dev/hidraw2") == 0);
    char *plain[] = {"input_mirror", "--scan"};
    CHECK(run_scan(2, plain) == EXIT_SUCCESS);
    CHECK(fake_sdl_scans == 2 && fake_sdl_skip[0] == '\0');
    char *bad[] = {"input_mirror", "--scan", "--skip"};
    CHECK(run_scan(3, bad) == EXIT_FAILURE);
    char *odd[] = {"input_mirror", "--scan", "--what"};
    CHECK(run_scan(3, odd) == EXIT_FAILURE);
    CHECK(fake_sdl_scans == 2);
}

static void kill_mid_sdl_usb_leaves_a_record_heal_uses(void) {
    char root[] = "/tmp/sdl_usbXXXXXX";
    make_usb_sysfs(root);
    make_usb_pad(root, "1-1.2.1", "1\n", "7\n");
    char state[64];
    temp_path(state, sizeof(state), "sdl_usb_state");
    struct mirror_state s;
    fresh_state(&s);
    s.usb_state_path = state;
    fake_sdl_fail = 0;
    CHECK(choose_sdl(&s, "usb:1:7:0", root, INPUT_DRIVER_AUTO) == 0);
    CHECK(strcmp(fake_sdl_path, "1-1.2.1:1.0") == 0);
    CHECK(strcmp(s.input_driver, "sdl ps4") == 0);
    int bus = 0, dev = 0, iface = -1;
    CHECK(usb_state_read(state, &bus, &dev, &iface) == 0 && bus == 1 && dev == 7 && iface == 0);
    // KILL lands here: nothing stops SDL, and the next heal gives the pad back to its driver.
    reconnects = 0;
    usb_reconnect = fake_reconnect;
    heal(NULL, NULL, state);
    CHECK(reconnects == 1 && reconnect_bus == 1 && reconnect_dev == 7 && reconnect_iface == 0);
    CHECK(access(state, F_OK) != 0);
    close(fake_sdl_write_fd);
    close(s.source_fd);
}

static void clean_sdl_stop_removes_the_record(void) {
    char root[] = "/tmp/sdl_usbXXXXXX";
    make_usb_sysfs(root);
    make_usb_pad(root, "1-1.2.1", "1\n", "7\n");
    char state[64];
    temp_path(state, sizeof(state), "sdl_usb_state");
    struct mirror_state s;
    fresh_state(&s);
    s.usb_state_path = state;
    fake_sdl_fail = 0;
    CHECK(choose_sdl(&s, "usb:1:7:0", root, INPUT_DRIVER_AUTO) == 0);
    CHECK(access(state, F_OK) == 0);
    int stops = fake_sdl_stops;
    sdl_source_stop(&s);
    CHECK(fake_sdl_stops == stops + 1);
    CHECK(access(state, F_OK) != 0);
    close(fake_sdl_write_fd);
    close(s.source_fd);
}

static int shell_noting_restore(const char *command, char *out, size_t size) {
    note_exit_step("restore");
    return fake_shell(command, out, size);
}

static void exit_stops_sdl_before_the_restore(void) {
    char root[] = "/tmp/sdl_resolveXXXXXX";
    make_hid_sysfs(root);
    struct mirror_state s;
    init_state(&s);
    fake_sdl_fail = 0;
    CHECK(choose_sdl(&s, "/dev/input/event9", root, INPUT_DRIVER_AUTO) == 0);
    CHECK(strcmp(fake_sdl_path, "/dev/hidraw0") == 0);
    CHECK(sdl_out_open(&s.pad) == 0);
    char state[64];
    temp_path(state, sizeof(state), "rumble_sdl_exit");
    write_text(state, "0\n");
    s.rumble_state_path = state;
    s.rumble_started = 1;
    s.sink.fd = open("/dev/null", O_RDWR);
    ff_map_init(&s.sink.map);
    s.sink.out = &s.pad;
    fake_settings("1");
    vibrate_shell = shell_noting_restore;
    exit_steps = 0;

    shutdown_outputs(&s);

    CHECK(exit_steps == 2);
    CHECK(strcmp(exit_order[0], "sdl stop") == 0);
    CHECK(strcmp(exit_order[1], "restore") == 0);
    CHECK(s.pad.upload == NULL);
    close(fake_sdl_write_fd);
    close(s.source_fd);
}

static void reload_keeps_the_sdl_source(void) {
    char root[] = "/tmp/sdl_resolveXXXXXX";
    make_hid_sysfs(root);
    struct mirror_state s;
    fresh_state(&s);
    fake_sdl_fail = 0;
    CHECK(choose_sdl(&s, "/dev/input/event9", root, INPUT_DRIVER_AUTO) == 0);
    int sdl_fd = s.source_fd;
    int grab[2];
    CHECK(pipe(grab) == 0);
    s.grab_fd = grab[0];  // the evdev node, held grabbed and drained
    int starts = fake_sdl_starts, stops = fake_sdl_stops;

    struct binding swap = {BIND_KEY, BTN_SOUTH, 0, BIND_KEY, BTN_EAST, 0};
    struct config next = {.kill_app_trigger = {2, {BTN_SELECT, BTN_START}}, .mouse_trigger = {2, {BTN_SELECT, BTN_THUMBR}},
                          .back_trigger = {1, {BTN_MODE}},
                          .generation = 7, .binding_count = 1};
    next.bindings[0] = swap;
    apply_config(&s, &next);

    CHECK(s.config_generation == 7 && s.mapping.count == 1);
    CHECK(fake_sdl_starts == starts && fake_sdl_stops == stops);
    struct pollfd fds[POLL_SLOTS];
    struct poll_index at;
    int count = build_poll_set(&s, fds, &at);
    CHECK(count >= 2);
    CHECK(fds[at.source].fd == sdl_fd && fds[at.source].events == POLLIN);
    CHECK(at.grab >= 0 && fds[at.grab].fd == grab[0]);

    // And the swapped mapping applies to what SDL sends.
    struct input_event batch[2];
    memset(batch, 0, sizeof(batch));
    batch[0].type = EV_KEY;
    batch[0].code = BTN_SOUTH;
    batch[0].value = 1;
    batch[1].type = EV_SYN;
    CHECK(write(fake_sdl_write_fd, batch, sizeof(batch)) == (ssize_t)sizeof(batch));
    CHECK(source_read(&s) == 0);
    struct input_event got[8];
    int n = read_target(got, 8);
    CHECK(find_event(got, n, EV_KEY, BTN_EAST, 1));
    close(fake_sdl_write_fd);
    close(sdl_fd);
    close(grab[0]);
    close(grab[1]);
}

static void sdl_open_timeout_falls_back_to_kernel(void) {
    char root[] = "/tmp/sdl_resolveXXXXXX";
    make_hid_sysfs(root);
    struct mirror_state s;
    fresh_state(&s);
    char beat[64];
    temp_path(beat, sizeof(beat), "sdl_beat");
    s.heartbeat_file_path = beat;
    s.heartbeat_fd = -1;
    fake_sdl_fail = 1;
    int starts = fake_sdl_starts;
    CHECK(choose_sdl(&s, "/dev/input/event9", root, INPUT_DRIVER_AUTO) < 0);
    fake_sdl_fail = 0;
    CHECK(fake_sdl_starts == starts + 1);
    CHECK(strcmp(s.input_driver, "kernel") == 0);

    // The kernel path: the evdev node is the source again.
    int evdev[2];
    CHECK(pipe(evdev) == 0);
    s.source_fd = evdev[0];
    struct input_event batch[2];
    memset(batch, 0, sizeof(batch));
    batch[0].type = EV_KEY;
    batch[0].code = BTN_SOUTH;
    batch[0].value = 1;
    batch[1].type = EV_SYN;
    CHECK(write(evdev[1], batch, sizeof(batch)) == (ssize_t)sizeof(batch));
    CHECK(source_read(&s) == 0);
    struct input_event got[8];
    int n = read_target(got, 8);
    CHECK(find_event(got, n, EV_KEY, BTN_SOUTH, 1));

    write_heartbeat(&s);
    char text[256] = {0};
    FILE *f = fopen(beat, "r");
    CHECK(f != NULL);
    if (f != NULL) {
        size_t got_bytes = fread(text, 1, sizeof(text) - 1, f);
        (void)got_bytes;
        fclose(f);
    }
    CHECK(strstr(text, "\ninput kernel\n") != NULL);
    if (s.heartbeat_fd >= 0) close(s.heartbeat_fd);
    unlink(beat);
    close(evdev[0]);
    close(evdev[1]);
}

static void input_driver_kernel_never_starts_sdl(void) {
    char root[] = "/tmp/sdl_resolveXXXXXX";
    make_hid_sysfs(root);
    struct mirror_state s;
    fresh_state(&s);
    fake_sdl_fail = 0;
    int starts = fake_sdl_starts;
    CHECK(choose_sdl(&s, "/dev/input/event9", root, INPUT_DRIVER_KERNEL) < 0);
    CHECK(fake_sdl_starts == starts);
    CHECK(strcmp(s.input_driver, "kernel") == 0);
    int driver = -1;
    CHECK(parse_input_driver("kernel", &driver) == 0 && driver == INPUT_DRIVER_KERNEL);
    CHECK(parse_input_driver("auto", &driver) == 0 && driver == INPUT_DRIVER_AUTO);
    CHECK(parse_input_driver("sdl", &driver) == 0 && driver == INPUT_DRIVER_SDL);
    CHECK(parse_input_driver("evdev", &driver) != 0);
}

// ---- input_mirror --scan ------------------------------------------------------------------------

static struct sdl_info scan_info(void) {
    struct sdl_info info;
    memset(&info, 0, sizeof(info));
    snprintf(info.driver, sizeof(info.driver), "ps4");
    snprintf(info.name, sizeof(info.name), "PS4 Controller");
    snprintf(info.serial, sizeof(info.serial), "a4:ae:12:00:11:22");
    snprintf(info.guid, sizeof(info.guid), "0300c1ce4c050000cc09000000016800");
    info.vendor = 0x054c;
    info.product = 0x09cc;
    info.can_rumble = 1;
    return info;
}

static void test_scan_format_fields(void) {
    struct sdl_info info = scan_info();
    char line[512];
    CHECK(sdl_scan_format(&info, "/dev/hidraw0", 0, "/sys/devices/x/0003:054C:09CC.0001", line, sizeof(line)) > 0);
    CHECK(strcmp(line, "pad\tsdl:/dev/hidraw0#0\t054c:09cc\t0300c1ce4c050000cc09000000016800\t"
                       "a4:ae:12:00:11:22\tps4\t1\t/sys/devices/x/0003:054C:09CC.0001\tPS4 Controller\n") == 0);
    // An empty serial is a field still, so the columns never shift.
    info.serial[0] = '\0';
    info.can_rumble = 0;
    CHECK(sdl_scan_format(&info, "1-1.2.1:1.0", 0, "/sys/bus/usb/devices/1-1.2.1", line, sizeof(line)) > 0);
    CHECK(strstr(line, "\tsdl:1-1.2.1:1.0#0\t") != NULL);
    CHECK(strstr(line, "\t\tps4\t0\t") != NULL);
    CHECK(sdl_scan_format(&info, "/dev/hidraw0", 0, "", line, 20) < 0);  // too small: nothing half-written
}

static void test_scan_format_scrubs_tabs(void) {
    struct sdl_info info = scan_info();
    snprintf(info.name, sizeof(info.name), "Evil\tPad\nnext");
    snprintf(info.serial, sizeof(info.serial), "s\tn");
    char line[512];
    CHECK(sdl_scan_format(&info, "/dev/hidraw0", 0, "/sys/x", line, sizeof(line)) > 0);
    CHECK(strstr(line, "Evil Pad next\n") != NULL);
    CHECK(strstr(line, "\ts n\t") != NULL);
    int tabs = 0, newlines = 0;
    for (const char *c = line; *c; c++) {
        tabs += *c == '\t';
        newlines += *c == '\n';
    }
    CHECK(tabs == 8 && newlines == 1);
}

static void test_scan_gamecube_ports_are_numbered(void) {
    struct sdl_info info = scan_info();
    snprintf(info.driver, sizeof(info.driver), "gamecube");
    char line[512];
    for (int n = 0; n < 4; n++) {
        char want[64];
        snprintf(want, sizeof(want), "\tsdl:/dev/hidraw3#%d\t", n);
        CHECK(sdl_scan_format(&info, "/dev/hidraw3", n, "/sys/x", line, sizeof(line)) > 0);
        CHECK(strstr(line, want) != NULL);
    }
}

static void test_scan_skips_the_firmware_and_evdev(void) {
    struct sdl_info info = scan_info();
    CHECK(sdl_scan_wants(&info, "/dev/hidraw0"));
    CHECK(sdl_scan_wants(&info, "1-1.2.1:1.0"));
    CHECK(!sdl_scan_wants(&info, "/dev/input/event5"));  // SDL's evdev backend, not a HIDAPI driver
    CHECK(!sdl_scan_wants(&info, NULL));
    info.vendor = 0x2020;  // the handheld's own pad and its republished twins
    CHECK(!sdl_scan_wants(&info, "/dev/hidraw0"));
}

static void test_syspath_of_hidraw_and_usb(void) {
    char root[] = "/tmp/sdl_resolveXXXXXX";
    make_hid_sysfs(root);
    char out[PATH_MAX], want[PATH_MAX];
    CHECK(sdl_syspath(root, "/dev/hidraw0", out, sizeof(out)) == 0);
    snprintf(want, sizeof(want), "%s/devices/hid0", root);
    char real[PATH_MAX];  // realpath() writes up to PATH_MAX
    CHECK(realpath(want, real) != NULL && strcmp(out, real) == 0);
    char usb[] = "/tmp/sdl_usbXXXXXX";
    make_usb_sysfs(usb);
    make_usb_pad(usb, "1-1.2.1", "1\n", "7\n");
    CHECK(sdl_syspath(usb, "1-1.2.1:1.0", out, sizeof(out)) == 0);
    snprintf(want, sizeof(want), "%s/bus/usb/devices/1-1.2.1", usb);
    CHECK(realpath(want, real) != NULL && strcmp(out, real) == 0);
    CHECK(sdl_syspath(root, "/dev/hidraw9", out, sizeof(out)) != 0);
}

// ---- the running daemon reports its own pad ----------------------------------------------------

static void read_whole(const char *path, char *out, size_t size) {
    memset(out, 0, size);
    FILE *f = fopen(path, "r");
    if (f != NULL) {
        size_t got = fread(out, 1, size - 1, f);
        (void)got;
        fclose(f);
    }
}

static void heartbeat_lists_the_open_pad(void) {
    char root[] = "/tmp/sdl_resolveXXXXXX";
    make_hid_sysfs(root);
    struct mirror_state s;
    fresh_state(&s);
    char beat[64];
    temp_path(beat, sizeof(beat), "sdl_pad_beat");
    s.heartbeat_file_path = beat;
    s.heartbeat_fd = -1;
    fake_sdl_fail = 0;
    CHECK(choose_sdl(&s, "/dev/input/event9", root, INPUT_DRIVER_AUTO) == 0);
    write_heartbeat(&s);
    char text[1024];
    read_whole(beat, text, sizeof(text));
    char sys[PATH_MAX], hid[PATH_MAX], want[PATH_MAX + 256];
    snprintf(hid, sizeof(hid), "%s/devices/hid0", root);
    CHECK(realpath(hid, sys) != NULL);
    snprintf(want, sizeof(want),
             "\npad\tsdl:/dev/hidraw0#0\t054c:09cc\t0300c1ce4c050000cc09000000016800\t\tps4\t1\t%s\tFake Pad\n", sys);
    CHECK(strstr(text, want) != NULL);
    CHECK(strstr(text, "\ninput sdl ps4\n") != NULL);
    if (s.heartbeat_fd >= 0) close(s.heartbeat_fd);
    unlink(beat);
    close(fake_sdl_write_fd);
    close(s.source_fd);

    // On the kernel path there is no SDL pad to report.
    fresh_state(&s);
    s.heartbeat_file_path = beat;
    s.heartbeat_fd = -1;
    CHECK(choose_sdl(&s, "/dev/input/event9", root, INPUT_DRIVER_KERNEL) < 0);
    write_heartbeat(&s);
    read_whole(beat, text, sizeof(text));
    CHECK(strstr(text, "\npad\t") == NULL);
    if (s.heartbeat_fd >= 0) close(s.heartbeat_fd);
    unlink(beat);
}

// ---- the pad's battery ------------------------------------------------------------------------

// A power supply as the kernel lays it out, under the class and, with `hid`, under the pad's HID device.
static void make_supply(const char *root, const char *hid, const char *name, const char *scope, const char *capacity,
                        const char *status) {
    char dir[256], rel[300];
    if (hid != NULL) {
        snprintf(rel, sizeof(rel), "%s/power_supply", hid);
        make_dir(root, rel);
        snprintf(dir, sizeof(dir), "%s/power_supply/%s", hid, name);
    } else {
        make_dir(root, "class/power_supply");
        snprintf(dir, sizeof(dir), "class/power_supply/%s", name);
    }
    make_dir(root, dir);
    if (scope != NULL) {
        snprintf(rel, sizeof(rel), "%s/scope", dir);
        put(root, rel, scope);
    }
    snprintf(rel, sizeof(rel), "%s/capacity", dir);
    put(root, rel, capacity);
    snprintf(rel, sizeof(rel), "%s/status", dir);
    put(root, rel, status);
}

static void battery_of_the_pads_own_hid_device(void) {
    char root[] = "/tmp/batteryXXXXXX";
    make_hid_sysfs(root);
    make_supply(root, "devices/hid0", "whatever", "Device\n", "62\n", "Discharging\n");
    struct battery b = battery_read_sysfs(root, "event9");
    CHECK(b.percent == 62 && b.charging == 0);
}

// The 8BitDo has said 116. A full pad on its cable is not running out either.
static void battery_is_clamped_and_full_counts_as_charging(void) {
    char root[] = "/tmp/batteryXXXXXX";
    make_hid_sysfs(root);
    make_supply(root, "devices/hid0", "b", "Device\n", "116\n", "Full\n");
    struct battery b = battery_read_sysfs(root, "event9");
    CHECK(b.percent == 100 && b.charging == 1);
}

// The firmware's twin has no HID device; what it shares with the real pad is the uniq.
static void battery_of_a_twin_is_found_by_uniq(void) {
    char root[] = "/tmp/batteryXXXXXX";
    make_hid_sysfs(root);
    put(root, "devices/virtual/input30/uniq", "E4:17:D8:01:02:03\n");
    make_supply(root, NULL, "battery", NULL, "77\n", "Discharging\n");
    make_supply(root, NULL, "hid-aa:aa:aa:aa:aa:aa-battery", "Device\n", "11\n", "Discharging\n");
    CHECK(battery_read_sysfs(root, "event30").percent == -1);
    make_supply(root, NULL, "sony_controller_battery_e4:17:d8:01:02:03", "Device\n", "45\n", "Charging\n");
    struct battery b = battery_read_sysfs(root, "event30");
    CHECK(b.percent == 45 && b.charging == 1);
}

// Most twins carry no uniq at all, and then it is the pad of that name made just before the twin.
static void battery_of_a_twin_with_no_uniq_is_the_pads_before_it(void) {
    char root[] = "/tmp/batteryXXXXXX";
    make_hid_sysfs(root);
    put(root, "devices/hid0/input/input9/name", "PS3 Pad\n");
    make_supply(root, "devices/hid0", "b", "Device\n", "45\n", "Discharging\n");
    put(root, "devices/virtual/input30/name", "Another Pad\n");
    CHECK(battery_read_sysfs(root, "event30").percent == -1);
    put(root, "devices/virtual/input30/name", "PS3 Pad\n");
    CHECK(battery_read_sysfs(root, "event30").percent == 45);
    // A second one of the same name, made after the twin: not its pad, whatever it says.
    make_dir(root, "devices/hid1");
    make_dir(root, "devices/hid1/input31");
    put(root, "devices/hid1/input31/name", "PS3 Pad\n");
    link_to(root, "devices/hid1/input31/device", "devices/hid1");
    make_dir(root, "class/input/event31");
    link_to(root, "class/input/event31/device", "devices/hid1/input31");
    make_supply(root, "devices/hid1", "b", "Device\n", "12\n", "Discharging\n");
    CHECK(battery_read_sysfs(root, "event30").percent == 45);
}

static void battery_is_never_the_consoles(void) {
    char root[] = "/tmp/batteryXXXXXX";
    make_hid_sysfs(root);
    make_supply(root, NULL, "battery", NULL, "77\n", "Discharging\n");
    // No uniq, or one so short it could sit in any name: no match by name.
    CHECK(battery_read_sysfs(root, "event30").percent == -1);
    put(root, "devices/virtual/input30/uniq", "battery\n");
    CHECK(battery_read_sysfs(root, "event30").percent == -1);
    // Nor one that hangs from the pad's device but does not say it powers a peripheral.
    make_supply(root, "devices/hid0", "bms", "System\n", "77\n", "Discharging\n");
    CHECK(battery_read_sysfs(root, "event9").percent == -1);
}

// The kernel says "Unknown" with a capacity of 0 until the pad has reported one.
static void battery_not_reported_yet_is_unknown(void) {
    char root[] = "/tmp/batteryXXXXXX";
    make_hid_sysfs(root);
    make_supply(root, "devices/hid0", "b", "Device\n", "0\n", "Unknown\n");
    CHECK(battery_read_sysfs(root, "event9").percent == -1);
}

static void battery_is_read_again_soon_when_it_matters(void) {
    struct battery_pace pace;
    battery_pace_init(&pace);
    const struct battery none = {-1, 0}, fine = {60, 0}, low = {18, 0}, empty = {5, 0}, plugged = {5, 1};
    // Nothing said yet: asked again shortly, but not for ever.
    for (int i = 0; i < 6; i++) CHECK(battery_pace_next(&pace, none) == 5000);
    CHECK(battery_pace_next(&pace, none) == 60000);
    CHECK(battery_pace_next(&pace, fine) == 60000);
    // Each threshold crossed is confirmed once, then back to the slow rate.
    CHECK(battery_pace_next(&pace, low) == 5000);
    CHECK(battery_pace_next(&pace, low) == 60000);
    CHECK(battery_pace_next(&pace, empty) == 5000);
    CHECK(battery_pace_next(&pace, empty) == 60000);
    CHECK(battery_pace_next(&pace, plugged) == 60000);
}

static void heartbeat_carries_the_battery(void) {
    struct mirror_state s;
    fresh_state(&s);
    char beat[64], text[1024];
    temp_path(beat, sizeof(beat), "battery_beat");
    s.heartbeat_file_path = beat;
    s.heartbeat_fd = -1;
    s.sdl_active = 1;
    snprintf(s.open_pad, sizeof(s.open_pad), "pad\tsdl:x\n");
    write_heartbeat(&s);
    read_whole(beat, text, sizeof(text));
    CHECK(strstr(text, "battery") == NULL);
    fake_sdl_battery = (struct battery){62, 0};
    write_heartbeat(&s);
    read_whole(beat, text, sizeof(text));
    CHECK(strstr(text, "\nbattery 62\npad\t") != NULL);
    fake_sdl_battery = (struct battery){100, 1};
    write_heartbeat(&s);
    read_whole(beat, text, sizeof(text));
    CHECK(strstr(text, "\nbattery 100 charging\npad\t") != NULL);
    fake_sdl_battery = (struct battery){-1, 0};

    // The kernel path has its own reading, and never SDL's.
    s.sdl_active = 0;
    battery_publish((struct battery){9, 0});
    write_heartbeat(&s);
    read_whole(beat, text, sizeof(text));
    CHECK(strstr(text, "\nbattery 9\n") != NULL);
    battery_publish((struct battery){-1, 0});
    if (s.heartbeat_fd >= 0) close(s.heartbeat_fd);
    unlink(beat);
}

// ---- a usb: source ---------------------------------------------------------------------------

static void test_source_arg_usb(void) {
    int bus = 0, dev = 0, iface = -1;
    CHECK(parse_usb_source("usb:001:007:0", &bus, &dev, &iface) == 0);
    CHECK(bus == 1 && dev == 7 && iface == 0);
    CHECK(parse_usb_source("usb:3:12:2", &bus, &dev, &iface) == 0);
    CHECK(bus == 3 && dev == 12 && iface == 2);
    CHECK(parse_usb_source("/dev/input/event3", &bus, &dev, &iface) != 0);
    CHECK(parse_usb_source("usb:1:7", &bus, &dev, &iface) != 0);
    CHECK(parse_usb_source("usb:1:7:0:9", &bus, &dev, &iface) != 0);
    CHECK(parse_usb_source("usb:0:7:0", &bus, &dev, &iface) != 0);
    CHECK(parse_usb_source("usb:1:200:0", &bus, &dev, &iface) != 0);
    CHECK(parse_usb_source("usb:a:7:0", &bus, &dev, &iface) != 0);

    // A usb: source is SDL's alone: it is opened through libusb at the interface's path.
    char root[] = "/tmp/usb_sourceXXXXXX";
    make_usb_sysfs(root);
    make_usb_pad(root, "1-1.2.1", "1\n", "7\n");
    char state[64];
    temp_path(state, sizeof(state), "usb_source_state");
    struct mirror_state s;
    init_state(&s);
    s.usb_state_path = state;
    fake_sdl_fail = 0;
    fake_sdl_path[0] = '\0';
    CHECK(open_source(&s, "usb:1:7:0", root, INPUT_DRIVER_AUTO) == 0);
    CHECK(strcmp(fake_sdl_path, "1-1.2.1:1.0") == 0);
    CHECK(s.sdl_active && s.sdl_usb);
    CHECK(s.grab_fd < 0);  // no evdev node to hold
    sdl_source_stop(&s);
    close(fake_sdl_write_fd);
    close(s.source_fd);
}

// An sdl: source names SDL's device and the pad's order there, as the scan listed it.
static void test_source_arg_sdl(void) {
    char hid[] = "/tmp/sdl_srcXXXXXX";
    make_hid_sysfs(hid);
    struct mirror_state s;
    init_state(&s);
    fake_sdl_fail = 0;
    CHECK(open_source(&s, "sdl:/dev/hidraw0#2", hid, INPUT_DRIVER_AUTO) == 0);
    CHECK(strcmp(fake_sdl_path, "/dev/hidraw0") == 0 && fake_sdl_index == 2);
    CHECK(s.sdl_active && !s.sdl_usb);
    sdl_source_stop(&s);
    close(fake_sdl_write_fd);
    close(s.source_fd);
    if (s.grab_fd >= 0) close(s.grab_fd);

    // A libusb device is recorded for the heal, as a usb: source is.
    char usb[] = "/tmp/sdl_srcXXXXXX";
    make_usb_sysfs(usb);
    make_usb_pad(usb, "1-1.2.1", "1\n", "7\n");
    char state[64];
    temp_path(state, sizeof(state), "sdl_src_state");
    init_state(&s);
    s.usb_state_path = state;
    CHECK(open_source(&s, "sdl:1-1.2.1:1.0#0", usb, INPUT_DRIVER_AUTO) == 0);
    CHECK(strcmp(fake_sdl_path, "1-1.2.1:1.0") == 0 && fake_sdl_index == 0 && s.sdl_usb);
    int bus = 0, dev = 0, iface = -1;
    CHECK(usb_state_read(state, &bus, &dev, &iface) == 0 && bus == 1 && dev == 7 && iface == 0);
    sdl_source_stop(&s);
    close(fake_sdl_write_fd);
    close(s.source_fd);

    // Nothing else reads an sdl: source: no SDL, no run. A malformed one never starts SDL.
    init_state(&s);
    s.usb_state_path = state;
    fake_sdl_fail = 1;
    CHECK(open_source(&s, "sdl:1-1.2.1:1.0#0", usb, INPUT_DRIVER_AUTO) != 0);
    CHECK(s.source_fd < 0 && access(state, F_OK) != 0);
    fake_sdl_fail = 0;
    int starts = fake_sdl_starts;
    const char *bad[] = {"sdl:", "sdl:/dev/hidraw0", "sdl:#0", "sdl:/dev/hidraw0#", "sdl:/dev/hidraw0#99", "sdl:/dev/hidraw0#x"};
    for (size_t i = 0; i < sizeof(bad) / sizeof(bad[0]); i++) {
        init_state(&s);
        CHECK(open_source(&s, bad[i], hid, INPUT_DRIVER_AUTO) != 0);
    }
    init_state(&s);
    CHECK(open_source(&s, "sdl:/dev/hidraw0#0", hid, INPUT_DRIVER_KERNEL) != 0);
    CHECK(fake_sdl_starts == starts);
}

// The pad's own evdev nodes, when the firmware left them, are found from its hidraw node: all of
// them (pad, touchpad, motion sensors) are held, so Android reads none of them while SDL drives the
// pad, and each may then be hidden whatever its vendor. The firmware's twin is hidden by its vendor.
// Stopping SDL closes the read end of its event pipe first: a thread blocked writing into a full pipe
// then fails instead of holding the join, and the daemon's exit, forever.
static void sdl_stop_closes_the_pipe_first(void) {
    char hid[] = "/tmp/sdl_stopXXXXXX";
    make_hid_sysfs(hid);
    struct mirror_state s;
    init_state(&s);
    fake_sdl_fail = 0;
    CHECK(open_source(&s, "sdl:/dev/hidraw0#0", hid, INPUT_DRIVER_AUTO) == 0);
    fake_sdl_read_open_at_stop = -1;
    sdl_source_stop(&s);
    CHECK(fake_sdl_read_open_at_stop == 0);
    CHECK(s.source_fd == -1);
    close(fake_sdl_write_fd);
}

static void sdl_source_hides_its_twin(void) {
    char hid[] = "/tmp/sdl_twinXXXXXX";
    make_hid_sysfs(hid);
    // A DualShock's HID device carries three evdev nodes: the pad, its touchpad, its motion sensors.
    make_dir(hid, "devices/hid0/input/input10");
    link_to(hid, "devices/hid0/input/input10/device", "devices/hid0");
    make_dir(hid, "class/input/event10");
    link_to(hid, "class/input/event10/device", "devices/hid0/input/input10");
    char found[4][64];
    int n = sdl_resolve_hidraw_evdevs(hid, "hidraw0", found, 4);
    CHECK(n == 2);
    int has9 = 0, has10 = 0;
    for (int i = 0; i < n; i++) {
        has9 |= strcmp(found[i], "/dev/input/event9") == 0;
        has10 |= strcmp(found[i], "/dev/input/event10") == 0;
    }
    CHECK(has9 && has10);
    CHECK(sdl_resolve_hidraw_evdevs(hid, "hidraw7", found, 4) == 0);
    CHECK(sdl_resolve_hidraw_evdevs(hid, "hidraw0", found, 1) == 1);  // never past the room given

    // Any node the daemon holds may be hidden whatever its vendor; any other keeps the vendor check.
    dev_t held[3] = {makedev(13, 76), makedev(13, 77), makedev(13, 78)};
    CHECK(own_rdev_for(held, 3, makedev(13, 78), makedev(13, 1)) == makedev(13, 78));
    CHECK(own_rdev_for(held, 3, makedev(13, 73), makedev(13, 1)) == makedev(13, 1));
    CHECK(own_rdev_for(held, 0, makedev(13, 76), 0) == 0);

    // The daemon hides the nodes it holds itself, after whatever the app named, never twice and never
    // past the list's room: the app only knows a node's name once Android lists it, and naming a
    // different one on each read restarted the mirror over and over.
    char held_nodes[3][64] = {"/dev/input/event12", "/dev/input/event13", "/dev/input/event14"};
    const char *paths[4] = {"/dev/input/event9", "/dev/input/event13"};
    int count = 2;
    add_held_nodes(paths, &count, 4, held_nodes, 3);
    CHECK(count == 4);
    CHECK(strcmp(paths[2], "/dev/input/event12") == 0 && strcmp(paths[3], "/dev/input/event14") == 0);
    count = 0;
    add_held_nodes(paths, &count, 4, held_nodes, 0);
    CHECK(count == 0);

    // On this host /dev/input/event9 cannot be opened: the run goes on without the grab.
    struct mirror_state s;
    init_state(&s);
    fake_sdl_fail = 0;
    CHECK(open_source(&s, "sdl:/dev/hidraw0#0", hid, INPUT_DRIVER_AUTO) == 0);
    CHECK(s.grab_fd < 0 && s.sibling_count == 0 && s.held_count == 0);
    CHECK(hide_vendor_for_target(1, 0x2020) == 0x2020);  // the twin's vendor stays hideable
    sdl_source_stop(&s);
    close(fake_sdl_write_fd);
    close(s.source_fd);
}

// Without SDL nothing reads a usb: source: the run ends, and the pad is left with its kernel driver.
static void usb_source_without_sdl_ends_the_run(void) {
    char root[] = "/tmp/usb_sourceXXXXXX";
    make_usb_sysfs(root);
    make_usb_pad(root, "1-1.2.1", "1\n", "7\n");
    char state[64];
    temp_path(state, sizeof(state), "usb_nosdl_state");
    struct mirror_state s;
    init_state(&s);
    s.usb_state_path = state;

    fake_sdl_fail = 1;  // SDL tried and did not open it
    CHECK(open_source(&s, "usb:1:7:0", root, INPUT_DRIVER_AUTO) != 0);
    CHECK(!s.sdl_active && s.source_fd < 0);
    CHECK(access(state, F_OK) != 0);  // nothing left for a heal to undo

    int starts = fake_sdl_starts;
    CHECK(open_source(&s, "usb:1:7:0", root, INPUT_DRIVER_KERNEL) != 0);  // no kernel path for it
    CHECK(fake_sdl_starts == starts);
    CHECK(s.source_fd < 0);

    CHECK(open_source(&s, "usb:1:9:0", root, INPUT_DRIVER_AUTO) != 0);  // no such interface
    CHECK(s.source_fd < 0);
    fake_sdl_fail = 0;
}

// ---- configurable combos ----------------------------------------------------------------------

static struct trigger pair(unsigned short a, unsigned short b) {
    return (struct trigger){2, {a, b}};
}

static void read_triggers(const char *json, const struct config *current, struct config *out) {
    char path[] = "/tmp/config_triggersXXXXXX";
    int fd = mkstemp(path);
    CHECK(fd >= 0);
    close(fd);
    write_config(path, json);
    CHECK(parse_config(path, current, out) == 0);
    unlink(path);
}

static void default_config(struct config *out) {
    struct mirror_state s;
    init_state(&s);
    running_config(&s, out);
}

static void test_config_reads_triggers(void) {
    struct config current, next;
    default_config(&current);
    read_triggers("{\"generation\": 1, \"triggers\": {\"kill_app\": [304, 305], \"mouse\": [314, 318], "
                  "\"back\": [314, 305]}}", &current, &next);
    struct trigger kill = pair(304, 305), mouse = pair(314, 318), back = pair(314, 305);
    CHECK(trigger_same(&next.kill_app_trigger, &kill));
    CHECK(trigger_same(&next.mouse_trigger, &mouse));
    CHECK(trigger_same(&next.back_trigger, &back));
}

static void test_config_without_triggers_keeps_defaults(void) {
    struct config current, next;
    default_config(&current);
    read_triggers("{\"generation\": 1, \"home_as_back\": true, \"virtual_mouse\": true}", &current, &next);
    CHECK(trigger_same(&next.kill_app_trigger, &TRIGGER_DEFAULT_KILL_APP));
    CHECK(trigger_same(&next.mouse_trigger, &TRIGGER_DEFAULT_MOUSE));
    CHECK(trigger_same(&next.back_trigger, &TRIGGER_DEFAULT_BACK));
}

static void test_config_invalid_trigger_falls_back(void) {
    struct config current, next;
    default_config(&current);
    current.kill_app_trigger = current.mouse_trigger = current.back_trigger = pair(304, 305);
    read_triggers("{\"generation\": 1, \"triggers\": {\"kill_app\": [304], \"mouse\": [314, 314], \"back\": []}}",
                  &current, &next);
    CHECK(trigger_same(&next.kill_app_trigger, &TRIGGER_DEFAULT_KILL_APP));
    CHECK(trigger_same(&next.mouse_trigger, &TRIGGER_DEFAULT_MOUSE));
    CHECK(trigger_same(&next.back_trigger, &TRIGGER_DEFAULT_BACK));
    read_triggers("{\"generation\": 1, \"triggers\": {\"kill_app\": [304, 305, 306], \"back\": [70000]}}",
                  &current, &next);
    CHECK(trigger_same(&next.kill_app_trigger, &TRIGGER_DEFAULT_KILL_APP));
    CHECK(trigger_same(&next.back_trigger, &TRIGGER_DEFAULT_BACK));
}

static void test_config_absent_action_keeps_current(void) {
    struct config current, next;
    default_config(&current);
    current.back_trigger = (struct trigger){1, {304}};
    read_triggers("{\"generation\": 1, \"triggers\": {\"kill_app\": [304, 305]}}", &current, &next);
    CHECK(next.back_trigger.count == 1 && next.back_trigger.codes[0] == 304);
}

static void test_trigger_aliases(void) {
    CHECK(trigger_key_matches(BTN_SELECT, KEY_SELECT));
    CHECK(!trigger_key_matches(BTN_SELECT, BTN_START));
    CHECK(trigger_key_matches(BTN_MODE, 172));
    CHECK(trigger_key_matches(BTN_MODE, KEY_HOME));
}

static void test_custom_kill_trigger_fires(void) {
    struct mirror_state s;
    fresh_state(&s);
    s.combo_hold_kill_app = 1;
    s.kill_app_trigger = pair(BTN_SOUTH, BTN_EAST);
    commands_run = 0;

    key(&s, BTN_SELECT, 1);
    key(&s, BTN_START, 1);
    CHECK(!hold_combo_pending(&s.kill_combo));  // the old combo is just two buttons now
    key(&s, BTN_SOUTH, 1);
    key(&s, BTN_EAST, 1);
    CHECK(compute_loop_timeout(&s) == 50);
    s.kill_combo.armed_at_ms -= COMBO_HOLD_KILL_APP_MS + 1;
    maybe_fire_kill_combo(&s);
    CHECK(commands_run == 1);
}

static void test_hold_fires_once_until_released(void) {
    struct hold_combo c;
    hold_combo_reset(&c);
    struct trigger t = pair(304, 305);
    struct input_event a = {.type = EV_KEY, .code = 304, .value = 1};
    struct input_event b = {.type = EV_KEY, .code = 305, .value = 1};
    hold_combo_feed(&c, &t, &a, 1000);
    hold_combo_feed(&c, &t, &b, 1000);
    CHECK(!hold_combo_due(&c, 3000, 3999));
    CHECK(hold_combo_due(&c, 3000, 4000));
    CHECK(!hold_combo_due(&c, 3000, 9000));
    b.value = 0;
    hold_combo_feed(&c, &t, &b, 9000);
    b.value = 1;
    hold_combo_feed(&c, &t, &b, 9100);
    CHECK(!hold_combo_due(&c, 3000, 12000));
    CHECK(hold_combo_due(&c, 3000, 12100));
}

static enum tap_result tap(struct tap_combo *c, const struct trigger *t, unsigned short code, int value, long long at) {
    struct input_event ev = {.type = EV_KEY, .code = code, .value = value};
    return tap_combo_feed(c, t, 1, &ev, at, 700);
}

static void test_back_single_custom_swallows(void) {
    struct tap_combo c;
    tap_combo_reset(&c);
    struct trigger t = {1, {304}};
    CHECK(tap(&c, &t, 304, 1, 1000) == TAP_SWALLOW);
    CHECK(tap(&c, &t, 304, 0, 1200) == TAP_FIRE);
    CHECK(tap(&c, &t, 304, 1, 2000) == TAP_SWALLOW);
    CHECK(tap(&c, &t, 304, 2, 2500) == TAP_SWALLOW);
    CHECK(tap(&c, &t, 304, 0, 2900) == TAP_SWALLOW);  // too long for a tap
    CHECK(tap(&c, &t, BTN_MODE, 1, 3000) == TAP_PASS);
}

static void test_back_chord_passes_the_first_button(void) {
    struct tap_combo c;
    tap_combo_reset(&c);
    struct trigger t = pair(314, 305);
    CHECK(tap(&c, &t, 314, 1, 1000) == TAP_PASS);
    CHECK(tap(&c, &t, 305, 1, 1100) == TAP_SWALLOW);
    CHECK(tap(&c, &t, 305, 0, 1300) == TAP_FIRE);
    CHECK(tap(&c, &t, 314, 0, 1400) == TAP_PASS);
    // Without the first, the second is an ordinary button, all the way to its release.
    CHECK(tap(&c, &t, 305, 1, 2000) == TAP_PASS);
    CHECK(tap(&c, &t, 314, 1, 2100) == TAP_PASS);
    CHECK(tap(&c, &t, 305, 0, 2200) == TAP_PASS);
}

static void test_back_chord_first_released_first(void) {
    struct tap_combo c;
    tap_combo_reset(&c);
    struct trigger t = pair(314, 305);
    CHECK(tap(&c, &t, 314, 1, 1000) == TAP_PASS);
    CHECK(tap(&c, &t, 305, 1, 1100) == TAP_SWALLOW);
    CHECK(tap(&c, &t, 314, 0, 1200) == TAP_PASS);
    CHECK(tap(&c, &t, 305, 0, 1300) == TAP_FIRE);
}

static void test_back_trigger_change_mid_press_finishes_old_press(void) {
    struct mirror_state s;
    fresh_state(&s);
    s.home_as_back = 1;
    commands_run = 0;
    CHECK(home(&s, 1) == 1);
    struct config next;
    running_config(&s, &next);
    next.back_trigger = (struct trigger){1, {304}};
    apply_config(&s, &next);
    CHECK(home(&s, 0) == 1);  // the target never saw it go down
    CHECK(home(&s, 1) == 0);  // from here on Home is a plain button
}

static void test_trigger_change_forgets_the_old_hold(void) {
    struct mirror_state s;
    fresh_state(&s);
    s.combo_hold_kill_app = 1;
    key(&s, BTN_SELECT, 1);
    struct config next;
    running_config(&s, &next);
    next.kill_app_trigger = pair(304, 305);
    apply_config(&s, &next);
    key(&s, 305, 1);
    CHECK(!hold_combo_pending(&s.kill_combo));
}

static void test_reset_combos_clears_every_trigger(void) {
    struct mirror_state s;
    fresh_state(&s);
    s.home_as_back = 1;
    key(&s, BTN_SELECT, 1);
    CHECK(home(&s, 1) == 1);
    reset_combos(&s);
    CHECK(!s.kill_combo.held[0] && !s.mouse_combo.held[0] && !s.back_combo.swallowing);
}

static char chord_path[] = "/tmp/chord_logXXXXXX";
static struct axis_range chord_axes[ABS_CNT];
static int chord_neutral[ABS_CNT];

static void chord_open(struct capture *c) {
    memset(c, 0, sizeof(*c));
    strcpy(chord_path, "/tmp/chord_logXXXXXX");
    int fd = mkstemp(chord_path);
    CHECK(fd >= 0);
    close(fd);
    memset(chord_axes, 0, sizeof(chord_axes));
    memset(chord_neutral, 0, sizeof(chord_neutral));
    chord_axes[ABS_Z] = (struct axis_range){.present = 1, .minimum = 0, .maximum = 255};
    chord_axes[ABS_RX] = (struct axis_range){.present = 1, .minimum = -32768, .maximum = 32767};
    chord_axes[ABS_HAT0X] = (struct axis_range){.present = 1, .minimum = -1, .maximum = 1};
    c->log_path = chord_path;
    capture_begin(c, CAPTURE_CHORD, 1000);
}

static void chord_send(struct capture *c, int type, int code, int value) {
    struct input_event ev = {.type = (unsigned short)type, .code = (unsigned short)code, .value = value};
    CHECK(capture_feed(c, &ev, chord_axes, chord_neutral, 1000) == 1);
}

static int chord_log_is(const char *expected) {
    char text[128] = {0};
    int fd = open(chord_path, O_RDONLY);
    (void)!read(fd, text, sizeof(text) - 1);
    close(fd);
    return strcmp(text, expected) == 0;
}

static void test_chord_single_button(void) {
    struct capture c;
    chord_open(&c);
    chord_send(&c, EV_KEY, 304, 0);  // the button that opened the dialog, let go late
    CHECK(chord_log_is(""));
    chord_send(&c, EV_KEY, 304, 1);
    chord_send(&c, EV_KEY, 304, 0);
    CHECK(chord_log_is("chord 304\n"));
    CHECK(c.latched);
    unlink(chord_path);
}

static void test_chord_two_buttons_wait_for_every_release(void) {
    struct capture c;
    chord_open(&c);
    chord_send(&c, EV_KEY, 314, 1);
    chord_send(&c, EV_KEY, 305, 1);
    chord_send(&c, EV_KEY, 305, 0);
    CHECK(chord_log_is(""));
    chord_send(&c, EV_KEY, 314, 0);
    CHECK(chord_log_is("chord 314 305\n"));
    unlink(chord_path);
}

static void test_chord_third_button_ignored(void) {
    struct capture c;
    chord_open(&c);
    int codes[] = {314, 305, 304};
    for (int v = 1; v >= 0; v--) {
        for (int i = 0; i < 3; i++) chord_send(&c, EV_KEY, codes[i], v);
    }
    CHECK(chord_log_is("chord 314 305\n"));
    unlink(chord_path);
}

static void test_chord_rejects_triggers_and_dpad_not_sticks(void) {
    struct capture c;
    chord_open(&c);
    chord_send(&c, EV_ABS, ABS_RX, 30000);  // R3 pushed off centre
    CHECK(chord_log_is(""));
    chord_send(&c, EV_ABS, ABS_Z, 200);
    CHECK(chord_log_is("chord_axis\n"));
    unlink(chord_path);
    chord_open(&c);
    chord_send(&c, EV_ABS, ABS_HAT0X, 1);
    CHECK(chord_log_is("chord_axis\n"));
    unlink(chord_path);
}

static void test_control_parses_capture_chord(void) {
    int fds[2];
    CHECK(pipe(fds) == 0);
    fcntl(fds[0], F_SETFL, O_NONBLOCK);
    (void)!write(fds[1], "capture chord\n", 14);
    CHECK(drain_one(fds[0]) == CONTROL_CAPTURE_CHORD);
    close(fds[0]);
    close(fds[1]);
}

// ---- start failures, shared targets, home apps, delayed rumble --------------------------------------

static struct input_event event_of(int type, int code, int value) {
    struct input_event ev;
    memset(&ev, 0, sizeof(ev));
    ev.type = (unsigned short)type;
    ev.code = (unsigned short)code;
    ev.value = value;
    return ev;
}

static void feed(struct mirror_state *s, int type, int code, int value) {
    struct input_event ev = event_of(type, code, value);
    process_events(s, &ev, 1);
}

// A start that fails must not look like a running mirror: the app trusts a heartbeat for 5 s.
static void a_failed_start_leaves_no_liveness_files(void) {
    char pid_path[64], beat_path[64];
    temp_path(pid_path, sizeof(pid_path), "failed-pid");
    temp_path(beat_path, sizeof(beat_path), "failed-beat");
    char *argv[] = {"input_mirror", "/nonexistent/event1", "/nonexistent/event2", "--input-driver", "kernel",
                    "--pid-file", pid_path, "--heartbeat-file", beat_path, NULL};
    int code = input_mirror_main(9, argv);
    signal(SIGCHLD, SIG_DFL);
    signal(SIGTERM, SIG_DFL);
    signal(SIGINT, SIG_DFL);
    signal(SIGHUP, SIG_DFL);
    CHECK(code == EXIT_FAILURE);
    CHECK(access(pid_path, F_OK) != 0);
    CHECK(access(beat_path, F_OK) != 0);
    unlink(pid_path);
    unlink(beat_path);
}

static void two_buttons_on_one_target_let_go_with_the_last(void) {
    struct mirror_state s;
    fresh_state(&s);
    s.capture.first_axis = -1;
    struct binding a_to_b = {BIND_KEY, BTN_SOUTH, 0, BIND_KEY, BTN_EAST, 0};
    mapping_load(&s.mapping, &a_to_b, 1);
    feed(&s, EV_KEY, BTN_SOUTH, 1);
    feed(&s, EV_KEY, BTN_EAST, 1);
    feed(&s, EV_KEY, BTN_SOUTH, 0);
    CHECK(s.key_down[BTN_EAST] == 1);
    feed(&s, EV_KEY, BTN_EAST, 0);
    CHECK(s.key_down[BTN_EAST] == 0);
    struct input_event out[16];
    int n = read_target(out, 16);
    int releases = 0;
    for (int i = 0; i < n; i++) releases += out[i].type == EV_KEY && out[i].value == 0;
    CHECK(releases == 1);
}

// Both ends of one stick on the same button: crossing over never leaves it held.
static void both_halves_of_a_stick_on_one_button_let_go(void) {
    struct mirror_state s;
    fresh_state(&s);
    s.capture.first_axis = -1;
    s.source_axes[ABS_X] = (struct axis_range){1, -32768, 32767, 0};
    struct binding rows[2] = {{BIND_HALF, ABS_X, 1, BIND_KEY, BTN_TL, 0}, {BIND_HALF, ABS_X, -1, BIND_KEY, BTN_TL, 0}};
    mapping_load(&s.mapping, rows, 2);
    feed(&s, EV_ABS, ABS_X, 32000);
    CHECK(s.key_down[BTN_TL] == 1);
    feed(&s, EV_ABS, ABS_X, -32000);
    CHECK(s.key_down[BTN_TL] == 1);
    feed(&s, EV_ABS, ABS_X, 0);
    CHECK(s.key_down[BTN_TL] == 0);
}

// The button's release will go through the new table and never reach what the old one pressed.
static void a_new_table_releases_plain_buttons_too(void) {
    struct mirror_state s;
    fresh_state(&s);
    s.capture.first_axis = -1;
    feed(&s, EV_KEY, BTN_SOUTH, 1);
    struct config next;
    running_config(&s, &next);
    next.binding_count = 1;
    next.bindings[0] = (struct binding){BIND_KEY, BTN_SOUTH, 0, BIND_KEY, BTN_EAST, 0};
    apply_config(&s, &next);
    CHECK(s.key_down[BTN_SOUTH] == 0);
}

// A trigger held as a button when everything is released must press again the next time.
static void a_release_of_everything_forgets_the_analog_presses(void) {
    struct mirror_state s;
    fresh_state(&s);
    s.capture.first_axis = -1;
    s.source_axes[ABS_Z] = (struct axis_range){1, 0, 255, 0};
    struct binding b = trigger_to_button();
    mapping_load(&s.mapping, &b, 1);
    feed(&s, EV_ABS, ABS_Z, 255);
    CHECK(s.key_down[BTN_TR] == 1);
    release_target_holds(&s);
    feed(&s, EV_ABS, ABS_Z, 250);
    CHECK(s.key_down[BTN_TR] == 1);
}

// The D-pad driving the left stick, with the stick itself in the table at rest and trembling.
static void a_resting_stick_does_not_undo_the_dpad_driving_its_axis(void) {
    struct mirror_state s;
    fresh_state(&s);
    s.capture.first_axis = -1;
    s.source_axes[ABS_X] = s.target_axes[ABS_X] = (struct axis_range){1, -32768, 32767, 0};
    s.source_axes[ABS_HAT0X] = s.target_axes[ABS_HAT0X] = (struct axis_range){1, -1, 1, 0};
    struct binding rows[4] = {{BIND_HALF, ABS_HAT0X, 1, BIND_HALF, ABS_X, 1}, {BIND_HALF, ABS_HAT0X, -1, BIND_HALF, ABS_X, -1},
                              {BIND_HALF, ABS_X, 1, BIND_HALF, ABS_X, 1}, {BIND_HALF, ABS_X, -1, BIND_HALF, ABS_X, -1}};
    mapping_load(&s.mapping, rows, 4);
    feed(&s, EV_ABS, ABS_HAT0X, 1);
    CHECK(s.abs_last[ABS_X] == 32767);
    feed(&s, EV_ABS, ABS_X, 120);
    CHECK(s.abs_last[ABS_X] == 32767);
    feed(&s, EV_ABS, ABS_X, -300);
    CHECK(s.abs_last[ABS_X] > 32000);
    feed(&s, EV_ABS, ABS_HAT0X, 0);
    feed(&s, EV_ABS, ABS_X, -20000);
    CHECK(s.abs_last[ABS_X] < -19000);
}

static char last_command[4096];
static void keep_command(const char *command) { snprintf(last_command, sizeof(last_command), "%s", command); }

// Runs the kill script against stand-ins for the Android tools. Whether it stopped `foreground`.
static int kill_script_stops(const char *foreground, const char *home) {
    char dir[] = "/tmp/daemon_test.XXXXXX";
    if (mkdtemp(dir) == NULL) exit(2);
    char setup[1024];
    snprintf(setup, sizeof(setup),
             "cd %s && printf '#!/bin/sh\\necho \"  ResumedActivity: ActivityRecord{1a2b u0 %s/.Main t42}\"\\n' > dumpsys && "
             "printf '#!/bin/sh\\ncase \"$*\" in *resolve-activity*) echo priority=0; echo %s;; esac\\n' > cmd && "
             "printf '#!/bin/sh\\necho \"$@\" >> %s/am.log\\n' > am && chmod 755 dumpsys cmd am", dir, foreground, home, dir);
    if (system(setup) != 0) exit(2);
    void (*previous)(const char *) = run_command;
    run_command = keep_command;
    force_stop_foreground_app();
    run_command = previous;
    char path[4600];
    snprintf(path, sizeof(path), "PATH=%s:$PATH\n%s", dir, last_command);
    if (system(path) == -1) exit(2);
    char log[64];
    snprintf(log, sizeof(log), "%s/am.log", dir);
    int stopped = access(log, F_OK) == 0;
    snprintf(path, sizeof(path), "rm -rf %s", dir);
    if (system(path) != 0) exit(2);
    return stopped;
}

static void the_kill_combo_spares_the_home_app(void) {
    CHECK(kill_script_stops("com.some.game", "com.magneticchen.daijishou/.app.HomeActivity"));
    // The "Open with" list is an activity of Android itself.
    CHECK(!kill_script_stops("android", "com.magneticchen.daijishou/.app.HomeActivity"));
    CHECK(!kill_script_stops("com.magneticchen.daijishou", "com.magneticchen.daijishou/.app.HomeActivity"));
    CHECK(!kill_script_stops("com.android.launcher3", "org.es_de.frontend/.MainActivity"));
    CHECK(!kill_script_stops("com.odininputmirror", "org.es_de.frontend/.MainActivity"));
    CHECK(kill_script_stops("com.some.game", ""));  // no home resolved: still kills the game
}

static void motor_out_waits_for_the_effects_delay(void) {
    struct pad_out o;
    motor_sent_count = 0;
    CHECK(motor_out_open(&o, record_motor, NULL, NULL) == 0);
    struct ff_effect e = rumble_effect(-1, 0x8000, 300);
    e.replay.delay = 200;
    int id = pad_out_upload(&o, &e, -1);
    long long before = now_ms();
    CHECK(pad_out_play(&o, id, 1) == 0);
    CHECK(motor_sent_count == 0);
    long long start = motor_out_due(&o);
    CHECK(start >= before + 200 && start <= now_ms() + 200);
    motor_out_tick(&o, start);
    CHECK(motor_sent_count == 1 && motor_sent[0][0] == 0x8000);
    CHECK(motor_out_due(&o) == start + 300);
    motor_out_tick(&o, start + 300);
    CHECK(motor_sent_count == 2 && motor_sent[1][0] == 0);
    // Stopped before it started: it never plays.
    CHECK(pad_out_play(&o, id, 1) == 0);
    CHECK(pad_out_play(&o, id, 0) == 0);
    int sent = motor_sent_count;
    motor_out_tick(&o, now_ms() + 1000);
    CHECK(motor_sent_count == sent);
    pad_out_close(&o);
}

static void a_stick_held_at_the_start_does_not_rest_there(void) {
    struct axis_range axes[ABS_CNT];
    memset(axes, 0, sizeof(axes));
    axes[ABS_X] = (struct axis_range){1, -32768, 32767, 18000};
    axes[ABS_Y] = (struct axis_range){1, -32768, 32767, -3000};  // a worn stick's own rest
    axes[ABS_RX] = (struct axis_range){1, 0, 255, 40};
    axes[ABS_RY] = (struct axis_range){1, 0, 255, 128};
    settle_stick_rests(axes);
    CHECK(axes[ABS_X].rest == 0);
    CHECK(axes[ABS_Y].rest == -3000);
    CHECK(axes[ABS_RX].rest == 127);
    CHECK(axes[ABS_RY].rest == 128);
}

// ---- control commands in order, captures, dropped events, the hidden record ---------------------------

static int queue_of(const char *text, struct control_queue *queue) {
    int fds[2];
    CHECK(pipe(fds) == 0);
    fcntl(fds[0], F_SETFL, O_NONBLOCK);
    (void)!write(fds[1], text, strlen(text));
    drain_control(fds[0], queue);
    close(fds[0]);
    close(fds[1]);
    return queue->count;
}

static void control_keeps_every_command_in_order(void) {
    struct control_queue q;
    CHECK(queue_of("capture stick\ncapture off\n", &q) == 2);
    CHECK(q.items[0] == CONTROL_CAPTURE_STICK && q.items[1] == CONTROL_CAPTURE_OFF);
    CHECK(queue_of("capture off\nreload\n", &q) == 2);
    CHECK(q.items[0] == CONTROL_CAPTURE_OFF && q.items[1] == CONTROL_RELOAD);
    CHECK(queue_of("monitor on\nmonitor off\n", &q) == 2);
    CHECK(q.items[1] == CONTROL_MONITOR_OFF);
    CHECK(queue_of("bogus\nreload\n", &q) == 1);
    CHECK(queue_of("reload", &q) == 1);  // a hand-typed command without its newline
}

// More than one read's worth: a line cut in two by the buffer is still one line, and when the queue
// overflows it is the newest commands that count.
static void control_survives_a_long_backlog(void) {
    char text[4096] = "";
    for (int i = 0; i < 100; i++) strcat(text, i % 2 == 0 ? "monitor on\n" : "capture stick\n");
    strcat(text, "hide /dev/input/event7\ncapture off\n");
    struct control_queue q;
    CHECK(queue_of(text, &q) == MAX_CONTROL_QUEUE);
    CHECK(q.items[q.count - 1] == CONTROL_CAPTURE_OFF);
    CHECK(q.items[q.count - 2] == CONTROL_CAPTURE_STICK);
    CHECK(q.late.count == 1 && strcmp(q.late.paths[0], "/dev/input/event7") == 0);
}

static void a_capture_lets_go_of_what_the_target_holds(void) {
    struct mirror_state s;
    fresh_state(&s);
    s.capture.first_axis = -1;
    feed(&s, EV_KEY, BTN_SOUTH, 1);
    run_control(&s, CONTROL_CAPTURE_BUTTON, NULL);
    CHECK(s.capture.want == CAPTURE_BUTTON);
    CHECK(s.key_down[BTN_SOUTH] == 0);
    struct input_event out[8];
    int n = read_target(out, 8);
    int released = 0;
    for (int i = 0; i < n; i++) released |= out[i].type == EV_KEY && out[i].code == BTN_SOUTH && out[i].value == 0;
    CHECK(released);
}

static int fake_state_result = 0;
static unsigned char fake_down[KEY_CNT];
static int fake_abs[ABS_CNT];
static int fake_source_state(int fd, const struct axis_range *axes, unsigned char *down, int *values) {
    (void)fd;
    (void)axes;
    memcpy(down, fake_down, sizeof(fake_down));
    memcpy(values, fake_abs, sizeof(fake_abs));
    return fake_state_result;
}

// The kernel dropped events: what it queued is stale up to the next report, and the pad's real state
// is asked for. Without that a release lost in the gap leaves its button held.
static void dropped_events_are_caught_up(void) {
    struct mirror_state s;
    fresh_state(&s);
    s.capture.first_axis = -1;
    s.source_axes[ABS_X] = s.target_axes[ABS_X] = (struct axis_range){1, -32768, 32767, 0};
    memset(fake_down, 0, sizeof(fake_down));
    memset(fake_abs, 0, sizeof(fake_abs));
    fake_down[BTN_EAST] = 1;
    fake_abs[ABS_X] = 500;
    int (*previous)(int, const struct axis_range *, unsigned char *, int *) = read_source_state;
    read_source_state = fake_source_state;
    fake_state_result = 0;
    feed(&s, EV_KEY, BTN_SOUTH, 1);
    feed(&s, EV_ABS, ABS_X, 30000);
    struct input_event batch[4] = {event_of(EV_SYN, SYN_DROPPED, 0), event_of(EV_KEY, BTN_NORTH, 1),
                                   event_of(EV_SYN, SYN_REPORT, 0), event_of(EV_KEY, BTN_WEST, 1)};
    process_events(&s, batch, 2);  // the report comes in the next read
    CHECK(s.key_down[BTN_NORTH] == 0 && s.key_down[BTN_SOUTH] == 1);
    process_events(&s, batch + 2, 2);
    CHECK(s.key_down[BTN_SOUTH] == 0);  // let go in the gap
    CHECK(s.key_down[BTN_EAST] == 1);   // pressed in the gap
    CHECK(s.key_down[BTN_NORTH] == 0);
    CHECK(s.key_down[BTN_WEST] == 1);   // after it, as usual
    CHECK(s.abs_last[ABS_X] == 500);

    // The pad cannot be asked: nothing stays held on a guess.
    fake_state_result = -1;
    process_events(&s, batch, 3);
    CHECK(s.key_down[BTN_EAST] == 0 && s.key_down[BTN_WEST] == 0);
    CHECK(s.abs_last[ABS_X] == 0);
    read_source_state = previous;
}

static char record_path[64];
static int recorded_before_removal;
static int check_record_then_remove(const char *path) {
    char text[512] = "";
    FILE *f = fopen(record_path, "r");
    if (f != NULL) {
        if (fgets(text, sizeof(text), f) == NULL) text[0] = '\0';
        fclose(f);
    }
    recorded_before_removal = strstr(text, path) != NULL;
    errno = EPERM;
    return -1;
}

static void a_node_is_recorded_before_it_is_hidden(void) {
    char node[64];
    temp_path(node, sizeof(node), "node");
    temp_path(record_path, sizeof(record_path), "hidden");
    CHECK(symlink("/dev/null", node) == 0);
    struct stat st;
    CHECK(stat(node, &st) == 0);
    struct hidden_node nodes[MAX_HIDE_NODES];
    memset(nodes, 0, sizeof(nodes));
    struct hidden_record record = {record_path, nodes, 1};
    int (*previous)(const char *) = remove_node;
    remove_node = check_record_then_remove;
    recorded_before_removal = 0;
    hide_node(node, &nodes[0], 0x2020, st.st_rdev, 0, &record);
    remove_node = previous;
    CHECK(recorded_before_removal);
    CHECK(!nodes[0].active);  // the removal failed: nothing is hidden
    hide_node(node, &nodes[0], 0x2020, st.st_rdev, 0, &record);
    CHECK(nodes[0].active);
    CHECK(access(node, F_OK) != 0);
    unlink(node);
    unlink(record_path);
}

// Storage full: a node hidden with nothing written down would never come back after a kill.
static void a_node_that_cannot_be_recorded_is_not_hidden(void) {
    char node[64];
    temp_path(node, sizeof(node), "node");
    CHECK(symlink("/dev/null", node) == 0);
    struct stat st;
    CHECK(stat(node, &st) == 0);
    struct hidden_node nodes[MAX_HIDE_NODES];
    memset(nodes, 0, sizeof(nodes));
    struct hidden_record record = {"/nonexistent/hidden", nodes, 1};
    hide_node(node, &nodes[0], 0x2020, st.st_rdev, 0, &record);
    CHECK(!nodes[0].active);
    CHECK(access(node, F_OK) == 0);
    unlink(node);
}

// A command can hang for good. If the daemon dies meanwhile, nothing it held may outlive it: a grab kept
// by a leftover process is a pad no game can read.
static void a_command_keeps_none_of_the_daemons_files(void) {
    int fds[2];
    CHECK(pipe2(fds, O_CLOEXEC) == 0);
    run_detached("sleep 2");
    close(fds[1]);
    struct pollfd held = {.fd = fds[0], .events = POLLIN};
    CHECK(poll(&held, 1, 1000) == 1);  // the other end is closed everywhere
    close(fds[0]);
}

static void a_node_put_back_for_a_pad_that_just_left_does_not_stay(void) {
    char staged[64];
    struct hidden_node node;
    memset(&node, 0, sizeof(node));
    temp_path(staged, sizeof(staged), "staged");
    temp_path(node.path, sizeof(node.path), "event");
    unlink(node.path);
    FILE *f = fopen(staged, "w");
    CHECK(f != NULL);
    if (f != NULL) fclose(f);
    node.rdev = makedev(1, 3);  // /dev/null: a device that is there
    put_node_back(staged, &node);
    CHECK(access(node.path, F_OK) == 0);
    unlink(node.path);
    node.rdev = makedev(13, 4000);  // an input device that is gone
    put_node_back(staged, &node);
    CHECK(access(node.path, F_OK) != 0);
    unlink(node.path);
    unlink(staged);
}

static void the_heartbeat_tells_opening_from_running(void) {
    struct mirror_state s;
    init_state(&s);
    char path[64], text[512];
    temp_path(path, sizeof(path), "beat");
    s.heartbeat_file_path = path;
    for (int running = 0; running <= 1; running++) {
        s.running = running;
        write_heartbeat(&s);
        FILE *f = fopen(path, "r");
        CHECK(f != NULL);
        size_t got = f != NULL ? fread(text, 1, sizeof(text) - 1, f) : 0;
        text[got] = '\0';
        if (f != NULL) fclose(f);
        CHECK(strstr(text, running ? "\nstate running\n" : "\nstate opening\n") != NULL);
    }
    remove_run_files(&s, NULL);
    CHECK(access(path, F_OK) != 0);
}

// ---- the touchpad as a mouse ----------------------------------------------------------------------

static int pointer_read_fd = -1;
static int pointers_made = 0;
static int fake_pointer(void) {
    int fds[2];
    if (pipe(fds) != 0) {
        perror("pipe");
        exit(2);
    }
    fcntl(fds[0], F_SETFL, O_NONBLOCK);
    if (pointer_read_fd >= 0) close(pointer_read_fd);
    pointer_read_fd = fds[0];
    pointers_made++;
    return fds[1];
}

static int read_pointer(struct input_event *out, int max) {
    ssize_t got = read(pointer_read_fd, out, sizeof(*out) * (size_t)max);
    return got <= 0 ? 0 : (int)(got / (ssize_t)sizeof(*out));
}

// A mirror of a pad with a touchpad, with the option as given and a pointer the test can read.
static void touch_state(struct mirror_state *s, int on) {
    fresh_state(s);
    make_pointer = fake_pointer;
    pointers_made = 0;
    s->sdl_active = 1;
    s->has_touchpad = 1;
    struct config next;
    running_config(s, &next);
    next.touchpad_mouse = on;
    apply_config(s, &next);
}

static void set_touchpad(struct mirror_state *s, int on) {
    struct config next;
    running_config(s, &next);
    next.touchpad_mouse = on;
    // The app sends the whole table with every change.
    next.binding_count = s->mapping.count;
    memcpy(next.bindings, s->mapping.entries, sizeof(next.bindings[0]) * (size_t)s->mapping.count);
    apply_config(s, &next);
}

static void send_event(struct mirror_state *s, unsigned short type, unsigned short code, int value) {
    struct input_event ev = {.type = type, .code = code, .value = value};
    CHECK(process_event(s, &ev) == 0);
}

// One report of one finger, as the SDL thread writes it.
static void touch(struct mirror_state *s, int finger, enum sdl_map_touch_phase phase, float x, float y) {
    struct input_event out[4];
    int n = sdl_map_touch(finger, phase, x, y, out, 4);
    CHECK(n > 0);
    for (int i = 0; i < n; i++) {
        CHECK(process_event(s, &out[i]) == 0);
    }
    send_event(s, EV_SYN, SYN_REPORT, 0);
}

static int sum_of(const struct input_event *ev, int count, unsigned short code) {
    int sum = 0;
    for (int i = 0; i < count; i++) {
        if (ev[i].type == EV_REL && ev[i].code == code) sum += ev[i].value;
    }
    return sum;
}

static void a_finger_moves_the_pointer_without_a_jump(void) {
    struct mirror_state s;
    touch_state(&s, 1);
    struct input_event out[32];
    touch(&s, 0, SDLM_TOUCH_DOWN, 0.5f, 0.5f);
    CHECK(read_pointer(out, 32) == 0);  // laying it down moves nothing
    touch(&s, 0, SDLM_TOUCH_MOVE, 0.55f, 0.4f);
    int n = read_pointer(out, 32);
    CHECK(sum_of(out, n, REL_X) == 96 && sum_of(out, n, REL_Y) == -108);
    CHECK(n > 0 && out[n - 1].type == EV_SYN);
    touch(&s, 0, SDLM_TOUCH_UP, 0.55f, 0.4f);
    touch(&s, 0, SDLM_TOUCH_DOWN, 0.1f, 0.9f);  // somewhere else: still no jump
    CHECK(read_pointer(out, 32) == 0);
    CHECK(!find_event(out, n, EV_KEY, BTN_LEFT, 1));  // and a tap is no click
}

static void the_rest_of_the_pad_keeps_playing(void) {
    struct mirror_state s;
    touch_state(&s, 1);
    touch(&s, 0, SDLM_TOUCH_DOWN, 0.5f, 0.5f);
    struct input_event out[16];
    read_target(out, 16);
    send_event(&s, EV_KEY, BTN_SOUTH, 1);
    touch(&s, 0, SDLM_TOUCH_MOVE, 0.6f, 0.5f);
    int n = read_target(out, 16);
    CHECK(find_event(out, n, EV_KEY, BTN_SOUTH, 1));
    for (int i = 0; i < n; i++) {
        CHECK(out[i].type != EV_ABS);  // no touch ever reaches the game
    }
}

static void two_fingers_scroll(void) {
    struct mirror_state s;
    touch_state(&s, 1);
    struct input_event out[64];
    touch(&s, 0, SDLM_TOUCH_DOWN, 0.4f, 0.2f);
    touch(&s, 1, SDLM_TOUCH_DOWN, 0.6f, 0.2f);
    for (int i = 1; i <= 10; i++) {
        touch(&s, 0, SDLM_TOUCH_MOVE, 0.4f, 0.2f + 0.05f * (float)i);
        touch(&s, 1, SDLM_TOUCH_MOVE, 0.6f, 0.2f + 0.05f * (float)i);
    }
    int n = read_pointer(out, 64);
    CHECK(sum_of(out, n, REL_WHEEL) == 9);  // half the pad down: the content follows the fingers
    CHECK(sum_of(out, n, REL_X) == 0 && sum_of(out, n, REL_Y) == 0);
    // One finger lifts first. The other, still sliding, must not drag the pointer.
    touch(&s, 1, SDLM_TOUCH_UP, 0.6f, 0.7f);
    touch(&s, 0, SDLM_TOUCH_MOVE, 0.5f, 0.9f);
    CHECK(read_pointer(out, 64) == 0);
    touch(&s, 0, SDLM_TOUCH_UP, 0.5f, 0.9f);
    touch(&s, 0, SDLM_TOUCH_DOWN, 0.5f, 0.5f);
    touch(&s, 0, SDLM_TOUCH_MOVE, 0.6f, 0.5f);
    n = read_pointer(out, 64);
    CHECK(sum_of(out, n, REL_X) == 192);  // all lifted: one finger points again
}

static void the_touchpad_press_is_a_left_click(void) {
    struct mirror_state s;
    touch_state(&s, 1);
    struct input_event out[16];
    send_event(&s, EV_KEY, SDLM_CODE_TOUCHPAD, 1);
    int n = read_pointer(out, 16);
    CHECK(find_event(out, n, EV_KEY, BTN_LEFT, 1));
    send_event(&s, EV_KEY, SDLM_CODE_TOUCHPAD, 0);
    n = read_pointer(out, 16);
    CHECK(find_event(out, n, EV_KEY, BTN_LEFT, 0));
    CHECK(read_target(out, 16) == 0);  // never the game's
}

static void the_option_off_ignores_the_touchpad(void) {
    struct mirror_state s;
    touch_state(&s, 0);
    CHECK(pointers_made == 0);
    touch(&s, 0, SDLM_TOUCH_DOWN, 0.5f, 0.5f);
    touch(&s, 0, SDLM_TOUCH_MOVE, 0.9f, 0.5f);
    CHECK(s.mouse.uinput_fd == -1);
    // Turned on with the finger down: what it moved before is not owed.
    set_touchpad(&s, 1);
    CHECK(pointers_made == 1);
    struct input_event out[16];
    touch(&s, 0, SDLM_TOUCH_MOVE, 0.9f, 0.55f);
    int n = read_pointer(out, 16);
    CHECK(sum_of(out, n, REL_X) == 0 && sum_of(out, n, REL_Y) == 54);
}

static void a_pad_without_a_touchpad_gets_no_pointer(void) {
    struct mirror_state s;
    touch_state(&s, 0);
    s.has_touchpad = 0;
    set_touchpad(&s, 1);
    CHECK(pointers_made == 0);
}

// Adding or removing an input device cuts a vibration in progress, so the pointer is made once.
static void one_pointer_serves_the_touchpad_and_mouse_mode(void) {
    struct mirror_state s;
    touch_state(&s, 1);
    CHECK(pointers_made == 1);
    enter_mouse_mode(&s);
    CHECK(s.mouse.mode == 1 && pointers_made == 1);
    leave_mouse_mode(&s);
    CHECK(s.mouse.mode == 0 && s.mouse.uinput_fd >= 0);
    enter_mouse_mode(&s);
    CHECK(pointers_made == 1);
    set_touchpad(&s, 0);  // Mouse mode still needs it
    CHECK(s.mouse.uinput_fd >= 0);
    leave_mouse_mode(&s);
    CHECK(s.mouse.uinput_fd == -1);
}

static int settled_with_the_release, settles;
static void watch_settle(void) {
    struct input_event out[16];
    settles++;
    settled_with_the_release = find_event(out, read_pointer(out, 16), EV_KEY, BTN_LEFT, 0);
}

// Android loses what it has not read yet when the device goes, so the pointer waits for its release to be read.
static void the_pointer_leaves_after_its_release_is_read(void) {
    struct mirror_state s;
    touch_state(&s, 1);
    void (*real)(void) = pointer_settle;
    pointer_settle = watch_settle;
    settles = settled_with_the_release = 0;
    send_event(&s, EV_KEY, SDLM_CODE_TOUCHPAD, 1);
    set_touchpad(&s, 0);
    CHECK(settles == 1 && settled_with_the_release);
    CHECK(s.mouse.uinput_fd == -1);
    set_touchpad(&s, 1);
    set_touchpad(&s, 0);  // nothing was held: nothing to wait for
    CHECK(settles == 1);
    pointer_settle = real;
}

static void turning_the_option_off_lets_go_of_the_click(void) {
    struct mirror_state s;
    touch_state(&s, 1);
    struct input_event out[16];
    send_event(&s, EV_KEY, SDLM_CODE_TOUCHPAD, 1);
    read_pointer(out, 16);
    set_touchpad(&s, 0);
    int n = read_pointer(out, 16);
    CHECK(find_event(out, n, EV_KEY, BTN_LEFT, 0));
    CHECK(s.mouse.uinput_fd == -1);
    send_event(&s, EV_KEY, SDLM_CODE_TOUCHPAD, 0);  // its release means nothing now
}

static void a_click_held_two_ways_ends_with_the_last(void) {
    struct mirror_state s;
    touch_state(&s, 1);
    struct input_event out[32];
    enter_mouse_mode(&s);
    send_event(&s, EV_KEY, BTN_SOUTH, 1);
    send_event(&s, EV_KEY, SDLM_CODE_TOUCHPAD, 1);
    read_pointer(out, 32);
    send_event(&s, EV_KEY, BTN_SOUTH, 0);
    int n = read_pointer(out, 32);
    CHECK(!find_event(out, n, EV_KEY, BTN_LEFT, 0));
    send_event(&s, EV_KEY, BTN_SOUTH, 1);
    leave_mouse_mode(&s);  // A's share ends here, the touchpad's does not
    n = read_pointer(out, 32);
    CHECK(!find_event(out, n, EV_KEY, BTN_LEFT, 0));
    send_event(&s, EV_KEY, SDLM_CODE_TOUCHPAD, 0);
    n = read_pointer(out, 32);
    CHECK(find_event(out, n, EV_KEY, BTN_LEFT, 0));
}

static void the_end_of_the_run_lets_go_of_the_click(void) {
    struct mirror_state s;
    touch_state(&s, 1);
    struct input_event out[16];
    send_event(&s, EV_KEY, SDLM_CODE_TOUCHPAD, 1);
    read_pointer(out, 16);
    mouse_destroy(&s.mouse);
    int n = read_pointer(out, 16);
    CHECK(find_event(out, n, EV_KEY, BTN_LEFT, 0));
}

static void the_config_carries_the_touchpad_option(void) {
    struct config current, next;
    default_config(&current);
    read_triggers("{\"generation\": 1, \"touchpad_mouse\": true}", &current, &next);
    CHECK(next.touchpad_mouse == 1);
    current.touchpad_mouse = 1;
    read_triggers("{\"generation\": 2}", &current, &next);
    CHECK(next.touchpad_mouse == 1);
    read_triggers("{\"generation\": 3, \"touchpad_mouse\": false}", &current, &next);
    CHECK(next.touchpad_mouse == 0);
}

// ---- extra buttons --------------------------------------------------------------------------------

static void extra_buttons_have_codes_of_their_own(void) {
    struct sdl_map_state st;
    sdl_map_init(&st);
    struct input_event out[4];
    CHECK(sdl_map_button(&st, 16, 1, out, 4) == 1 && out[0].code == BTN_TRIGGER_HAPPY5);  // right, upper
    CHECK(sdl_map_button(&st, 17, 1, out, 4) == 1 && out[0].code == BTN_TRIGGER_HAPPY7);  // left, upper
    CHECK(sdl_map_button(&st, 18, 1, out, 4) == 1 && out[0].code == BTN_TRIGGER_HAPPY6);  // right, lower
    CHECK(sdl_map_button(&st, 19, 1, out, 4) == 1 && out[0].code == BTN_TRIGGER_HAPPY8);  // left, lower
    CHECK(sdl_map_is_extra(KEY_RECORD) && sdl_map_is_extra(BTN_TRIGGER_HAPPY5) && sdl_map_is_extra(SDLM_CODE_TOUCHPAD));
    CHECK(!sdl_map_is_extra(BTN_SOUTH) && !sdl_map_is_extra(BTN_MODE) && !sdl_map_is_extra(BTN_SELECT));
}

static void the_heartbeat_line_names_the_pads_extras(void) {
    char line[64];
    unsigned standard = 0x7fff;  // every button up to the d-pad
    sdl_map_extras_line(0, standard, line, sizeof(line));
    CHECK(strcmp(line, "extras\n") == 0);
    sdl_map_extras_line(0, standard | 1u << 20, line, sizeof(line));
    CHECK(strcmp(line, "extras 712\n") == 0);
    sdl_map_extras_line(0, standard | 0x1fu << 15, line, sizeof(line));
    CHECK(strcmp(line, "extras 167 708 710 709 711\n") == 0);
    // The GameSir as a PS4: its touchpad click is Select, and its Capture comes as Share.
    sdl_map_extras_line(SDLM_QUIRK_TOUCHPAD_IS_SELECT, standard | 1u << 20, line, sizeof(line));
    CHECK(strcmp(line, "extras 167\n") == 0);
}

static void heartbeat_carries_the_extras_of_an_sdl_pad(void) {
    struct mirror_state s;
    fresh_state(&s);
    char beat[64], text[1024];
    temp_path(beat, sizeof(beat), "extras_beat");
    s.heartbeat_file_path = beat;
    s.heartbeat_fd = -1;
    s.sdl_active = 1;
    snprintf(s.extras, sizeof(s.extras), "extras 712\n");
    snprintf(s.open_pad, sizeof(s.open_pad), "pad\tsdl:x\n");
    write_heartbeat(&s);
    read_whole(beat, text, sizeof(text));
    CHECK(strstr(text, "\nextras 712\npad\t") != NULL);
    s.sdl_active = 0;
    write_heartbeat(&s);
    read_whole(beat, text, sizeof(text));
    CHECK(strstr(text, "extras") == NULL);
    if (s.heartbeat_fd >= 0) close(s.heartbeat_fd);
    unlink(beat);
}

static void an_unassigned_extra_never_reaches_the_game(void) {
    struct mirror_state s;
    touch_state(&s, 0);
    struct input_event out[16];
    send_event(&s, EV_KEY, KEY_RECORD, 1);
    send_event(&s, EV_KEY, KEY_RECORD, 0);
    send_event(&s, EV_KEY, BTN_TRIGGER_HAPPY5, 1);
    send_event(&s, EV_KEY, SDLM_CODE_TOUCHPAD, 1);
    CHECK(read_target(out, 16) == 0);
    // A pad the kernel reads has codes of its own, and nothing is known about them.
    s.sdl_active = 0;
    send_event(&s, EV_KEY, BTN_TRIGGER_HAPPY5, 1);
    CHECK(read_target(out, 16) == 1);
}

static void an_extra_shares_its_target_with_the_real_button(void) {
    struct mirror_state s;
    touch_state(&s, 0);
    struct binding paddle_to_a = {BIND_KEY, BTN_TRIGGER_HAPPY5, 0, BIND_KEY, BTN_SOUTH, 0};
    mapping_load(&s.mapping, &paddle_to_a, 1);
    struct input_event out[16];
    send_event(&s, EV_KEY, BTN_TRIGGER_HAPPY5, 1);
    send_event(&s, EV_KEY, BTN_SOUTH, 1);
    int n = read_target(out, 16);
    CHECK(find_event(out, n, EV_KEY, BTN_SOUTH, 1));
    send_event(&s, EV_KEY, BTN_TRIGGER_HAPPY5, 0);
    n = read_target(out, 16);
    CHECK(!find_event(out, n, EV_KEY, BTN_SOUTH, 0));
    send_event(&s, EV_KEY, BTN_SOUTH, 0);
    n = read_target(out, 16);
    CHECK(find_event(out, n, EV_KEY, BTN_SOUTH, 0));
}

// How the app keeps an unassigned button of a pad the kernel reads from the game.
static void a_row_to_nowhere_silences_its_button(void) {
    struct config current, next;
    default_config(&current);
    read_triggers("{\"generation\": 1, \"mapping\": {\"bindings\": [[0, 306, 0, 3, 0, 0]]}}", &current, &next);
    CHECK(next.binding_count == 1);
    struct mirror_state s;
    touch_state(&s, 0);
    s.sdl_active = 0;
    mapping_load(&s.mapping, next.bindings, next.binding_count);
    struct input_event out[16];
    send_event(&s, EV_KEY, BTN_C, 1);
    send_event(&s, EV_KEY, BTN_C, 0);
    CHECK(read_target(out, 16) == 0);
    send_event(&s, EV_KEY, BTN_SOUTH, 1);
    CHECK(read_target(out, 16) == 1);
}

static void an_extra_works_in_a_combo(void) {
    struct mirror_state s;
    touch_state(&s, 0);
    s.combo_hold_kill_app = 1;
    s.kill_app_trigger = pair(BTN_TRIGGER_HAPPY5, SDLM_CODE_TOUCHPAD);
    commands_run = 0;
    send_event(&s, EV_KEY, BTN_TRIGGER_HAPPY5, 1);
    send_event(&s, EV_KEY, SDLM_CODE_TOUCHPAD, 1);
    s.kill_combo.armed_at_ms -= COMBO_HOLD_KILL_APP_MS + 1;
    maybe_fire_kill_combo(&s);
    CHECK(commands_run == 1);
}

static void a_lost_gamesir_channel_lets_its_paddles_go(void) {
    struct mirror_state s;
    struct input_event out[8];
    touch_state(&s, 0);
    struct binding row = {BIND_KEY, BTN_TRIGGER_HAPPY7, 0, BIND_KEY, BTN_SOUTH, 0};
    mapping_load(&s.mapping, &row, 1);
    int fds[2];
    CHECK(pipe(fds) == 0);
    fcntl(fds[0], F_SETFL, O_NONBLOCK);
    s.paddles_fd = fds[0];
    unsigned char report[64] = {0x10};
    report[14] = 0x04;
    CHECK(write(fds[1], report, sizeof(report)) == sizeof(report));
    read_paddles(&s);
    int n = read_target(out, 8);
    CHECK(find_event(out, n, EV_KEY, BTN_SOUTH, 1));
    read_paddles(&s);
    CHECK(s.paddles_fd >= 0);  // nothing to read is not an end
    close(fds[1]);
    read_paddles(&s);
    n = read_target(out, 8);
    CHECK(find_event(out, n, EV_KEY, BTN_SOUTH, 0));
    CHECK(s.paddles_fd < 0);
}

static void put_bytes(const char *root, const char *rel, const void *bytes, size_t size) {
    char path[512];
    snprintf(path, sizeof(path), "%s/%s", root, rel);
    FILE *f = fopen(path, "wb");
    CHECK(f != NULL && fwrite(bytes, 1, size, f) == size);
    if (f != NULL) fclose(f);
}

static void the_gamesir_channel_is_found_beside_its_pad(void) {
    char root[] = "/tmp/gamesirXXXXXX";
    CHECK(mkdtemp(root) != NULL);
    const char *dirs[] = {"dev", "dev/1-1", "dev/1-1/1-1:1.1", "dev/1-1/1-1:1.1/hid1", "dev/1-1/1-1:1.2", "dev/1-1/1-1:1.2/hid2",
                          "dev/1-12", "dev/1-12/hid3", "class", "class/hidraw", "class/hidraw/hidraw1",
                          "class/hidraw/hidraw2", "class/hidraw/hidraw3"};
    for (size_t i = 0; i < sizeof(dirs) / sizeof(dirs[0]); i++) make_dir(root, dirs[i]);
    const unsigned char keyboard[] = {0x05, 0x01, 0x09, 0x06}, own[] = {0x06, 0xf0, 0xff, 0x09, 0x40, 0xa1, 0x01, 0x85, 0x10, 0xc0};
    put_bytes(root, "dev/1-1/1-1:1.1/hid1/report_descriptor", keyboard, sizeof(keyboard));
    put_bytes(root, "dev/1-1/1-1:1.2/hid2/report_descriptor", own, sizeof(own));
    put_bytes(root, "dev/1-12/hid3/report_descriptor", own, sizeof(own));  // another pad's
    link_to(root, "class/hidraw/hidraw1/device", "dev/1-1/1-1:1.1/hid1");
    link_to(root, "class/hidraw/hidraw2/device", "dev/1-1/1-1:1.2/hid2");
    link_to(root, "class/hidraw/hidraw3/device", "dev/1-12/hid3");
    char pad[512], out[64];
    snprintf(pad, sizeof(pad), "%s/dev/1-1", root);
    CHECK(gamesir_channel(root, pad, out, sizeof(out)) == 0 && strcmp(out, "/dev/hidraw2") == 0);
    snprintf(pad, sizeof(pad), "%s/dev/1-2", root);
    CHECK(gamesir_channel(root, pad, out, sizeof(out)) != 0);
    CHECK(gamesir_channel(root, "", out, sizeof(out)) != 0);
}

// What a GameSir gives Android, measured on an Odin: one interface, where the channel comes after a
// keyboard and a mouse. Windows shows the three apart.
static void the_gamesir_channel_is_found_behind_a_keyboard(void) {
    static const unsigned char whole[] = {
        0x05, 0x01, 0x09, 0x06, 0xa1, 0x01, 0x85, 0x03, 0x05, 0x07, 0x19, 0xe0, 0x29, 0xe7, 0x15, 0x00,
        0x25, 0x01, 0x75, 0x01, 0x95, 0x08, 0x81, 0x02, 0x75, 0x08, 0x95, 0x01, 0x81, 0x01, 0x05, 0x07,
        0x19, 0x00, 0x2a, 0xff, 0x00, 0x15, 0x00, 0x26, 0xff, 0x00, 0x75, 0x08, 0x95, 0x06, 0x81, 0x00,
        0x05, 0x08, 0x19, 0x01, 0x29, 0x03, 0x25, 0x01, 0x75, 0x01, 0x95, 0x03, 0x91, 0x02, 0x95, 0x05,
        0x91, 0x01, 0xc0, 0x05, 0x01, 0x09, 0x02, 0xa1, 0x01, 0x85, 0x09, 0x09, 0x01, 0xa1, 0x00, 0x05,
        0x09, 0x19, 0x01, 0x29, 0x05, 0x15, 0x00, 0x25, 0x01, 0x95, 0x05, 0x75, 0x01, 0x81, 0x02, 0x95,
        0x01, 0x75, 0x03, 0x81, 0x01, 0x05, 0x01, 0x09, 0x30, 0x09, 0x31, 0x16, 0x01, 0x80, 0x26, 0xff,
        0x7f, 0x75, 0x10, 0x95, 0x02, 0x81, 0x06, 0x09, 0x38, 0x15, 0x81, 0x25, 0x7f, 0x75, 0x08, 0x95,
        0x01, 0x81, 0x06, 0x95, 0x01, 0x81, 0x03, 0xc0, 0xc0, 0x06, 0xf0, 0xff, 0x09, 0x40, 0xa1, 0x01,
        0x06, 0x00, 0xff, 0x09, 0x00, 0x85, 0x10, 0x15, 0x00, 0x26, 0xff, 0x00, 0x35, 0x00, 0x46, 0xff,
        0x00, 0x75, 0x08, 0x95, 0x3f, 0x81, 0x02, 0x85, 0x0f, 0x09, 0x22, 0x95, 0x3f, 0x91, 0x02, 0xc0,
    };
    CHECK(sizeof(whole) == 176 && gamesir_describes_channel(whole, sizeof(whole)));
    CHECK(!gamesir_describes_channel(whole, 138));       // the keyboard and the mouse alone
    CHECK(!gamesir_describes_channel(whole, 150));       // cut before the report's number
    CHECK(!gamesir_describes_channel(whole, 0));
    // The same bytes as a value are no page.
    static const unsigned char value[] = {0x27, 0x06, 0xf0, 0xff, 0x00, 0xa1, 0x01, 0x85, 0x10, 0xc0};
    CHECK(!gamesir_describes_channel(value, sizeof(value)));
}


// ---- shortcuts and the quick menu -----------------------------------------------------------------

static struct binding row_of(unsigned short code, unsigned short shortcut) {
    return (struct binding){BIND_KEY, code, 0, BIND_SHORTCUT, shortcut, 0};
}

static void shortcut_state(struct mirror_state *s, enum shortcut shortcut) {
    touch_state(s, 0);
    struct binding row = row_of(BTN_TRIGGER_HAPPY7, (unsigned short)shortcut);
    mapping_load(&s->mapping, &row, 1);
    run_command = keep_command;
    last_command[0] = '\0';
}

static void the_config_carries_shortcuts(void) {
    struct config current, next;
    default_config(&current);
    read_triggers("{\"generation\": 1, \"bindings\": [[0, 306, 0, 4, 6, 0], [0, 309, 0, 4, 7, 0], [0, 309, 0, 4, 0, 0], [1, 0, 1, 4, 2, 0]]}",
                  &current, &next);
    CHECK(next.binding_count == 1);
    CHECK(next.bindings[0].target_kind == BIND_SHORTCUT && next.bindings[0].target_code == SHORTCUT_CLOSE_APP);
}

static void a_shortcut_runs_once_and_the_game_sees_nothing(void) {
    static const struct {
        enum shortcut id;
        const char *command;
    } taps[] = {{SHORTCUT_BACK, "input keyevent 4"}, {SHORTCUT_HOME, "input keyevent 3"}, {SHORTCUT_RECENTS, "input keyevent 187"}};
    for (size_t i = 0; i < sizeof(taps) / sizeof(taps[0]); i++) {
        struct mirror_state s;
        struct input_event out[16];
        shortcut_state(&s, taps[i].id);
        send_event(&s, EV_KEY, BTN_TRIGGER_HAPPY7, 1);
        CHECK(strcmp(last_command, taps[i].command) == 0);
        last_command[0] = '\0';
        send_event(&s, EV_KEY, BTN_TRIGGER_HAPPY7, 2);
        send_event(&s, EV_KEY, BTN_TRIGGER_HAPPY7, 0);
        CHECK(last_command[0] == '\0');
        CHECK(read_target(out, 16) == 0);
    }
    run_command = record_command;
}

// The settings can change while it is down: the release belongs to the press, whatever the table says.
static void a_shortcut_dropped_mid_press_still_swallows_its_release(void) {
    struct mirror_state s;
    struct input_event out[16];
    shortcut_state(&s, SHORTCUT_BACK);
    s.sdl_active = 0;
    send_event(&s, EV_KEY, BTN_TRIGGER_HAPPY7, 1);
    mapping_load(&s.mapping, NULL, 0);
    send_event(&s, EV_KEY, BTN_TRIGGER_HAPPY7, 0);
    CHECK(read_target(out, 16) == 0);
    send_event(&s, EV_KEY, BTN_TRIGGER_HAPPY7, 1);
    CHECK(read_target(out, 16) == 1);
    run_command = record_command;
}

static void close_app_needs_three_seconds(void) {
    struct mirror_state s;
    shortcut_state(&s, SHORTCUT_CLOSE_APP);
    send_event(&s, EV_KEY, BTN_TRIGGER_HAPPY7, 1);
    maybe_fire_close_shortcut(&s);
    CHECK(last_command[0] == '\0');
    CHECK(compute_loop_timeout(&s) <= 50);
    if (s.close_armed_at_ms != 0) s.close_armed_at_ms -= COMBO_HOLD_KILL_APP_MS + 1;
    maybe_fire_close_shortcut(&s);
    CHECK(strstr(last_command, "force-stop") != NULL);
    last_command[0] = '\0';
    maybe_fire_close_shortcut(&s);
    CHECK(last_command[0] == '\0');  // once per hold

    // Let go too soon.
    send_event(&s, EV_KEY, BTN_TRIGGER_HAPPY7, 0);
    send_event(&s, EV_KEY, BTN_TRIGGER_HAPPY7, 1);
    send_event(&s, EV_KEY, BTN_TRIGGER_HAPPY7, 0);
    if (s.close_armed_at_ms != 0) s.close_armed_at_ms -= COMBO_HOLD_KILL_APP_MS + 1;
    maybe_fire_close_shortcut(&s);
    CHECK(last_command[0] == '\0');
    run_command = record_command;
}

// With the combo off too: assigning the button is asking for it.
static void the_mouse_shortcut_turns_the_mode_on_and_off(void) {
    struct mirror_state s;
    shortcut_state(&s, SHORTCUT_MOUSE);
    CHECK(!s.virtual_mouse);
    send_event(&s, EV_KEY, BTN_TRIGGER_HAPPY7, 1);
    CHECK(s.mouse.mode);
    send_event(&s, EV_KEY, BTN_TRIGGER_HAPPY7, 0);
    send_event(&s, EV_KEY, BTN_TRIGGER_HAPPY7, 1);
    CHECK(!s.mouse.mode);
    run_command = record_command;
}

// Mouse mode has two ways in and two ways out, the combo and a button: whichever is used, the sticks move
// the pointer and scroll. The pad is the 8BitDo over its dongle, whose right stick is Z and RZ.
static void toggle_mouse_by(struct mirror_state *s, int button) {
    if (button) {
        send_event(s, EV_KEY, BTN_C, 1);
        send_event(s, EV_KEY, BTN_C, 0);
        return;
    }
    send_event(s, EV_KEY, BTN_SELECT, 1);
    send_event(s, EV_KEY, BTN_THUMBR, 1);
    s->mouse_combo.armed_at_ms -= MOUSE_TOGGLE_HOLD_MS + 1;
    maybe_toggle_mouse_mode(s);
    send_event(s, EV_KEY, BTN_THUMBR, 0);
    send_event(s, EV_KEY, BTN_SELECT, 0);
}

static void both_ways_into_mouse_mode_scroll(void) {
    for (int way = 0; way < 4; way++) {
        struct mirror_state s;
        touch_state(&s, 0);
        s.sdl_active = 0;
        s.has_touchpad = 0;
        s.virtual_mouse = 1;
        static const unsigned short sticks[] = {ABS_X, ABS_Y, ABS_Z, ABS_RZ};
        for (int i = 0; i < 4; i++) {
            s.source_axes[sticks[i]] = (struct axis_range){.present = 1, .minimum = 0, .maximum = 255, .rest = 128};
        }
        s.target_axes[ABS_X] = s.target_axes[ABS_Y] = s.target_axes[ABS_Z] = s.target_axes[ABS_RZ] =
            (struct axis_range){.present = 1, .minimum = -32768, .maximum = 32767, .rest = 0};
        mouse_bind_axis_ranges(&s.mouse, s.source_axes);
        struct binding row = row_of(BTN_C, SHORTCUT_MOUSE);
        mapping_load(&s.mapping, &row, 1);
        for (int round = 0; round < 3; round++) {
            toggle_mouse_by(&s, way & 1);
            CHECK(s.mouse.mode);
            struct input_event out[64];
            s.mouse.cursor_nudge_until_ms = 0;
            read_pointer(out, 64);
            send_event(&s, EV_ABS, ABS_RZ, 0);
            CHECK(compute_loop_timeout(&s) == MOUSE_FRAME_INTERVAL_MS);
            for (int i = 0; i < 10; i++) {
                s.mouse.last_frame_ms = 0;
                mouse_emit_frame(&s.mouse);
            }
            int n = read_pointer(out, 64);
            CHECK(sum_of(out, n, REL_WHEEL) >= 2);
            send_event(&s, EV_ABS, ABS_RZ, 128);
            toggle_mouse_by(&s, way >> 1);
            CHECK(!s.mouse.mode && s.mouse.uinput_fd == -1);
        }
    }
}

static void a_capture_forgets_a_shortcut_held_into_it(void) {
    struct mirror_state s;
    shortcut_state(&s, SHORTCUT_CLOSE_APP);
    send_event(&s, EV_KEY, BTN_TRIGGER_HAPPY7, 1);
    begin_capture(&s, CAPTURE_BUTTON);
    if (s.close_armed_at_ms != 0) s.close_armed_at_ms -= COMBO_HOLD_KILL_APP_MS + 1;
    maybe_fire_close_shortcut(&s);
    CHECK(last_command[0] == '\0');
    CHECK(!s.shortcut_down[BTN_TRIGGER_HAPPY7]);
    run_command = record_command;
}

static char menu_path[] = "/tmp/menu_logXXXXXX";
static void menu_state(struct mirror_state *s) {
    static int made = 0;
    if (!made) {
        close(mkstemp(menu_path));
        made = 1;
    }
    unlink(menu_path);
    shortcut_state(s, SHORTCUT_QUICK_MENU);
    s->menu.log_path = menu_path;
    for (int i = 0; i < 2; i++) {
        unsigned short code = i == 0 ? ABS_X : ABS_Y;
        s->source_axes[code] = s->target_axes[code] = (struct axis_range){.present = 1, .minimum = -32768, .maximum = 32767, .rest = 0};
        unsigned short hat = i == 0 ? ABS_HAT0X : ABS_HAT0Y;
        s->source_axes[hat] = s->target_axes[hat] = (struct axis_range){.present = 1, .minimum = -1, .maximum = 1, .rest = 0};
    }
}

static int menu_log_is(const char *expected) {
    char text[512];
    read_whole(menu_path, text, sizeof(text));
    // The first line carries when it opened, which is what tells one opening from the next.
    if (strncmp(text, "open ", 5) != 0) return 0;
    char *rest = strchr(text, '\n');
    if (rest == NULL || strcmp(rest + 1, expected) != 0) {
        fprintf(stderr, "  menu log: %s\n", text);
        return 0;
    }
    return 1;
}

static void tap_shortcut(struct mirror_state *s) {
    send_event(s, EV_KEY, BTN_TRIGGER_HAPPY7, 1);
    send_event(s, EV_KEY, BTN_TRIGGER_HAPPY7, 0);
}

static void the_open_menu_takes_the_controller(void) {
    struct mirror_state s;
    struct input_event out[32];
    menu_state(&s);
    send_event(&s, EV_KEY, BTN_TR, 1);
    send_event(&s, EV_ABS, ABS_X, 32767);
    read_target(out, 32);
    tap_shortcut(&s);
    CHECK(s.menu.open);
    // What the game held is let go.
    int n = read_target(out, 32);
    CHECK(find_event(out, n, EV_KEY, BTN_TR, 0));
    CHECK(find_event(out, n, EV_ABS, ABS_X, 0));

    send_event(&s, EV_KEY, BTN_TR, 0);
    send_event(&s, EV_ABS, ABS_X, 0);
    send_event(&s, EV_ABS, ABS_HAT0Y, 1);
    send_event(&s, EV_ABS, ABS_HAT0Y, 0);
    send_event(&s, EV_KEY, BTN_SOUTH, 1);
    send_event(&s, EV_KEY, BTN_SOUTH, 0);
    send_event(&s, EV_ABS, ABS_Y, -30000);
    send_event(&s, EV_ABS, ABS_Y, -31000);
    send_event(&s, EV_ABS, ABS_Y, 0);
    send_event(&s, EV_KEY, BTN_EAST, 1);
    CHECK(read_target(out, 32) == 0);
    CHECK(menu_log_is("down 1\ndown 0\na 1\na 0\nup 1\nup 0\nb 1\n"));

    run_control(&s, parse_control("menu close"), NULL);
    CHECK(!s.menu.open);
    send_event(&s, EV_KEY, BTN_EAST, 0);
    send_event(&s, EV_KEY, BTN_SOUTH, 1);
    n = read_target(out, 32);
    CHECK(find_event(out, n, EV_KEY, BTN_SOUTH, 1));
    run_command = record_command;
}

static void what_opened_the_menu_closes_it(void) {
    struct mirror_state s;
    menu_state(&s);
    tap_shortcut(&s);
    tap_shortcut(&s);
    CHECK(!s.menu.open);
    CHECK(menu_log_is("close\n"));

    s.quick_menu = 1;
    s.menu_trigger = TRIGGER_DEFAULT_MENU;
    for (int i = 0; i < 2; i++) {
        send_event(&s, EV_KEY, BTN_SELECT, 1);
        send_event(&s, EV_KEY, BTN_TR, 1);
        maybe_toggle_menu(&s);
        CHECK(s.menu.open == i);
        CHECK(compute_loop_timeout(&s) <= 50);
        s.menu_combo.armed_at_ms -= MENU_HOLD_MS + 1;
        maybe_toggle_menu(&s);
        CHECK(s.menu.open == !i);
        send_event(&s, EV_KEY, BTN_TR, 0);
        send_event(&s, EV_KEY, BTN_SELECT, 0);
    }
    run_command = record_command;
}

// R1 alone asks for the notification shade in mouse mode; as half of the menu's combo it must not.
static void the_menu_combo_leaves_the_shade_alone_in_mouse_mode(void) {
    struct mirror_state s;
    menu_state(&s);
    s.quick_menu = 1;
    s.menu_trigger = TRIGGER_DEFAULT_MENU;
    enter_mouse_mode(&s);
    send_event(&s, EV_KEY, BTN_SELECT, 1);
    send_event(&s, EV_KEY, BTN_TR, 1);
    CHECK(last_command[0] == '\0');
    s.menu_combo.armed_at_ms -= MENU_HOLD_MS + 1;
    maybe_toggle_menu(&s);
    CHECK(s.menu.open);
    close_menu(&s, 1);
    send_event(&s, EV_KEY, BTN_TR, 0);
    send_event(&s, EV_KEY, BTN_SELECT, 0);
    send_event(&s, EV_KEY, BTN_TR, 1);
    CHECK(strstr(last_command, "statusbar") != NULL);
    leave_mouse_mode(&s);
    run_command = record_command;
}

// What the game has been told since the last look, as "code value" pairs, reports left out.
static const char *game_heard(void) {
    static char text[256];
    struct input_event out[32];
    int n = read_target(out, 32);
    text[0] = '\0';
    for (int i = 0; i < n; i++) {
        if (out[i].type != EV_KEY) continue;
        size_t used = strlen(text);
        snprintf(text + used, sizeof(text) - used, "%x %d,", out[i].code, out[i].value);
    }
    return text;
}

static void tap_time_passes(struct mirror_state *s) {
    s->menu_tap.release_at_ms = now_ms() - 1;
    finish_menu_tap(s);
}

static void combo_state(struct mirror_state *s) {
    menu_state(s);
    s->quick_menu = 1;
    s->menu_trigger = TRIGGER_DEFAULT_MENU;
}

// Select + R1 is Save state in many RetroArch setups: opening the menu must not press it.
static void the_menu_combo_opens_without_the_game_hearing_it(void) {
    struct mirror_state s;
    combo_state(&s);
    send_event(&s, EV_KEY, BTN_SELECT, 1);
    send_event(&s, EV_KEY, BTN_TR, 1);
    CHECK(strcmp(game_heard(), "13a 1,") == 0);
    s.menu_combo.armed_at_ms -= MENU_HOLD_MS + 1;
    maybe_toggle_menu(&s);
    CHECK(s.menu.open);
    send_event(&s, EV_KEY, BTN_TR, 0);
    send_event(&s, EV_KEY, BTN_SELECT, 0);
    CHECK(strcmp(game_heard(), "13a 0,") == 0);
    close_menu(&s, 1);
    send_event(&s, EV_KEY, BTN_TR, 1);
    CHECK(strcmp(game_heard(), "137 1,") == 0);
    run_command = record_command;
}

static void a_short_menu_combo_reaches_the_game_as_a_tap(void) {
    struct mirror_state s;
    combo_state(&s);
    send_event(&s, EV_KEY, BTN_SELECT, 1);
    send_event(&s, EV_KEY, BTN_TR, 1);
    game_heard();
    send_event(&s, EV_KEY, BTN_TR, 0);
    CHECK(strcmp(game_heard(), "137 1,") == 0);  // a game that looks once a frame has to find it down
    CHECK(compute_loop_timeout(&s) <= MENU_TAP_MS);
    send_event(&s, EV_KEY, BTN_SELECT, 0);  // both let go of at once: Select stays for the whole tap
    CHECK(strcmp(game_heard(), "") == 0);
    tap_time_passes(&s);
    CHECK(strcmp(game_heard(), "137 0,13a 0,") == 0);
    CHECK(!s.menu.open);

    // Select let go of first, R1 still down.
    send_event(&s, EV_KEY, BTN_SELECT, 1);
    send_event(&s, EV_KEY, BTN_TR, 1);
    send_event(&s, EV_KEY, BTN_SELECT, 0);
    CHECK(strcmp(game_heard(), "13a 1,137 1,") == 0);
    tap_time_passes(&s);
    CHECK(strcmp(game_heard(), "13a 0,") == 0);
    send_event(&s, EV_KEY, BTN_TR, 0);
    CHECK(strcmp(game_heard(), "137 0,") == 0);
    run_command = record_command;
}

static void quick_taps_of_the_menu_combo_all_count(void) {
    struct mirror_state s;
    combo_state(&s);
    send_event(&s, EV_KEY, BTN_SELECT, 1);
    for (int i = 0; i < 2; i++) {
        send_event(&s, EV_KEY, BTN_TR, 1);
        send_event(&s, EV_KEY, BTN_TR, 0);
    }
    tap_time_passes(&s);
    CHECK(strcmp(game_heard(), "13a 1,137 1,137 0,137 1,137 0,") == 0);
    run_command = record_command;
}

static void a_button_is_held_back_only_for_the_menu_combo(void) {
    struct mirror_state s;
    combo_state(&s);
    send_event(&s, EV_KEY, BTN_TR, 1);
    CHECK(strcmp(game_heard(), "137 1,") == 0);
    send_event(&s, EV_KEY, BTN_TR, 0);
    CHECK(strcmp(game_heard(), "137 0,") == 0);
    send_event(&s, EV_KEY, BTN_SELECT, 1);
    send_event(&s, EV_KEY, BTN_SOUTH, 1);
    CHECK(strcmp(game_heard(), "13a 1,130 1,") == 0);
    send_event(&s, EV_KEY, BTN_SOUTH, 0);
    s.quick_menu = 0;
    game_heard();
    send_event(&s, EV_KEY, BTN_TR, 1);
    CHECK(strcmp(game_heard(), "137 1,") == 0);

    // The user's own pair, in either order: what completes it waits.
    combo_state(&s);
    s.menu_trigger = pair(BTN_TL, BTN_TR);
    send_event(&s, EV_KEY, BTN_TR, 1);
    send_event(&s, EV_KEY, BTN_TL, 1);
    CHECK(strcmp(game_heard(), "137 1,") == 0);

    // The menu switched off meanwhile: nothing is waiting for it any more.
    struct config next;
    running_config(&s, &next);
    next.binding_count = s.mapping.count;
    memcpy(next.bindings, s.mapping.entries, sizeof(next.bindings[0]) * (size_t)s.mapping.count);
    next.quick_menu = 0;
    apply_config(&s, &next);
    CHECK(strcmp(game_heard(), "136 1,") == 0);
    send_event(&s, EV_KEY, BTN_TL, 0);
    CHECK(strcmp(game_heard(), "136 0,") == 0);
    run_command = record_command;
}

// A new table of buttons in the middle of the tap: its releases are still owed to the game.
static void a_table_changed_mid_tap_leaves_nothing_held(void) {
    struct mirror_state s;
    combo_state(&s);
    send_event(&s, EV_KEY, BTN_SELECT, 1);
    send_event(&s, EV_KEY, BTN_TR, 1);
    send_event(&s, EV_KEY, BTN_TR, 0);
    send_event(&s, EV_KEY, BTN_SELECT, 0);
    struct config next;
    running_config(&s, &next);
    next.binding_count = 1;
    next.bindings[0] = row_of(BTN_TL, SHORTCUT_BACK);
    apply_config(&s, &next);
    CHECK(!s.key_down[BTN_TR] && !s.key_down[BTN_SELECT]);
    run_command = record_command;
}

static void a_short_menu_combo_still_opens_the_shade_in_mouse_mode(void) {
    struct mirror_state s;
    combo_state(&s);
    enter_mouse_mode(&s);
    send_event(&s, EV_KEY, BTN_SELECT, 1);
    send_event(&s, EV_KEY, BTN_TR, 1);
    CHECK(last_command[0] == '\0');
    send_event(&s, EV_KEY, BTN_TR, 0);
    CHECK(strstr(last_command, "statusbar") != NULL);
    leave_mouse_mode(&s);
    run_command = record_command;
}

// The click goes over to the pointer, and its release with it: whoever had the press must be told first.
static void the_touchpad_becoming_the_mouse_lets_go_of_its_click(void) {
    struct mirror_state s;
    struct input_event out[16];
    touch_state(&s, 0);
    struct binding click_to_a = {BIND_KEY, SDLM_CODE_TOUCHPAD, 0, BIND_KEY, BTN_SOUTH, 0};
    mapping_load(&s.mapping, &click_to_a, 1);
    send_event(&s, EV_KEY, SDLM_CODE_TOUCHPAD, 1);
    CHECK(find_event(out, read_target(out, 16), EV_KEY, BTN_SOUTH, 1));
    set_touchpad(&s, 1);
    send_event(&s, EV_KEY, SDLM_CODE_TOUCHPAD, 0);
    CHECK(find_event(out, read_target(out, 16), EV_KEY, BTN_SOUTH, 0));

    shortcut_state(&s, SHORTCUT_CLOSE_APP);
    struct binding row = row_of(SDLM_CODE_TOUCHPAD, SHORTCUT_CLOSE_APP);
    mapping_load(&s.mapping, &row, 1);
    send_event(&s, EV_KEY, SDLM_CODE_TOUCHPAD, 1);
    CHECK(s.close_armed_at_ms != 0);
    set_touchpad(&s, 1);
    send_event(&s, EV_KEY, SDLM_CODE_TOUCHPAD, 0);
    CHECK(s.close_armed_at_ms == 0 && !s.shortcut_down[SDLM_CODE_TOUCHPAD]);
    run_command = record_command;
}

static void the_menu_combo_is_off_until_asked_for(void) {
    struct mirror_state s;
    menu_state(&s);
    s.menu_trigger = TRIGGER_DEFAULT_MENU;
    send_event(&s, EV_KEY, BTN_SELECT, 1);
    send_event(&s, EV_KEY, BTN_TR, 1);
    s.menu_combo.armed_at_ms -= MENU_HOLD_MS + 1;
    maybe_toggle_menu(&s);
    CHECK(!s.menu.open);
    struct config current, next;
    default_config(&current);
    read_triggers("{\"generation\": 1}", &current, &next);
    CHECK(!next.quick_menu && trigger_same(&next.menu_trigger, &TRIGGER_DEFAULT_MENU));
    read_triggers("{\"generation\": 1, \"quick_menu\": true, \"menu\": [310, 311]}", &current, &next);
    CHECK(next.quick_menu && next.menu_trigger.codes[0] == 310);
    apply_config(&s, &next);
    CHECK(s.quick_menu && s.menu_trigger.codes[1] == 311);
    run_command = record_command;
}

// The app may be gone, or not allowed to draw: the controller must not stay mute.
static void a_menu_nobody_shows_gives_the_controller_back(void) {
    struct mirror_state s;
    struct input_event out[16];
    menu_state(&s);
    tap_shortcut(&s);
    CHECK(!quick_menu_expired(&s.menu, now_ms()));
    CHECK(compute_loop_timeout(&s) <= 500);
    s.menu.alive_ms -= QUICK_MENU_ALIVE_MS + 1;
    run_control(&s, parse_control("menu keep"), NULL);
    CHECK(!quick_menu_expired(&s.menu, now_ms()));
    s.menu.alive_ms -= QUICK_MENU_ALIVE_MS + 1;
    CHECK(quick_menu_expired(&s.menu, now_ms()));
    close_menu(&s, 1);
    CHECK(menu_log_is("close\n"));
    read_target(out, 16);
    send_event(&s, EV_KEY, BTN_SOUTH, 1);
    CHECK(read_target(out, 16) == 1);
    // A late order of an app that did not notice.
    run_control(&s, parse_control("menu keep"), NULL);
    CHECK(!s.menu.open);
    run_command = record_command;
}

// A stick held still sends nothing: the game would believe it at rest until it moves again.
static void closing_the_menu_tells_the_game_where_the_sticks_are(void) {
    for (int by = 0; by < 2; by++) {
        struct mirror_state s;
        struct input_event out[32];
        menu_state(&s);
        s.source_axes[ABS_GAS] = s.target_axes[ABS_GAS] = (struct axis_range){.present = 1, .minimum = 0, .maximum = 255, .rest = 0};
        tap_shortcut(&s);
        send_event(&s, EV_ABS, ABS_X, 20000);
        send_event(&s, EV_ABS, ABS_X, 30000);
        send_event(&s, EV_ABS, ABS_GAS, 200);
        // The d-pad is buttons, whatever it is sent as.
        send_event(&s, EV_ABS, ABS_HAT0Y, 1);
        CHECK(read_target(out, 32) == 1);  // the report that let go of everything
        if (by == 0) {
            run_control(&s, parse_control("menu close"), NULL);
        } else {
            tap_shortcut(&s);
        }
        CHECK(!s.menu.open);
        int n = read_target(out, 32);
        CHECK(find_event(out, n, EV_ABS, ABS_X, 30000));
        CHECK(find_event(out, n, EV_ABS, ABS_GAS, 200));
        CHECK(!find_event(out, n, EV_ABS, ABS_HAT0Y, 1));
        CHECK(n > 0 && out[n - 1].type == EV_SYN);
    }
    run_command = record_command;
}

static void a_button_pressed_in_the_menu_stays_out_of_the_game(void) {
    struct mirror_state s;
    struct input_event out[32];
    menu_state(&s);
    // A stick direction given to a button is a button too.
    struct binding rows[2] = {row_of(BTN_TRIGGER_HAPPY7, SHORTCUT_QUICK_MENU), {BIND_AXIS, ABS_X, 1, BIND_KEY, BTN_NORTH, 0}};
    mapping_load(&s.mapping, rows, 2);
    tap_shortcut(&s);
    send_event(&s, EV_KEY, BTN_EAST, 1);
    send_event(&s, EV_ABS, ABS_X, 32767);
    read_target(out, 32);
    run_control(&s, parse_control("menu close"), NULL);
    CHECK(!find_event(out, read_target(out, 32), EV_KEY, BTN_NORTH, 1));
    send_event(&s, EV_KEY, BTN_EAST, 2);  // held on
    send_event(&s, EV_KEY, BTN_EAST, 0);
    CHECK(read_target(out, 32) == 0);
    send_event(&s, EV_KEY, BTN_EAST, 1);
    CHECK(find_event(out, read_target(out, 32), EV_KEY, BTN_EAST, 1));
    run_command = record_command;
}

// The click began before the menu, so its release is still the pointer's.
static void a_click_held_across_the_menu_is_let_go(void) {
    struct mirror_state s;
    menu_state(&s);
    enter_mouse_mode(&s);
    send_event(&s, EV_KEY, BTN_SOUTH, 1);
    CHECK(s.mouse.left_click_down != 0);
    tap_shortcut(&s);
    run_control(&s, parse_control("menu close"), NULL);
    send_event(&s, EV_KEY, BTN_SOUTH, 0);
    CHECK(s.mouse.left_click_down == 0);
    leave_mouse_mode(&s);
    run_command = record_command;
}

// A step of the wizard takes every release, the pointer's included.
static void a_capture_lets_go_of_the_pointers_clicks(void) {
    struct mirror_state s;
    menu_state(&s);
    enter_mouse_mode(&s);
    send_event(&s, EV_KEY, BTN_SOUTH, 1);
    send_event(&s, EV_KEY, BTN_EAST, 1);
    run_control(&s, CONTROL_CAPTURE_BUTTON, NULL);
    send_event(&s, EV_KEY, BTN_SOUTH, 0);
    send_event(&s, EV_KEY, BTN_EAST, 0);
    run_control(&s, CONTROL_CAPTURE_OFF, NULL);
    struct input_event out[128];
    int n = read_pointer(out, 128);
    CHECK(find_event(out, n, EV_KEY, BTN_LEFT, 0));
    CHECK(find_event(out, n, EV_KEY, BTN_RIGHT, 0));
    leave_mouse_mode(&s);
    run_command = record_command;
}

// The kernel lost events and the pad cannot be asked: no click stays down on a guess.
static void lost_events_leave_no_click_down(void) {
    struct mirror_state s;
    menu_state(&s);
    enter_mouse_mode(&s);
    send_event(&s, EV_KEY, BTN_SOUTH, 1);
    int (*previous)(int, const struct axis_range *, unsigned char *, int *) = read_source_state;
    read_source_state = fake_source_state;
    fake_state_result = -1;
    struct input_event lost[2] = {{.type = EV_SYN, .code = SYN_DROPPED}, {.type = EV_SYN, .code = SYN_REPORT}};
    process_events(&s, lost, 2);
    read_source_state = previous;
    CHECK(s.mouse.left_click_down == 0);
    leave_mouse_mode(&s);
    run_command = record_command;
}

// Nor is a stick believed to be where it last was.
static void lost_events_forget_where_the_sticks_were(void) {
    struct mirror_state s;
    fresh_state(&s);
    const struct axis_range stick = {.present = 1, .minimum = -100, .maximum = 100, .rest = 0};
    s.source_axes[ABS_X] = s.target_axes[ABS_X] = stick;
    send_event(&s, EV_ABS, ABS_X, 100);
    int (*previous)(int, const struct axis_range *, unsigned char *, int *) = read_source_state;
    read_source_state = fake_source_state;
    fake_state_result = -1;
    struct input_event lost[2] = {{.type = EV_SYN, .code = SYN_DROPPED}, {.type = EV_SYN, .code = SYN_REPORT}};
    process_events(&s, lost, 2);
    read_source_state = previous;
    send_axis_positions(&s);
    CHECK(s.abs_last[ABS_X] == 0);
}

// A pad may declare any range its descriptor can spell. The checkers this is built with see the overflow.
static void the_widest_ranges_do_not_overflow(void) {
    static const struct axis_range wide[] = {{1, INT_MIN, INT_MAX, 0}, {1, INT_MIN, INT_MAX, INT_MIN},
                                             {1, INT_MIN, INT_MAX, INT_MAX}, {1, INT_MAX - 1, INT_MAX, INT_MAX},
                                             {1, INT_MIN, 0, 0}};
    static const int values[] = {INT_MIN, -1, 0, 1, INT_MAX};
    CHECK(mapping_scale_axis(&wide[0], &wide[0], INT_MAX, 0) == INT_MAX);
    CHECK(mapping_scale_axis(&wide[0], &wide[0], INT_MIN, 0) == INT_MIN);
    CHECK(mapping_scale_axis(&wide[0], &wide[0], INT_MAX, 1) == INT_MIN);
    CHECK(menu_direction(&wide[0], INT_MAX) == 1 && menu_direction(&wide[0], INT_MIN) == -1);
    CHECK(menu_direction(&wide[1], INT_MAX) == 1 && menu_direction(&wide[1], INT_MIN) == 0);
    for (size_t i = 0; i < sizeof(wide) / sizeof(wide[0]); i++) {
        struct mirror_state s;
        fresh_state(&s);
        s.source_axes[ABS_X] = s.target_axes[ABS_X] = s.target_axes[ABS_Y] = wide[i];
        struct binding rows[2] = {{BIND_AXIS, ABS_X, 1, BIND_HALF, ABS_Y, 1}, {BIND_HALF, ABS_X, 1, BIND_HALF, ABS_X, -1}};
        mapping_load(&s.mapping, rows, 2);
        mouse_bind_axis_ranges(&s.mouse, s.source_axes);
        for (size_t v = 0; v < sizeof(values) / sizeof(values[0]); v++) {
            send_event(&s, EV_ABS, ABS_X, values[v]);
            for (int code = ABS_X; code <= ABS_Y; code++) {
                CHECK(s.abs_last[code] >= wide[i].minimum && s.abs_last[code] <= wide[i].maximum);
            }
            double pushed = axis_normalised(&s.mouse.left_x);
            CHECK(pushed >= -1.0 && pushed <= 1.0);
        }
    }
}

// An app that is there says so at once. One that is not must not keep the pad mute for long.
static void a_menu_no_app_answers_is_over_sooner(void) {
    struct mirror_state s;
    menu_state(&s);
    tap_shortcut(&s);
    s.menu.alive_ms -= 1600;
    CHECK(quick_menu_expired(&s.menu, now_ms()));
    run_control(&s, parse_control("menu keep"), NULL);
    s.menu.alive_ms -= 1600;
    CHECK(!quick_menu_expired(&s.menu, now_ms()));
    run_command = record_command;
}

static void nothing_else_fires_under_the_menu(void) {
    struct mirror_state s;
    menu_state(&s);
    struct binding rows[2] = {row_of(BTN_TRIGGER_HAPPY7, SHORTCUT_QUICK_MENU), row_of(BTN_TRIGGER_HAPPY5, SHORTCUT_HOME)};
    mapping_load(&s.mapping, rows, 2);
    s.home_as_back = s.combo_hold_kill_app = s.virtual_mouse = 1;
    tap_shortcut(&s);
    send_event(&s, EV_KEY, BTN_TRIGGER_HAPPY5, 1);
    send_event(&s, EV_KEY, BTN_TRIGGER_HAPPY5, 0);
    send_event(&s, EV_KEY, BTN_MODE, 1);
    send_event(&s, EV_KEY, BTN_MODE, 0);
    send_event(&s, EV_KEY, BTN_SELECT, 1);
    send_event(&s, EV_KEY, BTN_START, 1);
    CHECK(!hold_combo_pending(&s.kill_combo));
    CHECK(last_command[0] == '\0');
    tap_shortcut(&s);
    CHECK(!s.menu.open);
    send_event(&s, EV_KEY, BTN_START, 0);
    send_event(&s, EV_KEY, BTN_START, 1);
    CHECK(!hold_combo_pending(&s.kill_combo));  // Select was pressed inside the menu
    run_command = record_command;
}

// A swap made from the menu itself would turn the A that made it into the B that closes it.
static void the_menu_reads_the_buttons_as_they_were_when_it_opened(void) {
    struct mirror_state s;
    menu_state(&s);
    struct binding swapped[3] = {row_of(BTN_TRIGGER_HAPPY7, SHORTCUT_QUICK_MENU),
                                 {BIND_KEY, BTN_SOUTH, 0, BIND_KEY, BTN_EAST, 0},
                                 {BIND_KEY, BTN_EAST, 0, BIND_KEY, BTN_SOUTH, 0}};
    tap_shortcut(&s);
    mapping_load(&s.mapping, swapped, 3);
    send_event(&s, EV_KEY, BTN_SOUTH, 1);
    CHECK(menu_log_is("a 1\n"));
    tap_shortcut(&s);
    send_event(&s, EV_KEY, BTN_SOUTH, 0);
    tap_shortcut(&s);
    send_event(&s, EV_KEY, BTN_SOUTH, 1);
    CHECK(menu_log_is("b 1\n"));
    run_command = record_command;
}

static void a_capture_closes_the_menu(void) {
    struct mirror_state s;
    menu_state(&s);
    tap_shortcut(&s);
    begin_capture(&s, CAPTURE_BUTTON);
    CHECK(!s.menu.open);
    CHECK(menu_log_is("close\n"));
    run_command = record_command;
}

int main(void) {
    run_command = record_command;
    struct {
        const char *name;
        void (*run)(void);
    } tests[] = {
        {"kill combo fires once held long enough", kill_combo_fires_once_held_long_enough},
        {"kill combo never fires without an armed hold", kill_combo_never_fires_without_an_armed_hold},
        {"a capture does not leave combo keys held", a_capture_does_not_leave_combo_keys_held},
        {"mouse entry releases axes to the target's rest", mouse_entry_releases_axes_to_the_targets_rest},
        {"a start puts the target at rest", a_start_puts_the_target_at_rest},
        {"a target axis held at its end is not its rest", a_target_axis_held_at_its_end_is_not_its_rest},
        {"a reload with the same table keeps a held trigger", a_reload_with_the_same_table_keeps_a_held_trigger},
        {"a new table releases what the old one held", a_new_table_releases_what_the_old_one_held},
        {"a new table lets go of a held stick", a_new_table_lets_go_of_a_held_stick},
        {"the pointer tracks sticks while it is down", the_pointer_tracks_sticks_while_it_is_down},
        {"exit removes only its own files", exit_removes_only_its_own_files},
        {"heal restores only evdev nodes", heal_restores_only_evdev_nodes},
        {"unbound axes are rescaled to the target", unbound_axes_are_rescaled_to_the_target},
        {"a kernel-layout pad is bridged to a HID target", a_kernel_layout_pad_is_bridged_to_a_hid_target},
        {"a stick sampled at its limit rests in the middle", a_stick_sampled_at_its_limit_rests_in_the_middle},
        {"monitor echoes forwarded events", monitor_echoes_forwarded_events},
        {"monitor tells the target ranges", monitor_tells_the_target_ranges},
        {"monitor expires and yields to capture", monitor_expires_and_yields_to_capture},
        {"control parses monitor commands", control_parses_monitor_commands},
        {"control parses rumble test", control_parses_rumble_test},
        {"control parses hide", control_parses_hide},
        {"late hide picks its slot", late_hide_picks_its_slot},
        {"a short home press sends back", a_short_home_press_sends_back},
        {"a long home hold sends nothing", a_long_home_hold_sends_nothing},
        {"a second home button keeps its own release", a_second_home_button_keeps_its_own_release},
        {"home passes through when the setting is off", home_passes_through_when_the_setting_is_off},
        {"a home press the target saw is released there", a_home_press_the_target_saw_is_released_there},
        {"pick ff node: source has ff", test_pick_ff_node_source_has_ff},
        {"pick ff node: prefers the real pad", test_pick_ff_node_prefers_real_pad},
        {"pick ff node: by name without uniq", test_pick_ff_node_by_name_without_uniq},
        {"pick ff node: ambiguous returns none", test_pick_ff_node_ambiguous_returns_none},
        {"pick ff node: none", test_pick_ff_node_none},
        {"pad_out scan reads sysfs", test_pad_out_scan_reads_sysfs},
        {"pad_out rumble uploads and plays", test_pad_out_rumble_uploads_and_plays},
        {"config activation_buzz default on", test_config_activation_buzz_default_on},
        {"pad_out strength scales effects", test_pad_out_strength_scales_effects},
        {"config rumble_strength", test_config_rumble_strength},
        {"config new strength plays a sample", test_config_new_strength_plays_a_sample},
        {"ff map roundtrip", test_ff_map_roundtrip},
        {"ff map out of range", test_ff_map_out_of_range},
        {"ff map full rejects upload", test_ff_map_full_rejects_upload},
        {"sink upload replicates", test_sink_upload_replicates},
        {"sink play/stop maps ids", test_sink_play_stop_maps_ids},
        {"restore command: null", test_restore_command_null},
        {"restore command keeps previous value", test_restore_command_keeps_previous_value},
        {"restore command rejects garbage", test_restore_command_rejects_garbage},
        {"vibrate setting save keeps the first value", test_vibrate_setting_save_keeps_the_first_value},
        {"heal restores vibrate setting alone", test_heal_restores_vibrate_setting_alone},
        {"heartbeat reports rumble", test_heartbeat_reports_rumble},
        {"config rumble off destroys sink", test_config_rumble_off_destroys_sink},
        {"usb state roundtrip", test_usb_state_roundtrip},
        {"motor out plays and stops by duration", test_motor_out_plays_and_stops_by_duration},
        {"motor out rejects non-rumble", test_motor_out_rejects_non_rumble},
        {"sdl map south is btn_south", test_sdl_map_south_is_btn_south},
        {"sdl map dpad to hat", test_sdl_map_dpad_to_hat},
        {"sdl map trigger range", test_sdl_map_trigger_range},
        {"sdl map face buttons match the odin", test_sdl_map_face_buttons_match_the_odin},
        {"sdl pump interval backs off when idle", test_sdl_pump_interval_backs_off_when_idle},
        {"sdl map drops what it does not carry", test_sdl_map_drops_what_it_does_not_carry},
        {"sdl map gamesir ps4 swaps select and capture", test_sdl_map_gamesir_ps4_swaps_select_and_capture},
        {"sdl map display name", test_sdl_map_display_name},
        {"sdl axis ranges cover sticks and triggers", test_sdl_axis_ranges_cover_sticks_and_triggers},
        {"resolve evdev finds sibling hidraw", test_resolve_evdev_finds_sibling_hidraw},
        {"resolve evdev without hidraw fails", test_resolve_evdev_without_hidraw_fails},
        {"resolve usb gives libusb path", test_resolve_usb_gives_libusb_path},
        {"usb numbers roundtrip", test_usb_numbers_roundtrip},
        {"two identical pads resolve by path", two_identical_pads_resolve_by_path},
        {"sdl events reach the target", sdl_events_reach_the_target},
        {"a gamesirs paddle is no finger", a_gamesirs_paddle_is_no_finger},
        {"a gamesirs own channel gives its paddles", a_gamesirs_own_channel_gives_its_paddles},
        {"the gamesir channel is found beside its pad", the_gamesir_channel_is_found_beside_its_pad},
        {"the gamesir channel is found behind a keyboard", the_gamesir_channel_is_found_behind_a_keyboard},
        {"a lost gamesir channel lets its paddles go", a_lost_gamesir_channel_lets_its_paddles_go},
        {"sdl removed ends the run", sdl_removed_ends_the_run},
        {"sdl rumble goes to sdl", sdl_rumble_goes_to_sdl},
        {"scan passes the skip path", scan_passes_the_skip_path},
        {"kill mid sdl usb leaves a record heal uses", kill_mid_sdl_usb_leaves_a_record_heal_uses},
        {"clean sdl stop removes the record", clean_sdl_stop_removes_the_record},
        {"exit stops sdl before the restore", exit_stops_sdl_before_the_restore},
        {"reload keeps the sdl source", reload_keeps_the_sdl_source},
        {"sdl open timeout falls back to kernel", sdl_open_timeout_falls_back_to_kernel},
        {"input driver kernel never starts sdl", input_driver_kernel_never_starts_sdl},
        {"scan format fields", test_scan_format_fields},
        {"scan format scrubs tabs", test_scan_format_scrubs_tabs},
        {"scan gamecube ports are numbered", test_scan_gamecube_ports_are_numbered},
        {"scan skips the firmware and evdev", test_scan_skips_the_firmware_and_evdev},
        {"syspath of hidraw and usb", test_syspath_of_hidraw_and_usb},
        {"heartbeat lists the open pad", heartbeat_lists_the_open_pad},
        {"source arg usb", test_source_arg_usb},
        {"usb source without sdl ends the run", usb_source_without_sdl_ends_the_run},
        {"source arg sdl", test_source_arg_sdl},
        {"sdl stop closes the pipe first", sdl_stop_closes_the_pipe_first},
        {"sdl source hides its twin", sdl_source_hides_its_twin},
        {"exit frees the pad before the restore", test_exit_frees_the_pad_before_the_restore},
        {"pick uniq disagrees returns none", test_pick_uniq_disagrees_returns_none},
        {"config reads triggers", test_config_reads_triggers},
        {"config without triggers keeps defaults", test_config_without_triggers_keeps_defaults},
        {"config invalid trigger falls back", test_config_invalid_trigger_falls_back},
        {"config absent action keeps current", test_config_absent_action_keeps_current},
        {"trigger aliases", test_trigger_aliases},
        {"custom kill trigger fires", test_custom_kill_trigger_fires},
        {"hold fires once until released", test_hold_fires_once_until_released},
        {"back single custom swallows", test_back_single_custom_swallows},
        {"back chord passes the first button", test_back_chord_passes_the_first_button},
        {"back chord first released first", test_back_chord_first_released_first},
        {"back trigger change mid press finishes old press", test_back_trigger_change_mid_press_finishes_old_press},
        {"trigger change forgets the old hold", test_trigger_change_forgets_the_old_hold},
        {"reset combos clears every trigger", test_reset_combos_clears_every_trigger},
        {"chord single button", test_chord_single_button},
        {"chord two buttons wait for every release", test_chord_two_buttons_wait_for_every_release},
        {"chord third button ignored", test_chord_third_button_ignored},
        {"chord rejects triggers and dpad not sticks", test_chord_rejects_triggers_and_dpad_not_sticks},
        {"control parses capture chord", test_control_parses_capture_chord},
        {"a failed start leaves no liveness files", a_failed_start_leaves_no_liveness_files},
        {"two buttons on one target let go with the last", two_buttons_on_one_target_let_go_with_the_last},
        {"both halves of a stick on one button let go", both_halves_of_a_stick_on_one_button_let_go},
        {"a new table releases plain buttons too", a_new_table_releases_plain_buttons_too},
        {"a release of everything forgets the analog presses", a_release_of_everything_forgets_the_analog_presses},
        {"a resting stick does not undo the dpad driving its axis", a_resting_stick_does_not_undo_the_dpad_driving_its_axis},
        {"the kill combo spares the home app", the_kill_combo_spares_the_home_app},
        {"motor out waits for the effects delay", motor_out_waits_for_the_effects_delay},
        {"a stick held at the start does not rest there", a_stick_held_at_the_start_does_not_rest_there},
        {"control keeps every command in order", control_keeps_every_command_in_order},
        {"control survives a long backlog", control_survives_a_long_backlog},
        {"a capture lets go of what the target holds", a_capture_lets_go_of_what_the_target_holds},
        {"dropped events are caught up", dropped_events_are_caught_up},
        {"a node is recorded before it is hidden", a_node_is_recorded_before_it_is_hidden},
        {"a node that cannot be recorded is not hidden", a_node_that_cannot_be_recorded_is_not_hidden},
        {"a command keeps none of the daemons files", a_command_keeps_none_of_the_daemons_files},
        {"the heartbeat tells opening from running", the_heartbeat_tells_opening_from_running},
        {"battery of the pads own hid device", battery_of_the_pads_own_hid_device},
        {"battery is clamped and full counts as charging", battery_is_clamped_and_full_counts_as_charging},
        {"battery of a twin is found by uniq", battery_of_a_twin_is_found_by_uniq},
        {"battery of a twin with no uniq is the pads before it", battery_of_a_twin_with_no_uniq_is_the_pads_before_it},
        {"battery is never the consoles", battery_is_never_the_consoles},
        {"battery not reported yet is unknown", battery_not_reported_yet_is_unknown},
        {"battery is read again soon when it matters", battery_is_read_again_soon_when_it_matters},
        {"heartbeat carries the battery", heartbeat_carries_the_battery},
        {"a finger moves the pointer without a jump", a_finger_moves_the_pointer_without_a_jump},
        {"the rest of the pad keeps playing", the_rest_of_the_pad_keeps_playing},
        {"a node put back for a pad that just left does not stay", a_node_put_back_for_a_pad_that_just_left_does_not_stay},
        {"two fingers scroll", two_fingers_scroll},
        {"the touchpad press is a left click", the_touchpad_press_is_a_left_click},
        {"the option off ignores the touchpad", the_option_off_ignores_the_touchpad},
        {"a pad without a touchpad gets no pointer", a_pad_without_a_touchpad_gets_no_pointer},
        {"one pointer serves the touchpad and mouse mode", one_pointer_serves_the_touchpad_and_mouse_mode},
        {"the pointer leaves after its release is read", the_pointer_leaves_after_its_release_is_read},
        {"turning the option off lets go of the click", turning_the_option_off_lets_go_of_the_click},
        {"a click held two ways ends with the last", a_click_held_two_ways_ends_with_the_last},
        {"the end of the run lets go of the click", the_end_of_the_run_lets_go_of_the_click},
        {"the config carries the touchpad option", the_config_carries_the_touchpad_option},
        {"extra buttons have codes of their own", extra_buttons_have_codes_of_their_own},
        {"the heartbeat line names the pads extras", the_heartbeat_line_names_the_pads_extras},
        {"heartbeat carries the extras of an sdl pad", heartbeat_carries_the_extras_of_an_sdl_pad},
        {"an unassigned extra never reaches the game", an_unassigned_extra_never_reaches_the_game},
        {"an extra shares its target with the real button", an_extra_shares_its_target_with_the_real_button},
        {"a row to nowhere silences its button", a_row_to_nowhere_silences_its_button},
        {"an extra works in a combo", an_extra_works_in_a_combo},
        {"the config carries shortcuts", the_config_carries_shortcuts},
        {"a shortcut runs once and the game sees nothing", a_shortcut_runs_once_and_the_game_sees_nothing},
        {"a shortcut dropped mid press still swallows its release", a_shortcut_dropped_mid_press_still_swallows_its_release},
        {"close app needs three seconds", close_app_needs_three_seconds},
        {"the mouse shortcut turns the mode on and off", the_mouse_shortcut_turns_the_mode_on_and_off},
        {"both ways into mouse mode scroll", both_ways_into_mouse_mode_scroll},
        {"a capture forgets a shortcut held into it", a_capture_forgets_a_shortcut_held_into_it},
        {"the open menu takes the controller", the_open_menu_takes_the_controller},
        {"what opened the menu closes it", what_opened_the_menu_closes_it},
        {"the touchpad becoming the mouse lets go of its click", the_touchpad_becoming_the_mouse_lets_go_of_its_click},
        {"closing the menu tells the game where the sticks are", closing_the_menu_tells_the_game_where_the_sticks_are},
        {"a button pressed in the menu stays out of the game", a_button_pressed_in_the_menu_stays_out_of_the_game},
        {"a click held across the menu is let go", a_click_held_across_the_menu_is_let_go},
        {"a capture lets go of the pointers clicks", a_capture_lets_go_of_the_pointers_clicks},
        {"lost events leave no click down", lost_events_leave_no_click_down},
        {"lost events forget where the sticks were", lost_events_forget_where_the_sticks_were},
        {"the widest ranges do not overflow", the_widest_ranges_do_not_overflow},
        {"a menu no app answers is over sooner", a_menu_no_app_answers_is_over_sooner},
        {"the menu combo is off until asked for", the_menu_combo_is_off_until_asked_for},
        {"the menu combo leaves the shade alone in mouse mode", the_menu_combo_leaves_the_shade_alone_in_mouse_mode},
        {"the menu combo opens without the game hearing it", the_menu_combo_opens_without_the_game_hearing_it},
        {"a short menu combo reaches the game as a tap", a_short_menu_combo_reaches_the_game_as_a_tap},
        {"quick taps of the menu combo all count", quick_taps_of_the_menu_combo_all_count},
        {"a button is held back only for the menu combo", a_button_is_held_back_only_for_the_menu_combo},
        {"a table changed mid tap leaves nothing held", a_table_changed_mid_tap_leaves_nothing_held},
        {"a short menu combo still opens the shade in mouse mode", a_short_menu_combo_still_opens_the_shade_in_mouse_mode},
        {"a menu nobody shows gives the controller back", a_menu_nobody_shows_gives_the_controller_back},
        {"nothing else fires under the menu", nothing_else_fires_under_the_menu},
        {"the menu reads the buttons as they were when it opened", the_menu_reads_the_buttons_as_they_were_when_it_opened},
        {"a capture closes the menu", a_capture_closes_the_menu},
    };
    size_t count = sizeof(tests) / sizeof(tests[0]);
    for (size_t i = 0; i < count; i++) {
        int before = failures;
        tests[i].run();
        printf("%s %s\n", failures == before ? "ok  " : "FAIL", tests[i].name);
    }
    printf("%zu tests, %d failed checks\n", count, failures);
    return failures == 0 ? 0 : 1;
}
