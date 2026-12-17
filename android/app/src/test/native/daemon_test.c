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
#include "../../main/native/capture.c"
#include "../../main/native/config.c"
#include "../../main/native/evdev.c"
#include "../../main/native/hide_nodes.c"
#include "../../main/native/mapping.c"
#include "../../main/native/motor_out.c"
#include "../../main/native/mouse.c"
#include "../../main/native/pad_out.c"
#include "../../main/native/rumble_sink.c"
#include "../../main/native/sdl_map.c"
#include "../../main/native/sdl_resolve.c"
#include "../../main/native/sdl_scan.c"
#include "../../main/native/vibrate_setting.c"
#include "../../main/native/xinput_usb.c"
#include "../../main/native/x360.c"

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
    update_combo_tracking(s, &ev);
    handle_kill_combo_event(s, &ev);
}

// A fresh state whose target writes land in a pipe the test can read back.
static int target_read_fd = -1;
static void fresh_state(struct mirror_state *s) {
    memset(s, 0, sizeof(*s));
    mouse_init(&s->mouse);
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
    s.combo_pressed_at_ms -= COMBO_HOLD_KILL_APP_MS + 1;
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
    struct config next = {.combo_hold_kill_app = 1, .generation = 1};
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
    s.combo_pressed_at_ms = now_ms() - COMBO_HOLD_KILL_APP_MS - 1;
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

    struct config next = {.home_as_back = 1, .generation = 2, .binding_count = 1};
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

    struct config next = {.generation = 2, .binding_count = 0};
    apply_config(&s, &next);

    struct input_event out[4];
    int n = read_target(out, 4);
    CHECK(n == 2);
    CHECK(out[0].type == EV_KEY && out[0].code == BTN_TR && out[0].value == 0);
    CHECK(s.key_down[BTN_TR] == 0);
    CHECK(s.mapping.count == 0);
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
     mapping_apply(&table, src, tgt, &in, out, MAX_MAPPED_EVENTS, &bound))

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
     mapping_apply(&table, src, tgt, &in, out, MAX_MAPPED_EVENTS, &bound))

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

static void control_parses_monitor_commands(void) {
    int fds[2];
    CHECK(pipe(fds) == 0);
    fcntl(fds[0], F_SETFL, O_NONBLOCK);
    (void)!write(fds[1], "monitor on\n", 11);
    CHECK(drain_control(fds[0]) == CONTROL_MONITOR_ON);
    (void)!write(fds[1], "monitor off\n", 12);
    CHECK(drain_control(fds[0]) == CONTROL_MONITOR_OFF);
    close(fds[0]);
    close(fds[1]);
}

static int home(struct mirror_state *s, int value) {
    struct input_event ev;
    memset(&ev, 0, sizeof(ev));
    ev.type = EV_KEY;
    ev.code = BTN_MODE;
    ev.value = value;
    return handle_home_as_back(s, &ev);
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
    s.home_pressed_at_ms -= HOME_AS_BACK_MAX_PRESS_MS + 1;
    CHECK(home(&s, 2) == 1);  // autorepeat while held is swallowed too
    CHECK(home(&s, 0) == 1);
    CHECK(commands_run == 0);
    CHECK(s.home_swallowed == 0);

    // The next tap is a fresh press, not tainted by the hold before it.
    CHECK(home(&s, 1) == 1);
    CHECK(home(&s, 0) == 1);
    CHECK(commands_run == 1);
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

// ---- XInput over usbfs ------------------------------------------------------------------------

static void test_xinput_class_match(void) {
    CHECK(xinput_iface_matches(0xff, 0x5d, 0x01) == 1);
    CHECK(xinput_iface_matches(0xff, 0x5d, 0x03) == 0);  // the 360's headset/security interface
    CHECK(xinput_iface_matches(0xff, 0x47, 0xd0) == 0);  // Xbox One: a different protocol
    CHECK(xinput_iface_matches(0x03, 0x00, 0x00) == 0);  // HID
}

static void test_xinput_table_has_8bitdo_2c(void) {
    const struct xinput_id *id = xinput_lookup(0x2dc8, 0x310a);
    CHECK(id != NULL);
    if (id != NULL) CHECK(strstr(id->name, "8BitDo Ultimate 2C") != NULL);
    CHECK(xinput_lookup(0x045e, 0x028e) != NULL);
    CHECK(xinput_lookup(0x054c, 0x09cc) == NULL);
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

static void test_xinput_scan_parses_sysfs(void) {
    char root[] = "/tmp/xinput_sysfsXXXXXX";
    CHECK(mkdtemp(root) != NULL);
    make_dir(root, "bus");
    make_dir(root, "bus/usb");
    make_dir(root, "bus/usb/devices");
    make_dir(root, "bus/usb/drivers");
    make_dir(root, "bus/usb/drivers/xpad");
    // The knock-off 360 dongle, held by xpad.
    make_dir(root, "bus/usb/devices/1-1.2.1");
    put(root, "bus/usb/devices/1-1.2.1/busnum", "1\n");
    put(root, "bus/usb/devices/1-1.2.1/devnum", "7\n");
    put(root, "bus/usb/devices/1-1.2.1/idVendor", "045e\n");
    put(root, "bus/usb/devices/1-1.2.1/idProduct", "028e\n");
    put(root, "bus/usb/devices/1-1.2.1/product", "Controller\n");
    make_dir(root, "bus/usb/devices/1-1.2.1:1.0");
    put(root, "bus/usb/devices/1-1.2.1:1.0/bInterfaceClass", "ff\n");
    put(root, "bus/usb/devices/1-1.2.1:1.0/bInterfaceSubClass", "5d\n");
    put(root, "bus/usb/devices/1-1.2.1:1.0/bInterfaceProtocol", "01\n");
    put(root, "bus/usb/devices/1-1.2.1:1.0/bInterfaceNumber", "00\n");
    make_dir(root, "bus/usb/devices/1-1.2.1:1.0/ep_81");
    put(root, "bus/usb/devices/1-1.2.1:1.0/ep_81/bEndpointAddress", "81\n");
    put(root, "bus/usb/devices/1-1.2.1:1.0/ep_81/bmAttributes", "03\n");
    put(root, "bus/usb/devices/1-1.2.1:1.0/ep_81/wMaxPacketSize", "0020\n");
    make_dir(root, "bus/usb/devices/1-1.2.1:1.0/ep_02");
    put(root, "bus/usb/devices/1-1.2.1:1.0/ep_02/bEndpointAddress", "02\n");
    put(root, "bus/usb/devices/1-1.2.1:1.0/ep_02/bmAttributes", "03\n");
    put(root, "bus/usb/devices/1-1.2.1:1.0/ep_02/wMaxPacketSize", "0020\n");
    char link[512], target[512];
    snprintf(link, sizeof(link), "%s/bus/usb/devices/1-1.2.1:1.0/driver", root);
    snprintf(target, sizeof(target), "%s/bus/usb/drivers/xpad", root);
    CHECK(symlink(target, link) == 0);
    // Its headset interface: vendor class too, but not the pad.
    make_dir(root, "bus/usb/devices/1-1.2.1:1.1");
    put(root, "bus/usb/devices/1-1.2.1:1.1/bInterfaceClass", "ff\n");
    put(root, "bus/usb/devices/1-1.2.1:1.1/bInterfaceSubClass", "5d\n");
    put(root, "bus/usb/devices/1-1.2.1:1.1/bInterfaceProtocol", "03\n");
    put(root, "bus/usb/devices/1-1.2.1:1.1/bInterfaceNumber", "01\n");
    // A HID pad elsewhere.
    make_dir(root, "bus/usb/devices/1-1.3");
    make_dir(root, "bus/usb/devices/1-1.3:1.0");
    put(root, "bus/usb/devices/1-1.3:1.0/bInterfaceClass", "03\n");
    put(root, "bus/usb/devices/1-1.3:1.0/bInterfaceSubClass", "00\n");
    put(root, "bus/usb/devices/1-1.3:1.0/bInterfaceProtocol", "00\n");
    put(root, "bus/usb/devices/1-1.3:1.0/bInterfaceNumber", "00\n");

    struct xinput_usb_dev found[4];
    int count = xinput_usb_scan(root, found, 4);
    CHECK(count == 1);
    if (count == 1) {
        CHECK(found[0].bus == 1);
        CHECK(found[0].dev == 7);
        CHECK(found[0].iface == 0);
        CHECK(found[0].ep_in == 0x81);
        CHECK(found[0].ep_out == 0x02);
        CHECK(found[0].ep_in_size == 32);
        CHECK(found[0].driver_bound == 1);
        CHECK(found[0].vendor == 0x045e && found[0].product == 0x028e);
        CHECK(strcmp(found[0].port, "1-1.2.1") == 0);
        CHECK(strcmp(found[0].name, "Microsoft X-Box 360 pad") == 0);
    }
}

static void test_usb_state_roundtrip(void) {
    char path[64];
    temp_path(path, sizeof(path), "usb_state");
    struct xinput_usb_dev d;
    memset(&d, 0, sizeof(d));
    d.bus = 1;
    d.dev = 12;
    d.iface = 0;
    CHECK(usb_state_write(path, &d) == 0);
    int bus = -1, dev = -1, iface = -1;
    CHECK(usb_state_read(path, &bus, &dev, &iface) == 0);
    CHECK(bus == 1 && dev == 12 && iface == 0);
    write_text(path, "1 12\n");
    CHECK(usb_state_read(path, &bus, &dev, &iface) != 0);
    write_text(path, "1 999 0\n");
    CHECK(usb_state_read(path, &bus, &dev, &iface) != 0);  // no such usbfs node name
    unlink(path);
    CHECK(usb_state_read(path, &bus, &dev, &iface) != 0);
}

// ---- Xbox 360 reports -------------------------------------------------------------------------

static void x360_report(unsigned char *r) {
    memset(r, 0, 20);
    r[0] = 0x00;
    r[1] = 0x14;
}

static int find_event(const struct input_event *ev, int count, unsigned short type, unsigned short code, int value) {
    for (int i = 0; i < count; i++) {
        if (ev[i].type == type && ev[i].code == code && ev[i].value == value) return 1;
    }
    return 0;
}

static void test_x360_a_button(void) {
    struct x360_state prev, next;
    x360_state_init(&prev);
    unsigned char r[20];
    x360_report(r);
    r[3] = 0x10;
    struct input_event out[32];
    int n = x360_parse(r, 20, &prev, out, 32, &next);
    CHECK(n == 2);
    CHECK(out[0].type == EV_KEY && out[0].code == BTN_SOUTH && out[0].value == 1);
    CHECK(out[n - 1].type == EV_SYN && out[n - 1].code == SYN_REPORT);
    prev = next;
    CHECK(x360_parse(r, 20, &prev, out, 32, &next) == 0);  // nothing changed: nothing, not even SYN
    prev = next;
    r[3] = 0x00;
    n = x360_parse(r, 20, &prev, out, 32, &next);
    CHECK(n == 2 && find_event(out, n, EV_KEY, BTN_SOUTH, 0));
}

static void test_x360_buttons_follow_xpad(void) {
    struct x360_state prev, next;
    x360_state_init(&prev);
    unsigned char r[20];
    x360_report(r);
    r[2] = 0x10 | 0x20 | 0x40 | 0x80;              // start, back, L3, R3
    r[3] = 0x01 | 0x02 | 0x04 | 0x20 | 0x40 | 0x80; // LB, RB, guide, B, X, Y
    struct input_event out[32];
    int n = x360_parse(r, 20, &prev, out, 32, &next);
    CHECK(find_event(out, n, EV_KEY, BTN_START, 1));
    CHECK(find_event(out, n, EV_KEY, BTN_SELECT, 1));
    CHECK(find_event(out, n, EV_KEY, BTN_THUMBL, 1));
    CHECK(find_event(out, n, EV_KEY, BTN_THUMBR, 1));
    CHECK(find_event(out, n, EV_KEY, BTN_TL, 1));
    CHECK(find_event(out, n, EV_KEY, BTN_TR, 1));
    CHECK(find_event(out, n, EV_KEY, BTN_MODE, 1));
    CHECK(find_event(out, n, EV_KEY, BTN_EAST, 1));
    CHECK(find_event(out, n, EV_KEY, BTN_NORTH, 1));  // xpad: X is BTN_X, an alias of BTN_NORTH
    CHECK(find_event(out, n, EV_KEY, BTN_WEST, 1));
    CHECK(!find_event(out, n, EV_KEY, BTN_SOUTH, 1));
}

static void test_x360_dpad_to_hat(void) {
    struct x360_state prev, next;
    x360_state_init(&prev);
    unsigned char r[20];
    x360_report(r);
    r[2] = 0x08 | 0x01;  // right + up
    struct input_event out[32];
    int n = x360_parse(r, 20, &prev, out, 32, &next);
    CHECK(find_event(out, n, EV_ABS, ABS_HAT0X, 1));
    CHECK(find_event(out, n, EV_ABS, ABS_HAT0Y, -1));
    prev = next;
    r[2] = 0x04 | 0x02;  // left + down
    n = x360_parse(r, 20, &prev, out, 32, &next);
    CHECK(find_event(out, n, EV_ABS, ABS_HAT0X, -1));
    CHECK(find_event(out, n, EV_ABS, ABS_HAT0Y, 1));
}

static void test_x360_left_stick(void) {
    struct x360_state prev, next;
    x360_state_init(&prev);
    unsigned char r[20];
    x360_report(r);
    r[6] = 0xff; r[7] = 0x7f;   // X = 32767
    r[8] = 0x00; r[9] = 0x80;   // Y = -32768 -> inverted to 32767
    r[10] = 0x00; r[11] = 0x80; // RX = -32768
    r[12] = 0xff; r[13] = 0x7f; // RY = 32767 -> inverted to -32768
    struct input_event out[32];
    int n = x360_parse(r, 20, &prev, out, 32, &next);
    CHECK(find_event(out, n, EV_ABS, ABS_X, 32767));
    CHECK(find_event(out, n, EV_ABS, ABS_Y, 32767));
    CHECK(find_event(out, n, EV_ABS, ABS_RX, -32768));
    CHECK(find_event(out, n, EV_ABS, ABS_RY, -32768));
}

static void test_x360_triggers(void) {
    struct x360_state prev, next;
    x360_state_init(&prev);
    unsigned char r[20];
    x360_report(r);
    r[4] = 255;
    r[5] = 17;
    struct input_event out[32];
    int n = x360_parse(r, 20, &prev, out, 32, &next);
    CHECK(find_event(out, n, EV_ABS, ABS_Z, 255));
    CHECK(find_event(out, n, EV_ABS, ABS_RZ, 17));
    struct axis_range axes[ABS_CNT];
    memset(axes, 0, sizeof(axes));
    x360_axis_ranges(axes);
    CHECK(axes[ABS_Z].present && axes[ABS_Z].minimum == 0 && axes[ABS_Z].maximum == 255 && axes[ABS_Z].rest == 0);
    CHECK(axes[ABS_X].minimum == -32768 && axes[ABS_X].maximum == 32767 && axes[ABS_X].rest == 0);
    CHECK(axes[ABS_HAT0X].minimum == -1 && axes[ABS_HAT0X].maximum == 1);
    CHECK(!axes[ABS_GAS].present);
}

static void test_x360_ignores_non_input_reports(void) {
    struct x360_state prev, next;
    x360_state_init(&prev);
    struct input_event out[32];
    unsigned char status[3] = { 0x08, 0x03, 0x00 };   // connection status
    unsigned char led[3] = { 0x01, 0x03, 0x0e };      // LED state
    unsigned char rumble[3] = { 0x03, 0x03, 0x00 };   // rumble status
    unsigned char shortr[10] = { 0x00, 0x14, 0x00, 0x10 };
    CHECK(x360_parse(status, 3, &prev, out, 32, &next) == 0);
    CHECK(x360_parse(led, 3, &prev, out, 32, &next) == 0);
    CHECK(x360_parse(rumble, 3, &prev, out, 32, &next) == 0);
    CHECK(x360_parse(shortr, 10, &prev, out, 32, &next) == 0);
    CHECK(memcmp(&prev, &next, sizeof(prev)) == 0);
    // A long report that is not an input report either.
    unsigned char other[20];
    memset(other, 0xff, sizeof(other));
    other[0] = 0x08;
    CHECK(x360_parse(other, 20, &prev, out, 32, &next) == 0);
    CHECK(memcmp(&prev, &next, sizeof(prev)) == 0);
}

static void test_x360_rumble_packet(void) {
    unsigned char p[8];
    CHECK(x360_rumble_packet(0xff00, 0x8000, p) == 8);
    unsigned char expected[8] = { 0x00, 0x08, 0x00, 0xff, 0x80, 0x00, 0x00, 0x00 };
    CHECK(memcmp(p, expected, 8) == 0);
}

// The usbfs-backed pad output: packets go out on play, and the stop is scheduled by duration.
static unsigned char sent_packets[8][8];
static int sent_count = 0;
static int fake_send(int fd, unsigned char ep, const unsigned char *data, int length) {
    (void)fd; (void)ep;
    if (sent_count < 8 && length == 8) memcpy(sent_packets[sent_count], data, 8);
    sent_count++;
    return 0;
}

static void test_x360_out_plays_and_stops_by_duration(void) {
    struct pad_out o;
    sent_count = 0;
    CHECK(x360_out_open(&o, -1, 0x02, fake_send) == 0);
    struct ff_effect e = rumble_effect(-1, 0xff00, 200);
    e.u.rumble.weak_magnitude = 0x4000;
    int id = pad_out_upload(&o, &e, -1);
    CHECK(id >= 0);
    CHECK(pad_out_play(&o, id, 1) == 0);
    CHECK(sent_count == 1 && sent_packets[0][3] == 0xff && sent_packets[0][4] == 0x40);
    long long due = x360_out_due(&o);
    CHECK(due > 0);
    x360_out_tick(&o, due - 1);
    CHECK(sent_count == 1);
    x360_out_tick(&o, due);
    CHECK(sent_count == 2 && sent_packets[1][3] == 0 && sent_packets[1][4] == 0);
    CHECK(x360_out_due(&o) == 0);
    // An explicit stop, and an effect type a 360 cannot play.
    CHECK(pad_out_play(&o, id, 1) == 0);
    CHECK(pad_out_play(&o, id, 0) == 0);
    CHECK(sent_count == 4 && sent_packets[3][3] == 0);
    struct ff_effect periodic;
    memset(&periodic, 0, sizeof(periodic));
    periodic.type = FF_PERIODIC;
    periodic.id = -1;
    CHECK(pad_out_upload(&o, &periodic, -1) < 0);
    CHECK(pad_out_erase(&o, id) == 0);
    CHECK(pad_out_play(&o, id, 1) < 0);
    pad_out_close(&o);
}

// The timed motor output any rumble-by-magnitude device sits on (a 360 over usbfs, SDL).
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

static void test_sdl_map_drops_touchpad(void) {
    struct sdl_map_state st;
    sdl_map_init(&st);
    struct input_event out[4];
    CHECK(sdl_map_button(&st, 20, 1, out, 4) == 0);  // TOUCHPAD
    CHECK(sdl_map_button(&st, 16, 1, out, 4) == 0);  // RIGHT_PADDLE1
    CHECK(sdl_map_axis(9, 5, out, 4) == 0);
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
static int fake_sdl_start(const char *path, int index, int timeout_ms, struct sdl_info *info) {
    (void)index; (void)timeout_ms;
    fake_sdl_starts++;
    snprintf(fake_sdl_path, sizeof(fake_sdl_path), "%s", path);
    if (fake_sdl_fail) {
        return -1;
    }
    int fds[2];
    if (pipe(fds) != 0) {
        return -1;
    }
    fake_sdl_write_fd = fds[1];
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
    note_exit_step("sdl stop");
}
static int fake_sdl_scan(int settle_ms, sdl_scan_emit emit, void *ctx) {
    (void)settle_ms; (void)emit; (void)ctx;
    return 0;
}
static const struct sdl_ops fake_sdl_ops = {fake_sdl_start, fake_sdl_rumble, fake_sdl_stop, fake_sdl_scan};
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
    struct config next = {.generation = 7, .binding_count = 1};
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

// ---- a usbfs source in the mirror loop ----------------------------------------------------------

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
}

// Stand-ins for the usbfs URB calls: a queue of completed reads, then EAGAIN or a dead device.
static struct mirror_state *urb_owner = NULL;
static unsigned char queued_reports[4][20];
static int queued_lengths[4];
static int queued_count = 0, queued_next = 0;
static int reap_errno_when_empty = EAGAIN;
static int urb_status = 0;
static int submits = 0;
static int fake_reap(int fd, struct usbdevfs_urb **urb) {
    (void)fd;
    if (queued_next >= queued_count) {
        errno = reap_errno_when_empty;
        return -1;
    }
    memcpy(urb_owner->urb_buffer, queued_reports[queued_next], (size_t)queued_lengths[queued_next]);
    urb_owner->urb.actual_length = queued_lengths[queued_next];
    urb_owner->urb.status = urb_status;
    queued_next++;
    *urb = &urb_owner->urb;
    return 0;
}
static int fake_submit(int fd, struct usbdevfs_urb *urb) {
    (void)fd; (void)urb;
    submits++;
    return 0;
}
static void fake_usb(struct mirror_state *s) {
    urb_owner = s;
    usb_reap = fake_reap;
    usb_submit = fake_submit;
    queued_count = queued_next = 0;
    reap_errno_when_empty = EAGAIN;
    urb_status = 0;
    submits = 0;
    s->usb_source = 1;
    s->source_fd = -1;
    x360_state_init(&s->x360);
    x360_axis_ranges(s->source_axes);
}
static void queue_report(unsigned char byte2, unsigned char byte3) {
    unsigned char *r = queued_reports[queued_count];
    memset(r, 0, 20);
    r[1] = 0x14;
    r[2] = byte2;
    r[3] = byte3;
    queued_lengths[queued_count++] = 20;
}

static void test_usb_events_reach_combos(void) {
    struct mirror_state s;
    fresh_state(&s);
    fake_usb(&s);
    s.combo_hold_kill_app = 1;
    commands_run = 0;

    queue_report(0x10 | 0x20, 0x00);  // Start + Back (Select) held
    CHECK(usb_service(&s) == 0);
    CHECK(submits == 1);  // the read is put back in flight
    CHECK(s.select_pressed && s.start_pressed);
    struct input_event got[16];
    int n = read_target(got, 16);
    CHECK(find_event(got, n, EV_KEY, BTN_START, 1));
    CHECK(find_event(got, n, EV_KEY, BTN_SELECT, 1));

    maybe_fire_kill_combo(&s);
    CHECK(commands_run == 0);
    s.combo_pressed_at_ms -= COMBO_HOLD_KILL_APP_MS + 1;
    maybe_fire_kill_combo(&s);
    CHECK(commands_run == 1);
}

static void test_usb_unplug_ends_run(void) {
    struct mirror_state s;
    fresh_state(&s);
    fake_usb(&s);
    reap_errno_when_empty = ENODEV;
    CHECK(usb_service(&s) != 0);

    fresh_state(&s);
    fake_usb(&s);
    queue_report(0, 0);
    urb_status = -ENODEV;  // the read itself completed with the device gone
    CHECK(usb_service(&s) != 0);

    // A stalled or timed-out read is not the end: it is put back.
    fresh_state(&s);
    fake_usb(&s);
    queue_report(0, 0);
    urb_status = -EPIPE;
    CHECK(usb_service(&s) == 0);
    CHECK(submits == 1);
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
        {"a reload with the same table keeps a held trigger", a_reload_with_the_same_table_keeps_a_held_trigger},
        {"a new table releases what the old one held", a_new_table_releases_what_the_old_one_held},
        {"the pointer tracks sticks while it is down", the_pointer_tracks_sticks_while_it_is_down},
        {"exit removes only its own files", exit_removes_only_its_own_files},
        {"heal restores only evdev nodes", heal_restores_only_evdev_nodes},
        {"unbound axes are rescaled to the target", unbound_axes_are_rescaled_to_the_target},
        {"a kernel-layout pad is bridged to a HID target", a_kernel_layout_pad_is_bridged_to_a_hid_target},
        {"a stick sampled at its limit rests in the middle", a_stick_sampled_at_its_limit_rests_in_the_middle},
        {"monitor echoes forwarded events", monitor_echoes_forwarded_events},
        {"monitor expires and yields to capture", monitor_expires_and_yields_to_capture},
        {"control parses monitor commands", control_parses_monitor_commands},
        {"a short home press sends back", a_short_home_press_sends_back},
        {"a long home hold sends nothing", a_long_home_hold_sends_nothing},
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
        {"xinput class match", test_xinput_class_match},
        {"xinput table has 8bitdo 2c", test_xinput_table_has_8bitdo_2c},
        {"xinput scan parses sysfs", test_xinput_scan_parses_sysfs},
        {"usb state roundtrip", test_usb_state_roundtrip},
        {"x360 a button", test_x360_a_button},
        {"x360 buttons follow xpad", test_x360_buttons_follow_xpad},
        {"x360 dpad to hat", test_x360_dpad_to_hat},
        {"x360 left stick", test_x360_left_stick},
        {"x360 triggers", test_x360_triggers},
        {"x360 ignores non-input reports", test_x360_ignores_non_input_reports},
        {"x360 rumble packet", test_x360_rumble_packet},
        {"x360 out plays and stops by duration", test_x360_out_plays_and_stops_by_duration},
        {"motor out plays and stops by duration", test_motor_out_plays_and_stops_by_duration},
        {"motor out rejects non-rumble", test_motor_out_rejects_non_rumble},
        {"sdl map south is btn_south", test_sdl_map_south_is_btn_south},
        {"sdl map dpad to hat", test_sdl_map_dpad_to_hat},
        {"sdl map trigger range", test_sdl_map_trigger_range},
        {"sdl map drops touchpad", test_sdl_map_drops_touchpad},
        {"sdl axis ranges cover sticks and triggers", test_sdl_axis_ranges_cover_sticks_and_triggers},
        {"resolve evdev finds sibling hidraw", test_resolve_evdev_finds_sibling_hidraw},
        {"resolve evdev without hidraw fails", test_resolve_evdev_without_hidraw_fails},
        {"resolve usb gives libusb path", test_resolve_usb_gives_libusb_path},
        {"usb numbers roundtrip", test_usb_numbers_roundtrip},
        {"two identical pads resolve by path", two_identical_pads_resolve_by_path},
        {"sdl events reach the target", sdl_events_reach_the_target},
        {"sdl removed ends the run", sdl_removed_ends_the_run},
        {"sdl rumble goes to sdl", sdl_rumble_goes_to_sdl},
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
        {"usb events reach combos", test_usb_events_reach_combos},
        {"usb unplug ends run", test_usb_unplug_ends_run},
        {"exit frees the pad before the restore", test_exit_frees_the_pad_before_the_restore},
        {"pick uniq disagrees returns none", test_pick_uniq_disagrees_returns_none},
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
