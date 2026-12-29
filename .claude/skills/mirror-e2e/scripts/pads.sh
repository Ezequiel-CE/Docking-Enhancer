#!/system/bin/sh
# Docking Enhancer — the same checks for every controller in the profile catalog.
#
# Each profile in e2e-profiles/ is a pad as vhid plugs it in through uhid: a real HID device with its
# own hidraw node, which the firmware twins and SDL opens exactly as it would the real pad. For every
# profile this suite checks, against the shipped daemon:
#
#   - `--scan` lists it (or not) under the name the app shows;
#   - the mirror starts on it once, through the driver the profile expects, and hides its twin;
#   - the target is at rest when the mirror starts: sticks centred, triggers at their minimum;
#   - every control the profile describes lands on the right target code, in the right direction;
#   - a control held when the mirror stops is released on the target;
#   - a pad SDL has no driver for is mirrored at once from its own node, twin or no twin;
#   - unplugging it stops the mirror cleanly, with the twin back and nothing left hidden;
#   - a fast unplug/replug, and a mode switch (the pad leaving and coming back as another), each
#     leave a pad the next start mirrors.
#
# And with the PS4 profile: its battery reaches the heartbeat, its touchpad is a mouse only while that
# option is on, and its touchpad's click does nothing until it is given something to do.
#
# Run from the host: adb shell sh /data/local/tmp/pads.sh [profile...]
# Without arguments, every profile in /data/local/tmp/e2e-profiles runs. E2E_DAEMON=<file> tests that
# binary, not the installed one.
#
# The daemon runs under its own name (pad_mirror), so the app's own daemon is never touched; the app
# is parked anyway, since its supervisor would see the virtual pads come and go.
#
# Profile test lines (vhid skips every T: line):
#   T: scan <name as the app lists it>|none
#   T: driver sdl|kernel
#   T: rest <report bytes>
#   T: set <label> <offset> <and> <or> <code> <expect>
#        The control's report is the rest report with byte <offset> = (byte & <and>) | <or>. <code> is
#        the target event code (hex) it must reach, <expect> its value: =N, >N or <N (decimal).

P=/data/local/tmp
TMP=$P/e2e-pads
MIRROR=$TMP/pad_mirror
VPAD=$P/vgamepad
VHID=$P/vhid
PROFILES=$P/e2e-profiles
. $P/vhid-lib.sh
. $P/guard-lib.sh

PASS=0
FAIL=0
ok()  { echo "  PASS  $1"; PASS=$((PASS + 1)); }
bad() { echo "  FAIL  $1"; FAIL=$((FAIL + 1)); }

mirror_pid() { cat $TMP/mirror.pid 2>/dev/null; }
mirror_alive() { P_=$(mirror_pid); [ -n "$P_" ] && [ -d /proc/$P_ ]; }

stop_mirror() {
    if mirror_alive; then su -c "kill -TERM $(mirror_pid)"; fi
    i=0
    while mirror_alive && [ "$i" -lt 40 ]; do sleep 0.1; i=$((i + 1)); done
    if mirror_alive; then su -c "kill -KILL $(mirror_pid)"; sleep 0.3; fi
    rm -f $TMP/mirror.pid
}

# start_mirror SOURCE [args...]: the shipped daemon as root, detached, logging to $TMP/mirror.log.
start_mirror() {
    rm -f $TMP/mirror.pid $TMP/heartbeat
    su -c "$MIRROR $1 $DST --pid-file $TMP/mirror.pid --heartbeat-file $TMP/heartbeat --hidden-state-file $TMP/hidden.state $2 >> $TMP/mirror.log 2>&1 &"
    i=0
    while [ ! -s $TMP/mirror.pid ] && [ "$i" -lt 30 ]; do sleep 0.1; i=$((i + 1)); done
}

heartbeat_input() { sed -n 's/^input //p' $TMP/heartbeat 2>/dev/null; }

# The value a profile's T: line gives, for the profile in $PROF.
profile_line() { sed -n "s/^T: $1 //p" "$PROF" | head -n 1; }

# --- one virtual pad ---------------------------------------------------------------------------

# plug UNIQ: plugs the profile in under UNIQ, its stdin on fd 5. Sets HIDRAW, OWN (its own event node,
# when the kernel made one) and TWIN (the firmware's republished node, when it made one).
plug() {
    rm -f $TMP/vhid.fifo $TMP/vhid.ready
    mkfifo $TMP/vhid.fifo
    $VHID --profile "$PROF" --uniq "$1" --ready-file $TMP/vhid.ready --out-log $TMP/vhid.out < $TMP/vhid.fifo 2>>$TMP/vhid.err &
    VHID_PID=$!
    exec 5> $TMP/vhid.fifo
    i=0
    while [ ! -s $TMP/vhid.ready ] && [ "$i" -lt 30 ]; do sleep 0.1; i=$((i + 1)); done
    # Found by phys, which vhid sets to vhid/<pid>: a driver may rewrite the uniq (hid-sony puts the
    # pad's MAC there).
    HIDRAW=""
    for h in /sys/class/hidraw/hidraw*; do
        grep -q "^HID_PHYS=vhid/$VHID_PID\$" $h/device/uevent 2>/dev/null && HIDRAW=/dev/$(basename $h)
    done
    OWN=$(node_for "Phys=vhid/$VHID_PID")
    # The firmware's twin comes a moment later: wait for it, but a pad it never twins is no failure.
    NAME=$(sed -n 's/^N: //p' "$PROF")
    TWIN=""
    i=0
    while [ -z "$TWIN" ] && [ "$i" -lt 50 ]; do
        sleep 0.1
        TWIN=$(twin_node "$NAME")
        i=$((i + 1))
    done
}

unplug() {
    echo quit >&5 2>/dev/null
    exec 5>&-
    i=0
    while [ -d /proc/$VHID_PID ] && [ "$i" -lt 30 ]; do sleep 0.1; i=$((i + 1)); done
}

send() { echo "report $1" >&5; }

# report_with OFFSET AND OR: the rest report with one byte changed.
report_with() {
    echo "$REST" | awk -v off="$1" -v andm="$2" -v orm="$3" '
        function hex(s,   i, c, v) { v = 0; s = tolower(s); for (i = 1; i <= length(s); i++) { c = index("0123456789abcdef", substr(s, i, 1)) - 1; v = v * 16 + c } return v }
        function band(a, b,   r, bit) { r = 0; for (bit = 1; bit <= 128; bit *= 2) if (int(a / bit) % 2 && int(b / bit) % 2) r += bit; return r }
        function bor(a, b,   r, bit) { r = 0; for (bit = 1; bit <= 128; bit *= 2) if (int(a / bit) % 2 || int(b / bit) % 2) r += bit; return r }
        { for (i = 1; i <= NF; i++) { v = hex($i); if (i - 1 == off) v = bor(band(v, hex(andm)), hex(orm)); printf "%s%02x", (i > 1 ? " " : ""), v } print "" }'
}

# got CODE EXPECT FILE: whether the getevent -t capture in FILE has an event of CODE (hex) whose value
# satisfies EXPECT (=N, >N, <N).
got() {
    awk -v code="$1" -v expect="$2" '
        function hex(s,   i, c, v) { v = 0; s = tolower(s); for (i = 1; i <= length(s); i++) { c = index("0123456789abcdef", substr(s, i, 1)) - 1; v = v * 16 + c } return v }
        {
            # "[   123.456] 0003 0000 00007fff" — the bracket may split into two fields.
            n = split($0, f, /[][ ]+/); t = f[n - 2]; c = f[n - 1]; v = hex(f[n])
            if (v >= 2147483648) v -= 4294967296
            if (hex(c) != hex(code) || t == "0000") next
            op = substr(expect, 1, 1); want = substr(expect, 2) + 0
            if ((op == "=" && v == want) || (op == ">" && v > want) || (op == "<" && v < want)) { found = 1; exit }
        }
        END { exit !found }' "$3"
}

# capture [NODE]: what the target, or NODE, receives while the caller's next commands run (stop with endcap).
capture() { getevent -t "${1:-$DST}" > $TMP/cap.txt 2>/dev/null & CAP=$!; sleep 0.3; }
endcap() { sleep 0.35; kill $CAP 2>/dev/null; wait $CAP 2>/dev/null; }

# The current value of an axis of the target, from getevent -p ("value N").
target_value() {
    getevent -p "$DST" 2>/dev/null | awk -v code="$1" '
        { for (i = 1; i <= NF; i++) if ($i == code) { for (j = i; j <= NF; j++) if ($j == "value") { v = $(j + 1); sub(",", "", v); print v; exit } } }'
}

# However the run ends, Ctrl+C and a lost adb included.
cleanup() {
    trap '' INT TERM HUP
    stop_mirror
    [ -s $TMP/hidden.state ] && su -c "$MIRROR --heal --hidden-state-file $TMP/hidden.state" 2>/dev/null
    su -c "rm -rf /dev/e2e-pads"
    exec 4>&- 5>&-
    sleep 0.3
    guard_stop
    cp $TMP/mirror.log $P/e2e-pads-mirror.log 2>/dev/null
    su -c "rm -rf $TMP"
}
trap cleanup EXIT
trap 'exit 1' INT TERM HUP

# --- setup -------------------------------------------------------------------------------------

echo "=== setup ==="
am force-stop com.odininputmirror 2>/dev/null
guard_start
su -c "rm -rf $TMP"; mkdir -p $TMP
if ! su -c "cp ${E2E_DAEMON:-/data/data/com.odininputmirror/files/bin/input_mirror} $MIRROR && chmod 755 $MIRROR"; then
    echo "  ABORT: no pude copiar el binario del daemon (esta instalada la app?)"
    exit 1
fi
# The target imitates the handheld's own pad: firmware vendor, product 0112, its layout and ranges
# (right stick on Z/RZ, triggers on BRAKE/GAS from 0, a d-pad hat).
mkfifo $TMP/dst.fifo
$VPAD --name "E2E Pads Target" --vendor 0x2020 --product 0x0112 --layout odin --path-file $TMP/dst.path < $TMP/dst.fifo &
exec 4> $TMP/dst.fifo
i=0; while [ ! -s $TMP/dst.path ] && [ "$i" -lt 30 ]; do sleep 0.1; i=$((i + 1)); done
DST=$(cat $TMP/dst.path)
[ -n "$DST" ] || { echo "  ABORT: no se creo el target"; exit 1; }
echo "  target=$DST"

if [ $# -gt 0 ]; then
    LIST=""
    for a in "$@"; do LIST="$LIST $PROFILES/$a.hid"; done
else
    LIST=$(ls $PROFILES/*.hid)
fi

# --- every profile -----------------------------------------------------------------------------

for PROF in $LIST; do
    ID=$(basename "$PROF" .hid)
    echo ""
    echo "=== $ID ==="
    REST=$(profile_line rest)
    WANT_SCAN=$(profile_line scan)
    WANT_DRIVER=$(profile_line driver)

    # Leave the target somewhere a careless start would not fix: both triggers half in, a stick off
    # centre. The start must put it back at rest.
    echo "abs 9 16000" >&4; echo "abs 10 9000" >&4; echo "abs 0 20000" >&4; echo "syn" >&4

    plug "e2e-$ID-1"
    if [ -z "$HIDRAW" ]; then bad "$ID: el pad virtual tiene hidraw"; unplug; continue; fi
    ok "$ID: enchufado ($HIDRAW, propio ${OWN:-ninguno}, gemelo ${TWIN:-ninguno})"
    send "$REST"

    # The scan, as the app runs it: privileged, since hidraw nodes belong to system.
    su -c "$MIRROR --scan" > $TMP/scan.txt 2>/dev/null
    LINE=$(grep "	sdl:$HIDRAW#" $TMP/scan.txt)
    if [ "$WANT_SCAN" = "none" ]; then
        if [ -z "$LINE" ]; then ok "$ID: el scan no lo lista"; else bad "$ID: el scan lo lista y no deberia"; fi
        # The kernel path reads the firmware's twin: the firmware deletes the pad's own node.
        SOURCE=${TWIN:-$OWN}
    else
        SHOWN=$(echo "$LINE" | awk -F'\t' '{ print $NF }')
        if [ "$SHOWN" = "$WANT_SCAN" ]; then ok "$ID: el scan lo lista como \"$SHOWN\""; else bad "$ID: el scan lo lista como \"$SHOWN\", esperaba \"$WANT_SCAN\""; fi
        SOURCE="sdl:$HIDRAW#0"
    fi

    HIDE=""
    [ -n "$TWIN" ] && [ "$SOURCE" != "$TWIN" ] && HIDE="--hide-node $TWIN"
    start_mirror "$SOURCE" "$HIDE"
    # The heartbeat says "kernel" until SDL has opened the pad: wait for the driver the profile names.
    i=0; while [ "$(heartbeat_input | cut -d' ' -f1)" != "$WANT_DRIVER" ] && [ "$i" -lt 60 ]; do sleep 0.1; i=$((i + 1)); done
    if ! mirror_alive; then
        bad "$ID: el mirror arranco ($(tail -n 2 $TMP/mirror.log | tr '\n' ' '))"
        unplug; continue
    fi
    DRIVER=$(heartbeat_input | cut -d' ' -f1)
    if [ "$DRIVER" = "$WANT_DRIVER" ]; then ok "$ID: lo lee por $(heartbeat_input)"; else bad "$ID: lo lee por [$(heartbeat_input)], esperaba $WANT_DRIVER"; fi
    if [ -n "$TWIN" ] && [ "$SOURCE" != "$TWIN" ]; then
        if [ -e "$TWIN" ]; then bad "$ID: el gemelo sigue visible"; else ok "$ID: el gemelo queda oculto"; fi
    fi

    # At rest from the start. The heartbeat's first beat can come before the first reset is read
    # back, so give it a moment.
    sleep 0.5
    GAS=$(target_value 0009); BRAKE=$(target_value 000a); X=$(target_value 0000)
    if [ "$GAS" = "0" ] && [ "$BRAKE" = "0" ]; then ok "$ID: gatillos en 0 al arrancar"; else bad "$ID: gatillos en GAS=$GAS BRAKE=$BRAKE al arrancar"; fi
    if [ "${X#-}" -lt 2000 ] 2>/dev/null; then ok "$ID: stick centrado al arrancar ($X)"; else bad "$ID: stick en $X al arrancar"; fi

    # Every control the profile describes.
    sed -n 's/^T: set //p' "$PROF" > $TMP/controls.txt
    while read -r LABEL OFF ANDM ORM CODE EXPECT; do
        capture
        send "$(report_with "$OFF" "$ANDM" "$ORM")"
        sleep 0.15
        send "$REST"
        endcap
        if got "$CODE" "$EXPECT" $TMP/cap.txt; then ok "$ID: $LABEL llega ($CODE $EXPECT)"; else bad "$ID: $LABEL no llega como $CODE $EXPECT [$(tail -n 4 $TMP/cap.txt | tr '\n' '|')]"; fi
    done < $TMP/controls.txt

    # Released on the way out: hold the first control, stop the mirror, the target lets go.
    read -r LABEL OFF ANDM ORM CODE EXPECT < $TMP/controls.txt
    send "$(report_with "$OFF" "$ANDM" "$ORM")"
    sleep 0.3
    capture
    stop_mirror
    endcap
    if got "$CODE" "=0" $TMP/cap.txt; then ok "$ID: al parar suelta $LABEL"; else bad "$ID: al parar $LABEL quedo apretado"; fi
    send "$REST"
    if [ -s $TMP/hidden.state ]; then bad "$ID: al parar quedo algo oculto ($(cat $TMP/hidden.state))"; else ok "$ID: al parar no queda nada oculto"; fi
    [ -n "$TWIN" ] && { if [ -e "$TWIN" ]; then ok "$ID: el gemelo vuelve al parar"; else bad "$ID: el gemelo no volvio"; fi; }

    # A pad SDL has no driver for, read from its own node: what the app does when the firmware makes no
    # twin (a second pad, say). SDL is tried first and must give it up at once, not after its 3 s bound,
    # during which every press is lost. With a twin the firmware deletes that node, so it is made again
    # aside, under its own name (the daemon finds the hidraw node by it).
    if [ "$WANT_SCAN" = "none" ] && [ -n "$OWN" ]; then
        EV=$(basename "$OWN")
        DEVNO=$(cat /sys/class/input/$EV/dev | tr ':' ' ')
        su -c "mkdir -p /dev/e2e-pads && rm -f /dev/e2e-pads/$EV && mknod /dev/e2e-pads/$EV c $DEVNO"
        echo "abs 9 16000" >&4; echo "syn" >&4
        sleep 0.2
        start_mirror "/dev/e2e-pads/$EV" ""
        i=0; while [ "$(target_value 0009)" != "0" ] && [ "$i" -lt 50 ]; do sleep 0.1; i=$((i + 1)); done
        if [ "$i" -lt 15 ]; then ok "$ID: sin gemelo, el mirror queda listo en $((i * 100)) ms"; else bad "$ID: sin gemelo, el mirror tardo $((i * 100)) ms en quedar listo"; fi
        stop_mirror
        su -c "rm -rf /dev/e2e-pads"
    fi

    # Unplugged while mirroring: the mirror stops by itself, cleanly.
    start_mirror "$SOURCE" "$HIDE"
    sleep 1.5
    unplug
    i=0; while mirror_alive && [ "$i" -lt 50 ]; do sleep 0.1; i=$((i + 1)); done
    if mirror_alive; then bad "$ID: desenchufado, el mirror sigue vivo"; stop_mirror; else ok "$ID: desenchufado, el mirror se apaga en $((i * 100)) ms"; fi
    if [ -s $TMP/hidden.state ]; then bad "$ID: desenchufado, quedo algo oculto"; else ok "$ID: desenchufado, no queda nada oculto"; fi

    # Fast replug: out and back within half a second, and the next start mirrors it.
    plug "e2e-$ID-2"; send "$REST"; unplug; sleep 0.2
    plug "e2e-$ID-3"; send "$REST"
    if [ "$WANT_SCAN" = "none" ]; then SOURCE=${TWIN:-$OWN}; else SOURCE="sdl:$HIDRAW#0"; fi
    HIDE=""; [ -n "$TWIN" ] && [ "$SOURCE" != "$TWIN" ] && HIDE="--hide-node $TWIN"
    start_mirror "$SOURCE" "$HIDE"
    i=0; while [ "$(heartbeat_input | cut -d' ' -f1)" != "$WANT_DRIVER" ] && [ "$i" -lt 60 ]; do sleep 0.1; i=$((i + 1)); done
    read -r LABEL OFF ANDM ORM CODE EXPECT < $TMP/controls.txt
    capture
    send "$(report_with "$OFF" "$ANDM" "$ORM")"; sleep 0.15; send "$REST"
    endcap
    if got "$CODE" "$EXPECT" $TMP/cap.txt; then ok "$ID: tras reenchufar rapido, $LABEL llega"; else bad "$ID: tras reenchufar rapido, $LABEL no llega"; fi
    stop_mirror
    unplug
done

# --- mode switch -------------------------------------------------------------------------------
# A pad changing mode leaves as one device and comes back as another within a second. Every pair of
# profiles in the run stands in for that: the second, plugged right after the first left, mirrors.

set -- $LIST
if [ $# -ge 2 ]; then
    echo ""
    echo "=== cambio de modo: $(basename $1 .hid) -> $(basename $2 .hid) ==="
    PROF=$1; REST=$(profile_line rest); plug "e2e-mode-a"; send "$REST"
    unplug
    PROF=$2; REST=$(profile_line rest); WANT_SCAN=$(profile_line scan); WANT_DRIVER=$(profile_line driver); plug "e2e-mode-b"; send "$REST"
    if [ "$WANT_SCAN" = "none" ]; then SOURCE=${TWIN:-$OWN}; else SOURCE="sdl:$HIDRAW#0"; fi
    HIDE=""; [ -n "$TWIN" ] && [ "$SOURCE" != "$TWIN" ] && HIDE="--hide-node $TWIN"
    start_mirror "$SOURCE" "$HIDE"
    i=0; while [ "$(heartbeat_input | cut -d' ' -f1)" != "$WANT_DRIVER" ] && [ "$i" -lt 60 ]; do sleep 0.1; i=$((i + 1)); done
    sed -n 's/^T: set //p' "$PROF" | head -n 1 > $TMP/controls.txt
    read -r LABEL OFF ANDM ORM CODE EXPECT < $TMP/controls.txt
    capture
    send "$(report_with "$OFF" "$ANDM" "$ORM")"; sleep 0.15; send "$REST"
    endcap
    if got "$CODE" "$EXPECT" $TMP/cap.txt; then ok "cambio de modo: el pad nuevo se espeja"; else bad "cambio de modo: el pad nuevo no se espeja"; fi
    stop_mirror
    unplug
fi

# --- battery, touchpad and extra buttons ---------------------------------------------------------
# Bytes of the PS4 report: 30 battery (low half: tenths, 0x10: on its cable), 7 bit 0x02 the touchpad's
# click, 35 and 39 the two fingers (0x80: lifted), each followed by x and y, 12 bits apiece.

CFG=$TMP/config.json
FIFO=$TMP/ctl
MOUSE_NAME='Name="Docking Enhancer Mouse"'

# ps4 BYTE=HEX...: the rest report with those bytes replaced.
ps4() {
    echo "$REST" | awk -v set="$*" '{ n = split(set, s, " "); for (i = 1; i <= n; i++) { split(s[i], p, "="); $(p[1] + 1) = p[2] } print }'
}
# ps4_config GENERATION TOUCHPAD_MOUSE BINDINGS, and wait for the daemon to run it.
ps4_config() {
    printf '{ "generation": %s, "touchpad_mouse": %s, "mapping": { "bindings": [%s] } }\n' "$1" "$2" "$3" > $CFG.tmp
    mv $CFG.tmp $CFG
    [ -p $FIFO ] && mirror_alive && timeout 2 sh -c "echo reload > $FIFO"
    i=0; while ! grep -q "^generation $1\$" $TMP/heartbeat 2>/dev/null && [ "$i" -lt 40 ]; do sleep 0.1; i=$((i + 1)); done
}
# A 12-bit x and y as the three bytes that follow a finger: x low, y low half + x high, y high.
at() { printf '%s=%02x %s=%02x %s=%02x' $(($1 + 1)) $(($2 & 255)) $(($1 + 2)) $(((($3 & 15) << 4) | ($2 >> 8))) $(($1 + 3)) $(($3 >> 4)); }
events() { grep -vc "0000 0000 00000000" $TMP/cap.txt; }

case "$LIST" in *gamesir-ps4*)
    echo ""
    echo "=== PS4: bateria, touchpad y botones extra ==="
    PROF=$PROFILES/gamesir-ps4.hid; REST=$(profile_line rest)
    rm -f $FIFO; mkfifo $FIFO
    plug "e2e-ps4-extras"
    REST=$(ps4 30=06)
    send "$REST"
    ps4_config 1 false "" > /dev/null &
    sleep 0.2
    start_mirror "sdl:$HIDRAW#0" "--config-file $CFG --control-fifo $FIFO"
    wait $!
    i=0; while ! grep -q "^battery " $TMP/heartbeat && [ "$i" -lt 60 ]; do send "$REST"; sleep 0.1; i=$((i + 1)); done
    if grep -q "^battery 65\$" $TMP/heartbeat; then ok "PS4: la bateria llega al heartbeat (65)"; else bad "PS4: bateria [$(grep '^battery' $TMP/heartbeat)], esperaba 65"; fi
    if grep -q "^extras.* 712" $TMP/heartbeat; then ok "PS4: anuncia el clic del touchpad ($(grep '^extras' $TMP/heartbeat))"; else bad "PS4: extras [$(grep '^extras' $TMP/heartbeat)], esperaba 712"; fi
    if [ -z "$(node_for "$MOUSE_NAME")" ]; then ok "PS4: sin la opcion no hay mouse"; else bad "PS4: hay un mouse con la opcion apagada"; fi

    capture; send "$(ps4 7=02)"; sleep 0.15; send "$REST"; endcap
    if [ "$(events)" -eq 0 ]; then ok "PS4: el clic sin asignar no llega al juego"; else bad "PS4: el clic sin asignar llega [$(tail -n 3 $TMP/cap.txt | tr '\n' '|')]"; fi

    ps4_config 2 false "[0, 712, 0, 0, 304, 0]"
    capture; send "$(ps4 7=02)"; sleep 0.15; send "$REST"; endcap
    if got 130 "=1" $TMP/cap.txt && got 130 "=0" $TMP/cap.txt; then ok "PS4: asignado a A, aprieta y suelta A"; else bad "PS4: asignado a A no llega"; fi

    ps4_config 3 true "[0, 712, 0, 0, 304, 0]"
    sleep 0.5
    MOUSE=$(node_for "$MOUSE_NAME")
    if [ -z "$MOUSE" ]; then
        bad "PS4: con la opcion encendida aparece el mouse"
    else
        ok "PS4: con la opcion encendida aparece el mouse ($MOUSE)"
        capture $MOUSE; send "$(ps4 35=01 $(at 35 1500 800))"; sleep 0.1; send "$REST"; endcap
        if [ "$(events)" -eq 0 ]; then ok "PS4: apoyar y levantar el dedo no mueve nada"; else bad "PS4: apoyar el dedo mueve el puntero [$(tail -n 3 $TMP/cap.txt | tr '\n' '|')]"; fi

        capture $MOUSE
        for x in 400 440 480 520; do send "$(ps4 35=02 $(at 35 $x 400))"; sleep 0.03; done
        send "$REST"; endcap
        if got 0 ">0" $TMP/cap.txt; then ok "PS4: un dedo a la derecha mueve el puntero"; else bad "PS4: un dedo no mueve el puntero"; fi
        if got 8 ">0" $TMP/cap.txt || got 8 "<0" $TMP/cap.txt; then bad "PS4: un dedo hace scroll"; else ok "PS4: un dedo no hace scroll"; fi

        capture $MOUSE
        for y in 200 260 320 380 440; do send "$(ps4 35=03 $(at 35 600 $y) 39=04 $(at 39 1200 $y))"; sleep 0.03; done
        send "$REST"; endcap
        if got 8 ">0" $TMP/cap.txt; then ok "PS4: dos dedos hacia abajo hacen scroll"; else bad "PS4: dos dedos no hacen scroll"; fi
        if got 1 ">0" $TMP/cap.txt; then bad "PS4: dos dedos mueven el puntero"; else ok "PS4: dos dedos no mueven el puntero"; fi

        capture; send "$(ps4 7=02)"; sleep 0.15; send "$REST"; endcap
        if [ "$(events)" -eq 0 ]; then ok "PS4: con mouse, el clic no llega al juego"; else bad "PS4: con mouse, el clic tambien llega al juego"; fi

        capture $MOUSE; send "$(ps4 7=02)"; sleep 0.3
        ps4_config 4 false ""
        endcap; send "$REST"
        if got 110 "=1" $TMP/cap.txt && got 110 "=0" $TMP/cap.txt; then ok "PS4: apagar la opcion suelta el clic apretado"; else bad "PS4: el clic quedo apretado al apagar la opcion"; fi
        if [ -z "$(node_for "$MOUSE_NAME")" ]; then ok "PS4: apagar la opcion saca el mouse"; else bad "PS4: el mouse sigue con la opcion apagada"; fi

        ps4_config 5 true ""
        sleep 0.5
        capture "$(node_for "$MOUSE_NAME")"; send "$(ps4 7=02)"; sleep 0.3; unplug
        i=0; while mirror_alive && [ "$i" -lt 50 ]; do sleep 0.1; i=$((i + 1)); done
        endcap
        if got 110 "=0" $TMP/cap.txt; then ok "PS4: desenchufar suelta el clic apretado"; else bad "PS4: el clic quedo apretado al desenchufar"; fi
        if [ -z "$(node_for "$MOUSE_NAME")" ]; then ok "PS4: desenchufado no queda ningun mouse"; else bad "PS4: quedo un mouse sin daemon"; fi
    fi
    stop_mirror
    unplug

    # The kernel's driver has its own reading of the same pad.
    plug "e2e-ps4-kernel"
    send "$REST"
    start_mirror "${TWIN:-$OWN}" "--input-driver kernel"
    i=0; while ! grep -q "^battery " $TMP/heartbeat 2>/dev/null && [ "$i" -lt 60 ]; do send "$REST"; sleep 0.1; i=$((i + 1)); done
    if grep -qE "^battery 6[05]" $TMP/heartbeat; then ok "PS4: por el kernel tambien dice su bateria"; else bad "PS4: por el kernel dice [$(grep '^battery' $TMP/heartbeat)]"; fi
    if grep -q "^extras" $TMP/heartbeat; then bad "PS4: por el kernel anuncia extras"; else ok "PS4: por el kernel no anuncia extras"; fi
    stop_mirror
    unplug
;; esac

# --- teardown ----------------------------------------------------------------------------------

echo ""
echo "=== teardown ==="
trap - EXIT
cleanup
echo "  limpio (log del daemon: $P/e2e-pads-mirror.log)"

echo ""
echo "=================================="
echo "  PASS: $PASS    FAIL: $FAIL"
echo "=================================="
[ "$FAIL" -eq 0 ] || exit 1
exit 0
