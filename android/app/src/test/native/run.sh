#!/bin/sh
# Build and run the daemon's host tests. Needs a desktop C compiler and Linux input headers
# (linux/input.h, linux/uinput.h); no NDK and no device.
set -eu
here=$(cd "$(dirname "$0")" && pwd)
cc=${CC:-cc}
out=${TMPDIR:-/tmp}/input_mirror_daemon_test
"$cc" -std=c11 -D_GNU_SOURCE -O1 -g -Wall -Wextra -Werror -Wno-unused-function \
    -fsanitize=address,undefined -fno-sanitize-recover=undefined -fno-omit-frame-pointer \
    "$here/daemon_test.c" -lm -o "$out"
"$out"
