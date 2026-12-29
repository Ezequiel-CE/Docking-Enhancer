#!/bin/sh
# Build the daemon with the address checker, SDL left out, and run live.py on it. As root, on Linux:
# `wsl -u root -- sh .../live/run.sh [test...]`
set -eu
here=$(cd "$(dirname "$0")" && pwd)
native=${NATIVE:-$here/../../../main/native}
modprobe -a evdev uinput 2>/dev/null || true
out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT
for f in "$native"/*.c; do
    case $f in */sdl_source.c) ;; *) cp "$f" "$out/" ;; esac
done
cp "$native"/*.h "$out/"
sed 's#../../../main/native/##' "$here/no_sdl.c" > "$out/no_sdl.c"
# Built in parallel: this many files with the checker on take a while.
(cd "$out" && ls ./*.c | xargs -P 8 -I{} "${CC:-cc}" -std=c11 -D_GNU_SOURCE -O1 -g \
    -fsanitize=address,undefined -fno-sanitize-recover=undefined -c {})
"${CC:-cc}" -fsanitize=address,undefined -Wl,--wrap=sdl_resolve_hidraw_evdevs "$out"/*.o -lm -lpthread -o "$out/input_mirror"
python3 "$here/live.py" "$out/input_mirror" "$@"
