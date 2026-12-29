// Whether a virtual pad may press: only while the tests' own screen is in front (NeutralScreen.java).
#ifndef GUARD_H
#define GUARD_H
#include <stdio.h>
#include <stdlib.h>
#include <time.h>

#define GUARD_FRESH_MS 700
#define GUARD_POLL_MS 100

// Without E2E_GUARD in the environment, always.
static int guard_ok(void) {
    const char *path = getenv("E2E_GUARD");
    if (path == NULL || path[0] == '\0') {
        return 1;
    }
    long long said = -1;
    FILE *f = fopen(path, "r");
    if (f != NULL) {
        if (fscanf(f, "ok %lld", &said) != 1) {
            said = -1;
        }
        fclose(f);
    }
    struct timespec now;
    clock_gettime(CLOCK_BOOTTIME, &now);
    return said >= 0 && now.tv_sec * 1000LL + now.tv_nsec / 1000000 - said <= GUARD_FRESH_MS;
}
#endif
