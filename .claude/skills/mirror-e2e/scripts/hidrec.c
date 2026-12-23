/*
 * hidrec — records a real controller into a vhid profile.
 *
 * Usage: hidrec /dev/hidrawN [SECONDS] > pad.hid
 *
 * Writes the pad's name, ids and report descriptor (N:, I:, R:), the current value of every feature
 * report its descriptor declares (F:, the replies its driver and SDL ask for when they open it), then
 * SECONDS (default 3) of its input reports (E:). Lines follow hid-tools' hid-recorder, so the same
 * file opens in its tools. Read-only: it never writes to the pad.
 *
 * Record a pad that nothing else holds (the mirror off, or mirroring another pad), and leave it at
 * rest: the first E: line becomes the profile's rest report.
 */
#include <fcntl.h>
#include <linux/hidraw.h>
#include <poll.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <time.h>
#include <unistd.h>

#include "hidrec_parse.h"

static double now_s(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (double)ts.tv_sec + (double)ts.tv_nsec / 1e9;
}

static void print_bytes(const unsigned char *data, int len) {
    printf("%d", len);
    for (int i = 0; i < len; i++) {
        printf(" %02x", data[i]);
    }
    putchar('\n');
}

int main(int argc, char **argv) {
    if (argc < 2 || argc > 3) {
        fprintf(stderr, "usage: hidrec /dev/hidrawN [SECONDS]\n");
        return 2;
    }
    double seconds = argc == 3 ? atof(argv[2]) : 3.0;
    int fd = open(argv[1], O_RDWR | O_CLOEXEC);
    if (fd < 0) {
        perror(argv[1]);
        return 1;
    }

    char name[256] = "";
    ioctl(fd, HIDIOCGRAWNAME(sizeof(name)), name);
    struct hidraw_devinfo info;
    if (ioctl(fd, HIDIOCGRAWINFO, &info) < 0) {
        perror("HIDIOCGRAWINFO");
        return 1;
    }
    struct hidraw_report_descriptor rd;
    memset(&rd, 0, sizeof(rd));
    if (ioctl(fd, HIDIOCGRDESCSIZE, &rd.size) < 0 || ioctl(fd, HIDIOCGRDESC, &rd) < 0) {
        perror("HIDIOCGRDESC");
        return 1;
    }
    printf("# recorded by hidrec from %s\n", argv[1]);
    printf("N: %s\n", name);
    printf("I: %x %04x %04x\n", info.bustype, (unsigned)(info.vendor & 0xffff), (unsigned)(info.product & 0xffff));
    printf("R: ");
    print_bytes(rd.value, (int)rd.size);

    unsigned char ids[256];
    int n_ids = hidrec_feature_ids(rd.value, (int)rd.size, ids);
    for (int i = 0; i < n_ids; i++) {
        unsigned char buf[4096];
        memset(buf, 0, sizeof(buf));
        buf[0] = ids[i];
        int len = ioctl(fd, HIDIOCGFEATURE(sizeof(buf)), buf);
        if (len > 0) {
            printf("F: %02x ", ids[i]);
            print_bytes(buf, len);
        } else {
            printf("# feature %02x: the pad refused it\n", ids[i]);
        }
    }
    fflush(stdout);

    double start = now_s();
    while (now_s() - start < seconds) {
        struct pollfd p = {fd, POLLIN, 0};
        if (poll(&p, 1, 100) <= 0) {
            continue;
        }
        unsigned char buf[4096];
        ssize_t len = read(fd, buf, sizeof(buf));
        if (len <= 0) {
            break;
        }
        double t = now_s() - start;
        printf("E: %06ld.%06ld ", (long)t, (long)((t - (long)t) * 1e6));
        print_bytes(buf, (int)len);
    }
    close(fd);
    return 0;
}
