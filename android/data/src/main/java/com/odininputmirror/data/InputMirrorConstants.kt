package com.odininputmirror.data

import android.view.KeyEvent
import android.view.MotionEvent

internal val CONTROLLER_BUTTONS = intArrayOf(
    KeyEvent.KEYCODE_BUTTON_A,
    KeyEvent.KEYCODE_BUTTON_B,
    KeyEvent.KEYCODE_BUTTON_X,
    KeyEvent.KEYCODE_BUTTON_Y,
    KeyEvent.KEYCODE_BUTTON_L1,
    KeyEvent.KEYCODE_BUTTON_R1,
    KeyEvent.KEYCODE_BUTTON_L2,
    KeyEvent.KEYCODE_BUTTON_R2,
    KeyEvent.KEYCODE_BUTTON_THUMBL,
    KeyEvent.KEYCODE_BUTTON_THUMBR,
    KeyEvent.KEYCODE_BUTTON_START,
    KeyEvent.KEYCODE_BUTTON_SELECT,
    KeyEvent.KEYCODE_DPAD_UP,
    KeyEvent.KEYCODE_DPAD_DOWN,
    KeyEvent.KEYCODE_DPAD_LEFT,
    KeyEvent.KEYCODE_DPAD_RIGHT,
)

internal val CONTROLLER_AXES = intArrayOf(
    MotionEvent.AXIS_X,
    MotionEvent.AXIS_Y,
    MotionEvent.AXIS_Z,
    MotionEvent.AXIS_RX,
    MotionEvent.AXIS_RY,
    MotionEvent.AXIS_RZ,
    MotionEvent.AXIS_HAT_X,
    MotionEvent.AXIS_HAT_Y,
    MotionEvent.AXIS_LTRIGGER,
    MotionEvent.AXIS_RTRIGGER,
)

internal const val BUS_USB = 0x0003
internal const val BUS_BLUETOOTH = 0x0005

internal const val PREFS = "input_mirror"
internal const val KEY_SOURCE = "source"
internal const val KEY_TARGET = "target"
internal const val KEY_SOURCE_GUID = "source_guid"
internal const val KEY_TARGET_GUID = "target_guid"
internal const val KEY_HOME_AS_BACK = "home_as_back"
internal const val KEY_COMBO_HOLD_KILL_APP = "combo_hold_kill_app"
internal const val KEY_VIRTUAL_MOUSE = "virtual_mouse"
internal const val KEY_TOUCHPAD_MOUSE = "touchpad_mouse"
internal const val KEY_QUICK_MENU = "quick_menu"
internal const val KEY_RUMBLE = "rumble"
internal const val KEY_RUMBLE_STRENGTH = "rumble_strength"
internal const val KEY_SEPARATE_CHARGING_IN_DOCK = "separate_charging_in_dock"
internal const val KEY_SEPARATE_CHARGING_RESTORE_OFF = "separate_charging_restore_off"
internal const val KEY_TRIGGER_KILL_APP = "trigger_kill_app"
internal const val KEY_TRIGGER_MOUSE = "trigger_mouse"
internal const val KEY_TRIGGER_BACK = "trigger_back"
internal const val KEY_TRIGGER_MENU = "trigger_menu"
internal const val KEY_POPUP_MESSAGES = "popup_messages"
internal const val KEY_AUTO_MIRROR_ENABLED = "auto_mirror_enabled"
// Generation of the live options (see MirrorSettings.configGeneration docs).
internal const val KEY_CONFIG_GENERATION = "config_generation"
internal const val KEY_EXPECTED_RUNNING = "expected_running"
internal const val KEY_STARTED_AT = "started_at"
internal const val KEY_MANUAL_INTERNAL_GUID = "manual_internal_guid"
internal const val KEY_MANUAL_EXTERNAL_GUID = "manual_external_guid"
internal const val KEY_MANUAL_EXTERNAL_NAME = "manual_external_name"
internal const val KEY_MANUAL_EXTERNAL_ID = "manual_external_id"
internal const val KEY_FAVORITE_EXTERNAL_ID = "favorite_external_id"
internal const val KEY_FAVORITE_EXTERNAL_NAME = "favorite_external_name"
internal const val KEY_STARTED_HIDE_NODES = "started_hide_nodes"
// Namespace for per-controller mappings, keyed by the REAL device's vendor:product. Namespaced
// because these share a preferences file with the mirror's own settings.
internal const val KEY_MAPPING_PREFIX = "mapping_"

/** Per-controller profile records (see ProfileCodec); `mapping_` entries are only read to migrate. */
internal const val KEY_PROFILE_PREFIX = "profile_v1_"

internal const val STARTING_GRACE_MS = 1500L
internal const val HEARTBEAT_STALE_MS = 5000L
// How far ahead of the clock a heartbeat may read and still count: rounding, not a clock set back.
internal const val HEARTBEAT_FUTURE_MS = 1000L
// Line prefix the daemon uses to acknowledge the config it is actually running. Line 1 of the
// heartbeat stays the timestamp the liveness check reads; everything after is "key value" pairs.
internal const val STATE_PREFIX = "state "
internal const val BATTERY_PREFIX = "battery "
internal const val EXTRAS_PREFIX = "extras"
internal const val GENERATION_PREFIX = "generation "
internal const val RUMBLE_PREFIX = "rumble "
internal const val INPUT_PREFIX = "input "
// Commands the control fifo carries. It is a channel rather than a signal precisely so that the
// mapping wizard's capture steps could join it without any new machinery.
internal const val RELOAD_COMMAND = "reload\n"
// The daemon stops forwarding while a capture step is open — pressing A to map it must not also
// press A in whatever is on screen — and closes the step on its own after 30s, so a wizard that
// crashed cannot leave the controller mute.
internal const val CAPTURE_BUTTON_COMMAND = "capture button\n"
internal const val CAPTURE_STICK_COMMAND = "capture stick\n"
internal const val CAPTURE_CHORD_COMMAND = "capture chord\n"
internal const val CAPTURE_OFF_COMMAND = "capture off\n"
internal const val MONITOR_ON_COMMAND = "monitor on\n"
internal const val MONITOR_OFF_COMMAND = "monitor off\n"
internal const val RUMBLE_TEST_COMMAND = "rumble test\n"
// The daemon gives the controller back to the game 5 s after the last "keep".
internal const val MENU_KEEP_COMMAND = "menu keep\n"
internal const val MENU_CLOSE_COMMAND = "menu close\n"
internal const val HIDE_COMMAND = "hide "
// Give the daemon time to run its cleanup on SIGTERM before escalating to SIGKILL: restore hidden
// nodes, destroy its uinput devices, hand a claimed USB pad back to its driver, and put the
// vibration setting back. That last step runs `settings`, which starts a JVM (a few hundred ms), so
// the wait is up to 1.5 s, polled every 0.1 s: a daemon that is done early is not waited on.
internal const val STOP_MIRROR_COMMAND =
    "pids=\$(pidof input_mirror 2>/dev/null); [ -z \"\$pids\" ] && exit 0; kill -TERM \$pids 2>/dev/null; " +
        "i=0; while [ \$i -lt 15 ]; do alive=; for pid in \$pids; do [ -d /proc/\$pid ] && alive=1; done; " +
        "[ -z \"\$alive\" ] && exit 0; sleep 0.1; i=\$((i+1)); done; " +
        "for pid in \$pids; do [ -d /proc/\$pid ] && kill -KILL \$pid 2>/dev/null; done; exit 0"
