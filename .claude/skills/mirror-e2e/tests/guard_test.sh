#!/bin/sh
# The guard of the virtual pads, on Linux with uinput (root): sh guard_test.sh
set -u
cd "$(dirname "$0")/../scripts"
T=$(mktemp -d); trap 'rm -rf $T' EXIT
FAILED=0
check() { if [ "$2" = "$3" ]; then echo "ok   $1"; else echo "FAIL $1 [$2, not $3]"; FAILED=1; fi; }
now() { awk '{ printf "%d", $1 * 1000 }' /proc/uptime; }
${CC:-cc} -O1 -Wall -Wextra -std=c11 -D_GNU_SOURCE vgamepad.c -o $T/vgamepad || exit 1

start() { rm -f $T/path $T/in; mkfifo $T/in; $T/vgamepad --path-file $T/path < $T/in > /dev/null 2>$T/err & PAD=$!; exec 3> $T/in
          i=0; while [ ! -s $T/path ] && [ $i -lt 30 ]; do sleep 0.1; i=$((i + 1)); done; }
running() { kill -0 $PAD 2>/dev/null && echo yes || echo no; }
finish() { exec 3>&-; wait $PAD; }

start; echo "key 304 1" >&3; sleep 0.3
check "with no guard it presses" "$(running)" yes; finish

export E2E_GUARD=$T/guard
start; sleep 0.3
check "with no answer it leaves without being asked" "$(running)" no; finish

echo "ok $(now)" > $T/guard
( while [ ! -e $T/enough ]; do echo "ok $(now)" > $T/g; mv $T/g $T/guard; sleep 0.1; done ) & BEAT=$!
start; echo "key 304 1" >&3; echo syn >&3; sleep 1.2
check "while the screen answers it stays" "$(running)" yes
touch $T/enough; wait $BEAT; echo "stop another app" > $T/guard; sleep 0.4
check "told to stop, it leaves with the button held" "$(running)" no
finish; check "and says so" "$?" 3

echo "ok $(($(now) - 5000))" > $T/guard
start; sleep 0.3
check "an old answer does not count" "$(running)" no; finish
exit $FAILED
