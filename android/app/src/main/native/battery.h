// SPDX-License-Identifier: GPL-2.0-or-later
/*
 * The external pad's battery, for a pad the kernel reads. (One SDL reads answers through sdl_ops.)
 *
 * The kernel's driver publishes it as a power_supply. Reading that can make the kernel ask the pad and
 * wait seconds for the answer, so it happens on a thread of its own, never in the mirror loop, which
 * only picks up the last value.
 */
#ifndef BATTERY_H
#define BATTERY_H

#include <stddef.h>

struct battery {
    int percent;   // 0..100, or -1 when the pad does not say
    int charging;  // on its cable, a full one included
};

/**
 * The battery of the pad behind evdev node `event_name` ("event9"): the one under its own HID device,
 * else, for a firmware twin, the one named after its uniq or, as most twins have none, that of the pad
 * with the same name made just before it. Only a supply
 * that says it powers a peripheral counts, so it is never the console's. Percent -1 when there is none.
 */
struct battery battery_read_sysfs(const char *sysfs_root, const char *event_name);

/**
 * When to read again. Once a minute, but shortly after a pad that has not said anything yet (a few
 * times) and after a level that has just become low, so the app gets a second reading to trust.
 */
struct battery_pace {
    int band;
    int blanks;
};

void battery_pace_init(struct battery_pace *pace);

/** Milliseconds until the next reading, given the one just taken. */
int battery_pace_next(struct battery_pace *pace, struct battery now);

/** The heartbeat's line for it, newline included; "" when it is unknown. */
void battery_line(struct battery now, char *out, size_t size);

/** Starts the thread that reads the battery of `source_path` ("/dev/input/event9") until the process ends. */
void battery_start(const char *source_path);

/** The last value read. Any thread. */
struct battery battery_latest(void);
void battery_publish(struct battery now);

/** A battery as one integer, for handing it between threads in one store. */
int battery_pack(struct battery now);
struct battery battery_unpack(int packed);

#endif  // BATTERY_H
