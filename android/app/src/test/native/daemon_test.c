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
#include "../../main/native/mouse.c"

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
