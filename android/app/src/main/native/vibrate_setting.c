#include "vibrate_setting.h"

#include <errno.h>
#include <fcntl.h>
#include <signal.h>
#include <stdio.h>
#include <string.h>
#include <sys/stat.h>
#include <sys/wait.h>
#include <unistd.h>

#define SETTING "vibrate_input_devices"

// popen, with SIGCHLD back at its default for the duration: the daemon ignores it to auto-reap its
// detached children, and with it ignored pclose can never learn the exit status.
static int run_popen(const char *command, char *out, size_t size) {
    void (*previous)(int) = signal(SIGCHLD, SIG_DFL);
    FILE *pipe = popen(command, "r");
    if (pipe == NULL) {
        signal(SIGCHLD, previous);
        return -1;
    }
    char line[128];
    if (out != NULL && size > 0) {
        out[0] = '\0';
    }
    if (fgets(line, sizeof(line), pipe) != NULL && out != NULL && size > 0) {
        snprintf(out, size, "%s", line);
    }
    while (fgets(line, sizeof(line), pipe) != NULL) {
        // drain
    }
    int status = pclose(pipe);
    signal(SIGCHLD, previous);
    return status != -1 && WIFEXITED(status) && WEXITSTATUS(status) == 0 ? 0 : -1;
}

int (*vibrate_shell)(const char *command, char *out, size_t size) = run_popen;

static int is_short_number(const char *value) {
    size_t length = strlen(value);
    if (length == 0 || length > 10) {
        return 0;
    }
    for (size_t i = 0; i < length; i++) {
        if (value[i] < '0' || value[i] > '9') {
            return 0;
        }
    }
    return 1;
}

int vibrate_setting_restore_command(const char *previous, char *out, size_t size) {
    int written;
    if (previous != NULL && is_short_number(previous)) {
        written = snprintf(out, size, "settings put system " SETTING " %s", previous);
    } else {
        written = snprintf(out, size, "settings delete system " SETTING);
    }
    return written < 0 || (size_t)written >= size ? -1 : 0;
}

int vibrate_setting_save(const char *state_path) {
    if (state_path == NULL) {
        return -1;
    }
    if (access(state_path, F_OK) != 0) {
        char value[64];
        if (vibrate_shell("settings get system " SETTING " 2>/dev/null", value, sizeof(value)) != 0) {
            fprintf(stderr, "rumble: cannot read %s\n", SETTING);
            return -1;
        }
        value[strcspn(value, "\r\n")] = '\0';
        // Written whole before the switch is touched: a crash between the two then leaves a record
        // of a value that was never changed, which restores to itself.
        char tmp[512];
        snprintf(tmp, sizeof(tmp), "%s.tmp", state_path);
        FILE *f = fopen(tmp, "w");
        if (f == NULL) {
            fprintf(stderr, "rumble: cannot write %s: %s\n", tmp, strerror(errno));
            return -1;
        }
        fprintf(f, "%s\n", value);
        if (fclose(f) != 0 || rename(tmp, state_path) != 0) {
            unlink(tmp);
            return -1;
        }
        chmod(state_path, 0644);
    }
    if (vibrate_shell("settings put system " SETTING " 1", NULL, 0) != 0) {
        fprintf(stderr, "rumble: cannot set %s\n", SETTING);
        return -1;
    }
    return 0;
}

int vibrate_setting_restore(const char *state_path) {
    if (state_path == NULL) {
        return 0;
    }
    FILE *f = fopen(state_path, "r");
    if (f == NULL) {
        return 0;
    }
    char value[64] = "";
    if (fgets(value, sizeof(value), f) == NULL) {
        value[0] = '\0';
    }
    fclose(f);
    value[strcspn(value, "\r\n")] = '\0';
    char command[128];
    if (vibrate_setting_restore_command(value, command, sizeof(command)) != 0) {
        return -1;
    }
    if (vibrate_shell(command, NULL, 0) != 0) {
        // Keep the record: the next heal is the user's way back to a vibrating handheld.
        fprintf(stderr, "rumble: could not restore %s; keeping %s\n", SETTING, state_path);
        return -1;
    }
    unlink(state_path);
    return 0;
}
