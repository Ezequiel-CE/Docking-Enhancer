// SDL's place in the daemon of live.py: every pad there is one the kernel reads.
#include "../../../main/native/battery.h"
#include "../../../main/native/sdl_source.h"

static int start(const char *path, int index, int timeout_ms, struct sdl_info *info) {
    (void)path; (void)index; (void)timeout_ms; (void)info;
    return -1;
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
