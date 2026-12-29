// SDL's place in the daemon of live.py: every pad there is one the kernel reads, unless LIVE_SDL_FIFO
// names a fifo to read a pad from. LIVE_SDL_NODES then says which event nodes are that pad's.
#include <fcntl.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include "../../../main/native/battery.h"
#include "../../../main/native/sdl_source.h"

static int start(const char *path, int index, int timeout_ms, struct sdl_info *info) {
    (void)path; (void)index; (void)timeout_ms;
    const char *fifo = getenv("LIVE_SDL_FIFO");
    if (fifo == NULL) {
        return -1;
    }
    snprintf(info->driver, sizeof(info->driver), "live");
    return open(fifo, O_RDONLY | O_CLOEXEC | O_NONBLOCK);
}
static int rumble(unsigned short strong, unsigned short weak, unsigned short duration_ms) {
    (void)strong; (void)weak; (void)duration_ms;
    return -1;
}
static void stop(void) {}
static int scan(int settle_ms, const char *skip, sdl_scan_emit emit, void *ctx) {
    (void)settle_ms; (void)skip; (void)emit; (void)ctx;
    return 0;
}
static struct battery battery(void) { return (struct battery){-1, 0}; }
static const struct sdl_ops none = {start, rumble, stop, scan, battery};
const struct sdl_ops *sdl = &none;

// Linked in place of the daemon's own: this machine has no hidraw to look the nodes up by.
int __wrap_sdl_resolve_hidraw_evdevs(const char *sysfs_root, const char *hidraw_name, char (*out)[64], int max);
int __wrap_sdl_resolve_hidraw_evdevs(const char *sysfs_root, const char *hidraw_name, char (*out)[64], int max) {
    (void)sysfs_root; (void)hidraw_name;
    char list[256];
    const char *nodes = getenv("LIVE_SDL_NODES");
    snprintf(list, sizeof(list), "%s", nodes != NULL ? nodes : "");
    int count = 0;
    for (char *n = strtok(list, " "); n != NULL && count < max; n = strtok(NULL, " ")) {
        snprintf(out[count++], 64, "%s", n);
    }
    return count;
}
