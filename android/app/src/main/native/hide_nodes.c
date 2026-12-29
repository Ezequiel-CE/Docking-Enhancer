#include "hide_nodes.h"

#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <linux/input.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/stat.h>
#include <sys/sysmacros.h>
#include <sys/xattr.h>
#include <unistd.h>

// How many nodes are still hidden, i.e. still owed a restore. Drives whether the hidden-state file
// is kept for a later --heal or dropped as fully settled.
int count_active_hidden(const struct hidden_node *nodes, int count) {
    int active = 0;
    for (int i = 0; i < count; i++) {
        if (nodes[i].active) {
            active++;
        }
    }
    return active;
}

int hide_slot_for(const struct hidden_node *nodes, int *count, const char *path) {
    int settled = -1;
    for (int i = 0; i < *count; i++) {
        if (strcmp(nodes[i].path, path) == 0) {
            return i;
        }
        if (!nodes[i].active && settled < 0) {
            settled = i;
        }
    }
    if (settled >= 0) {
        return settled;
    }
    return *count < MAX_HIDE_NODES ? (*count)++ : -1;
}

// Unlink a /dev/input node so Android's EventHub drops it from the device list (it watches
// /dev/input for IN_DELETE) — WITHOUT disturbing any process that already holds an open fd on it
// (POSIX: unlink removes the name, not the open description). The mirror never reads these nodes;
// they are duplicate representations of the source we simply want gone while mirroring. Records the
// device number so restore_hidden_nodes can recreate the node on exit.
static int (*remove_node)(const char *path) = unlink;  // a pointer only for the host tests

void hide_node(const char *path, struct hidden_node *slot, unsigned short expected_vendor, dev_t own_rdev,
               dev_t target_rdev, const struct hidden_record *record) {
    memset(slot, 0, sizeof(*slot));
    // Refuse anything we could not record verbatim. unlink() below would take the FULL path while the
    // state file kept a truncated one, so the node would go away and no restore — not on exit, not on
    // a later heal — could ever name it again. A /dev/input path never comes close to this, which is
    // exactly why the invariant is worth asserting rather than assuming.
    int written = snprintf(slot->path, sizeof(slot->path), "%s", path);
    if (written < 0 || (size_t)written >= sizeof(slot->path)) {
        fprintf(stderr, "hide: path too long to record, refusing: %s\n", path);
        return;
    }
    // A space would come back as two fields from the state file's scanner and strand the node the
    // same way. Also impossible for /dev/input/eventNN, also cheap to rule out.
    if (strchr(path, ' ') != NULL || strchr(path, '\n') != NULL) {
        fprintf(stderr, "hide: path is not recordable, refusing: %s\n", path);
        return;
    }

    // Verify identity before unlinking. Event numbers renumber across reconnects, so between the app
    // resolving this path and us acting on it the node could point to a DIFFERENT device. Open it,
    // confirm it is the vendor the caller expects — or exactly the device we are reading from — and
    // capture the device number from the SAME fd; refuse to unlink anything else.
    int probe = open(path, O_RDONLY | O_CLOEXEC);
    if (probe < 0) {
        fprintf(stderr, "hide: cannot open %s to verify: %s\n", path, strerror(errno));
        return;
    }
    struct stat st;
    struct input_id id;
    if (fstat(probe, &st) != 0 || !S_ISCHR(st.st_mode)) {
        fprintf(stderr, "hide: %s is not a character device, refusing\n", path);
        close(probe);
        return;
    }
    if (target_rdev != 0 && st.st_rdev == target_rdev) {
        fprintf(stderr, "hide: %s is the mirror target, refusing\n", path);
        close(probe);
        return;
    }
    const int is_own_source = own_rdev != 0 && st.st_rdev == own_rdev;
    if (!is_own_source &&
        (expected_vendor == 0 || ioctl(probe, EVIOCGID, &id) != 0 || id.vendor != expected_vendor)) {
        fprintf(stderr, "hide: %s failed identity check (vendor is not %04x), refusing\n",
                path, expected_vendor);
        close(probe);
        return;
    }
    close(probe);

    slot->rdev = st.st_rdev;
    slot->twin_vendor = expected_vendor;
    // Recorded first: dying in between leaves a record of a node still there, which a heal finds back
    // in its place, instead of a hidden one that nothing would ever restore.
    slot->active = 1;
    if (write_hidden_state(record->path, record->nodes, record->count) != 0) {
        fprintf(stderr, "hide: %s stays, as nothing would remember to restore it\n", path);
        slot->active = 0;
        return;
    }
    if (remove_node(path) != 0) {
        fprintf(stderr, "hide: unlink %s failed: %s\n", path, strerror(errno));
        slot->active = 0;
    }
}

// Read the first line of a sysfs file into buf, newline stripped. 0 on success.
static int read_sys_line(const char *path, char *buf, size_t size) {
    FILE *f = fopen(path, "r");
    if (f == NULL) {
        return -1;
    }
    char *got = fgets(buf, (int)size, f);
    fclose(f);
    if (got == NULL) {
        return -1;
    }
    buf[strcspn(buf, "\n")] = '\0';
    return 0;
}

// Name and vendor of the input device behind an event directory (".../eventN"). 0 on success.
static int read_event_identity(const char *event_dir, char *name, size_t name_size, unsigned int *vendor) {
    char path[512];
    char vendor_hex[16];
    snprintf(path, sizeof(path), "%s/device/name", event_dir);
    if (read_sys_line(path, name, name_size) != 0) {
        return -1;
    }
    snprintf(path, sizeof(path), "%s/device/id/vendor", event_dir);
    if (read_sys_line(path, vendor_hex, sizeof(vendor_hex)) != 0) {
        return -1;
    }
    *vendor = (unsigned int)strtoul(vendor_hex, NULL, 16);
    return 0;
}

// The N of the inputN behind an event node's sysfs directory, or -1. The kernel counts up, so of two
// devices the higher one was created later.
static int input_number(const char *event_dir) {
    char path[320];
    char target[512];
    snprintf(path, sizeof(path), "%s/device", event_dir);
    ssize_t len = readlink(path, target, sizeof(target) - 1);
    if (len <= 0) {
        return -1;
    }
    target[len] = '\0';
    const char *last = strrchr(target, '/');
    int number;
    return sscanf(last != NULL ? last + 1 : target, "input%d", &number) == 1 ? number : -1;
}

// Whether the node for `rdev` is a REAL pad the firmware has since republished. The daemon may hide
// a pad's real node when the firmware left it untwinned; if the firmware twinned it in the meantime
// it deletes the real node itself, and recreating it would list the pad twice. A twin is a device
// with the same name, the handheld's twin vendor, its own node present in /dev/input, and created
// after the pad: the built-in pad has the first three when an Xbox pad is paired over Bluetooth, since
// both are called "Xbox Wireless Controller", but it was there before. Without a
// recorded twin vendor there is nothing to compare against, and the node is simply restored.
static int superseded_by_twin(dev_t rdev, unsigned int twin_vendor) {
    if (twin_vendor == 0) {
        return 0;
    }
    char own_dir[64];
    snprintf(own_dir, sizeof(own_dir), "/sys/dev/char/%u:%u", major(rdev), minor(rdev));
    char own_name[256];
    unsigned int own_vendor = 0;
    if (read_event_identity(own_dir, own_name, sizeof(own_name), &own_vendor) != 0 ||
        own_vendor == twin_vendor) {
        return 0;
    }
    DIR *dir = opendir("/sys/class/input");
    if (dir == NULL) {
        return 0;
    }
    int found = 0;
    struct dirent *entry;
    while (!found && (entry = readdir(dir)) != NULL) {
        if (strncmp(entry->d_name, "event", 5) != 0) {
            continue;
        }
        char event_dir[300];
        snprintf(event_dir, sizeof(event_dir), "/sys/class/input/%s", entry->d_name);
        char name[256];
        unsigned int vendor = 0;
        if (read_event_identity(event_dir, name, sizeof(name), &vendor) != 0 ||
            vendor != twin_vendor || strcmp(name, own_name) != 0 ||
            input_number(event_dir) < input_number(own_dir)) {
            continue;
        }
        char node[300];
        snprintf(node, sizeof(node), "/dev/input/%s", entry->d_name);
        found = access(node, F_OK) == 0;
    }
    closedir(dir);
    return found;
}

// Make a character node for an input device, owned and labelled like the ones ueventd creates:
// root:input, 0666, SELinux input_device. The label is what lets EventHub (and the daemon's own
// pservice domain) open it at all. Returns 0 once the node exists; a failed chown or label is
// logged and left to the caller's open to judge.
int make_input_node(const char *path, dev_t rdev) {
    static const char ctx[] = "u:object_r:input_device:s0";
    if (mknod(path, S_IFCHR | 0666, rdev) != 0) {
        fprintf(stderr, "mknod %s failed: %s\n", path, strerror(errno));
        return -1;
    }
    if (chown(path, 0, 1004) != 0) {  // root:input
        // Non-fatal: EventHub can still open a root-owned node; log and continue.
        fprintf(stderr, "chown %s: %s\n", path, strerror(errno));
    }
    chmod(path, 0666);
    if (setxattr(path, "security.selinux", ctx, sizeof(ctx), 0) != 0) {
        fprintf(stderr, "setxattr %s: %s\n", path, strerror(errno));
    }
    return 0;
}

int open_input_device(const char *path, dev_t rdev, int flags) {
    unlink(path);
    if (make_input_node(path, rdev) != 0) {
        return -1;
    }
    int fd = open(path, flags);
    int open_errno = errno;
    unlink(path);
    errno = open_errno;
    return fd;
}

static int device_present(dev_t rdev) {
    char syschar[64];
    snprintf(syschar, sizeof(syschar), "/sys/dev/char/%u:%u", major(rdev), minor(rdev));
    return access(syschar, F_OK) == 0;
}

// Give a staged node its name back, unless its device left meanwhile. An unplugged pad's devices go
// one by one while this runs, and ueventd deletes a node only once: a name linked after that stays, dead,
// and Android never sees the next pad to get its number. The kernel drops the /sys/dev/char entry
// before it tells ueventd, so a device still there after the link has its deletion yet to come.
static void put_node_back(const char *staged, const struct hidden_node *n) {
    if (link(staged, n->path) != 0) {
        fprintf(stderr, "restore: link %s failed: %s\n", n->path, strerror(errno));
        return;
    }
    if (!device_present(n->rdev)) {
        unlink(n->path);
    }
}

// Recreate the nodes hidden by hide_node so the framework re-enumerates them when the mirror stops.
// Only recreate when the underlying device still exists (/sys/dev/char/<maj>:<min>) — if the
// controller disconnected, its input_dev is gone and the framework already dropped it; a mknod then
// would leave a dead, unopenable node. The node is created OUTSIDE the watched dir with the correct
// SELinux label and hardlinked in: EventHub opens it on the resulting IN_CREATE, and a label set
// only after the node appears would lose that race and the device would never be listed.
void restore_hidden_nodes(struct hidden_node *nodes, int count) {
    // Per-process staging name. A shared constant meant a shutting-down daemon and a concurrent
    // `--heal` could collide: one's unlink(tmp) removes the node the other had just mknod'd, between
    // its mknod and its link, and that node is then lost with no name left to restore it by. The
    // supervisor is built to keep those two apart; this makes the collision impossible rather than
    // merely unlikely.
    char tmp[64];
    snprintf(tmp, sizeof(tmp), "/dev/.input_mirror_restore.%d", (int)getpid());
    for (int i = 0; i < count; i++) {
        struct hidden_node *n = &nodes[i];
        if (!n->active) {
            continue;
        }
        if (!device_present(n->rdev)) {
            n->active = 0;  // device gone; nothing to restore
            continue;
        }
        if (superseded_by_twin(n->rdev, n->twin_vendor)) {
            fprintf(stderr, "restore: %s now has a firmware twin, leaving it hidden\n", n->path);
            n->active = 0;  // the firmware owns this pad's visibility now
            continue;
        }
        unlink(tmp);
        if (make_input_node(tmp, n->rdev) != 0) {
            fprintf(stderr, "restore: could not stage %s\n", n->path);
            continue;
        }
        put_node_back(tmp, n);
        unlink(tmp);
        // Settle this node only once the name is really back — the filesystem, not the return code,
        // is the authority. A link() that failed with EEXIST means it returned on its own (fine);
        // any other failure means it is STILL hidden, and clearing the flag there would drop it from
        // the state file and strand the user's controller with nothing left to heal it.
        if (access(n->path, F_OK) == 0 || !device_present(n->rdev)) {
            n->active = 0;
        }
    }
}

static struct recorded_target target_on_record;

void record_target(const char *path, unsigned vendor, unsigned product) {
    if ((size_t)snprintf(target_on_record.path, sizeof(target_on_record.path), "%s", path) >= sizeof(target_on_record.path)) {
        target_on_record.path[0] = '\0';
    }
    target_on_record.vendor = vendor;
    target_on_record.product = product;
}

int read_recorded_target(const char *state_path, struct recorded_target *out) {
    FILE *f = state_path != NULL ? fopen(state_path, "r") : NULL;
    if (f == NULL) {
        return -1;
    }
    char line[320];
    int found = -1;
    while (found != 0 && fgets(line, sizeof(line), f) != NULL) {
        if (sscanf(line, "target %63s %x %x", out->path, &out->vendor, &out->product) == 3) {
            found = 0;
        }
    }
    fclose(f);
    return found;
}

// Persist which nodes we have hidden (path, device number and twin vendor, one per line) so a crashed or KILL'd
// session — which never runs restore_hidden_nodes — can be healed later. Rewritten each time the
// hidden set changes; cleared on clean exit. 0 when it is written, or nobody asked for a record.
int write_hidden_state(const char *path, const struct hidden_node *nodes, int count) {
    if (path == NULL) {
        return 0;
    }
    // Written whole and renamed into place: a KILL mid-write must not cost the record already there.
    char tmp[512];
    int length = snprintf(tmp, sizeof(tmp), "%s.tmp", path);
    if (length < 0 || (size_t)length >= sizeof(tmp)) {
        return -1;
    }
    FILE *f = fopen(tmp, "w");
    if (f == NULL) {
        fprintf(stderr, "hide: cannot write %s: %s\n", tmp, strerror(errno));
        return -1;
    }
    // A line a daemon that does not know it reads as no node at all.
    if (target_on_record.path[0] != '\0') {
        fprintf(f, "target %s %x %x\n", target_on_record.path, target_on_record.vendor, target_on_record.product);
    }
    for (int i = 0; i < count; i++) {
        if (nodes[i].active) {
            fprintf(f, "%s %u %u %x\n", nodes[i].path, major(nodes[i].rdev), minor(nodes[i].rdev),
                    (unsigned int)nodes[i].twin_vendor);
        }
    }
    chmod(tmp, 0644);
    if (fclose(f) != 0 || rename(tmp, path) != 0) {
        fprintf(stderr, "hide: cannot write %s: %s\n", path, strerror(errno));
        unlink(tmp);
        return -1;
    }
    return 0;
}

// Only an evdev node is ever hidden, so only one may be recreated. The state file sits in the app's
// directory, and restoring makes a world-writable device node: a corrupt or foreign line must not
// turn into one at an arbitrary path, or for an arbitrary device.
#define INPUT_MAJOR 13
static int is_restorable_input_node(const char *path, unsigned int maj) {
    static const char prefix[] = "/dev/input/event";
    if (maj != INPUT_MAJOR || strncmp(path, prefix, sizeof(prefix) - 1) != 0) {
        fprintf(stderr, "heal: refusing to restore %s (major %u)\n", path, maj);
        return 0;
    }
    const char *digits = path + sizeof(prefix) - 1;
    if (*digits == '\0') {
        return 0;
    }
    for (; *digits != '\0'; digits++) {
        if (*digits < '0' || *digits > '9') {
            return 0;
        }
    }
    return 1;
}

// Restore nodes recorded in a hidden-state file left by a previous session (orphaned by a crash),
// then remove the file. restore_hidden_nodes skips any whose device is gone, so a controller that
// disconnected meanwhile leaves no dead node behind.
void restore_from_state_file(const char *path) {
    if (path == NULL) {
        return;
    }
    FILE *f = fopen(path, "r");
    if (f == NULL) {
        return;
    }
    struct hidden_node nodes[MAX_HIDE_NODES];
    memset(nodes, 0, sizeof(nodes));
    int count = 0;
    char line[320];
    while (count < MAX_HIDE_NODES && fgets(line, sizeof(line), f) != NULL) {
        char parsed[256];
        unsigned int maj = 0;
        unsigned int min = 0;
        unsigned int twin_vendor = 0;
        // The fourth field is newer than the format; a line without it reads as "vendor unknown".
        if (sscanf(line, "%255s %u %u %x", parsed, &maj, &min, &twin_vendor) >= 3 &&
            is_restorable_input_node(parsed, maj)) {
            snprintf(nodes[count].path, sizeof(nodes[count].path), "%s", parsed);
            nodes[count].rdev = makedev(maj, min);
            nodes[count].twin_vendor = (unsigned short)twin_vendor;
            nodes[count].active = 1;
            count++;
        }
    }
    fclose(f);
    restore_hidden_nodes(nodes, count);
    // Keep whatever refused to come back so the next heal tries again; a heal that restored
    // everything (or found the devices gone) has nothing left to record.
    if (count_active_hidden(nodes, count) > 0) {
        write_hidden_state(path, nodes, count);
    } else {
        unlink(path);
    }
}
