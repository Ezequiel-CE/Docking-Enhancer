#!/bin/sh
# Build and run the daemon's host tests. Needs a desktop C compiler and Linux input headers
# (linux/input.h, linux/uinput.h); no NDK and no device.
set -eu
here=$(cd "$(dirname "$0")" && pwd)
cc=${CC:-cc}
out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT
chmod 755 "$out"
build() {
    "$cc" -std=c11 -D_GNU_SOURCE -O1 -g -Wall -Wextra -Werror -Wno-unused-function \
        -fsanitize=address,undefined -fno-sanitize-recover=undefined -fno-omit-frame-pointer \
        "$here/$1.c" -lm -o "$out/$1"
}
build daemon_test & tests=$!
build fuzz_test
wait $tests
# Random runs: what the daemon says of them would bury a failure, so it is shown only for one.
fuzz() { "$out/fuzz_test" "$1" >"$out/$1.log" 2>&1 || { tail -40 "$out/$1.log"; return 1; }; tail -1 "$out/$1.log"; }
fuzz play & play=$!
fuzz inputs & inputs=$!
failed=0
"$out/daemon_test" || failed=1
wait $play || failed=1
wait $inputs || failed=1
exit $failed
