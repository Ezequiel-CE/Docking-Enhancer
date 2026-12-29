#!/bin/sh
# Build and run the pad's host tests. Needs a desktop C compiler, no board.
set -eu
cd "$(dirname "$0")/.."
cc=${CC:-cc}
build() {
    name=$1
    shift
    out=${TMPDIR:-/tmp}/pico_pad_$name
    "$cc" -std=c11 -O1 -g -Wall -Wextra -Werror -Wno-format-extra-args \
        -fsanitize=address,undefined -fno-omit-frame-pointer \
        "test/$name.c" pad_mode.c mode_*.c "$@" -o "$out"
    "$out"
}
build mode_test
build command_test pad_command.c
python3 test/pad_test.py
python3 test/extras_test.py
python3 test/guard_test.py
