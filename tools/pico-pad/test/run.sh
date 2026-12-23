#!/bin/sh
# Build and run the host tests of the Xbox 360 wire format. Needs a desktop C compiler, no board.
set -eu
here=$(cd "$(dirname "$0")" && pwd)
cc=${CC:-cc}
out=${TMPDIR:-/tmp}/pico_pad_proto_test
"$cc" -std=c11 -O1 -g -Wall -Wextra -Werror -Wno-format-extra-args \
    -fsanitize=address,undefined -fno-omit-frame-pointer \
    "$here/proto_test.c" "$here/../xinput_proto.c" -o "$out"
"$out"
