#!/bin/sh
# Build and run the pad's host tests. Needs a desktop C compiler, no board.
set -eu
here=$(cd "$(dirname "$0")" && pwd)
cc=${CC:-cc}
build() {
    out=${TMPDIR:-/tmp}/pico_pad_$1
    "$cc" -std=c11 -O1 -g -Wall -Wextra -Werror -Wno-format-extra-args \
        -fsanitize=address,undefined -fno-omit-frame-pointer \
        "$here/$1.c" "$here/../$2" -o "$out"
    "$out"
}
build proto_test xinput_proto.c
build command_test pad_command.c
