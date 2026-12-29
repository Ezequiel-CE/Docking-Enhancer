#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <linux/input.h>
#include <signal.h>
#include <paths.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/file.h>
#include <sys/ioctl.h>
#include <sys/poll.h>
#include <sys/stat.h>
#include <sys/sysmacros.h>
#include <sys/types.h>
#include <unistd.h>

#include "battery.h"
#include "capture.h"
#include "combos.h"
#include "config.h"
#include "evdev.h"
#include "hide_nodes.h"
#include "mapping.h"
#include "gamesir.h"
#include "motor_out.h"
#include "mouse.h"
#include "pad_out.h"
#include "quick_menu.h"
#include "rumble_sink.h"
#include "sdl_map.h"
#include "sdl_resolve.h"
#include "sdl_scan.h"
#include "sdl_source.h"
#include "vibrate_setting.h"
#include "usb_state.h"

static volatile sig_atomic_t keep_running = 1;
static const long long COMBO_HOLD_KILL_APP_MS = 3000;
static const long long HEARTBEAT_INTERVAL_MS = 1000;
// Consecutive beats the heartbeat path may stay missing before we conclude this daemon has no owner
// left and shut down. The app deletes that path exactly when it wants us gone (it was uninstalled,
// its data was cleared, or it is abandoning a duplicate launch), so five seconds of absence is
// decisive without being twitchy.
static const int HEARTBEAT_MISSING_LIMIT = 5;

// Events pulled from the source in a single read(). evdev returns whole events only, so one read
// coalesces a frame's worth of axis+button+SYN events instead of one syscall each. 32 is ample —
// a single frame rarely exceeds ~10 events; any overflow is drained by the next loop.
#define EVENT_BATCH_SIZE 32

// Virtual mouse mode (opt-in via --virtual-mouse). Select+R3 held this long toggles the mode; while
// on, the grabbed controller drives a self-created uinput pointer instead of the target node. The
// pointer itself lives in mouse.c; what stays here is the combo that summons it and the shell
// command it occasionally asks for.
static const long long MOUSE_TOGGLE_HOLD_MS = 500;

// The quick menu's combo is held as long.
static const long long MENU_HOLD_MS = 500;
// How long a button held back for the menu's combo then stays down in the game, when the combo was let
// go of too soon. A game that reads the pad once a frame misses a press shorter than one.
static const long long MENU_TAP_MS = 50;

// Home-as-Back sends Back only for a press shorter than this. Holding Home is how many pads power
// off (8BitDo ~3 s), and that hold ends in a release, either the user letting go or the one the
// kernel synthesises as the pad drops off. A tap is well under half a second, so this leaves room
// for a slow tap while staying far below any power-off hold.
static const long long HOME_AS_BACK_MAX_PRESS_MS = 700;

/*
 * When the built-in pad is in a Nintendo-layout mode we remap the four face buttons of a mirrored
 * external controller to match: A and B (south/east) are swapped, and X and Y (north/west) are
 * swapped, so the physically-labelled button acts as its label rather than its Xbox-position
 * equivalent. Which target ids mean "Nintendo layout" is handheld data the app owns; it tells us
 * with --nintendo-layout, and an Xbox-layout target passes through untouched.
 */
#ifndef BTN_SOUTH
#define BTN_SOUTH 0x130
#endif
#ifndef BTN_EAST
#define BTN_EAST 0x131
#endif
#ifndef BTN_NORTH
#define BTN_NORTH 0x133
#endif
#ifndef BTN_WEST
#define BTN_WEST 0x134
#endif
#ifndef BTN_THUMBR
#define BTN_THUMBR 0x13e
#endif
#ifndef BTN_TR
#define BTN_TR 0x137
#endif
#ifndef BTN_SELECT
#define BTN_SELECT 0x13a
#endif
#ifndef BTN_START
#define BTN_START 0x13b
#endif
// The vendor a node must carry before hide_node will unlink it. A handheld's firmware republishes
// external pads under its OWN vendor — the one its built-in pad, the mirror target, carries — so the
// target says which vendor marks a firmware twin on this device, with no list of handhelds to keep.
// Zero (the target's id could not be read) lets nothing but the daemon's own source be hidden.
static unsigned short hide_vendor_for_target(int have_target_id, unsigned short target_vendor) {
    return have_target_id ? target_vendor : 0;
}

static unsigned short swap_nintendo_face_button(unsigned short code) {
    switch (code) {
        case BTN_SOUTH:
            return BTN_EAST;
        case BTN_EAST:
            return BTN_SOUTH;
        case BTN_NORTH:
            return BTN_WEST;
        case BTN_WEST:
            return BTN_NORTH;
        default:
            return code;
    }
}

static void handle_signal(int signal_number) {
    (void)signal_number;
    keep_running = 0;
}

/*
 * Run a shell command WITHOUT blocking the mirror loop. A plain system() here would stall input
 * forwarding for the whole duration of the command — `input keyevent` spins up an app_process (JVM)
 * and `dumpsys`/`am` can take hundreds of ms — dropping controller events and, if long enough,
 * starving the heartbeat into a false "dead" state. Forking lets the parent keep polling the source.
 */
static void run_detached(const char *command) {
    pid_t pid = fork();
    if (pid < 0) {
        return;
    }
    if (pid == 0) {
        // Straight into the shell: a copy of the daemon waiting for it would keep the grabbed pad for as
        // long as the command hangs, even with the daemon gone. The shell needs SIGCHLD back to wait.
        signal(SIGCHLD, SIG_DFL);
        execl(_PATH_BSHELL, "sh", "-c", command, (char *)NULL);
        _exit(127);
    }
    // Parent: with SIGCHLD ignored (set in main) the child is auto-reaped; never wait on it.
}

// Where the shell commands go. A pointer only so the host tests can record them instead of forking a
// shell; the daemon itself never changes it.
static void (*run_command)(const char *command) = run_detached;

static void force_stop_foreground_app(void) {
    // The home app is never stopped, whatever it is called: many people use a frontend as theirs.
    // Each dumpsys is read once and reused: the activity dump alone can take a few hundred ms, and
    // the old script ran it twice (and the window dump twice more on the fallback path).
    run_command(
        "act=$(dumpsys activity activities 2>/dev/null); "
        "pkg=$(printf '%s\\n' \"$act\" | sed -n 's/.*ResumedActivity: ActivityRecord{[^ ]* [^ ]* \\([^/ ]*\\)\\/.*/\\1/p' | head -n 1); "
        "task=$(printf '%s\\n' \"$act\" | sed -n 's/.*ResumedActivity: ActivityRecord{.* t\\([0-9][0-9]*\\)}.*/\\1/p' | head -n 1); "
        "if [ -z \"$pkg\" ] || [ -z \"$task\" ]; then win=$(dumpsys window 2>/dev/null); fi; "
        "[ -z \"$pkg\" ] && pkg=$(printf '%s\\n' \"$win\" | sed -n 's/.*mFocusedApp=ActivityRecord{[^ ]* [^ ]* \\([^/ ]*\\)\\/.*/\\1/p' | head -n 1); "
        "[ -z \"$task\" ] && task=$(printf '%s\\n' \"$win\" | sed -n 's/.*mFocusedApp=ActivityRecord{.* t\\([0-9][0-9]*\\)}.*/\\1/p' | head -n 1); "
        "home=$(cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME 2>/dev/null | tail -n 1); "
        "home=${home%%/*}; "
        "case \"$pkg\" in ''|android|\"$home\"|com.odininputmirror|com.android.systemui|com.android.launcher*|*launcher*) ;; *) [ -n \"$task\" ] && cmd activity stack remove \"$task\" 2>/dev/null; am force-stop \"$pkg\" ;; esac"
    );
}

static int write_pid_file(const char *pid_file_path) {
    if (pid_file_path == NULL) {
        return 0;
    }

    FILE *pid_file = fopen(pid_file_path, "w");
    if (pid_file == NULL) {
        fprintf(stderr, "Failed to open pid file %s: %s\n", pid_file_path, strerror(errno));
        return -1;
    }

    fprintf(pid_file, "%ld\n", (long)getpid());
    fclose(pid_file);
    // 644: the app only ever READS these root-owned files back (delete goes through the
    // app-owned parent directory, which needs no write bit on the file itself).
    chmod(pid_file_path, 0644);
    return 0;
}

// Whether the pid file still names this process. A replacement daemon rewrites it with its own pid.
static int pid_file_is_ours(const char *pid_file_path) {
    FILE *pid_file = fopen(pid_file_path, "r");
    if (pid_file == NULL) {
        return 0;
    }
    long recorded = -1;
    int parsed = fscanf(pid_file, "%ld", &recorded);
    fclose(pid_file);
    return parsed == 1 && recorded == (long)getpid();
}

// Whether `path` still names the file open on `fd`. A replacement daemon's heartbeat is a new file
// at the same path, so the inode is what tells the two apart.
static int same_file(int fd, const char *path) {
    struct stat held;
    struct stat named;
    if (fstat(fd, &held) != 0 || stat(path, &named) != 0) {
        return 0;
    }
    return held.st_dev == named.st_dev && held.st_ino == named.st_ino;
}

// Open the heartbeat file once, to be rewritten in place for the life of the run. Keeping the fd
// avoids an open/close pair every second in the mirror loop.
//
// `create` is false for every reopen after the first: the file's absence is how the app orders this
// daemon to stop, so only the opening beat may bring it into existence.
static int open_heartbeat_file(const char *heartbeat_file_path, int create) {
    if (heartbeat_file_path == NULL) {
        return -1;
    }

    int flags = O_WRONLY | O_CLOEXEC | (create ? O_CREAT : 0);
    int fd = open(heartbeat_file_path, flags, 0644);
    if (fd < 0) {
        fprintf(stderr, "Failed to open heartbeat file %s: %s\n", heartbeat_file_path, strerror(errno));
        return -1;
    }
    // Explicit, since umask can strip bits off the O_CREAT mode: the app reads this root-owned file.
    chmod(heartbeat_file_path, 0644);
    return fd;
}

/*
 * Put a stick whose sampled rest sits at one end of its travel back in the middle.
 *
 * The kernel only learns an axis's position from the pad's reports, and a plain HID pad that has not
 * sent one yet (just plugged in, the mirror starting straight away) reads 0 on every axis. On a
 * 0..255 stick that is the far end, not the centre: a binding measuring "how far is this pushed" from
 * there sees the untouched stick at half deflection one way and none of the other, and the mapping
 * wizard sees a stick pushed before anyone touches it. The same goes for a stick held as the mirror
 * starts. A real stick rests near its centre, worn or not, so one found further out than a quarter of
 * the way is reset to mid-travel. Triggers are left alone: resting at the minimum is
 * exactly what they do. Which codes are sticks depends on the layout: Z/RZ are the right stick only
 * on a pad without RX/RY, and its triggers otherwise.
 */
static void settle_stick_rests(struct axis_range *axes) {
    int z_is_stick = !(axes[ABS_RX].present && axes[ABS_RY].present);
    static const unsigned short sticks[] = { ABS_X, ABS_Y, ABS_RX, ABS_RY, ABS_Z, ABS_RZ };
    for (size_t i = 0; i < sizeof(sticks) / sizeof(sticks[0]); i++) {
        unsigned short code = sticks[i];
        if ((code == ABS_Z || code == ABS_RZ) && !z_is_stick) {
            continue;
        }
        struct axis_range *a = &axes[code];
        if (!a->present) {
            continue;
        }
        const long long middle = ((long long)a->minimum + (long long)a->maximum) / 2;
        const long long off = llabs((long long)a->rest - middle);
        if (off * 4 > (long long)a->maximum - middle) {
            a->rest = (int)middle;
        }
    }
}

// Record every absolute axis a device declares, with its travel, so a remapped axis can be rescaled
// between the two controllers. Asked once per device at startup: the source is grabbed straight
// afterwards, and neither device's ranges change while it is connected.
/*
 * The target is the handheld's own pad node, and the kernel keeps the last value written to it: a run
 * that died with a trigger, a stick or the d-pad held leaves the node reading "held", and taken as the
 * rest it stayed held through every reset after. So what the node reads is believed only where it
 * cannot tell: a signed axis (stick, hat) rests at its centre, a trigger at its minimum, and an
 * unsigned axis other than those (a 0..255 stick or trigger) only leaves a value at its far end.
 */
static void settle_target_rest(struct axis_range *axes) {
    for (int code = 0; code < ABS_CNT; code++) {
        struct axis_range *a = &axes[code];
        if (!a->present) {
            continue;
        }
        int at_end = a->rest == a->maximum || a->rest == a->minimum;
        // A trigger rests at its minimum and nowhere else. Whatever a node holds in between is the
        // last value someone wrote, not a rest: believed, a run would put it back there on exit.
        int trigger = (code == ABS_GAS || code == ABS_BRAKE) && a->minimum >= 0;
        if (at_end || trigger || a->minimum < 0) {
            a->rest = a->minimum < 0 ? (int)(((long long)a->minimum + a->maximum) / 2) : a->minimum;
        }
    }
}

static void query_axis_ranges(int fd, struct axis_range *out) {
    unsigned long bits[(ABS_CNT + 8 * sizeof(unsigned long) - 1) / (8 * sizeof(unsigned long))];
    memset(bits, 0, sizeof(bits));
    if (ioctl(fd, EVIOCGBIT(EV_ABS, sizeof(bits)), bits) < 0) {
        return;
    }

    for (int code = 0; code < ABS_CNT; code++) {
        size_t word = (size_t)code / (8 * sizeof(unsigned long));
        unsigned long bit = 1UL << ((size_t)code % (8 * sizeof(unsigned long)));
        if (!(bits[word] & bit)) {
            continue;
        }
        struct input_absinfo info;
        if (ioctl(fd, EVIOCGABS(code), &info) == 0 && info.maximum > info.minimum) {
            out[code].present = 1;
            out[code].minimum = info.minimum;
            out[code].maximum = info.maximum;
            // Where the axis sits untouched, asked for rather than assumed: a stick rests mid-travel
            // and a trigger at its minimum, and a binding that pushes an axis one way has to know
            // which end it is pushing from. Clamped because a stick held at this instant would
            // otherwise be recorded as its own resting place.
            int resting = info.value;
            if (resting < info.minimum) resting = info.minimum;
            if (resting > info.maximum) resting = info.maximum;
            out[code].rest = resting;
        }
    }
    settle_stick_rests(out);
}

// What the heartbeat says about rumble: routed to the pad, impossible with this pad, or turned off.
enum rumble_state { RUMBLE_OFF = 0, RUMBLE_NO_FF, RUMBLE_OK };

static const char *rumble_state_name(enum rumble_state state) {
    switch (state) {
        case RUMBLE_OK:
            return "ok";
        case RUMBLE_NO_FF:
            return "no_ff";
        default:
            return "off";
    }
}

// All state carried across mirror-loop iterations: the fds, the option flags, and the runtime state
// for the kill-app combo, the heartbeat, and virtual-mouse mode. Grouping it keeps the loop body a
// readable dispatcher and lets each feature live in its own handler.
// The most evdev nodes one pad has besides the one polled (a DualShock: touchpad, motion sensors).
#define MAX_SIBLINGS 3
// How often a node waiting for its pad to be let go is asked again.
#define UNLISTED_RETRY_MS 100

#define MAX_KEY_HOLDS 64
struct key_hold {
    unsigned short target;
    int origin;  // the binding's row, or MAX_BINDINGS + the source's code for a button none claims
};

// The press that completes the menu's combo waits until it is known what it was: held, it opened the
// menu and the game never hears of it; let go of sooner, the game gets it as a tap.
struct menu_tap {
    int withheld;
    struct input_event press;
    // The tap being delivered: the releases of the combo's buttons, kept until it has lasted.
    struct input_event owed[TRIGGER_MAX_KEYS];
    int owed_count;
    long long release_at_ms;
};

struct mirror_state {
    int source_fd;
    int target_fd;
    int control_fd; // command fifo the app pokes to ask for a config reload

    // Generation of the config currently in force, echoed in the heartbeat so the app can tell an
    // applied change from one still in flight.
    long long config_generation;

    const char *heartbeat_file_path;
    int heartbeat_fd;  // held open for the whole run; rewritten in place each beat
    int heartbeat_created;  // the opening beat made the file; later reopens must never re-create it
    int heartbeat_missing_beats;  // consecutive beats the heartbeat PATH has been gone
    int home_as_back;
    int combo_hold_kill_app;
    int virtual_mouse;
    int touchpad_mouse;
    int activation_buzz;
    int swap_nintendo_layout;

    // The shortcuts: what fires each one, and how far along each is (see combos.h).
    struct trigger kill_app_trigger;
    struct trigger mouse_trigger;
    struct trigger back_trigger;
    struct hold_combo kill_combo;
    struct hold_combo mouse_combo;
    struct tap_combo back_combo;
    int quick_menu;
    struct trigger menu_trigger;
    struct hold_combo menu_combo;
    struct menu_tap menu_tap;
    struct quick_menu menu;

    // Buttons whose press ran a shortcut: the rest of that press is swallowed, whatever the table has
    // become. Close app is the one that is held, by this button since then (0: no hold to time).
    unsigned char shortcut_down[KEY_CNT];
    unsigned short close_code;
    long long close_armed_at_ms;

    long long last_heartbeat_ms;

    // The pointer, when the user has summoned it. Owned by mouse.c: what is left here is only the
    // combo that toggles it and the one thing it cannot do for itself.
    struct mouse_state mouse;
    int running;     // the pad is open and grabbed: what the heartbeat's `state` line says
    int shade_open;  // our view of whether R1 last opened the notification shade

    // The mapping wizard's capture step, when one is open. While it is, nothing is forwarded.
    struct capture capture;

    // The mapping in force, copied out of the config so the hot path never walks the document.
    struct mapping_table mapping;

    // Both controllers' absolute travel, read once at startup: a remapped axis is rescaled between
    // them, and the pad is grabbed afterwards so this is the only chance to ask.
    struct axis_range source_axes[ABS_CNT];
    struct axis_range target_axes[ABS_CNT];

    // Everything the TARGET currently believes held/deflected, tracked as events are forwarded, so
    // entering mouse mode can release all of it (see enter_mouse_mode). Indexed by TARGET code: with
    // a mapping, what was forwarded is not necessarily the code that came in.
    unsigned char key_down[KEY_CNT];
    int abs_last[ABS_CNT];

    // Who presses each of those buttons. Two controls may share one (a remap, or a remap onto a
    // button that also acts as itself), and the target lets go only with the last of them.
    struct key_hold holds[MAX_KEY_HOLDS];
    int hold_count;

    // The source's own buttons as of its last event, to tell what changed when the kernel says it
    // dropped events (see resync_source). `source_dropped`: skipping up to the next report.
    unsigned char source_down[KEY_CNT];
    int source_dropped;

    // Where each source axis was last reported, and whether it was, to tell the game after a menu.
    int source_values[ABS_CNT];
    unsigned char source_moved[ABS_CNT];

    // Source buttons that were down when the menu closed: not the game's until they are let go.
    unsigned char menu_held[KEY_CNT];

    // Each SOURCE axis's resting value, sampled before the grab. The capture step measures
    // deflection from here; it is the source's own rest, never the target's.
    int abs_neutral[ABS_CNT];

    // Force feedback on the external pad, when one can be tied to the source.
    struct pad_out pad;

    // Game rumble: the sink Android vibrates, replayed onto `pad`. Only touched once the mirror is
    // committed (rumble_started), so a config read at startup never creates a sink early.
    int rumble;
    int rumble_strength;
    int rumble_started;
    enum rumble_state rumble_state;
    struct rumble_sink sink;
    const char *rumble_state_path;

    // Where a USB pad SDL took from its kernel driver is recorded while it holds it (see usb_state.h).
    const char *usb_state_path;

    // Who reads the pad. With SDL (sdl_active), `source_fd` is the SDL thread's event pipe and
    // `grab_fd` the pad's evdev node, if it has one: still grabbed and hidden so Android never sees the
    // pad twice, its events drained and dropped. `sdl_usb`: SDL holds a USB interface through libusb,
    // recorded in usb_state_path. `input_driver` is what the heartbeat reports.
    int sdl_active;
    int sdl_usb;
    int sdl_can_rumble;
    int has_touchpad;  // SDL reports its touches; no other source does
    int grab_fd;
    int paddles_fd;  // a GameSir's own channel, -1 without one
    int paddles_heard;  // it has sent a report: what a log is asked first when the paddles do nothing
    unsigned char paddles_held;
    // An sdl: source's other evdev nodes (a DualShock's touchpad and motion sensors): grabbed too, so
    // Android reads none of the pad's nodes while SDL drives it, never polled.
    int sibling_fds[MAX_SIBLINGS];
    int sibling_count;
    // Those of its nodes whose /dev entry the firmware deleted, opened by number: held so that the
    // firmware's service, which has them open still, stops reading the pad (see hold_unlisted_nodes).
    struct unlisted_node {
        int fd;
        int held;
        char path[64];
    } unlisted[MAX_SIBLINGS + 1];
    int unlisted_count;
    long long unlisted_next_ms;
    // The paths of every node held above (grab_fd's and the siblings'): the daemon hides them itself.
    char held_paths[MAX_SIBLINGS + 1][64];
    int held_count;
    char input_driver[48];
    char extras[64];     // the heartbeat's line on its extra buttons
    char open_pad[768];  // the pad SDL holds, as a --scan line: a scan cannot open it while we do
};

// A state with nothing open and every option at its default.
static void init_state(struct mirror_state *s) {
    memset(s, 0, sizeof(*s));
    mouse_init(&s->mouse);
    s->source_fd = -1;
    s->target_fd = -1;
    s->grab_fd = -1;
    s->paddles_fd = -1;
    s->sibling_count = 0;
    s->held_count = 0;
    snprintf(s->input_driver, sizeof(s->input_driver), "kernel");
    s->control_fd = -1;
    s->heartbeat_fd = -1;
    s->activation_buzz = 1;
    s->rumble = 1;
    s->rumble_strength = 100;
    s->kill_app_trigger = TRIGGER_DEFAULT_KILL_APP;
    s->mouse_trigger = TRIGGER_DEFAULT_MOUSE;
    s->back_trigger = TRIGGER_DEFAULT_BACK;
    s->menu_trigger = TRIGGER_DEFAULT_MENU;
    s->pad.fd = -1;
    s->pad.buzz_id = -1;
    s->sink.fd = -1;
}

// The options in force, as a config: what a document that names nothing would leave them at.
static void running_config(const struct mirror_state *s, struct config *out) {
    memset(out, 0, sizeof(*out));
    out->home_as_back = s->home_as_back;
    out->combo_hold_kill_app = s->combo_hold_kill_app;
    out->virtual_mouse = s->virtual_mouse;
    out->touchpad_mouse = s->touchpad_mouse;
    out->activation_buzz = s->activation_buzz;
    out->rumble = s->rumble;
    out->rumble_strength = s->rumble_strength;
    out->kill_app_trigger = s->kill_app_trigger;
    out->mouse_trigger = s->mouse_trigger;
    out->back_trigger = s->back_trigger;
    out->quick_menu = s->quick_menu;
    out->menu_trigger = s->menu_trigger;
    out->generation = s->config_generation;
}

// Stamp the heartbeat by rewriting the held-open file in place. The watchdog on the app side only
// checks that the file is non-empty and its mtime is recent, and a write updates mtime — so this is
// equivalent to the old rewrite-from-scratch, minus an open/close pair per second. A write failure
// drops the fd so the next beat reopens, keeping the old code's self-healing behaviour.
static void write_heartbeat(struct mirror_state *s) {
    if (s->heartbeat_file_path == NULL) {
        return;
    }
    // Only the FIRST beat is allowed to create the file. After that its absence is the app's way of
    // saying this daemon should be gone, and re-creating it would be us answering our own summons:
    // a write error drops the fd below, and a reopen with O_CREAT on the next beat would put back the
    // very file the app had just deleted, reset the counter, and leave a root daemon holding the
    // user's controller with nothing left to stop it.
    if (s->heartbeat_fd < 0 && !s->heartbeat_created) {
        s->heartbeat_fd = open_heartbeat_file(s->heartbeat_file_path, 1);
        if (s->heartbeat_fd >= 0) {
            s->heartbeat_created = 1;
        }
    }

    // Owner watchdog. Deliberately tests the PATH, never the fd: unlinking a file does not disturb an
    // open description, so a daemon whose app was uninstalled goes on writing happily to an inode
    // nobody can reach — grabbing the user's controller and keeping its node hidden with no app left
    // to stop or heal it. The app deletes this path only when it wants this daemon gone, so treat a
    // sustained absence as our cue to leave through the normal shutdown, which restores what we hid.
    // Placed after the create above so the first beat makes the file instead of tripping on it.
    if (access(s->heartbeat_file_path, F_OK) != 0) {
        if (++s->heartbeat_missing_beats >= HEARTBEAT_MISSING_LIMIT) {
            fprintf(stderr, "heartbeat file %s missing for %d beats; shutting down\n",
                    s->heartbeat_file_path, s->heartbeat_missing_beats);
            keep_running = 0;
        }
        return;
    }
    s->heartbeat_missing_beats = 0;

    // A previous write failed and dropped the fd. The file is still there — the access() above just
    // proved it — so take it back WITHOUT O_CREAT, which keeps the recovery from doubling as a way to
    // resurrect a heartbeat the app deleted between the two checks.
    if (s->heartbeat_fd < 0) {
        s->heartbeat_fd = open_heartbeat_file(s->heartbeat_file_path, 0);
        if (s->heartbeat_fd < 0) {
            return;
        }
    }

    // Line 1 stays exactly the timestamp: the app judges liveness by this file's mtime and
    // non-emptiness, and nothing appended below may disturb that. Line 2 carries the generation of
    // the config actually in force, which is how a reload is acknowledged.
    // `state` tells a daemon still opening its pad (which may yet fail) from a mirror that works.
    char battery[32];
    battery_line(s->sdl_active ? sdl->battery() : battery_latest(), battery, sizeof(battery));
    char stamp[1248];
    int length = snprintf(stamp, sizeof(stamp), "%lld\nstate %s\ngeneration %lld\nrumble %s\ninput %s\n%s%s%s", now_ms(),
                          s->running ? "running" : "opening", s->config_generation, rumble_state_name(s->rumble_state),
                          s->input_driver[0] != '\0' ? s->input_driver : "kernel",
                          battery, s->sdl_active ? s->extras : "", s->sdl_active ? s->open_pad : "");
    if (length <= 0 || (size_t)length >= sizeof(stamp)) {
        return;
    }

    if (pwrite(s->heartbeat_fd, stamp, (size_t)length, 0) != (ssize_t)length) {
        fprintf(stderr, "Failed to write heartbeat file %s: %s\n", s->heartbeat_file_path, strerror(errno));
        close(s->heartbeat_fd);
        s->heartbeat_fd = -1;
        return;
    }

    // Trim any tail left by a longer previous stamp. now_ms() is monotonic so this never actually
    // shortens in practice; keeping it makes the file exact regardless.
    if (ftruncate(s->heartbeat_fd, (off_t)length) != 0) {
        // Harmless: a stale tail byte doesn't affect the reader, which only checks mtime and size.
    }
}

// Take our liveness files away, so a daemon that is gone never reads as alive. Only files that are
// still ours: the app starts a replacement after waiting a bounded time for us to go; if we outlived
// that wait, these paths may already belong to the new daemon, and deleting its heartbeat would have
// its own watchdog shut it down five seconds later.
static void remove_run_files(struct mirror_state *s, const char *pid_file_path) {
    if (pid_file_path != NULL && pid_file_is_ours(pid_file_path)) {
        unlink(pid_file_path);
    }
    if (s->heartbeat_fd >= 0) {
        if (same_file(s->heartbeat_fd, s->heartbeat_file_path)) {
            unlink(s->heartbeat_file_path);
        }
        close(s->heartbeat_fd);
        s->heartbeat_fd = -1;
    }
}

// Note that `origin` pressed (down) or let go of `target`. Returns whether the target should hear it:
// not a release while another control still holds the same button.
static int note_key_hold(struct mirror_state *s, unsigned short target, int origin, int down) {
    int at = -1;
    int others = 0;
    for (int i = 0; i < s->hold_count; i++) {
        if (s->holds[i].target != target) {
            continue;
        }
        if (s->holds[i].origin == origin) {
            at = i;
        } else {
            others++;
        }
    }
    if (down) {
        if (at < 0 && s->hold_count < MAX_KEY_HOLDS) {
            s->holds[s->hold_count++] = (struct key_hold){target, origin};
        }
        return 1;
    }
    if (at >= 0) {
        s->holds[at] = s->holds[--s->hold_count];
    }
    return others == 0;
}

// Every button and axis row of the target forgotten: it was just told to let go of all of them.
static void forget_holds(struct mirror_state *s) {
    s->hold_count = 0;
    mapping_forget_drives(&s->mapping);
}

/*
 * Release everything the TARGET currently believes held, before the pointer takes over.
 *
 * Mirror-side, not mouse-side: these shadows are what the forwarding path recorded on its way past,
 * and only it knows what it has told the target. Once mouse mode starts nothing is forwarded, so a
 * key still down here — or a stick still deflected — would stay that way for as long as the pointer
 * is up, and the game underneath would sit there holding a direction nobody is pressing.
 */
static void release_target_holds(struct mirror_state *s) {
    memset(&s->menu_tap, 0, sizeof(s->menu_tap));
    for (int code = 0; code < KEY_CNT; code++) {
        if (s->key_down[code]) {
            emit_event(s->target_fd, EV_KEY, (unsigned short)code, 0);
            s->key_down[code] = 0;
        }
    }
    // Back to the TARGET's own rest. The source's would be the wrong number whenever the two
    // disagree about an axis — a remapped axis, or a trigger reporting 0..255 into one expecting
    // -32767..32767 — and an axis the mapping writes but the source lacks would never be released.
    for (int code = 0; code < ABS_CNT; code++) {
        const struct axis_range *axis = &s->target_axes[code];
        if (axis->present && s->abs_last[code] != axis->rest) {
            emit_event(s->target_fd, EV_ABS, (unsigned short)code, axis->rest);
            s->abs_last[code] = axis->rest;
        }
    }
    emit_event(s->target_fd, EV_SYN, SYN_REPORT, 0);
    forget_holds(s);
}

// Every target axis written back to its rest, and every key the node reports down released. The
// target is the handheld's own pad node and the kernel keeps the last value written to it: a run
// that died with a trigger held, or a pad pulled out mid-press, leaves it held, and the next run
// (which assumes rest) would leave Android seeing L2/R2 down until the first press of each.
static void reset_target(struct mirror_state *s) {
    unsigned char keys[KEY_CNT / 8 + 1];
    memset(keys, 0, sizeof(keys));
    if (ioctl(s->target_fd, EVIOCGKEY(sizeof(keys)), keys) >= 0) {
        for (int code = 0; code < KEY_CNT; code++) {
            if (keys[code / 8] & (1 << (code % 8))) {
                emit_event(s->target_fd, EV_KEY, (unsigned short)code, 0);
            }
        }
    }
    for (int code = 0; code < ABS_CNT; code++) {
        const struct axis_range *axis = &s->target_axes[code];
        if (axis->present) {
            emit_event(s->target_fd, EV_ABS, (unsigned short)code, axis->rest);
            s->abs_last[code] = axis->rest;
        }
    }
    emit_event(s->target_fd, EV_SYN, SYN_REPORT, 0);
}

// Hand control to the pointer, then quiesce the target — in that order, because a pointer that fails
// to come up leaves us in gamepad mode with everything still forwarding, and releasing the user's
// held buttons on the way to not changing anything would be a visible glitch for no reason.
static void enter_mouse_mode(struct mirror_state *s) {
    if (mouse_enter(&s->mouse) != 0) {
        return;
    }
    release_target_holds(s);
    s->shade_open = 0;
}

static void leave_mouse_mode(struct mirror_state *s) {
    mouse_leave(&s->mouse);
}

// Whether one of the pad's unlisted nodes waits for the pad to be let go.
static int unlisted_waiting(const struct mirror_state *s) {
    for (int i = 0; i < s->unlisted_count; i++) {
        if (s->unlisted[i].fd >= 0 && !s->unlisted[i].held) {
            return 1;
        }
    }
    return 0;
}

// Poll timeout for the next iteration: fast while a hold combo is pending (to catch the threshold
// without new events) or in mouse mode (frame cadence), otherwise idle at 1s (heartbeat rate).
static int compute_loop_timeout(const struct mirror_state *s) {
    int timeout_ms = 1000;
    // Frame cadence only while the pointer has somewhere to go. A pointer at rest used to wake the
    // loop 83 times a second for frames that emitted nothing.
    if (s->mouse.mode && !s->menu.open && mouse_wants_frames(&s->mouse, now_ms())) {
        timeout_ms = (int)MOUSE_FRAME_INTERVAL_MS;
    } else if (s->combo_hold_kill_app && hold_combo_pending(&s->kill_combo)) {
        timeout_ms = 50;
    }
    if (s->virtual_mouse && hold_combo_pending(&s->mouse_combo) && timeout_ms > 50) {
        timeout_ms = 50;
    }
    if (((s->quick_menu && hold_combo_pending(&s->menu_combo)) || s->close_armed_at_ms != 0) && timeout_ms > 50) {
        timeout_ms = 50;
    }
    if (s->menu.open && timeout_ms > 500) {
        timeout_ms = 500;
    }
    if (timeout_ms > UNLISTED_RETRY_MS && unlisted_waiting(s)) {
        timeout_ms = UNLISTED_RETRY_MS;
    }
    if (s->menu_tap.owed_count > 0) {
        long long left = s->menu_tap.release_at_ms - now_ms();
        if (left < timeout_ms) {
            timeout_ms = left > 0 ? (int)left : 0;
        }
    }
    // A rumble on a usbfs pad has no kernel timer to end it: wake up when its stop is due.
    long long due = motor_out_due(&s->pad);
    if (due != 0) {
        long long wait = due - now_ms();
        if (wait < 0) {
            wait = 0;
        }
        if (wait < timeout_ms) {
            timeout_ms = (int)wait;
        }
    }
    return timeout_ms;
}

// Release what is held on the target through the mapping in force: every button, since a button's
// release will go wherever the new table sends it, and every axis off its rest, since its next move will
// too. Called before that mapping is replaced; the caller closes the report. Returns whether it wrote.
static int release_mapping_holds(struct mirror_state *s) {
    int wrote = 0;
    for (int code = 0; code < KEY_CNT; code++) {
        if (s->key_down[code]) {
            emit_event(s->target_fd, EV_KEY, (unsigned short)code, 0);
            s->key_down[code] = 0;
            wrote = 1;
        }
    }
    for (int code = 0; code < ABS_CNT; code++) {
        const struct axis_range *axis = &s->target_axes[code];
        if (axis->present && s->abs_last[code] != axis->rest) {
            emit_event(s->target_fd, EV_ABS, (unsigned short)code, axis->rest);
            s->abs_last[code] = axis->rest;
            wrote = 1;
        }
    }
    forget_holds(s);
    return wrote;
}

// Take the sink down and give the user's setting back.
static void rumble_stop(struct mirror_state *s) {
    if (rumble_sink_active(&s->sink)) {
        rumble_sink_destroy(&s->sink);
        vibrate_setting_restore(s->rumble_state_path);
    }
}

// Everything that drives the pad goes away on exit: SDL (which holds the pad), the sink, the pad
// output, and last the vibration setting. Last because it is the slow one (`settings` starts a
// JVM) and the stop command follows TERM with KILL: whatever is still owed when that lands waits for
// the next heal, and a pad left without its driver is the costlier loss. The setting's record stays
// on disk until the restore succeeds, so a heal can always finish it.
// Hand the pad back: SDL closes it (reattaching a kernel driver it detached from a USB pad), and a
// clean stop settles the USB record, which only a crash leaves for the heal.
static void sdl_source_stop(struct mirror_state *s) {
    if (!s->sdl_active) {
        return;
    }
    // The read end of SDL's event pipe goes first: a thread blocked writing into a full pipe then
    // fails with EPIPE (it takes no signals) instead of holding the join, and the run, forever.
    if (s->source_fd >= 0) {
        close(s->source_fd);
        s->source_fd = -1;
    }
    sdl->stop();
    s->sdl_active = 0;
    if (s->sdl_usb && s->usb_state_path != NULL) {
        unlink(s->usb_state_path);
    }
    s->sdl_usb = 0;
}

static void shutdown_outputs(struct mirror_state *s) {
    // SDL first: it is what holds the pad, and stopping it is what frees it.
    sdl_source_stop(s);
    int restore = rumble_sink_active(&s->sink);
    if (restore) {
        rumble_sink_destroy(&s->sink);
    }
    pad_out_close(&s->pad);
    if (restore) {
        vibrate_setting_restore(s->rumble_state_path);
    }
}

/*
 * Bring rumble to what the config asks for. Failure anywhere only costs the rumble: the sink is not
 * made, or is taken down, and the mirror goes on as before.
 */
static void rumble_sync(struct mirror_state *s) {
    if (!s->rumble_started) {
        return;
    }
    if (!pad_out_ready(&s->pad)) {
        rumble_stop(s);
        s->rumble_state = RUMBLE_NO_FF;
        return;
    }
    if (!s->rumble) {
        rumble_stop(s);
        s->rumble_state = RUMBLE_OFF;
        return;
    }
    if (rumble_sink_active(&s->sink)) {
        s->rumble_state = RUMBLE_OK;
        return;
    }
    // The setting is recorded and switched only once the sink exists: Android routing vibrations to
    // input devices with no device there to take them would silence the handheld for nothing.
    if (rumble_sink_create(&s->sink, &s->pad) != 0) {
        s->rumble_state = RUMBLE_OFF;
        return;
    }
    if (vibrate_setting_save(s->rumble_state_path) != 0) {
        fprintf(stderr, "rumble: setting unavailable; rumble off\n");
        rumble_sink_destroy(&s->sink);
        vibrate_setting_restore(s->rumble_state_path);
        s->rumble_state = RUMBLE_OFF;
        return;
    }
    s->rumble_state = RUMBLE_OK;
}

static int deliver_withheld_press(struct mirror_state *s);
static int deliver_owed_releases(struct mirror_state *s);
static void send_axis_positions(struct mirror_state *s);

/*
 * Adopt a freshly parsed config.
 *
 * The reason this is not `*current = *next` is that a flag turning OFF may own live state only the
 * old value knows how to unwind. Mouse mode is the clear case: dropping --virtual-mouse while the
 * pointer exists would strand a uinput device and a visible cursor with nothing left that would ever
 * destroy them. So unwind first against the OLD values, then adopt.
 *
 * Turning a flag ON needs no such care — every feature here starts from an idle state.
 */
static int process_event(struct mirror_state *s, struct input_event *event);

static void apply_config(struct mirror_state *s, const struct config *next) {
    // The touchpad's click is about to be the pointer's, and so is its release: let go of a press now,
    // while it still means what it did, or whatever it was holding stays held.
    if (next->touchpad_mouse && !s->mouse.touch_on && s->has_touchpad && s->source_down[SDLM_CODE_TOUCHPAD]) {
        struct input_event release = {.type = EV_KEY, .code = SDLM_CODE_TOUCHPAD, .value = 0};
        struct input_event end = {.type = EV_SYN, .code = SYN_REPORT, .value = 0};
        process_event(s, &release);
        process_event(s, &end);
    }
    // A press waiting for a menu that is now off, or on other buttons, is an ordinary one.
    if (s->quick_menu != next->quick_menu || !trigger_same(&s->menu_trigger, &next->menu_trigger)) {
        deliver_withheld_press(s);
    }
    deliver_owed_releases(s);  // while the table they were pressed under is still the one in force
    if (s->virtual_mouse && !next->virtual_mouse) {
        if (s->mouse.mode) {
            leave_mouse_mode(s);
        }
    }
    // Drop a hold in progress when its switch flips either way. The buttons are tracked even while the
    // action is off, so without this turning it on could inherit a stale, already-expired timer.
    if (s->combo_hold_kill_app != next->combo_hold_kill_app) {
        hold_combo_disarm(&s->kill_combo);
    }
    if (s->virtual_mouse != next->virtual_mouse) {
        hold_combo_disarm(&s->mouse_combo);
    }
    // New buttons: which of the old ones were down says nothing about them.
    if (!trigger_same(&s->kill_app_trigger, &next->kill_app_trigger)) {
        hold_combo_reset(&s->kill_combo);
    }
    if (!trigger_same(&s->mouse_trigger, &next->mouse_trigger)) {
        hold_combo_reset(&s->mouse_combo);
    }
    if (s->quick_menu != next->quick_menu) {
        hold_combo_disarm(&s->menu_combo);
    }
    if (!trigger_same(&s->menu_trigger, &next->menu_trigger)) {
        hold_combo_reset(&s->menu_combo);
    }
    if (!trigger_same(&s->back_trigger, &next->back_trigger)) {
        // Only the modifier: a press already swallowed still owes its release (see tap_combo).
        s->back_combo.first_held = 0;
    }
    s->kill_app_trigger = next->kill_app_trigger;
    s->mouse_trigger = next->mouse_trigger;
    s->back_trigger = next->back_trigger;
    s->quick_menu = next->quick_menu;
    s->menu_trigger = next->menu_trigger;

    s->home_as_back = next->home_as_back;
    s->combo_hold_kill_app = next->combo_hold_kill_app;
    s->virtual_mouse = next->virtual_mouse;
    s->touchpad_mouse = next->touchpad_mouse;
    mouse_set_touchpad(&s->mouse, s->touchpad_mouse && s->has_touchpad);
    s->activation_buzz = next->activation_buzz;
    s->config_generation = next->generation;
    if (s->rumble != next->rumble) {
        s->rumble = next->rumble;
        rumble_sync(s);
    }
    if (s->rumble_strength != next->rumble_strength) {
        s->rumble_strength = next->rumble_strength;
        pad_out_set_strength(&s->pad, s->rumble_strength);
        // A sample of the new strength, so the user can choose it by feel.
        if (s->rumble && s->rumble_started) {
            pad_out_rumble(&s->pad, 0xffff, 0xffff, 250);
        }
    }

    // Most reloads are a toggle and carry the very table already in force. Loading it again would
    // still wipe the drive state, so a trigger held as a button would lose the press it is holding
    // and the target would never be told to let go.
    if (mapping_same_table(&s->mapping, next->bindings, next->binding_count)) {
        return;
    }
    // A different table: let go of everything the old one is holding first. Its rows mean nothing
    // to the new one, so nothing else would ever release them.
    int wrote = release_mapping_holds(s);
    mapping_load(&s->mapping, next->bindings, next->binding_count);
    if (!s->mouse.mode && !s->menu.open && s->capture.want == CAPTURE_OFF) {
        // In the same report, so a stick the new table leaves alone does not blink.
        send_axis_positions(s);
    } else if (wrote) {
        emit_event(s->target_fd, EV_SYN, SYN_REPORT, 0);
    }
}

// Read whatever the app queued on the control fifo and report whether a reload was asked for.
// Commands are one per line and unknown ones are ignored, so a newer app talking to an older daemon
// degrades to "no-op" rather than to a parse error.
enum control_command {
    CONTROL_NONE = 0,
    CONTROL_RELOAD,
    CONTROL_CAPTURE_BUTTON,
    CONTROL_CAPTURE_STICK,
    CONTROL_CAPTURE_CHORD,
    CONTROL_CAPTURE_OFF,
    CONTROL_MONITOR_ON,
    CONTROL_MONITOR_OFF,
    CONTROL_RUMBLE_TEST,
    CONTROL_MENU_KEEP,
    CONTROL_MENU_CLOSE,
};

static enum control_command parse_control(const char *line) {
    static const struct {
        const char *word;
        enum control_command command;
    } words[] = {
        {"reload", CONTROL_RELOAD},
        {"capture button", CONTROL_CAPTURE_BUTTON},
        {"capture stick", CONTROL_CAPTURE_STICK},
        {"capture chord", CONTROL_CAPTURE_CHORD},
        {"capture off", CONTROL_CAPTURE_OFF},
        {"monitor on", CONTROL_MONITOR_ON},
        {"monitor off", CONTROL_MONITOR_OFF},
        {"rumble test", CONTROL_RUMBLE_TEST},
        {"menu keep", CONTROL_MENU_KEEP},
        {"menu close", CONTROL_MENU_CLOSE},
    };
    for (size_t i = 0; i < sizeof(words) / sizeof(words[0]); i++) {
        if (strcmp(line, words[i].word) == 0) {
            return words[i].command;
        }
    }
    return CONTROL_NONE;
}

// The nodes "hide <node>" lines asked for: a firmware twin that appeared after the start.
struct late_hides {
    char paths[MAX_HIDE_NODES][64];
    int count;
};

// What the app asked for since the last look, oldest first. One command is the usual case; several
// wait only when the loop was held up, and then they are pairs like "capture off" and "reload", or
// "monitor on" and "monitor off", where losing one or swapping them leaves the pad in the wrong mode.
#define MAX_CONTROL_QUEUE 32
struct control_queue {
    enum control_command items[MAX_CONTROL_QUEUE];
    int count;
    struct late_hides late;
};

static void queue_control_line(struct control_queue *queue, char *line) {
    line[strcspn(line, "\r")] = '\0';
    static const char hide[] = "hide /dev/input/event";
    if (strncmp(line, hide, sizeof(hide) - 1) == 0) {
        const char *path = line + 5;
        struct late_hides *late = &queue->late;
        if (late->count < MAX_HIDE_NODES && strlen(path) < sizeof(late->paths[0])) {
            strcpy(late->paths[late->count++], path);
        }
        return;
    }
    enum control_command command = parse_control(line);
    if (command == CONTROL_NONE) {
        return;
    }
    if (queue->count == MAX_CONTROL_QUEUE) {
        // The oldest goes: the newest ones are what the app wants now.
        memmove(&queue->items[0], &queue->items[1], (MAX_CONTROL_QUEUE - 1) * sizeof(queue->items[0]));
        queue->count--;
    }
    queue->items[queue->count++] = command;
}

static void drain_control(int fd, struct control_queue *queue) {
    char buffer[1024];
    size_t held = 0;  // the start of a line whose end is still to be read
    memset(queue, 0, sizeof(*queue));

    for (;;) {
        ssize_t got = read(fd, buffer + held, sizeof(buffer) - 1 - held);
        if (got <= 0) {
            break;
        }
        buffer[held + (size_t)got] = '\0';
        char *line = buffer;
        for (char *end = strchr(line, '\n'); end != NULL; end = strchr(line, '\n')) {
            *end = '\0';
            queue_control_line(queue, line);
            line = end + 1;
        }
        held = strlen(line);
        if (held == sizeof(buffer) - 1) {
            held = 0;  // no command is this long: noise
        }
        memmove(buffer, line, held);
    }
    if (held > 0) {
        buffer[held] = '\0';
        queue_control_line(queue, buffer);
    }
}

// Flip mouse mode if its combo has been held past the threshold. Checked every loop because the hold
// may complete on a poll timeout with no new event.
static void toggle_mouse_mode(struct mirror_state *s) {
    if (!s->mouse.mode) {
        enter_mouse_mode(s);
    } else {
        leave_mouse_mode(s);
    }
}

static void maybe_toggle_mouse_mode(struct mirror_state *s) {
    if (s->virtual_mouse && hold_combo_due(&s->mouse_combo, MOUSE_TOGGLE_HOLD_MS, now_ms())) {
        toggle_mouse_mode(s);
    }
}

// The same hold, on a button of its own.
static void maybe_fire_close_shortcut(struct mirror_state *s) {
    if (s->close_armed_at_ms != 0 && now_ms() - s->close_armed_at_ms >= COMBO_HOLD_KILL_APP_MS) {
        s->close_armed_at_ms = 0;
        force_stop_foreground_app();
    }
}

// Fire the kill-app combo once it has been held long enough. Checked on EVERY loop, events or not: it
// used to run only on a poll timeout, so a pad streaming events — a jittery stick, a resting thumb, a
// noisy Bluetooth link — never gave it a quiet moment and the combo never fired.
static void maybe_fire_kill_combo(struct mirror_state *s) {
    if (s->combo_hold_kill_app && hold_combo_due(&s->kill_combo, COMBO_HOLD_KILL_APP_MS, now_ms())) {
        force_stop_foreground_app();
    }
}

static void feed_hold_combos(struct mirror_state *s, const struct input_event *ev) {
    long long now = now_ms();
    hold_combo_feed(&s->menu_combo, &s->menu_trigger, ev, now);
    if (s->menu.open) {
        return;
    }
    hold_combo_feed(&s->kill_combo, &s->kill_app_trigger, ev, now);
    hold_combo_feed(&s->mouse_combo, &s->mouse_trigger, ev, now);
}

// Forget every combo key and hold. Used around a capture step: the step swallows events before the
// combo tracking sees them, so a key released inside it would otherwise stay "held" forever — and a
// later Start alone would complete Select+Start. Failing closed is the safe side: a key still held
// when the step ends simply has to be pressed again to count.
static void reset_combos(struct mirror_state *s) {
    hold_combo_reset(&s->kill_combo);
    hold_combo_reset(&s->mouse_combo);
    tap_combo_reset(&s->back_combo);
    hold_combo_reset(&s->menu_combo);
    memset(s->shortcut_down, 0, sizeof(s->shortcut_down));
    s->close_armed_at_ms = 0;
}

// Give the controller to the menu. Only what was held for the other actions is forgotten: their
// releases happen in there, and the button that opened the menu is still down.
static void open_menu(struct mirror_state *s) {
    release_target_holds(s);
    hold_combo_reset(&s->kill_combo);
    hold_combo_reset(&s->mouse_combo);
    tap_combo_reset(&s->back_combo);
    s->close_armed_at_ms = 0;
    quick_menu_open(&s->menu, &s->mapping, now_ms());
}

static int translate_event(const struct mirror_state *s, struct mapping_table *table, const struct input_event *ev,
                           struct input_event *mapped, int *rows);

// The sticks and triggers as they are now: one held still through the menu sends nothing more. Only what
// reaches the game as an axis; a direction that acts as a button waits to be let go, as buttons do.
static void send_axis_positions(struct mirror_state *s) {
    for (int code = 0; code < ABS_CNT; code++) {
        if (!s->source_moved[code] || !s->source_axes[code].present || (code >= ABS_HAT0X && code <= ABS_HAT3Y)) {
            continue;
        }
        struct input_event at = {.type = EV_ABS, .code = (unsigned short)code, .value = s->source_values[code]};
        struct input_event mapped[MAX_MAPPED_EVENTS];
        int rows[MAX_MAPPED_EVENTS];
        int count = translate_event(s, &s->mapping, &at, mapped, rows);
        for (int i = 0; i < count; i++) {
            if (mapped[i].type == EV_ABS && mapped[i].code < ABS_CNT) {
                s->abs_last[mapped[i].code] = mapped[i].value;
                emit_event(s->target_fd, EV_ABS, mapped[i].code, mapped[i].value);
            }
        }
    }
    emit_event(s->target_fd, EV_SYN, SYN_REPORT, 0);
}

// Back to the game. `tell`: the app does not know yet.
static void close_menu(struct mirror_state *s, int tell) {
    if (!s->menu.open) {
        return;
    }
    quick_menu_close(&s->menu, tell);
    // The pointer has followed the sticks meanwhile, and a click it holds must still end.
    if (!s->mouse.mode) {
        memcpy(s->menu_held, s->source_down, sizeof(s->menu_held));
        send_axis_positions(s);
    }
}

static void toggle_menu(struct mirror_state *s) {
    if (s->menu.open) {
        close_menu(s, 1);
    } else {
        open_menu(s);
    }
}

static void maybe_toggle_menu(struct mirror_state *s) {
    if (s->quick_menu && hold_combo_due(&s->menu_combo, MENU_HOLD_MS, now_ms())) {
        toggle_menu(s);
    }
}

static void run_shortcut(struct mirror_state *s, enum shortcut shortcut, unsigned short code) {
    if (shortcut == SHORTCUT_QUICK_MENU) {
        toggle_menu(s);
        return;
    }
    if (s->menu.open) {
        return;
    }
    switch (shortcut) {
        case SHORTCUT_BACK:
            run_command("input keyevent 4");
            break;
        case SHORTCUT_HOME:
            run_command("input keyevent 3");
            break;
        case SHORTCUT_RECENTS:
            run_command("input keyevent 187");
            break;
        case SHORTCUT_MOUSE:
            toggle_mouse_mode(s);
            break;
        case SHORTCUT_CLOSE_APP:
            s->close_code = code;
            s->close_armed_at_ms = now_ms();
            break;
        default:
            break;
    }
}

// A button given a shortcut. Returns 1 if the event was its own and must not be forwarded.
static int handle_shortcut(struct mirror_state *s, const struct input_event *ev) {
    if (ev->type != EV_KEY || ev->code >= KEY_CNT) {
        return 0;
    }
    if (s->shortcut_down[ev->code]) {
        if (ev->value == 0) {
            s->shortcut_down[ev->code] = 0;
            if (s->close_code == ev->code) {
                s->close_armed_at_ms = 0;
            }
        }
        return 1;
    }
    for (int i = 0; ev->value == 1 && i < s->mapping.count; i++) {
        const struct binding *b = &s->mapping.entries[i];
        if (b->target_kind == BIND_SHORTCUT && b->source_code == ev->code) {
            s->shortcut_down[ev->code] = 1;
            run_shortcut(s, (enum shortcut)b->target_code, ev->code);
            return 1;
        }
    }
    return 0;
}

// Send Back on a tap of its trigger. Returns 1 if the event was consumed (must not be forwarded).
static int handle_back(struct mirror_state *s, const struct input_event *ev) {
    enum tap_result result = tap_combo_feed(&s->back_combo, &s->back_trigger, s->home_as_back, ev,
                                            now_ms(), HOME_AS_BACK_MAX_PRESS_MS);
    if (result == TAP_FIRE) {
        run_command("input keyevent 4");
    }
    return result != TAP_PASS;
}

// One source event as the target is to get it, through `table` and the Nintendo face-button swap. One
// event in, several possibly out: a mapping may change an event's very type, and more than one binding
// may name the same source. Returns how many.
static int translate_event(const struct mirror_state *s, struct mapping_table *table, const struct input_event *ev,
                           struct input_event *mapped, int *rows) {
    int bound = 0;
    int count = mapping_apply(table, s->source_axes, s->target_axes, ev, mapped, MAX_MAPPED_EVENTS, &bound, rows);

    // An extra button does what the user chose for it, and nothing until then.
    if (!bound && s->sdl_active && ev->type == EV_KEY && sdl_map_is_extra(ev->code)) {
        return 0;
    }

    // The face-button swap corrects a pad whose layout we had to GUESS at. A binding is the user
    // telling us, so it wins: swapping on top of one would invert exactly what they just set, which
    // is maddening precisely because the editor shows the binding they wanted, working, and the pad
    // does the opposite.
    int swap = s->swap_nintendo_layout && !bound;
    for (int i = 0; swap && i < count; i++) {
        if (mapped[i].type == EV_KEY) {
            mapped[i].code = swap_nintendo_face_button(mapped[i].code);
        }
    }
    return count;
}

// Forward one event to the target, recording what it now believes held/deflected (for mouse-mode
// entry), and write it tolerantly. Returns 0, or -1 if the target write kept failing.
static int forward_event(struct mirror_state *s, const struct input_event *ev) {
    struct input_event mapped[MAX_MAPPED_EVENTS];
    int rows[MAX_MAPPED_EVENTS];
    int count = translate_event(s, &s->mapping, ev, mapped, rows);

    for (int i = 0; i < count; i++) {
        struct input_event *out = &mapped[i];
        if (out->type == EV_KEY && out->value != 2 &&
            !note_key_hold(s, out->code, rows[i] >= 0 ? rows[i] : MAX_BINDINGS + ev->code, out->value != 0)) {
            continue;
        }
        // Post-swap: this is what the TARGET believes.
        if (out->type == EV_KEY && out->code < KEY_CNT) {
            s->key_down[out->code] = out->value != 0;
        } else if (out->type == EV_ABS && out->code < ABS_CNT) {
            s->abs_last[out->code] = out->value;
        }
        if (write_event_tolerant(s->target_fd, out) != 0) {
            return -1;
        }
        monitor_note(&s->capture, out);
    }
    return 0;
}

// Hand an event to whoever has the controller: the pointer, or the game.
static int deliver_event(struct mirror_state *s, const struct input_event *event) {
    if (s->mouse.mode) {
        // The pointer reports back what it cannot do itself. R1 asks for the notification
        // shade because a mouse has no way to drag it down; the commands are idempotent
        // enough that a stale view of it just costs the user one extra press.
        if (mouse_handle_event(&s->mouse, event) == MOUSE_ACTION_TOGGLE_SHADE) {
            run_command(s->shade_open ? "cmd statusbar collapse"
                                      : "cmd statusbar expand-notifications");
            s->shade_open = !s->shade_open;
        }
        return 0;
    }
    return forward_event(s, event);
}

static int deliver_owed_releases(struct mirror_state *s) {
    struct menu_tap *tap = &s->menu_tap;
    int count = tap->owed_count;
    tap->owed_count = 0;
    for (int i = 0; i < count; i++) {
        if (deliver_event(s, &tap->owed[i]) != 0) {
            return -1;
        }
        emit_event(s->target_fd, EV_SYN, SYN_REPORT, 0);
    }
    return 0;
}

// Checked every loop: once the tap has lasted, its releases follow.
static int finish_menu_tap(struct mirror_state *s) {
    return s->menu_tap.owed_count > 0 && now_ms() >= s->menu_tap.release_at_ms ? deliver_owed_releases(s) : 0;
}

static int deliver_withheld_press(struct mirror_state *s) {
    if (!s->menu_tap.withheld) {
        return 0;
    }
    s->menu_tap.withheld = 0;
    int result = deliver_event(s, &s->menu_tap.press);
    emit_event(s->target_fd, EV_SYN, SYN_REPORT, 0);
    return result;
}

// Keep the press that completes the menu's combo from the game (see struct menu_tap). Returns 1 if the
// event was taken, 0 if it goes on as usual, -1 when the target can no longer be written.
static int hold_back_for_menu(struct mirror_state *s, const struct input_event *ev) {
    struct menu_tap *tap = &s->menu_tap;
    if (ev->type != EV_KEY || (!trigger_key_matches(s->menu_trigger.codes[0], ev->code) &&
                               !trigger_key_matches(s->menu_trigger.codes[1], ev->code))) {
        return 0;
    }
    if (tap->withheld) {
        if (ev->value != 0) {
            return 1;
        }
        if (deliver_withheld_press(s) != 0) {
            return -1;
        }
        tap->release_at_ms = now_ms() + MENU_TAP_MS;
        tap->owed[tap->owed_count++] = *ev;
        return 1;
    }
    if (tap->owed_count > 0) {
        if (ev->value == 0 && tap->owed_count < TRIGGER_MAX_KEYS) {
            tap->owed[tap->owed_count++] = *ev;
            return 1;
        }
        if (deliver_owed_releases(s) != 0) {
            return -1;
        }
    }
    if (ev->value == 1 && s->quick_menu && hold_combo_pending(&s->menu_combo)) {
        tap->withheld = 1;
        tap->press = *ev;
        return 1;
    }
    return 0;
}

// Everything one source event does: the capture step, the combos, Back, the pointer, and forwarding.
// Shared by the evdev and usbfs sources. Returns -1 when the target can no longer be written, which
// ends the run.
static int process_event(struct mirror_state *s, struct input_event *event) {
    if (event->type == EV_KEY && event->code < KEY_CNT) {
        s->source_down[event->code] = event->value != 0;
    }

    // The touchpad first: with the option on it is a mouse of its own, while everything else plays on.
    // Its touches are never anyone else's; its click is, with the option off.
    if (mouse_touch_event(&s->mouse, event, SDLM_CODE_TOUCHPAD)) {
        return 0;
    }

    if (event->type == EV_ABS && event->code < ABS_CNT) {
        s->source_values[event->code] = event->value;
        s->source_moved[event->code] = 1;
    }

    // The pointer keeps its own view of the sticks current in every mode. Tracked only while
    // it was up, a stick still deflected when it went down (R3 is half of the toggle combo,
    // and pressing it moves the stick) was remembered that way, and the next time the pointer
    // came up it scrolled or drifted on its own until that stick was touched.
    mouse_observe(&s->mouse, event);

    // Capture first and alone: while the wizard has a step open the controller drives the
    // wizard and nothing else — not the combos, not the mouse, and above all not the target.
    if (capture_feed(&s->capture, event, s->source_axes, s->abs_neutral, now_ms())) {
        return 0;
    }

    // Follow the hold combos' buttons regardless of which feature is enabled.
    if (event->type == EV_KEY) {
        feed_hold_combos(s, event);
    }

    if (handle_shortcut(s, event)) {
        return 0;
    }

    if (s->menu.open) {
        struct input_event mapped[MAX_MAPPED_EVENTS];
        int rows[MAX_MAPPED_EVENTS];
        int count = translate_event(s, &s->menu.mapping, event, mapped, rows);
        for (int i = 0; i < count; i++) {
            quick_menu_feed(&s->menu, &mapped[i], s->target_axes);
        }
        // A click held on the way in is let go in here.
        if (s->mouse.mode && event->type == EV_KEY && event->value == 0) {
            mouse_handle_event(&s->mouse, event);
        }
        return 0;
    }

    if (event->type == EV_KEY && event->code < KEY_CNT && s->menu_held[event->code]) {
        if (event->value != 1) {
            s->menu_held[event->code] = event->value != 0;
            return 0;
        }
        s->menu_held[event->code] = 0;  // its release was not told to anyone
    }

    if (handle_back(s, event)) {
        return 0;
    }

    int held_back = hold_back_for_menu(s, event);
    if (held_back != 0) {
        return held_back < 0 ? -1 : 0;
    }
    return deliver_event(s, event);
}

// The source's buttons and axes as they are now. A pointer only so the host tests can stand in.
static int query_source_state(int fd, const struct axis_range *axes, unsigned char *down, int *values) {
    unsigned char bits[KEY_CNT / 8 + 1];
    memset(bits, 0, sizeof(bits));
    if (ioctl(fd, EVIOCGKEY(sizeof(bits)), bits) < 0) {
        return -1;
    }
    for (int code = 0; code < KEY_CNT; code++) {
        down[code] = (bits[code / 8] >> (code % 8)) & 1;
    }
    for (int code = 0; code < ABS_CNT; code++) {
        struct input_absinfo info;
        if (axes[code].present) {
            if (ioctl(fd, EVIOCGABS(code), &info) < 0) {
                return -1;
            }
            values[code] = info.value;
        }
    }
    return 0;
}
static int (*read_source_state)(int fd, const struct axis_range *axes, unsigned char *down,
                                int *values) = query_source_state;

// The kernel dropped events of a source we were too slow to read (SYN_DROPPED). Ask it where every
// control is now and act on what changed, or a release lost in the gap leaves its button held.
static int resync_source(struct mirror_state *s) {
    unsigned char down[KEY_CNT];
    int values[ABS_CNT];
    fprintf(stderr, "source: events dropped; reading the pad's state again\n");
    if (read_source_state(s->source_fd, s->source_axes, down, values) != 0) {
        release_target_holds(s);
        mouse_release_clicks(&s->mouse);
        memset(s->source_down, 0, sizeof(s->source_down));
        memset(s->source_moved, 0, sizeof(s->source_moved));
        return 0;
    }
    struct input_event event;
    memset(&event, 0, sizeof(event));
    event.type = EV_KEY;
    for (int code = 0; code < KEY_CNT; code++) {
        if (down[code] != s->source_down[code]) {
            event.code = (unsigned short)code;
            event.value = down[code];
            if (process_event(s, &event) != 0) {
                return -1;
            }
        }
    }
    event.type = EV_ABS;
    for (int code = 0; code < ABS_CNT; code++) {
        if (s->source_axes[code].present) {
            event.code = (unsigned short)code;
            event.value = values[code];
            if (process_event(s, &event) != 0) {
                return -1;
            }
        }
    }
    return 0;
}

static int process_events(struct mirror_state *s, struct input_event *events, size_t event_count) {
    for (size_t i = 0; i < event_count; i++) {
        struct input_event *event = &events[i];
        if (event->type == EV_SYN && event->code == SYN_DROPPED) {
            s->source_dropped = 1;
            continue;
        }
        if (s->source_dropped) {
            // Stale up to the next report, which then closes the frame the resync wrote.
            if (event->type != EV_SYN || event->code != SYN_REPORT) {
                continue;
            }
            s->source_dropped = 0;
            if (resync_source(s) != 0) {
                return -1;
            }
        }
        if (process_event(s, event) != 0) {
            return -1;
        }
    }
    return 0;
}

// "usb:BUS:DEV:IFACE" names a pad to read over usbfs. Returns 0 and fills the numbers, or -1 for
// anything else (an evdev path included).
static int parse_usb_source(const char *source, int *bus, int *dev, int *iface) {
    if (source == NULL || strncmp(source, "usb:", 4) != 0) {
        return -1;
    }
    int values[3];
    const char *p = source + 4;
    for (int i = 0; i < 3; i++) {
        if (*p < '0' || *p > '9') {
            return -1;
        }
        long value = 0;
        while (*p >= '0' && *p <= '9') {
            value = value * 10 + (*p - '0');
            if (value > 1000) {
                return -1;
            }
            p++;
        }
        values[i] = (int)value;
        if (i < 2) {
            if (*p != ':') {
                return -1;
            }
            p++;
        }
    }
    if (*p != '\0' || values[0] < 1 || values[0] > 255 || values[1] < 1 || values[1] > 127 ||
        values[2] > 31) {
        return -1;
    }
    *bus = values[0];
    *dev = values[1];
    *iface = values[2];
    return 0;
}

// The pad output of an SDL source: SDL plays a rumble for the length it is given, and the motor
// output still sends the stop when it is due, so an effect stopped early stops at once.
static int sdl_motor_send(void *ctx, unsigned short strong, unsigned short weak, unsigned short duration_ms) {
    (void)ctx;
    return sdl->rumble(strong, weak, duration_ms);
}

static int sdl_out_open(struct pad_out *o) {
    return motor_out_open(o, sdl_motor_send, NULL, NULL);
}

// Drain every event the source has queued in one read(): an evdev node, or the SDL thread's pipe,
// which carries the same struct input_event batches. Returns -1 when the run must end (the source
// is gone, or the target cannot be written), else 0.
//
// The mode is decided once per batch (maybe_toggle_mouse_mode in the loop); a batch spans
// microseconds, far below the 500ms toggle hold, so processing it under a single mode matches the old
// event-at-a-time loop.
static int source_read(struct mirror_state *s) {
    struct input_event events[EVENT_BATCH_SIZE];
    ssize_t bytes_read = read(s->source_fd, events, sizeof(events));
    if (bytes_read == 0) {
        fprintf(stderr, "source closed\n");
        return -1;
    }
    if (bytes_read < 0) {
        if (errno == EINTR || errno == EAGAIN) {
            return 0;
        }
        fprintf(stderr, "Read error from the source: %s\n", strerror(errno));
        return -1;
    }
    size_t event_count = (size_t)bytes_read / sizeof(struct input_event);
    if (event_count == 0) {
        fprintf(stderr, "Short read from the source: %zd bytes\n", bytes_read);
        return 0;
    }
    if (process_events(s, events, event_count) != 0) {
        fprintf(stderr, "Write error to the target: %s\n", strerror(errno));
        return -1;
    }
    return 0;
}

// The paddles a GameSir reports beside its gamepad. Losing that channel is not losing the pad.
static void read_paddles(struct mirror_state *s) {
    unsigned char report[64];
    struct input_event events[GAMESIR_EVENTS];
    ssize_t size;
    while ((size = read(s->paddles_fd, report, sizeof(report))) > 0) {
        if (!s->paddles_heard && report[0] == GAMESIR_REPORT) {
            s->paddles_heard = 1;
            fprintf(stderr, "gamesir: its own channel is reporting\n");
        }
        int count = gamesir_paddles(&s->paddles_held, report, (size_t)size, events);
        if (count > 0 && process_events(s, events, (size_t)count) != 0) {
            return;  // the target is failing: the pad's own events find out and end the run
        }
    }
    if (size < 0 && (errno == EAGAIN || errno == EINTR)) {
        return;
    }
    fprintf(stderr, "gamesir: its own channel closed; the paddles are gone\n");
    memset(report, 0, sizeof(report));
    report[0] = 0x10;
    int count = gamesir_paddles(&s->paddles_held, report, sizeof(report), events);
    if (count > 0) {
        process_events(s, events, (size_t)count);
    }
    close(s->paddles_fd);
    s->paddles_fd = -1;
}

enum input_driver { INPUT_DRIVER_AUTO, INPUT_DRIVER_SDL, INPUT_DRIVER_KERNEL };

// How long SDL may take to open a pad (its driver's handshake included) before the kernel takes it.
static const int SDL_OPEN_TIMEOUT_MS = 3000;

// --input-driver: auto (SDL when it has a driver for the pad, else the kernel) and sdl behave alike
// for now: both fall back to the kernel. kernel never starts SDL.
static int parse_input_driver(const char *value, int *out) {
    if (strcmp(value, "auto") == 0) {
        *out = INPUT_DRIVER_AUTO;
    } else if (strcmp(value, "sdl") == 0) {
        *out = INPUT_DRIVER_SDL;
    } else if (strcmp(value, "kernel") == 0) {
        *out = INPUT_DRIVER_KERNEL;
    } else {
        return -1;
    }
    return 0;
}

// Append the nodes the daemon holds to the --hide-node list, each once and only while there is room.
// The daemon hides its own nodes itself: the app could only name them once Android listed them,
// one at a time, and each new name restarted the mirror.
static void add_held_nodes(const char **paths, int *count, int max, char (*held)[64], int held_count) {
    for (int i = 0; i < held_count; i++) {
        int seen = 0;
        for (int j = 0; j < *count && !seen; j++) {
            seen = strcmp(paths[j], held[i]) == 0;
        }
        if (!seen && *count < max) {
            paths[(*count)++] = held[i];
        }
    }
}

static int read_dev_number(const char *path, unsigned out[2]) {
    FILE *f = fopen(path, "r");
    if (f == NULL) {
        return -1;
    }
    const int read = fscanf(f, "%u:%u", &out[0], &out[1]);
    fclose(f);
    return read == 2 ? 0 : -1;
}

// Open a node the firmware deleted from /dev/input by its number. The number is read again once it is open:
// a pad that left meanwhile may have passed it on to another device.
static int open_unlisted_node(const char *sysfs_root, const char *hidraw, const char *path) {
    char event[PATH_MAX];
    snprintf(event, sizeof(event), "%s/class/input/%s/dev", sysfs_root, path + strlen("/dev/input/"));
    unsigned before[2], after[2];
    if (read_dev_number(event, before) != 0) {
        errno = ENOENT;
        return -1;
    }
    // One name for every run, so that whatever a kill leaves the next run takes away.
    int fd = open_input_device("/dev/.input_mirror_own", makedev(before[0], before[1]), O_RDONLY | O_CLOEXEC | O_NONBLOCK);
    if (fd < 0) {
        return -1;
    }
    char now[MAX_SIBLINGS + 1][64];
    int count = sdl_resolve_hidraw_evdevs(sysfs_root, hidraw, now, MAX_SIBLINGS + 1);
    int same = 0;
    for (int i = 0; i < count; i++) {
        same |= strcmp(now[i], path) == 0;
    }
    if (!same || read_dev_number(event, after) != 0 || before[0] != after[0] || before[1] != after[1]) {
        close(fd);
        errno = ENODEV;
        return -1;
    }
    return fd;
}

// Closing one lets go of it, as the daemon's death does.
static void close_unlisted_nodes(struct mirror_state *s) {
    for (int i = 0; i < s->unlisted_count; i++) {
        if (s->unlisted[i].fd >= 0) {
            close(s->unlisted[i].fd);
        }
    }
    s->unlisted_count = 0;
}

// Whether nothing on it is held. An axis is judged only on a gamepad: a motion sensor never rests.
static int node_at_rest(int fd) {
    unsigned long bits[KEY_CNT / (8 * sizeof(unsigned long)) + 1];
    const size_t word = 8 * sizeof(unsigned long);
    memset(bits, 0, sizeof(bits));
    if (ioctl(fd, EVIOCGKEY(sizeof(bits)), bits) < 0) {
        return 0;
    }
    for (size_t i = 0; i < sizeof(bits) / sizeof(bits[0]); i++) {
        if (bits[i] != 0) {
            return 0;
        }
    }
    memset(bits, 0, sizeof(bits));
    if (ioctl(fd, EVIOCGBIT(EV_KEY, sizeof(bits)), bits) < 0 || !(bits[BTN_GAMEPAD / word] >> (BTN_GAMEPAD % word) & 1)) {
        return 1;
    }
    memset(bits, 0, sizeof(bits));
    ioctl(fd, EVIOCGBIT(EV_ABS, sizeof(bits)), bits);
    for (int code = ABS_X; code <= ABS_HAT3Y; code++) {
        struct input_absinfo a;
        if (!(bits[(size_t)code / word] >> ((size_t)code % word) & 1) || ioctl(fd, EVIOCGABS(code), &a) < 0 ||
            a.maximum <= a.minimum) {
            continue;
        }
        const long long travel = (long long)a.maximum - a.minimum;
        const long long from_low = (long long)a.value - a.minimum;
        const long long from_middle = llabs(2 * from_low - travel);  // twice the distance
        // A trigger rests at its low end, and only these codes are ever a trigger's.
        const int trigger = code == ABS_Z || code == ABS_RZ || (code >= ABS_THROTTLE && code <= ABS_BRAKE);
        if (from_middle > travel / 4 && !(trigger && from_low <= travel / 8)) {
            return 0;
        }
    }
    return 1;
}

/*
 * Take the pad's unlisted nodes for ourselves. The firmware's service reads them to feed its copy of the
 * pad, which is hidden anyway, and crashes when many controls change at once.
 *
 * Each only while nothing on it is held: the service would never read the release, and its copy would come
 * back after the mirror with that button down. A node the firmware has taken itself stays the firmware's.
 */
static void hold_unlisted_nodes(struct mirror_state *s) {
    for (int i = 0; i < s->unlisted_count; i++) {
        struct unlisted_node *n = &s->unlisted[i];
        if (n->fd < 0 || n->held || !node_at_rest(n->fd)) {
            continue;
        }
        if (ioctl(n->fd, EVIOCGRAB, 1) < 0) {
            fprintf(stderr, "sdl: cannot hold %s (%s); the run goes on without it\n", n->path, strerror(errno));
            close(n->fd);
            n->fd = -1;
        } else if (!node_at_rest(n->fd)) {  // pressed in between
            ioctl(n->fd, EVIOCGRAB, 0);
        } else {
            n->held = 1;
            fprintf(stderr, "sdl: holding %s by its number\n", n->path);
        }
    }
    s->unlisted_next_ms = now_ms() + UNLISTED_RETRY_MS;
}

// Everything open_source opened, closed again on a start that goes no further.
static void close_source(struct mirror_state *s) {
    if (s->sdl_active) {
        sdl_source_stop(s);
    }
    if (s->source_fd >= 0) {
        close(s->source_fd);
        s->source_fd = -1;
    }
    if (s->grab_fd >= 0) {
        close(s->grab_fd);
        s->grab_fd = -1;
    }
    if (s->paddles_fd >= 0) {
        close(s->paddles_fd);
        s->paddles_fd = -1;
    }
    for (int i = 0; i < s->sibling_count; i++) {
        close(s->sibling_fds[i]);
    }
    s->sibling_count = 0;
    close_unlisted_nodes(s);
}

// `node` when it is one of the nodes in `owned` (the daemon holds it, so it may be hidden whatever its
// vendor), else `fallback`, the source's own.
static dev_t own_rdev_for(const dev_t *owned, int count, dev_t node, dev_t fallback) {
    for (int i = 0; i < count; i++) {
        if (owned[i] == node) {
            return node;
        }
    }
    return fallback;
}

static void hide_checked(const char *path, struct hidden_node *slot, unsigned short vendor, const dev_t *owned,
                         int owned_count, dev_t source_rdev, dev_t target_rdev, const struct hidden_record *record) {
    struct stat st;
    dev_t own = source_rdev;
    if (stat(path, &st) == 0) {
        own = own_rdev_for(owned, owned_count, st.st_rdev, source_rdev);
    }
    hide_node(path, slot, vendor, own, target_rdev, record);
}

// "sdl:<path>#<n>", as the scan lists a pad: SDL's device path and the pad's order there (0-15).
static int parse_sdl_source(const char *source, char *path, size_t path_size, int *index) {
    if (strncmp(source, "sdl:", 4) != 0) {
        return -1;
    }
    const char *rest = source + 4;
    const char *hash = strrchr(rest, '#');
    if (hash == NULL || hash == rest || (size_t)(hash - rest) >= path_size) {
        return -1;
    }
    const char *digits = hash + 1;
    int value = 0;
    if (*digits == '\0' || strlen(digits) > 2) {
        return -1;
    }
    for (const char *p = digits; *p != '\0'; p++) {
        if (*p < '0' || *p > '9') {
            return -1;
        }
        value = value * 10 + (*p - '0');
    }
    if (value > 15) {
        return -1;
    }
    memcpy(path, rest, (size_t)(hash - rest));
    path[hash - rest] = '\0';
    *index = value;
    return 0;
}

/*
 * Try to have SDL read the source: an evdev node through its pad's hidraw node, a "usb:" source
 * through libusb. Returns 0 with `source_fd` set to SDL's event pipe, or -1 when the kernel is to
 * read it (driver "kernel", no HIDAPI device behind the source, or SDL did not open it in time).
 *
 * A USB interface is recorded BEFORE SDL starts, because SDL detaches its kernel driver: a KILL
 * from then on leaves the record the heal uses to give the pad back.
 */
static int choose_sdl(struct mirror_state *s, const char *source_path, const char *sysfs_root, int driver) {
    snprintf(s->input_driver, sizeof(s->input_driver), "kernel");
    s->open_pad[0] = '\0';
    if (driver == INPUT_DRIVER_KERNEL) {
        return -1;
    }
    char path[256];
    int index = -1;
    int bus = 0, dev = 0, iface = 0;
    int usb = parse_usb_source(source_path, &bus, &dev, &iface) == 0;
    if (parse_sdl_source(source_path, path, sizeof(path), &index) == 0) {
        // Named as the scan listed it. A libusb device is recorded like a usb: source.
        usb = sdl_usb_numbers(sysfs_root, path, &bus, &dev, &iface) == 0;
        if (usb && usb_state_write(s->usb_state_path, bus, dev, iface) != 0) {
            fprintf(stderr, "sdl: cannot record the USB pad; not handing it to SDL\n");
            return -1;
        }
    } else if (usb) {
        if (sdl_resolve_usb(sysfs_root, bus, dev, iface, path, sizeof(path)) != 0) {
            return -1;
        }
        if (usb_state_write(s->usb_state_path, bus, dev, iface) != 0) {
            fprintf(stderr, "sdl: cannot record the USB pad; not handing it to SDL\n");
            return -1;
        }
    } else {
        const char *name = strrchr(source_path, '/');
        name = name != NULL ? name + 1 : source_path;
        if (sdl_resolve_evdev(sysfs_root, name, path, sizeof(path)) != 0) {
            return -1;  // no hidraw node: not a pad SDL has a HIDAPI driver for
        }
    }
    struct sdl_info info;
    memset(&info, 0, sizeof(info));
    int fd = sdl->start(path, index, SDL_OPEN_TIMEOUT_MS, &info);
    if (fd < 0) {
        // start() has stopped SDL already, so a detached driver is back: the record is settled.
        if (usb && s->usb_state_path != NULL) {
            unlink(s->usb_state_path);
        }
        fprintf(stderr, "sdl: did not open %s; the kernel driver reads %s\n", path, source_path);
        return -1;
    }
    s->source_fd = fd;
    s->sdl_active = 1;
    s->sdl_usb = usb;
    s->sdl_can_rumble = info.can_rumble;
    s->has_touchpad = info.has_touchpad && !(sdl_map_quirks_for_guid(info.guid) & SDLM_QUIRK_TOUCH_IS_R4);
    snprintf(s->input_driver, sizeof(s->input_driver), "sdl %s", info.driver);
    char syspath[256] = "";
    if (sdl_syspath(sysfs_root, path, syspath, sizeof(syspath)) != 0) {
        syspath[0] = '\0';
    }
    char channel[64];
    if (info.vendor == GAMESIR_VENDOR && gamesir_channel(sysfs_root, syspath, channel, sizeof(channel)) == 0) {
        s->paddles_fd = open(channel, O_RDONLY | O_CLOEXEC | O_NONBLOCK);
        if (s->paddles_fd >= 0) {
            info.buttons |= 1u << SDLM_BUTTON_LEFT_PADDLE1 | 1u << SDLM_BUTTON_RIGHT_PADDLE1;
        }
        fprintf(stderr, "gamesir: paddles on %s%s\n", channel, s->paddles_fd >= 0 ? "" : " cannot be read");
    }
    sdl_map_extras_line(sdl_map_quirks_for_guid(info.guid), info.buttons, s->extras, sizeof(s->extras));
    if (sdl_scan_format(&info, path, info.n, syspath, s->open_pad, sizeof(s->open_pad)) < 0) {
        s->open_pad[0] = '\0';
    }
    fprintf(stderr, "sdl: reading %s through %s (%s, %04x:%04x)\n", source_path, path, info.driver,
            info.vendor, info.product);
    return 0;
}

/*
 * Open the source: through SDL when it has a driver for the pad, else the evdev node itself. Returns
 * 0 with `source_fd` set (and, under SDL, `grab_fd` the evdev node it keeps), or -1 having said why.
 *
 * A "usb:" or "sdl:" source has no kernel path: the first is a pad no kernel driver here reads (or
 * reads without rumble), the second a pad as SDL listed it. Without SDL the run ends with "no
 * driver" and the supervisor holds, as for any start that fails.
 */
static int open_source(struct mirror_state *s, const char *source_path, const char *sysfs_root, int driver) {
    int bus = 0, dev = 0, iface = 0, index = 0;
    char sdl_path[256];
    const int usb = parse_usb_source(source_path, &bus, &dev, &iface) == 0;
    const int named = parse_sdl_source(source_path, sdl_path, sizeof(sdl_path), &index) == 0;
    if (usb || named) {
        // A claim a crashed daemon left is handed back to the kernel first, so this one starts clean.
        usb_heal_from_state(s->usb_state_path);
    }
    if (choose_sdl(s, source_path, sysfs_root, driver) == 0) {
        if (usb) {
            return 0;
        }
        if (named) {
            // The pad's own evdev nodes, if the firmware left them: held like an evdev source's, so
            // Android never reads the pad twice (its kernel driver may even misread the reports
            // SDL's driver switches it to) and --hide-node may hide them. Optional: the firmware
            // deletes a republished pad's, whose twin is hidden by vendor.
            char events[MAX_SIBLINGS + 1][64];
            const char *base = strncmp(sdl_path, "/dev/", 5) == 0 ? sdl_path + 5 : NULL;
            int found = base != NULL ? sdl_resolve_hidraw_evdevs(sysfs_root, base, events, MAX_SIBLINGS + 1) : 0;
            for (int i = 0; i < found; i++) {
                int fd = open(events[i], O_RDONLY | O_CLOEXEC | O_NONBLOCK);
                if (fd < 0 && errno == ENOENT && (fd = open_unlisted_node(sysfs_root, base, events[i])) >= 0) {
                    struct unlisted_node *n = &s->unlisted[s->unlisted_count++];
                    *n = (struct unlisted_node){.fd = fd};
                    memcpy(n->path, events[i], sizeof(n->path));
                    continue;
                }
                if (fd < 0) {
                    fprintf(stderr, "sdl: cannot hold %s (%s); the run goes on without it\n", events[i], strerror(errno));
                    continue;
                }
                memcpy(s->held_paths[s->held_count++], events[i], sizeof(events[i]));
                if (s->grab_fd < 0) {
                    s->grab_fd = fd;
                } else {
                    s->sibling_fds[s->sibling_count++] = fd;
                }
            }
            return 0;
        }
        // The pad's evdev node stays ours: grabbed and hidden, so Android never sees it twice.
        s->grab_fd = open(source_path, O_RDONLY | O_CLOEXEC | O_NONBLOCK);
        if (s->grab_fd < 0) {
            fprintf(stderr, "Failed to open source %s: %s\n", source_path, strerror(errno));
            sdl_source_stop(s);
            return -1;
        }
        return 0;
    }
    if (usb || named || strncmp(source_path, "sdl:", 4) == 0) {
        fprintf(stderr, "no driver for %s: SDL did not open it\n", source_path);
        return -1;
    }
    s->source_fd = open(source_path, O_RDONLY | O_CLOEXEC);
    if (s->source_fd < 0) {
        fprintf(stderr, "Failed to open source %s: %s\n", source_path, strerror(errno));
        return -1;
    }
    return 0;
}

#define POLL_SLOTS 5

// Where each watched fd sits in the poll set; -1 when it is not watched.
struct poll_index {
    int source;
    int grab;
    int control;
    int sink;
    int paddles;
};

// The fds the loop waits on: the source (and, under SDL, the evdev node it keeps grabbed), the
// control fifo, and the rumble sink. Rebuilt every pass, so a reload never drops the source.
static int build_poll_set(const struct mirror_state *s, struct pollfd *fds, struct poll_index *at) {
    memset(fds, 0, sizeof(*fds) * POLL_SLOTS);
    at->grab = at->control = at->sink = at->paddles = -1;
    int count = 0;
    fds[count].fd = s->source_fd;
    fds[count].events = POLLIN;
    at->source = count++;
    if (s->grab_fd >= 0) {
        fds[count].fd = s->grab_fd;
        fds[count].events = POLLIN;
        at->grab = count++;
    }
    if (s->control_fd >= 0) {
        fds[count].fd = s->control_fd;
        fds[count].events = POLLIN;
        at->control = count++;
    }
    if (rumble_sink_active(&s->sink)) {
        fds[count].fd = s->sink.fd;
        fds[count].events = POLLIN;
        at->sink = count++;
    }
    if (s->paddles_fd >= 0) {
        fds[count].fd = s->paddles_fd;
        fds[count].events = POLLIN;
        at->paddles = count++;
    }
    return count;
}

// How long a scan lets SDL's drivers finish their handshakes before it lists the pads.
static const int SCAN_SETTLE_MS = 1000;

static void print_scanned_pad(const struct sdl_info *info, const char *path, int n, void *ctx) {
    (void)ctx;
    if (!sdl_scan_wants(info, path)) {
        return;
    }
    char syspath[256] = "";
    if (sdl_syspath("/sys", path, syspath, sizeof(syspath)) != 0) {
        syspath[0] = '\0';
    }
    char line[768];
    if (sdl_scan_format(info, path, n, syspath, line, sizeof(line)) > 0) {
        fputs(line, stdout);
    }
}

// --scan [--skip PATH]: list the pads SDL can drive (see sdl_scan.h), leaving PATH, the pad a
// running mirror reads, unopened.
static int run_scan(int argc, char **argv) {
    const char *skip = NULL;
    for (int i = 2; i < argc; i++) {
        if (strcmp(argv[i], "--skip") == 0 && i + 1 < argc) {
            skip = argv[++i];
        } else {
            fprintf(stderr, "--scan: unknown argument %s\n", argv[i]);
            return EXIT_FAILURE;
        }
    }
    int scanned = sdl->scan(SCAN_SETTLE_MS, skip, print_scanned_pad, NULL);
    fflush(stdout);
    return scanned == 0 ? EXIT_SUCCESS : EXIT_FAILURE;
}

static void begin_capture(struct mirror_state *s, enum capture_want want) {
    // The step swallows every release, so whatever is held now would stay held in the game behind it.
    quick_menu_close(&s->menu, 1);
    release_target_holds(s);
    mouse_release_clicks(&s->mouse);
    capture_begin(&s->capture, want, now_ms());
    reset_combos(s);
}

static void run_control(struct mirror_state *s, enum control_command command, const char *config_path) {
    switch (command) {
        case CONTROL_CAPTURE_BUTTON:
            begin_capture(s, CAPTURE_BUTTON);
            break;
        case CONTROL_CAPTURE_STICK:
            begin_capture(s, CAPTURE_STICK);
            break;
        case CONTROL_CAPTURE_CHORD:
            begin_capture(s, CAPTURE_CHORD);
            break;
        case CONTROL_CAPTURE_OFF:
            capture_end(&s->capture);
            reset_combos(s);
            break;
        case CONTROL_MONITOR_ON:
            monitor_begin(&s->capture, now_ms());
            monitor_ranges(&s->capture, s->target_axes, s->abs_last);
            break;
        case CONTROL_MONITOR_OFF:
            monitor_end(&s->capture);
            break;
        case CONTROL_RUMBLE_TEST:
            pad_out_rumble(&s->pad, 0xffff, 0xffff, 500);
            break;
        case CONTROL_MENU_KEEP:
            quick_menu_keep(&s->menu, now_ms());
            break;
        case CONTROL_MENU_CLOSE:
            close_menu(s, 0);
            break;
        case CONTROL_RELOAD: {
            struct config running;
            running_config(s, &running);
            struct config next = running;
            if (parse_config(config_path, &running, &next) == 0) {
                apply_config(s, &next);
            } else {
                // Keep running exactly as we were. The app notices because the generation it is
                // waiting for never shows up in the heartbeat, and can put its toggle back.
                fprintf(stderr, "reload: keeping the running config\n");
            }
            break;
        }
        case CONTROL_NONE:
            break;
    }
}

/*
 * A mirror holds a lock on its target for as long as it lives, and the kernel drops it however it dies. So a
 * heal can tell a dead mirror's leftovers from the next one's: it holds the same lock while it works.
 * 0 when it is ours, or when this kernel will not lock a device at all; -1 when somebody else has it.
 */
static int lock_target(int fd, int patience_ms) {
    while (flock(fd, LOCK_EX | LOCK_NB) != 0) {
        if (errno == EINTR) {
            continue;
        }
        if (errno != EWOULDBLOCK) {
            return 0;
        }
        if (patience_ms <= 0) {
            return -1;
        }
        usleep(10000);
        patience_ms -= 10;
    }
    return 0;
}

// Let go of what a killed mirror was holding on the handheld's own pad: the kernel keeps the last value
// written to it, so without this a game goes on seeing the button down until the next mirror starts.
// -1 when a live mirror has that pad: then the records are its own, and nothing is to be put back.
static int release_recorded_target(const char *state_path) {
    struct recorded_target was;
    if (read_recorded_target(state_path, &was) != 0) {
        return 0;
    }
    static struct mirror_state s;
    init_state(&s);
    s.target_fd = open(was.path, O_RDWR | O_CLOEXEC);
    if (s.target_fd >= 0 && lock_target(s.target_fd, 0) != 0) {
        close(s.target_fd);
        return -1;
    }
    struct input_id id;
    // Numbers move after a reboot: only the same pad.
    if (s.target_fd >= 0 && ioctl(s.target_fd, EVIOCGID, &id) == 0 && id.vendor == was.vendor && id.product == was.product) {
        query_axis_ranges(s.target_fd, s.target_axes);
        settle_target_rest(s.target_axes);
        reset_target(&s);
    }
    // Left open: the lock lasts until the heal is done.
    return 0;
}

// Put back what a crashed session left behind: hidden nodes first (a pad missing from every game is
// the worse loss), then a USB pad it took from its kernel driver, then the vibration setting. Any of
// the files may be absent.
static int heal(const char *hidden_state_path, const char *rumble_state_path, const char *usb_state_path) {
    if (release_recorded_target(hidden_state_path) != 0) {
        fprintf(stderr, "heal: a mirror is running, nothing to put back\n");
        return 0;
    }
    restore_from_state_file(hidden_state_path);
    usb_heal_from_state(usb_state_path);
    return vibrate_setting_restore(rumble_state_path) == 0 ? 0 : -1;
}

int main(int argc, char **argv) {
    // Scan mode (no mirroring): list the pads SDL can drive, see sdl_scan.h.
    if (argc >= 2 && strcmp(argv[1], "--scan") == 0) {
        return run_scan(argc, argv);
    }

    // Heal mode (no mirroring): restore nodes a crashed session left hidden and the vibration
    // setting it changed, then exit. Invoked as
    // `input_mirror --heal [--hidden-state-file PATH] [--rumble-state-file PATH] [--usb-state-file PATH]`. Detected up front
    // so the source/target positional args aren't required.
    {
        int healing = 0;
        const char *state = NULL;
        const char *rumble_state = NULL;
        const char *usb_state = NULL;
        for (int i = 1; i < argc; i++) {
            if (strcmp(argv[i], "--heal") == 0) {
                healing = 1;
            } else if (strcmp(argv[i], "--hidden-state-file") == 0 && i + 1 < argc) {
                state = argv[++i];
            } else if (strcmp(argv[i], "--rumble-state-file") == 0 && i + 1 < argc) {
                rumble_state = argv[++i];
            } else if (strcmp(argv[i], "--usb-state-file") == 0 && i + 1 < argc) {
                usb_state = argv[++i];
            }
        }
        if (healing) {
            // A heal takes milliseconds, but its middle — a node staged outside /dev/input and not yet
            // linked in — must not be cut short: the app stops every input_mirror by name, a heal
            // included. Ignoring the polite signals lets it finish; SIGKILL still ends it.
            signal(SIGTERM, SIG_IGN);
            signal(SIGINT, SIG_IGN);
            signal(SIGHUP, SIG_IGN);
            heal(state, rumble_state, usb_state);
            return EXIT_SUCCESS;
        }
    }

    if (argc < 3) {
        fprintf(stderr, "Usage: %s /dev/input/eventSOURCE /dev/input/eventTARGET [--home-as-back] [--combo-hold-kill-app] [--virtual-mouse] [--nintendo-layout] [--hide-node PATH]... [--hidden-state-file PATH] [--rumble-state-file PATH] [--usb-state-file PATH] [--input-driver auto|sdl|kernel] [--config-file PATH] [--control-fifo PATH] [--capture-file PATH] [--menu-file PATH] [--pid-file PATH] [--heartbeat-file PATH]\n       %s --heal [--hidden-state-file PATH] [--rumble-state-file PATH] [--usb-state-file PATH]\n       %s --scan [--skip PATH]\n", argv[0], argv[0], argv[0]);
        return EXIT_FAILURE;
    }

    const char *source_path = argv[1];
    const char *target_path = argv[2];
    const char *pid_file_path = NULL;
    const char *heartbeat_file_path = NULL;
    const char *hidden_state_path = NULL;
    const char *rumble_state_path = NULL;
    const char *usb_state_path = NULL;
    const char *config_path = NULL;
    const char *control_fifo_path = NULL;
    const char *capture_file_path = NULL;
    const char *menu_file_path = NULL;
    int home_as_back = 0;
    int combo_hold_kill_app = 0;
    int virtual_mouse = 0;
    int nintendo_layout = 0;
    int input_driver = INPUT_DRIVER_AUTO;
    const char *hide_paths[MAX_HIDE_NODES];
    int hide_count = 0;

    for (int index = 3; index < argc; index++) {
        if (strcmp(argv[index], "--home-as-back") == 0) {
            home_as_back = 1;
            continue;
        }

        if (strcmp(argv[index], "--hidden-state-file") == 0 && index + 1 < argc) {
            hidden_state_path = argv[++index];
            continue;
        }

        if (strcmp(argv[index], "--rumble-state-file") == 0 && index + 1 < argc) {
            rumble_state_path = argv[++index];
            continue;
        }

        if (strcmp(argv[index], "--usb-state-file") == 0 && index + 1 < argc) {
            usb_state_path = argv[++index];
            continue;
        }

        if (strcmp(argv[index], "--input-driver") == 0 && index + 1 < argc) {
            if (parse_input_driver(argv[++index], &input_driver) != 0) {
                fprintf(stderr, "Unknown input driver: %s\n", argv[index]);
                return EXIT_FAILURE;
            }
            continue;
        }

        if (strcmp(argv[index], "--hide-node") == 0 && index + 1 < argc) {
            if (hide_count < MAX_HIDE_NODES) {
                hide_paths[hide_count++] = argv[++index];
            } else {
                index++;  // drop the value; capacity reached
            }
            continue;
        }

        if (strcmp(argv[index], "--combo-hold-kill-app") == 0) {
            combo_hold_kill_app = 1;
            continue;
        }

        if (strcmp(argv[index], "--virtual-mouse") == 0) {
            virtual_mouse = 1;
            continue;
        }

        if (strcmp(argv[index], "--nintendo-layout") == 0) {
            nintendo_layout = 1;
            continue;
        }

        if (strcmp(argv[index], "--config-file") == 0 && index + 1 < argc) {
            config_path = argv[++index];
            continue;
        }

        if (strcmp(argv[index], "--control-fifo") == 0 && index + 1 < argc) {
            control_fifo_path = argv[++index];
            continue;
        }

        if (strcmp(argv[index], "--capture-file") == 0 && index + 1 < argc) {
            capture_file_path = argv[++index];
            continue;
        }

        if (strcmp(argv[index], "--menu-file") == 0 && index + 1 < argc) {
            menu_file_path = argv[++index];
            continue;
        }

        if (strcmp(argv[index], "--pid-file") == 0 && index + 1 < argc) {
            pid_file_path = argv[++index];
            continue;
        }

        if (strcmp(argv[index], "--heartbeat-file") == 0 && index + 1 < argc) {
            heartbeat_file_path = argv[++index];
            continue;
        }

        fprintf(stderr, "Unknown argument: %s\n", argv[index]);
        return EXIT_FAILURE;
    }

    signal(SIGINT, handle_signal);
    signal(SIGTERM, handle_signal);
    signal(SIGHUP, handle_signal);
    // Auto-reap the short-lived children spawned by run_detached so they never linger as zombies.
    signal(SIGCHLD, SIG_IGN);

    struct mirror_state s;
    init_state(&s);
    s.heartbeat_file_path = heartbeat_file_path;
    s.rumble_state_path = rumble_state_path;
    s.usb_state_path = usb_state_path;
    s.home_as_back = home_as_back;
    s.combo_hold_kill_app = combo_hold_kill_app;
    s.virtual_mouse = virtual_mouse;
    s.swap_nintendo_layout = nintendo_layout;
    s.capture.first_axis = -1;
    s.capture.log_path = capture_file_path;
    s.menu.log_path = menu_file_path;

    // Announced before the source opens: SDL's handshake can take seconds, and an app that sees no
    // pid file and no heartbeat by then takes the start for failed and launches another daemon.
    write_pid_file(pid_file_path);
    write_heartbeat(&s);

    s.target_fd = open(target_path, O_RDWR | O_CLOEXEC);
    if (s.target_fd < 0) {
        fprintf(stderr, "Failed to open target %s: %s\n", target_path, strerror(errno));
        remove_run_files(&s, pid_file_path);
        return EXIT_FAILURE;
    }
    // Before anything of the pad's is touched: a heal of the last mirror may still be putting it back. Not for
    // ever, though: two mirrors is what the app sees to.
    lock_target(s.target_fd, 2000);

    if (strncmp(source_path, "sdl:", 4) == 0) {
        // An sdl: source holds every node of its pad, found by name now: a node a crashed session
        // left hidden must be back first, or it is missed and left for Android to read.
        restore_from_state_file(hidden_state_path);
    }
    if (open_source(&s, source_path, "/sys", input_driver) != 0) {
        remove_run_files(&s, pid_file_path);
        return EXIT_FAILURE;
    }
    if (!keep_running) {
        // Stopped while the pad was opening: leave now, before anything is grabbed or hidden.
        close_source(&s);
        remove_run_files(&s, pid_file_path);
        return EXIT_SUCCESS;
    }
    // The node to grab and hide as our own source: the evdev source, or the node SDL's pad keeps.
    const int grab_target = s.sdl_active ? s.grab_fd : s.source_fd;

    struct input_id target_id;
    memset(&target_id, 0, sizeof(target_id));
    int have_target_id = ioctl(s.target_fd, EVIOCGID, &target_id) == 0;
    const unsigned short hide_vendor = hide_vendor_for_target(have_target_id, target_id.vendor);
    record_target(target_path, target_id.vendor, target_id.product);

    // Read both devices while the source is still ungrabbed: which source axes drive the pointer, and
    // each side's axis travel and resting value. Done unconditionally, even with the virtual mouse
    // off: the setting can be turned ON at runtime through a config reload, and by then this is the
    // only chance we had — the pad is grabbed and its rest values long since moved.
    //
    // The travel is what lets a remapped axis be rescaled between controllers that disagree about
    // their ranges (a trigger reporting 0..255 into one expecting -32767..32767, say).
    if (s.sdl_active) {
        // SDL's gamepad API has one travel for every pad: the one sdl_map writes.
        sdl_axis_ranges(s.source_axes);
        mouse_bind_axis_ranges(&s.mouse, s.source_axes);
    } else {
        mouse_bind_source_axes(&s.mouse, s.source_fd);
        query_axis_ranges(s.source_fd, s.source_axes);
    }
    query_axis_ranges(s.target_fd, s.target_axes);
    settle_target_rest(s.target_axes);
    for (int code = 0; code < ABS_CNT; code++) {
        // The capture step measures deflection from the SOURCE's rest; the target side starts out
        // believing its own rest, which is what release_target_holds puts it back to.
        s.abs_neutral[code] = s.source_axes[code].rest;
        s.abs_last[code] = s.target_axes[code].rest;
    }
    reset_target(&s);

    // A config file, when present, is the authority; the command-line flags are only what to start
    // from if it is missing or unreadable. Reading it here also means a daemon restarted for an
    // unrelated reason (a reconnect, a crash) comes back with whatever the user last chose rather
    // than with the flags of whichever launch happened to create it.
    if (config_path != NULL) {
        struct config from_flags;
        running_config(&s, &from_flags);
        struct config initial = from_flags;
        if (parse_config(config_path, &from_flags, &initial) == 0) {
            apply_config(&s, &initial);
        }
    }

    s.control_fd = open_control_fifo(control_fifo_path);

    // Create the touch helper on every mirror start, regardless of the virtual-mouse setting: it is
    // what hides the cursor on mouse-mode exit when enabled, and mouse mode can be switched on live.
    // Created once and kept for the whole session, so it has long been enumerated when it is needed.
    mouse_create_touch_device(&s.mouse);

    // A USB interface SDL holds is already ours alone; an evdev node needs the grab.
    if (grab_target >= 0 && ioctl(grab_target, EVIOCGRAB, 1) < 0) {
        fprintf(stderr, "Failed to grab source %s: %s\n", source_path, strerror(errno));
        mouse_destroy(&s.mouse);
        if (s.control_fd >= 0) {
            close(s.control_fd);
        }
        close(s.target_fd);
        close_source(&s);
        remove_run_files(&s, pid_file_path);
        return EXIT_FAILURE;
    }
    for (int i = 0; i < s.sibling_count; i++) {
        if (ioctl(s.sibling_fds[i], EVIOCGRAB, 1) < 0) {
            fprintf(stderr, "sdl: cannot grab a node of the pad: %s\n", strerror(errno));
        }
    }

    hold_unlisted_nodes(&s);

    s.running = 1;
    if (!s.sdl_active) {
        battery_start(source_path);
    }
    write_heartbeat(&s);

    // Heal anything a previous crashed session left hidden before we hide this session's set —
    // self-cleaning across hard kills, independent of which controller is now connected.
    restore_from_state_file(hidden_state_path);

    // Hide requested duplicate nodes now that the mirror is committed (source grabbed). Done after
    // the grab so a failed start never disturbs the framework's device list. Record the hidden set
    // so a crash before clean exit can be healed.
    struct hidden_node hidden[MAX_HIDE_NODES];
    memset(hidden, 0, sizeof(hidden));
    // The grabbed source's device number: a node carrying it is our own source by construction, so it
    // may be hidden whatever its vendor (see hide_node).
    struct stat source_st;
    const int rdev_fd = s.sdl_active ? s.grab_fd : s.source_fd;
    dev_t source_rdev = rdev_fd >= 0 && fstat(rdev_fd, &source_st) == 0 ? source_st.st_rdev : 0;
    // The target carries the hide vendor by definition, so the vendor check alone would let it go:
    // it is named here to be refused outright.
    struct stat target_st;
    dev_t target_rdev = fstat(s.target_fd, &target_st) == 0 ? target_st.st_rdev : 0;
    add_held_nodes(hide_paths, &hide_count, MAX_HIDE_NODES, s.held_paths, s.held_count);
    // Under SDL, every node of the pad we hold counts as our own.
    dev_t owned[MAX_SIBLINGS + 1];
    int owned_count = 0;
    for (int i = 0; i < s.sibling_count; i++) {
        struct stat st;
        if (fstat(s.sibling_fds[i], &st) == 0) {
            owned[owned_count++] = st.st_rdev;
        }
    }
    struct hidden_record record = {hidden_state_path, hidden, hide_count};
    for (int i = 0; i < hide_count; i++) {
        hide_checked(hide_paths[i], &hidden[i], hide_vendor, owned, owned_count, source_rdev, target_rdev, &record);
    }
    write_hidden_state(hidden_state_path, hidden, hide_count);

    // Rumble is a bonus on top of the mirror: a pad we cannot drive just gets none.
    int pad_opened;
    if (s.sdl_active) {
        pad_opened = s.sdl_can_rumble ? sdl_out_open(&s.pad) : -1;
    } else {
        pad_opened = pad_out_open(&s.pad, s.source_fd);
    }
    pad_out_set_strength(&s.pad, s.rumble_strength);
    if (pad_opened == 0 && s.activation_buzz) {
        pad_out_rumble(&s.pad, 0x8000, 0x8000, 250);
    }
    // A setting a previous daemon left switched on is recorded in the state file still, and
    // rumble_sync keeps that record rather than writing its own over it.
    s.rumble_started = 1;
    rumble_sync(&s);
    write_heartbeat(&s);

    while (keep_running) {
        int timeout_ms = compute_loop_timeout(&s);

        long long heartbeat_now_ms = now_ms();
        if (heartbeat_now_ms >= s.unlisted_next_ms && unlisted_waiting(&s)) {
            hold_unlisted_nodes(&s);
        }
        // A daemon left capturing forwards nothing, so an app that died mid-wizard would leave the
        // controller mute with no way to revive it from the controller itself.
        if (capture_expired(&s.capture, heartbeat_now_ms)) {
            fprintf(stderr, "capture: no command in 30s; resuming forwarding\n");
            capture_end(&s.capture);
            reset_combos(&s);
        }
        if (monitor_expired(&s.capture, heartbeat_now_ms)) {
            fprintf(stderr, "monitor: no command in 30s; stopping the echo\n");
            monitor_end(&s.capture);
        }
        if (heartbeat_now_ms - s.last_heartbeat_ms >= HEARTBEAT_INTERVAL_MS) {
            write_heartbeat(&s);
            s.last_heartbeat_ms = heartbeat_now_ms;
        }

        if (s.mouse.mode && !s.menu.open) {
            mouse_emit_frame(&s.mouse);
        }

        // Watch the source and the control fifo together. Adding the fifo here rather than checking
        // it on a timer is what keeps a settings change effectively instant while leaving the grab,
        // and the forwarding path, completely untouched.
        struct pollfd fds[POLL_SLOTS];
        struct poll_index at;
        int poll_count = build_poll_set(&s, fds, &at);
        const int control_index = at.control;
        const int sink_index = at.sink;

        int poll_result = poll(fds, (nfds_t)poll_count, timeout_ms);
        if (poll_result < 0) {
            if (errno == EINTR) {
                continue;
            }
            fprintf(stderr, "Poll error from %s: %s\n", source_path, strerror(errno));
            break;
        }

        if (sink_index >= 0 && fds[sink_index].revents != 0) {
            if (rumble_sink_handle(&s.sink) != 0) {
                fprintf(stderr, "rumble: sink failed; rumble off\n");
                rumble_stop(&s);
                s.rumble_state = RUMBLE_OFF;
            }
        }

        // A usbfs rumble ends here, not in a kernel timer.
        motor_out_tick(&s.pad, now_ms());

        // Both holds may complete with or without a new event, so check them on every loop.
        maybe_toggle_mouse_mode(&s);
        maybe_fire_kill_combo(&s);
        maybe_fire_close_shortcut(&s);
        maybe_toggle_menu(&s);
        finish_menu_tap(&s);
        if (quick_menu_expired(&s.menu, now_ms())) {
            fprintf(stderr, "menu: nobody is showing it; resuming forwarding\n");
            close_menu(&s, 1);
        }

        // Settings first: applying them before this batch of events means the events are handled
        // under the config the user has already asked for, never under the one they just replaced.
        if (control_index >= 0 && (fds[control_index].revents & POLLIN)) {
            struct control_queue queue;
            drain_control(s.control_fd, &queue);
            const struct late_hides *late = &queue.late;
            for (int i = 0; i < late->count; i++) {
                // Already hidden and not back: hiding it again would only lose its record.
                int slot = access(late->paths[i], F_OK) == 0 ? hide_slot_for(hidden, &hide_count, late->paths[i]) : -1;
                if (slot < 0) {
                    fprintf(stderr, "hide: nothing to do for %s\n", late->paths[i]);
                    continue;
                }
                record.count = hide_count;
                hide_checked(late->paths[i], &hidden[slot], hide_vendor, owned, owned_count, source_rdev, target_rdev, &record);
                fprintf(stderr, "hide: %s %s\n", late->paths[i], hidden[slot].active ? "hidden live" : "not hidden");
            }
            if (late->count > 0) {
                write_hidden_state(hidden_state_path, hidden, hide_count);
            }
            for (int i = 0; i < queue.count; i++) {
                run_control(&s, queue.items[i], config_path);
            }
        }
        if (at.paddles >= 0 && fds[at.paddles].revents != 0) {
            read_paddles(&s);
        }
        // The controller went away: unplugged, powered off, or dropped its Bluetooth link.
        //
        // This has to end the run rather than be waited out. A dead source never reports POLLIN
        // again, only POLLERR/POLLHUP, so treating "not readable" as "nothing to do" left the daemon
        // spinning forever — alive, still beating its heartbeat, still holding the node hidden, and
        // forwarding nothing. The app read that heartbeat and reported a healthy mirror, which is the
        // worst possible answer: the user sees "on" and the pad does nothing. Leaving through the
        // normal shutdown puts the hidden node back and lets the supervisor start a fresh daemon on
        // whatever node the controller comes back as.
        if (fds[at.source].revents & (POLLERR | POLLHUP | POLLNVAL)) {
            fprintf(stderr, "source %s went away (revents 0x%x); shutting down\n",
                    source_path, fds[at.source].revents);
            break;
        }
        if (at.grab >= 0) {
            // The node SDL's pad keeps: its events are already coming through SDL. Drop them, and
            // treat its loss like the source's.
            if (fds[at.grab].revents & (POLLERR | POLLHUP | POLLNVAL)) {
                fprintf(stderr, "source %s went away (revents 0x%x); shutting down\n",
                        source_path, fds[at.grab].revents);
                break;
            }
            if (fds[at.grab].revents & POLLIN) {
                struct input_event dropped[EVENT_BATCH_SIZE];
                while (read(s.grab_fd, dropped, sizeof(dropped)) > 0) {
                }
            }
        }

        if (!(fds[at.source].revents & POLLIN)) {
            continue;
        }

        if (source_read(&s) != 0) {
            break;
        }
    }

    // A panel with no controller behind it would only be in the way.
    close_menu(&s, 1);

    // Restore the hidden nodes FIRST — highest-priority cleanup, so a KILL escalation racing this
    // shutdown is least likely to leave them orphaned. Then drop the state file: a clean exit has
    // nothing left to heal.
    restore_hidden_nodes(hidden, hide_count);
    // Nothing the mirror held stays held on the handheld's pad once it is gone. Before the record goes:
    // it is what lets a heal do this.
    release_target_holds(&s);
    if (hidden_state_path != NULL) {
        // Drop the file only on a restore that actually settled everything. If a node is still
        // hidden, leave the record behind: the supervisor's next heal is the user's only remaining
        // path back to a visible controller.
        if (count_active_hidden(hidden, hide_count) > 0) {
            write_hidden_state(hidden_state_path, hidden, hide_count);
        } else {
            unlink(hidden_state_path);
        }
    }

    // Then the pad's outputs, the USB claim, and the vibration setting, in that order.
    shutdown_outputs(&s);

    if (grab_target >= 0 && ioctl(grab_target, EVIOCGRAB, 0) < 0) {
        fprintf(stderr, "Failed to release source %s: %s\n", source_path, strerror(errno));
    }
    if (s.grab_fd >= 0) {
        close(s.grab_fd);
    }
    for (int i = 0; i < s.sibling_count; i++) {
        ioctl(s.sibling_fds[i], EVIOCGRAB, 0);
        close(s.sibling_fds[i]);
    }
    close_unlisted_nodes(&s);

    // Shut mouse mode down the same way the user's own toggle does. Destroying the pointer device
    // is not enough on its own: Android goes on drawing the cursor until it fades, so stopping the
    // mirror from within mouse mode used to strand it on screen. mouse_leave also flushes the touch
    // helper, which is what actually takes it away — hence this runs while that helper is still
    // alive, and before mouse_destroy below (which is then only cleaning up the helper itself).
    if (s.mouse.mode) {
        leave_mouse_mode(&s);
    }
    mouse_destroy(&s.mouse);
    if (s.control_fd >= 0) {
        close(s.control_fd);
    }
    close(s.target_fd);
    if (s.source_fd >= 0) {
        close(s.source_fd);
    }
    remove_run_files(&s, pid_file_path);
    return EXIT_SUCCESS;
}
