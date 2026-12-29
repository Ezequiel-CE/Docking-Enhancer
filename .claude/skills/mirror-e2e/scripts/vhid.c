/*
 * vhid — a virtual HID controller for the Docking Enhancer e2e suite, built on /dev/uhid.
 *
 * Why this exists: vgamepad (uinput) makes an input device and nothing else, so it never reaches
 * SDL, which drives pads through their hidraw node. A uhid device is a whole HID device: the kernel
 * binds its real driver to it (hid-playstation for 054c:09cc, hid-generic otherwise), and it gets a
 * hidraw node and event nodes exactly like a pad on a USB cable. So the suite can plug a pad that is
 * byte for byte a real one — its ids, name, report descriptor and feature reports — into the whole
 * path the app uses: the firmware's twin, `input_mirror --scan`, SDL's HIDAPI driver and the mirror.
 *
 * No root needed: `shell` is in the uhid group on the Odin.
 *
 * Usage: vhid --profile FILE [--uniq STRING] [--ready-file PATH] [--out-log PATH]
 *
 * The profile describes one pad, in the line format of hid-tools' hid-recorder, plus feature replies:
 *
 *   N: <name>                          the device name
 *   I: <bus> <vendor> <product>        hex, as hid-recorder writes them (bus 3 is USB)
 *   R: <len> <byte> <byte> ...         the report descriptor: decimal length, then hex bytes
 *   F: <id> <len> <byte> ...           the reply to a GET_REPORT of feature report <id> (hex id)
 *   E: <sec.usec> <len> <byte> ...     a recorded input report; skipped here (tests send their own)
 *   T: ...                             a test line for pads.sh; skipped here
 *   # ...                              a comment
 *
 * A GET_REPORT with no F: line is refused (EIO), as a pad that lacks the report would.
 *
 * Once the kernel has started the device, writes "started" to --ready-file. Then runs one command per
 * line of stdin:
 *
 *   report <byte> ...      send one input report (hex bytes, report id first when the pad numbers them)
 *   sleep <ms>             pause
 *   quit                   destroy the device and exit (EOF does the same)
 *
 * Every output report and SET_REPORT the host sends (rumble, LEDs, mode switches) is appended to
 * --out-log as `output <bytes>` / `set <id> <bytes>`, so a test can see what the host asked of the pad.
 */
#include <errno.h>
#include <fcntl.h>
#include <linux/uhid.h>
#include <poll.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/prctl.h>
#include <time.h>
#include <unistd.h>

#include "guard.h"

#define MAX_FEATURES 64

struct feature {
    unsigned char id;
    unsigned short len;
    unsigned char data[UHID_DATA_MAX];
};

static struct {
    char name[128];
    char uniq[64];
    unsigned bus, vendor, product;
    unsigned short rd_len;
    unsigned char rd[HID_MAX_DESCRIPTOR_SIZE];
    struct feature features[MAX_FEATURES];
    int n_features;
} profile;

static FILE *out_log;

// Parses `<len> <byte>...` (len decimal, bytes hex, as hid-recorder writes them) into `out`. The
// byte count, or -1 when the bytes do not match <len>.
static int parse_bytes(const char *s, unsigned char *out, size_t cap) {
    char *end;
    unsigned long len = strtoul(s, &end, 10);
    if (end == s || len > cap) {
        return -1;
    }
    size_t n = 0;
    for (s = end; n < len; n++) {
        unsigned long b = strtoul(s, &end, 16);
        if (end == s || b > 0xff) {
            return -1;
        }
        out[n] = (unsigned char)b;
        s = end;
    }
    return (int)n;
}

static int load_profile(const char *path) {
    FILE *f = fopen(path, "r");
    if (f == NULL) {
        perror(path);
        return -1;
    }
    char line[8192];
    int lineno = 0;
    while (fgets(line, sizeof(line), f) != NULL) {
        lineno++;
        line[strcspn(line, "\r\n")] = '\0';
        if (line[0] == '\0' || line[0] == '#' || line[0] == 'E' || line[0] == 'T') {
            continue;
        }
        if (strlen(line) < 3 || line[1] != ':') {
            fprintf(stderr, "%s:%d: not a profile line\n", path, lineno);
            fclose(f);
            return -1;
        }
        const char *v = line + 3;
        int bad = 0;
        switch (line[0]) {
        case 'N':
            snprintf(profile.name, sizeof(profile.name), "%s", v);
            break;
        case 'I':
            bad = sscanf(v, "%x %x %x", &profile.bus, &profile.vendor, &profile.product) != 3;
            break;
        case 'R': {
            int n = parse_bytes(v, profile.rd, sizeof(profile.rd));
            bad = n <= 0;
            profile.rd_len = (unsigned short)(n > 0 ? n : 0);
            break;
        }
        case 'F': {
            if (profile.n_features == MAX_FEATURES) {
                bad = 1;
                break;
            }
            struct feature *ft = &profile.features[profile.n_features];
            char *end;
            unsigned long id = strtoul(v, &end, 16);
            int n = parse_bytes(end, ft->data, sizeof(ft->data));
            bad = end == v || id > 0xff || n <= 0;
            if (!bad) {
                ft->id = (unsigned char)id;
                ft->len = (unsigned short)n;
                profile.n_features++;
            }
            break;
        }
        default:
            bad = 1;
        }
        if (bad) {
            fprintf(stderr, "%s:%d: cannot read this line\n", path, lineno);
            fclose(f);
            return -1;
        }
    }
    fclose(f);
    if (profile.rd_len == 0 || profile.vendor == 0) {
        fprintf(stderr, "%s: a profile needs an I: and an R: line\n", path);
        return -1;
    }
    return 0;
}

static int uhid_write(int fd, const struct uhid_event *ev) {
    ssize_t n = write(fd, ev, sizeof(*ev));
    if (n != (ssize_t)sizeof(*ev)) {
        fprintf(stderr, "uhid write: %s\n", n < 0 ? strerror(errno) : "short write");
        return -1;
    }
    return 0;
}

static int create_device(int fd) {
    struct uhid_event ev;
    memset(&ev, 0, sizeof(ev));
    ev.type = UHID_CREATE2;
    snprintf((char *)ev.u.create2.name, sizeof(ev.u.create2.name), "%s", profile.name);
    snprintf((char *)ev.u.create2.phys, sizeof(ev.u.create2.phys), "vhid/%d", (int)getpid());
    snprintf((char *)ev.u.create2.uniq, sizeof(ev.u.create2.uniq), "%s", profile.uniq);
    ev.u.create2.rd_size = profile.rd_len;
    ev.u.create2.bus = (unsigned short)profile.bus;
    ev.u.create2.vendor = profile.vendor;
    ev.u.create2.product = profile.product;
    memcpy(ev.u.create2.rd_data, profile.rd, profile.rd_len);
    return uhid_write(fd, &ev);
}

static void log_bytes(const char *what, int id, const unsigned char *data, size_t len) {
    if (out_log == NULL) {
        return;
    }
    fprintf(out_log, "%s", what);
    if (id >= 0) {
        fprintf(out_log, " %02x", id);
    }
    for (size_t i = 0; i < len; i++) {
        fprintf(out_log, " %02x", data[i]);
    }
    fputc('\n', out_log);
    fflush(out_log);
}

static void answer_get_report(int fd, const struct uhid_get_report_req *req) {
    struct uhid_event ev;
    memset(&ev, 0, sizeof(ev));
    ev.type = UHID_GET_REPORT_REPLY;
    ev.u.get_report_reply.id = req->id;
    ev.u.get_report_reply.err = EIO;
    for (int i = 0; i < profile.n_features; i++) {
        const struct feature *ft = &profile.features[i];
        if (ft->id == req->rnum) {
            ev.u.get_report_reply.err = 0;
            ev.u.get_report_reply.size = ft->len;
            memcpy(ev.u.get_report_reply.data, ft->data, ft->len);
            break;
        }
    }
    if (out_log != NULL) {
        fprintf(out_log, "get %02x %s\n", req->rnum, ev.u.get_report_reply.err ? "refused" : "answered");
        fflush(out_log);
    }
    uhid_write(fd, &ev);
}

// Handles one event from the kernel. Sets *started on UHID_START.
static void handle_uhid(int fd, int *started) {
    struct uhid_event ev;
    ssize_t n = read(fd, &ev, sizeof(ev));
    if (n <= 0) {
        return;
    }
    switch (ev.type) {
    case UHID_START:
        *started = 1;
        break;
    case UHID_OUTPUT:
        log_bytes("output", -1, ev.u.output.data, ev.u.output.size);
        break;
    case UHID_GET_REPORT:
        answer_get_report(fd, &ev.u.get_report);
        break;
    case UHID_SET_REPORT: {
        log_bytes("set", ev.u.set_report.rnum, ev.u.set_report.data, ev.u.set_report.size);
        struct uhid_event reply;
        memset(&reply, 0, sizeof(reply));
        reply.type = UHID_SET_REPORT_REPLY;
        reply.u.set_report_reply.id = ev.u.set_report.id;
        uhid_write(fd, &reply);
        break;
    }
    default:
        break;
    }
}

// Runs one stdin command. 0 to go on, 1 to quit, -1 on a malformed line (reported, then skipped).
static int run_command(int fd, char *line) {
    line[strcspn(line, "\r\n")] = '\0';
    if (strncmp(line, "report ", 7) == 0) {
        struct uhid_event ev;
        memset(&ev, 0, sizeof(ev));
        ev.type = UHID_INPUT2;
        size_t n = 0;
        char *s = line + 7, *end;
        while (n < sizeof(ev.u.input2.data)) {
            unsigned long b = strtoul(s, &end, 16);
            if (end == s) {
                break;
            }
            ev.u.input2.data[n++] = (unsigned char)b;
            s = end;
        }
        if (n == 0) {
            fprintf(stderr, "vhid: empty report\n");
            return -1;
        }
        ev.u.input2.size = (unsigned short)n;
        return uhid_write(fd, &ev);
    }
    if (strncmp(line, "sleep ", 6) == 0) {
        usleep((useconds_t)atoi(line + 6) * 1000);
        return 0;
    }
    if (strcmp(line, "quit") == 0) {
        return 1;
    }
    if (line[0] != '\0') {
        fprintf(stderr, "vhid: unknown command: %s\n", line);
        return -1;
    }
    return 0;
}

int main(int argc, char **argv) {
    const char *profile_path = NULL, *ready_file = NULL, *out_path = NULL;
    for (int i = 1; i < argc; i++) {
        if (strcmp(argv[i], "--profile") == 0 && i + 1 < argc) {
            profile_path = argv[++i];
        } else if (strcmp(argv[i], "--uniq") == 0 && i + 1 < argc) {
            snprintf(profile.uniq, sizeof(profile.uniq), "%s", argv[++i]);
        } else if (strcmp(argv[i], "--ready-file") == 0 && i + 1 < argc) {
            ready_file = argv[++i];
        } else if (strcmp(argv[i], "--out-log") == 0 && i + 1 < argc) {
            out_path = argv[++i];
        } else {
            fprintf(stderr, "usage: vhid --profile FILE [--uniq STRING] [--ready-file PATH] [--out-log PATH]\n");
            return 2;
        }
    }
    if (profile_path == NULL || load_profile(profile_path) != 0) {
        return 2;
    }
    if (out_path != NULL && (out_log = fopen(out_path, "a")) == NULL) {
        perror(out_path);
        return 2;
    }
    // A test that dies mid-run must not leave its pad plugged in: the device goes with this process.
    prctl(PR_SET_PDEATHSIG, SIGTERM);
    signal(SIGPIPE, SIG_IGN);
    // Unbuffered, so a line poll() reported is never left sitting in stdio's buffer unread.
    setvbuf(stdin, NULL, _IONBF, 0);

    int fd = open("/dev/uhid", O_RDWR | O_CLOEXEC);
    if (fd < 0) {
        perror("/dev/uhid");
        return 1;
    }
    if (create_device(fd) != 0) {
        return 1;
    }

    int started = 0, announced = 0, done = 0, stdin_open = 1;
    while (!done) {
        struct pollfd fds[2] = {{fd, POLLIN, 0}, {STDIN_FILENO, POLLIN, 0}};
        int nfds = stdin_open && started ? 2 : 1;  // commands wait for the device to exist
        int polled = poll(fds, (nfds_t)nfds, GUARD_POLL_MS);
        if (!guard_ok()) {
            fprintf(stderr, "vhid: the test screen is not in front, leaving\n");
            break;
        }
        if (polled < 0) {
            if (errno == EINTR) {
                continue;
            }
            break;
        }
        if (fds[0].revents & POLLIN) {
            handle_uhid(fd, &started);
        }
        if (started && !announced) {
            announced = 1;
            if (ready_file != NULL) {
                FILE *r = fopen(ready_file, "w");
                if (r != NULL) {
                    fputs("started\n", r);
                    fclose(r);
                }
            }
        }
        if (nfds == 2 && (fds[1].revents & (POLLIN | POLLHUP))) {
            char line[4096];
            if (fgets(line, sizeof(line), stdin) == NULL) {
                stdin_open = 0;
                done = 1;
            } else if (run_command(fd, line) == 1) {
                done = 1;
            }
        }
    }

    struct uhid_event ev;
    memset(&ev, 0, sizeof(ev));
    ev.type = UHID_DESTROY;
    uhid_write(fd, &ev);
    close(fd);
    return 0;
}
