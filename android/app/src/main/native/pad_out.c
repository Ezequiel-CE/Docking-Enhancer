#include "pad_out.h"

#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/stat.h>
#include <sys/sysmacros.h>
#include <unistd.h>

#include "evdev.h"
#include "hide_nodes.h"

int pad_out_pick(const struct pad_candidate *source, const struct pad_candidate *all, int count) {
    if (source == NULL || all == NULL || count <= 0) {
        return -1;
    }
    if (source->has_ff_rumble) {
        for (int i = 0; i < count; i++) {
            if (all[i].rdev == source->rdev) {
                return i;
            }
        }
        return -1;
    }

    // The source has no FF: it is a firmware twin, or a pad that cannot rumble. Look for the real
    // device behind it, by the identity the twin copies from it.
    if (source->uniq[0] != '\0') {
        int match = -1;
        int matches = 0;
        for (int i = 0; i < count; i++) {
            if (all[i].rdev != source->rdev && all[i].has_ff_rumble && strcmp(all[i].uniq, source->uniq) == 0) {
                match = i;
                matches++;
            }
        }
        if (matches == 1) {
            return match;
        }
        if (matches > 1) {
            return -1;
        }
        // A pad carrying this uniq is there but cannot rumble: it IS the real pad, and any other
        // pad of the same name is a different controller.
        for (int i = 0; i < count; i++) {
            if (all[i].rdev != source->rdev && strcmp(all[i].uniq, source->uniq) == 0) {
                return -1;
            }
        }
    }
    int match = -1;
    int matches = 0;
    for (int i = 0; i < count; i++) {
        // A known uniq that disagrees says this is another pad of the same model.
        int uniq_disagrees = source->uniq[0] != '\0' && all[i].uniq[0] != '\0' &&
                             strcmp(all[i].uniq, source->uniq) != 0;
        if (all[i].rdev != source->rdev && all[i].has_ff_rumble && source->name[0] != '\0' &&
            !uniq_disagrees && strcmp(all[i].name, source->name) == 0) {
            match = i;
            matches++;
        }
    }
    return matches == 1 ? match : -1;
}

int ff_bitmap_has_bit(const char *hex, int bit) {
    if (hex == NULL || bit < 0) {
        return 0;
    }
    // Words are printed most significant first, each one unsigned long wide, with leading zero words
    // left out. Count them from the end.
    const int word_bits = (int)(8 * sizeof(unsigned long));
    const char *words[64];
    int count = 0;
    const char *at = hex;
    while (*at != '\0' && count < 64) {
        while (*at == ' ' || *at == '\n') {
            at++;
        }
        if (*at == '\0') {
            break;
        }
        words[count++] = at;
        while (*at != '\0' && *at != ' ' && *at != '\n') {
            at++;
        }
    }
    int index = bit / word_bits;
    if (index >= count) {
        return 0;
    }
    unsigned long word = strtoul(words[count - 1 - index], NULL, 16);
    return (word >> (bit % word_bits)) & 1UL ? 1 : 0;
}

// First line of a small sysfs file, newline stripped. "" when unreadable.
static void read_line(const char *path, char *out, size_t size) {
    out[0] = '\0';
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

int pad_out_scan_root(const char *root, struct pad_candidate *out, int max) {
    DIR *dir = opendir(root);
    if (dir == NULL) {
        return 0;
    }
    int count = 0;
    struct dirent *entry;
    while (count < max && (entry = readdir(dir)) != NULL) {
        if (strncmp(entry->d_name, "event", 5) != 0) {
            continue;
        }
        struct pad_candidate *c = &out[count];
        memset(c, 0, sizeof(*c));
        char path[512];
        char line[256];
        int length = snprintf(path, sizeof(path), "%s/%s", root, entry->d_name);
        if (length < 0 || (size_t)length >= sizeof(c->event_dir)) {
            continue;
        }
        memcpy(c->event_dir, path, (size_t)length + 1);

        snprintf(path, sizeof(path), "%s/%s/dev", root, entry->d_name);
        read_line(path, line, sizeof(line));
        unsigned maj = 0;
        unsigned min = 0;
        if (sscanf(line, "%u:%u", &maj, &min) != 2) {
            continue;
        }
        c->rdev = makedev(maj, min);

        snprintf(path, sizeof(path), "%s/%s/device/name", root, entry->d_name);
        read_line(path, c->name, sizeof(c->name));
        snprintf(path, sizeof(path), "%s/%s/device/uniq", root, entry->d_name);
        read_line(path, c->uniq, sizeof(c->uniq));
        snprintf(path, sizeof(path), "%s/%s/device/id/vendor", root, entry->d_name);
        read_line(path, line, sizeof(line));
        c->vendor = (unsigned)strtoul(line, NULL, 16);
        snprintf(path, sizeof(path), "%s/%s/device/capabilities/ff", root, entry->d_name);
        read_line(path, line, sizeof(line));
        c->has_ff_rumble = ff_bitmap_has_bit(line, FF_RUMBLE);
        count++;
    }
    closedir(dir);
    return count;
}

int pad_out_scan(struct pad_candidate *out, int max) {
    return pad_out_scan_root("/sys/class/input", out, max);
}

static int evdev_upload(struct pad_out *o, struct ff_effect *effect) {
    return ioctl(o->fd, EVIOCSFF, effect) < 0 ? -errno : 0;
}

static int evdev_play(struct pad_out *o, int id, int count) {
    struct input_event ev;
    memset(&ev, 0, sizeof(ev));
    ev.type = EV_FF;
    ev.code = (unsigned short)id;
    ev.value = count;
    return write_full(o->fd, &ev, sizeof(ev)) != 0 ? -errno : 0;
}

static int evdev_erase(struct pad_out *o, int id) {
    return ioctl(o->fd, EVIOCRMFF, id) < 0 ? -errno : 0;
}

static void evdev_release(struct pad_out *o) {
    if (o->fd >= 0) {
        close(o->fd);  // the kernel drops any effect this file still owns
    }
    o->fd = -1;
}

int pad_out_open(struct pad_out *o, int source_fd) {
    memset(o, 0, sizeof(*o));
    o->fd = -1;
    o->buzz_id = -1;

    struct stat st;
    if (fstat(source_fd, &st) != 0 || !S_ISCHR(st.st_mode)) {
        return -1;
    }
    struct pad_candidate all[32];
    int count = pad_out_scan(all, 32);
    const struct pad_candidate *source = NULL;
    for (int i = 0; i < count; i++) {
        if (all[i].rdev == st.st_rdev) {
            source = &all[i];
        }
    }
    int pick = pad_out_pick(source, all, count);
    if (pick < 0) {
        fprintf(stderr, "rumble: no controller with FF_RUMBLE behind the source\n");
        return -1;
    }

    // The real pad's /dev entry may be gone (the firmware deletes it when it makes its twin), and the
    // source node is read-only anyway. A private node, labelled like a real input node and unlinked
    // as soon as it is open, gives us a writable fd and leaves nothing behind for a heal to clean.
    // In /dev, not /dev/input (EventHub would list it), and not /data (mounted nodev).
    char path[64];
    snprintf(path, sizeof(path), "/dev/de_ff_%d", (int)getpid());
    unlink(path);
    if (make_input_node(path, all[pick].rdev) != 0) {
        return -1;
    }
    o->fd = open(path, O_RDWR | O_CLOEXEC | O_NONBLOCK);
    int open_errno = errno;
    unlink(path);
    if (o->fd < 0) {
        fprintf(stderr, "rumble: cannot open %s: %s\n", all[pick].event_dir, strerror(open_errno));
        return -1;
    }
    o->upload = evdev_upload;
    o->play = evdev_play;
    o->erase = evdev_erase;
    o->release = evdev_release;
    fprintf(stderr, "rumble: output on %s (%s)\n", all[pick].event_dir, all[pick].name);
    return 0;
}

int pad_out_ready(const struct pad_out *o) {
    return o != NULL && o->upload != NULL && o->play != NULL && o->erase != NULL;
}

void pad_out_set_strength(struct pad_out *o, int percent) {
    o->cut_percent = 100 - percent;
}

static unsigned short scaled(unsigned short magnitude, int percent) {
    return (unsigned short)((unsigned)magnitude * (unsigned)percent / 100);
}

int pad_out_upload(struct pad_out *o, const struct ff_effect *effect, int real_id) {
    if (!pad_out_ready(o) || effect == NULL) {
        errno = ENODEV;
        return -1;
    }
    struct ff_effect copy = *effect;
    copy.id = (short)real_id;
    // The sink announces FF_RUMBLE alone, so no other kind of effect reaches this.
    if (copy.type == FF_RUMBLE) {
        copy.u.rumble.strong_magnitude = scaled(copy.u.rumble.strong_magnitude, 100 - o->cut_percent);
        copy.u.rumble.weak_magnitude = scaled(copy.u.rumble.weak_magnitude, 100 - o->cut_percent);
    }
    int result = o->upload(o, &copy);
    if (result != 0) {
        fprintf(stderr, "rumble: upload failed: %s\n", strerror(-result));
        errno = -result;
        return -1;
    }
    return copy.id;
}

int pad_out_play(struct pad_out *o, int real_id, int count) {
    if (!pad_out_ready(o) || real_id < 0) {
        return -1;
    }
    return o->play(o, real_id, count) == 0 ? 0 : -1;
}

int pad_out_erase(struct pad_out *o, int real_id) {
    if (!pad_out_ready(o) || real_id < 0) {
        return -1;
    }
    return o->erase(o, real_id) == 0 ? 0 : -1;
}

int pad_out_rumble(struct pad_out *o, unsigned short strong, unsigned short weak, unsigned short duration_ms) {
    struct ff_effect effect;
    memset(&effect, 0, sizeof(effect));
    effect.type = FF_RUMBLE;
    effect.u.rumble.strong_magnitude = strong;
    effect.u.rumble.weak_magnitude = weak;
    effect.replay.length = duration_ms;
    int id = pad_out_upload(o, &effect, o != NULL ? o->buzz_id : -1);
    if (id < 0) {
        return -1;
    }
    o->buzz_id = id;
    return pad_out_play(o, id, 1);
}

void pad_out_close(struct pad_out *o) {
    if (o == NULL) {
        return;
    }
    if (pad_out_ready(o) && o->buzz_id >= 0) {
        o->erase(o, o->buzz_id);
    }
    if (o->release != NULL) {
        o->release(o);
    }
    o->upload = NULL;
    o->play = NULL;
    o->erase = NULL;
    o->release = NULL;
    o->buzz_id = -1;
}
