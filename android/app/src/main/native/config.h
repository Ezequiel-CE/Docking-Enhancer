/*
 * Live configuration.
 *
 * Every option here used to be fixed at launch, so changing one meant restarting the daemon — which
 * costs the exclusive grab, and with it about a second of the controller being visible to the whole
 * system. Instead the app writes this document and pokes the control fifo; the daemon re-reads it
 * between two events.
 *
 * `generation` is the contract that makes the change observable: the app picks the next number,
 * writes the file, asks for a reload, and waits to see that number come back in the heartbeat. A
 * config we fail to parse is never adopted, so the previous one keeps running and the app sees its
 * generation stall rather than a toggle that silently lied.
 */
#ifndef CONFIG_H
#define CONFIG_H

#include "combos.h"

// Custom mapping capacity. A controller has far fewer controls than this; the limit exists so a
// malformed config can never walk us off the end of the table.
#define MAX_BINDINGS 64

/*
 * What one end of a binding refers to.
 *
 * This used to be two separate tables — buttons to buttons, axes to axes — with no way to cross
 * between them, so a controller reporting its triggers as axes could not fill a button slot and no
 * button could ever stand in for a stick direction. Naming the kind on each end instead makes the
 * target space wide enough that both fall out of the same table.
 */
enum bind_kind {
    BIND_KEY = 0,   // a button; `dir` unused, stored as 0
    BIND_AXIS = 1,  // a whole axis; `dir` is its orientation (+1 as-is, -1 flipped)
    BIND_HALF = 2,  // one half of an axis's travel; `dir` says which half, measured from rest
    BIND_NONE = 3,  // target only: nowhere, for an extra button with nothing to do
    BIND_SHORTCUT = 4,  // target only: its code is an enum shortcut, and the game gets nothing
};

// What a button can do on the console instead of reaching the game.
enum shortcut {
    SHORTCUT_NONE = 0,
    SHORTCUT_QUICK_MENU,
    SHORTCUT_BACK,
    SHORTCUT_HOME,
    SHORTCUT_RECENTS,
    SHORTCUT_MOUSE,
    SHORTCUT_CLOSE_APP,  // held, as its combo is
    SHORTCUT_COUNT,
};

// One remapped control. A source absent from the table is forwarded untouched, which is what lets
// the wizard's "skip" mean "leave this one alone" rather than "break it".
struct binding {
    unsigned char source_kind;
    unsigned short source_code;
    signed char source_dir;
    unsigned char target_kind;
    unsigned short target_code;
    signed char target_dir;
};

struct config {
    int home_as_back;
    int combo_hold_kill_app;
    int virtual_mouse;
    // The pad's touchpad moves the pointer, whatever the mode.
    int touchpad_mouse;
    // A short rumble on the external pad when the mirror takes it, so the user feels which one it is.
    int activation_buzz;
    // Game vibration goes to the external pad (through the rumble sink) instead of the handheld.
    int rumble;
    // How hard it plays there, 0 to 100 percent of what the game asked for.
    int rumble_strength;
    // What fires each shortcut. Always usable: a list that makes no sense reads as the default.
    struct trigger kill_app_trigger;
    struct trigger mouse_trigger;
    struct trigger back_trigger;
    // The quick menu's own combo. A button given the menu opens it with this off too.
    int quick_menu;
    struct trigger menu_trigger;
    long long generation;

    struct binding bindings[MAX_BINDINGS];
    int binding_count;
};

/**
 * Read and parse the config, leaving `out` untouched unless the whole document is good. Values the
 * document omits fall back to `current`, so a partial config is a change to what it names and
 * nothing else. `generation` is mandatory: it is what makes a half-written or foreign file fail
 * loudly here rather than be adopted as a set of defaults. Returns 0 on success.
 */
int parse_config(const char *path, const struct config *current, struct config *out);

/**
 * Open the control fifo. Opened O_RDWR so the daemon is its own phantom writer: as the only reader
 * it would otherwise see POLLHUP on every gap between the app's writes and spin the loop at full
 * speed. Returns the fd, or -1.
 */
int open_control_fifo(const char *path);

#endif  // CONFIG_H
