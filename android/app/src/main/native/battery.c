// SPDX-License-Identifier: GPL-2.0-or-later
#include "battery.h"

#include <dirent.h>
#include <limits.h>
#include <pthread.h>
#include <signal.h>
#include <stdatomic.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <strings.h>
#include <unistd.h>

#define BATTERY_SLOW_MS 60000
#define BATTERY_SOON_MS 5000
#define BATTERY_BLANK_TRIES 6
// The levels the app warns at.
#define BATTERY_LOW 20
#define BATTERY_VERY_LOW 10
// A uniq shorter than a Bluetooth address could turn up inside any supply's name.
#define BATTERY_UNIQ_MIN 12

static const struct battery unknown = {-1, 0};

static void battery_attr(const char *dir, const char *name, char *out, size_t size) {
    char path[PATH_MAX];
    out[0] = '\0';
    if (snprintf(path, sizeof(path), "%s/%s", dir, name) >= (int)sizeof(path)) {
        return;
    }
    FILE *f = fopen(path, "r");
    if (f == NULL) {
        return;
    }
    if (fgets(out, (int)size, f) == NULL) {
        out[0] = '\0';
    }
    fclose(f);
    out[strcspn(out, "\n")] = '\0';
}

static struct battery read_supply(const char *dir) {
    char text[64];
    battery_attr(dir, "scope", text, sizeof(text));
    if (strcmp(text, "Device") != 0) {
        return unknown;
    }
    // The status first: a kernel that has to ask the pad does it here, and says "Unknown", with a
    // capacity of 0, while it has no answer.
    battery_attr(dir, "status", text, sizeof(text));
    if (text[0] == '\0' || strcmp(text, "Unknown") == 0) {
        return unknown;
    }
    struct battery b = {-1, strcmp(text, "Charging") == 0 || strcmp(text, "Full") == 0};
    battery_attr(dir, "capacity", text, sizeof(text));
    char *end = NULL;
    long percent = strtol(text, &end, 10);
    if (end == text) {
        return unknown;
    }
    b.percent = percent < 0 ? 0 : (percent > 100 ? 100 : (int)percent);
    return b;
}

// The first supply in `dir` that answers; with `uniq`, only one named after it.
static struct battery find_supply(const char *dir, const char *uniq) {
    DIR *d = opendir(dir);
    if (d == NULL) {
        return unknown;
    }
    struct battery found = unknown;
    struct dirent *e;
    while (found.percent < 0 && (e = readdir(d)) != NULL) {
        if (e->d_name[0] == '.' || (uniq != NULL && strcasestr(e->d_name, uniq) == NULL)) {
            continue;
        }
        char path[PATH_MAX];
        if (snprintf(path, sizeof(path), "%s/%s", dir, e->d_name) < (int)sizeof(path)) {
            found = read_supply(path);
        }
    }
    closedir(d);
    return found;
}

static struct battery own_supply(const char *sysfs_root, const char *event_name) {
    char path[PATH_MAX];
    snprintf(path, sizeof(path), "%s/class/input/%s/device/device/power_supply", sysfs_root, event_name);
    return find_supply(path, NULL);
}

// The N of the kernel's inputN behind an event node, which only grows, and its name. -1 when it is gone.
static long numbered_input(const char *sysfs_root, const char *event_name, char *name, size_t size) {
    char path[PATH_MAX], real[PATH_MAX];
    if (snprintf(path, sizeof(path), "%s/class/input/%s/device", sysfs_root, event_name) >= (int)sizeof(path) ||
        realpath(path, real) == NULL) {
        return -1;
    }
    battery_attr(real, "name", name, size);
    const char *base = strrchr(real, '/');
    long n = -1;
    return base != NULL && name[0] != '\0' && sscanf(base, "/input%ld", &n) == 1 ? n : -1;
}

// The pad a twin was made from: same name, and the last one made before it. The app pairs them the same way.
static struct battery battery_of_twinned(const char *sysfs_root, const char *event_name) {
    char name[128], path[PATH_MAX], pad[64] = "";
    long twin = numbered_input(sysfs_root, event_name, name, sizeof(name)), nearest = -1;
    snprintf(path, sizeof(path), "%s/class/input", sysfs_root);
    DIR *d = twin < 0 ? NULL : opendir(path);
    if (d == NULL) {
        return unknown;
    }
    struct dirent *e;
    while ((e = readdir(d)) != NULL) {
        char other[128];
        if (strncmp(e->d_name, "event", 5) != 0 || strlen(e->d_name) >= sizeof(pad)) {
            continue;
        }
        long n = numbered_input(sysfs_root, e->d_name, other, sizeof(other));
        if (n > nearest && n < twin && strcmp(other, name) == 0) {
            nearest = n;
            strcpy(pad, e->d_name);
        }
    }
    closedir(d);
    return nearest < 0 ? unknown : own_supply(sysfs_root, pad);
}

struct battery battery_read_sysfs(const char *sysfs_root, const char *event_name) {
    char path[PATH_MAX];
    struct battery own = own_supply(sysfs_root, event_name);
    if (own.percent >= 0) {
        return own;
    }
    char uniq[64];
    snprintf(path, sizeof(path), "%s/class/input/%s/device", sysfs_root, event_name);
    battery_attr(path, "uniq", uniq, sizeof(uniq));
    if (strlen(uniq) < BATTERY_UNIQ_MIN) {
        return battery_of_twinned(sysfs_root, event_name);
    }
    snprintf(path, sizeof(path), "%s/class/power_supply", sysfs_root);
    return find_supply(path, uniq);
}

void battery_pace_init(struct battery_pace *pace) {
    pace->band = 0;
    pace->blanks = 0;
}

int battery_pace_next(struct battery_pace *pace, struct battery now) {
    if (now.percent < 0) {
        pace->band = 0;
        if (pace->blanks < BATTERY_BLANK_TRIES) {
            pace->blanks++;
            return BATTERY_SOON_MS;
        }
        return BATTERY_SLOW_MS;
    }
    int band = now.charging || now.percent > BATTERY_LOW ? 0 : (now.percent > BATTERY_VERY_LOW ? 1 : 2);
    int lower = band > pace->band;
    pace->band = band;
    return lower ? BATTERY_SOON_MS : BATTERY_SLOW_MS;
}

void battery_line(struct battery now, char *out, size_t size) {
    if (now.percent < 0) {
        out[0] = '\0';
        return;
    }
    snprintf(out, size, "battery %d%s\n", now.percent, now.charging ? " charging" : "");
}

int battery_pack(struct battery now) {
    return now.percent < 0 ? -1 : now.percent * 2 + (now.charging != 0);
}

struct battery battery_unpack(int packed) {
    if (packed < 0) {
        return unknown;
    }
    return (struct battery){packed / 2, packed % 2};
}

static atomic_int latest = -1;

struct battery battery_latest(void) {
    return battery_unpack(atomic_load(&latest));
}

void battery_publish(struct battery now) {
    atomic_store(&latest, battery_pack(now));
}

static char watched_event[64];

static void *battery_thread(void *unused) {
    (void)unused;
    struct battery_pace pace;
    battery_pace_init(&pace);
    for (;;) {
        struct battery now = battery_read_sysfs("/sys", watched_event);
        battery_publish(now);
        usleep((useconds_t)battery_pace_next(&pace, now) * 1000);
    }
    return NULL;
}

void battery_start(const char *source_path) {
    const char *name = strrchr(source_path, '/');
    snprintf(watched_event, sizeof(watched_event), "%s", name != NULL ? name + 1 : source_path);
    // No signals here: TERM must interrupt the main loop's poll.
    sigset_t all, saved;
    sigfillset(&all);
    pthread_sigmask(SIG_SETMASK, &all, &saved);
    pthread_t thread;
    if (pthread_create(&thread, NULL, battery_thread, NULL) == 0) {
        pthread_detach(thread);
    } else {
        fprintf(stderr, "battery: no thread to read it; not reported\n");
    }
    pthread_sigmask(SIG_SETMASK, &saved, NULL);
}
