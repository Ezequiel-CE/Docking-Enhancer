/*
 * Settings.System vibrate_input_devices: the switch that makes Android send vibrations to input
 * devices with force feedback instead of the handheld's own motor.
 *
 * The daemon turns it on while the rumble sink exists and must give the user back exactly what they
 * had, including "never set". The previous value is written to its own state file BEFORE the change,
 * and that file is never overwritten while it exists: a daemon that died with the setting at 1 left
 * the original value there, and the next save must not record its own 1 over it. Restoring deletes
 * the file, and --heal restores from it, so a hard kill never leaves the motor silenced.
 */
#ifndef VIBRATE_SETTING_H
#define VIBRATE_SETTING_H

#include <stddef.h>

/**
 * The command that puts back `previous` (as `settings get` printed it). Pure. NULL, "null" and
 * anything that is not a short run of digits mean "delete the setting": a value we did not write
 * ourselves is never handed to a shell. Returns 0, or -1 when `out` is too small.
 */
int vibrate_setting_restore_command(const char *previous, char *out, size_t size);

/** Record the current value in `state_path` (unless a record exists), then set the switch to 1. */
int vibrate_setting_save(const char *state_path);

/** Put back the value recorded in `state_path` and delete it. No record: nothing to do. */
int vibrate_setting_restore(const char *state_path);

/**
 * Runs a shell command and collects the first line of its output into `out` (may be NULL). Returns
 * 0 when the command ran and exited 0. A pointer so the host tests can stand in for `settings`.
 */
extern int (*vibrate_shell)(const char *command, char *out, size_t size);

#endif  // VIBRATE_SETTING_H
