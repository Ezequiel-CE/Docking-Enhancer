#!/system/bin/sh
# Docking Enhancer — on-device e2e suite.
#
# Exercises the shipped daemon against synthetic controllers, so every run is identical and no
# physical pad has to stay awake. Run it from the host with:
#     adb shell sh /data/local/tmp/e2e.sh
#
# Scope note: this drives the DAEMON directly. The app's supervisor flows (dock gating, auto-start,
# settings) are covered separately in the skill's manual checklist, because they need the real
# no-root PServer path rather than a shell-spawned process.

MIRROR=/data/local/tmp/input_mirror
VPAD=/data/local/tmp/vgamepad
TMP=/data/local/tmp/e2e
STATE=$TMP/hidden.state
HEART=$TMP/heartbeat
LOG=$TMP/mirror.log

PASS=0
FAIL=0

ok()  { echo "  PASS  $1"; PASS=$((PASS + 1)); }
bad() { echo "  FAIL  $1"; FAIL=$((FAIL + 1)); }

expect_exists()    { if [ -e "$1" ]; then ok "$2"; else bad "$2  [falta $1]"; fi; }
expect_missing()   { if [ ! -e "$1" ]; then ok "$2"; else bad "$2  [todavia existe $1]"; fi; }
expect_contains()  { if grep -q "$2" "$1" 2>/dev/null; then ok "$3"; else bad "$3"; fi; }

wait_for_file() {
    i=0
    while [ ! -s "$1" ] && [ "$i" -lt 60 ]; do sleep 0.1; i=$((i + 1)); done
}

wait_for_gone() {
    # $1 = path, $2 = max tenths of a second
    i=0
    while [ -e "$1" ] && [ "$i" -lt "$2" ]; do sleep 0.1; i=$((i + 1)); done
}

mirror_pid() { pidof input_mirror 2>/dev/null; }

stop_mirror() {
    P=$(mirror_pid)
    [ -n "$P" ] && su -c "kill -KILL $P" 2>/dev/null
    i=0
    while [ -n "$(mirror_pid)" ] && [ "$i" -lt 30 ]; do sleep 0.1; i=$((i + 1)); done
}

# Start the daemon as root, detached. Root is test scaffolding only — the product itself reaches the
# same binary through PServerBinder with no root at all.
start_mirror() {
    su -c "$MIRROR $* > $LOG 2>&1 &"
    i=0
    while [ -z "$(mirror_pid)" ] && [ "$i" -lt 30 ]; do sleep 0.1; i=$((i + 1)); done
}

# However the run ends, Ctrl+C and a lost adb included: no daemon left holding a pad, nothing left
# hidden, and the user's vibration setting as it was.
cleanup() {
    trap '' INT TERM HUP
    stop_mirror
    [ -e "$STATE" ] && su -c "$MIRROR --heal --hidden-state-file $STATE" 2>/dev/null
    restore_vibration
    exec 3>&- 4>&- 5>&-
    sleep 0.5
    su -c "rm -rf $TMP $MIRROR" 2>/dev/null
}
restore_vibration() {
    [ -n "$ORIG_VIB" ] || return
    if [ "$ORIG_VIB" = "null" ]; then settings delete system vibrate_input_devices >/dev/null; else settings put system vibrate_input_devices "$ORIG_VIB"; fi
    ORIG_VIB=""
}

# --- setup ---------------------------------------------------------------------------------------

echo "=== setup ==="

# The app's supervisor would fight the suite for the controllers, so park it first.
am force-stop com.odininputmirror 2>/dev/null
stop_mirror

trap cleanup EXIT
trap 'exit 1' INT TERM HUP

rm -rf $TMP
mkdir -p $TMP

# Test the binary the app actually ships, not a rebuild that might drift from it.
if ! su -c "cp /data/data/com.odininputmirror/files/bin/input_mirror $MIRROR && chmod 755 $MIRROR" 2>/dev/null; then
    echo "  ABORT: no pude copiar el binario del daemon (esta instalada la app?)"
    exit 1
fi
echo "  daemon: $(su -c "$MIRROR" 2>&1 | head -n 1 | cut -c1-40)..."

SRCFIFO=$TMP/src.fifo
DSTFIFO=$TMP/dst.fifo
mkfifo $SRCFIFO $DSTFIFO

# Source keeps the Odin quirk vendor (0x2020): hide_node refuses anything else. The target takes the
# Xbox product id so the daemon's Nintendo face-button swap stays off and forwarding is 1:1.
$VPAD --name "E2E Source Pad" --vendor 0x2020 --product 0x0111 --path-file $TMP/src.path < $SRCFIFO &
exec 3> $SRCFIFO
$VPAD --name "E2E Target Pad" --vendor 0x2020 --product 0x0112 --path-file $TMP/dst.path < $DSTFIFO &
exec 4> $DSTFIFO

wait_for_file $TMP/src.path
wait_for_file $TMP/dst.path
SRC=$(cat $TMP/src.path)
DST=$(cat $TMP/dst.path)

if [ -z "$SRC" ] || [ -z "$DST" ]; then
    echo "  ABORT: no se crearon los pads sinteticos"
    exit 1
fi
echo "  source=$SRC  target=$DST"

# --- T1: forwarding fidelity ---------------------------------------------------------------------

echo ""
echo "=== T1: el daemon reenvia eventos al target ==="

start_mirror "$SRC" "$DST" --heartbeat-file $HEART
if [ -z "$(mirror_pid)" ]; then
    bad "el daemon arranco"
else
    ok "el daemon arranco (pid $(mirror_pid))"

    getevent -lt "$DST" > $TMP/fwd.txt 2>&1 &
    CAP=$!
    sleep 0.4

    echo "key 304 1" >&3; echo "syn" >&3
    echo "key 304 0" >&3; echo "syn" >&3
    echo "burst 40" >&3
    sleep 1.2
    kill $CAP 2>/dev/null

    # getevent labels 0x130 as BTN_GAMEPAD; BTN_SOUTH/BTN_A are aliases of the same code.
    expect_contains $TMP/fwd.txt "BTN_GAMEPAD" "el boton llega al target"
    expect_contains $TMP/fwd.txt "SYN_REPORT" "las tramas cierran con SYN_REPORT"

    ABS=$(grep -c "ABS_X" $TMP/fwd.txt 2>/dev/null)
    [ -z "$ABS" ] && ABS=0
    if [ "$ABS" -ge 30 ]; then
        ok "la rafaga llega completa (ABS_X x$ABS de 40)"
    else
        bad "la rafaga se perdio (ABS_X x$ABS, esperaba >=30)"
    fi
fi
stop_mirror

# --- T2: hide + restore --------------------------------------------------------------------------

echo ""
echo "=== T2: oculta el pad externo y lo devuelve al salir ==="

start_mirror "$SRC" "$DST" --hide-node "$SRC" --hidden-state-file $STATE --heartbeat-file $HEART
if [ -z "$(mirror_pid)" ]; then
    bad "el daemon arranco para ocultar"
else
    sleep 0.5
    expect_missing "$SRC" "el nodo del source desaparece de /dev/input"
    expect_exists  "$STATE" "queda registro de lo ocultado"

    # SIGTERM is the product's own stop signal; it must take the clean path that restores.
    su -c "kill -TERM $(mirror_pid)" 2>/dev/null
    stop_mirror
    sleep 0.5

    expect_exists  "$SRC" "el nodo vuelve tras una parada limpia"
    expect_missing "$STATE" "el registro se borra cuando restauro todo"
fi

# --- T3: orphan heal -----------------------------------------------------------------------------

echo ""
echo "=== T3: un daemon matado a lo bruto se puede sanar ==="

start_mirror "$SRC" "$DST" --hide-node "$SRC" --hidden-state-file $STATE --heartbeat-file $HEART
if [ -z "$(mirror_pid)" ]; then
    bad "el daemon arranco para el test de huerfano"
else
    sleep 0.5
    su -c "kill -KILL $(mirror_pid)" 2>/dev/null
    sleep 0.5

    expect_missing "$SRC" "SIGKILL deja el nodo oculto (sin cleanup)"
    expect_exists  "$STATE" "el registro sobrevive para poder sanar"

    su -c "$MIRROR --heal --hidden-state-file $STATE" 2>/dev/null
    sleep 0.3

    expect_exists  "$SRC" "--heal devuelve el nodo huerfano"
    expect_missing "$STATE" "--heal limpia el registro"
fi

# --- T4: owner watchdog --------------------------------------------------------------------------

echo ""
echo "=== T4: el daemon no sobrevive a su app ==="

start_mirror "$SRC" "$DST" --hide-node "$SRC" --hidden-state-file $STATE --heartbeat-file $HEART
if [ -z "$(mirror_pid)" ]; then
    bad "el daemon arranco para el test de watchdog"
else
    sleep 0.5
    expect_missing "$SRC" "el nodo esta oculto antes de la prueba"

    # Deleting the heartbeat is how the app signals "you have no owner": uninstalled, data cleared,
    # or a duplicate launch it abandoned.
    su -c "rm -f $HEART"
    wait_for_gone "/proc/$(mirror_pid)" 80

    if [ -z "$(mirror_pid)" ]; then
        ok "el daemon se apaga solo al perder su heartbeat"
    else
        bad "el daemon sigue vivo sin dueno"
        stop_mirror
    fi
    sleep 0.3
    expect_exists "$SRC" "y aun asi devuelve el nodo al salir"
fi

# --- T5: refuses to hide a node that is not the expected device ------------------------------------

echo ""
echo "=== T5: se niega a ocultar un dispositivo ajeno ==="

# Event numbers get recycled across reconnects, so the path the app resolved may point at something
# else by the time the daemon acts on it. Unlinking blindly there would take out an unrelated
# device; the daemon must check identity (EVIOCGID) and refuse.
#
# The decoy is --plain (a non-controller) rather than a foreign-vendor pad, because this handheld
# never lets a foreign-vendor CONTROLLER keep its node: the firmware republishes it as a 0x2020 twin
# and deletes the original, so there would be nothing left to test the refusal against.
FOREIGNFIFO=$TMP/foreign.fifo
mkfifo $FOREIGNFIFO
$VPAD --plain --name "E2E Decoy Device" --vendor 0x1234 --product 0x5678 --path-file $TMP/foreign.path < $FOREIGNFIFO &
exec 5> $FOREIGNFIFO
wait_for_file $TMP/foreign.path
FOREIGN=$(cat $TMP/foreign.path)

if [ -z "$FOREIGN" ] || [ ! -e "$FOREIGN" ]; then
    bad "se creo el senuelo y sobrevivio (sin el, el test no prueba nada)"
else
    ok "el senuelo existe antes de la prueba"
    start_mirror "$SRC" "$DST" --hide-node "$FOREIGN" --hidden-state-file $STATE --heartbeat-file $HEART
    sleep 0.6
    expect_exists "$FOREIGN" "el daemon NO desvincula un dispositivo ajeno"
    expect_contains $LOG "failed identity check" "y lo rechaza por identidad, no por accidente"
    stop_mirror
fi
exec 5>&-

# --- T6: hot reload ------------------------------------------------------------------------------

echo ""
echo "=== T6: cambiar un ajuste no reinicia el daemon ==="

CFG=$TMP/config.json
FIFO=$TMP/ctl
rm -f $CFG $FIFO
mkfifo $FIFO 2>/dev/null

generation() { sed -n 's/^generation //p' $HEART 2>/dev/null; }
write_config() {
    printf '{ "generation": %s, "home_as_back": %s, "combo_hold_kill_app": false, "virtual_mouse": false }\n' \
        "$1" "$2" > $CFG.tmp
    mv $CFG.tmp $CFG
}
# El daemon mantiene el fifo abierto en O_RDWR, asi que siempre hay lector; el timeout esta para que
# un daemon muerto a mitad del test falle en vez de colgar la suite entera.
poke() { poke_cmd reload; }
# Cualquier comando del canal de control. El daemon mantiene el fifo abierto en O_RDWR, asi que
# siempre hay lector; el timeout esta para que un daemon muerto falle en vez de colgar la suite.
poke_cmd() { timeout 2 sh -c "echo '$1' > $FIFO"; }
# Una pulsacion completa en el pad sintetico de origen (fd 3 es su stdin).
press_source() { echo "key $1 1" >&3; echo "syn" >&3; echo "key $1 0" >&3; echo "syn" >&3; }
# Un eje del pad de origen a un valor concreto. Los ejes van de -32768 a 32767 con reposo en 0.
move_source() { echo "abs $1 $2" >&3; echo "syn" >&3; }

write_config 1 false
start_mirror "$SRC" "$DST" --config-file $CFG --control-fifo $FIFO --hidden-state-file $STATE --heartbeat-file $HEART
PID_BEFORE=$(mirror_pid)
if [ -z "$PID_BEFORE" ]; then
    bad "el daemon arranco para el test de reload"
else
    sleep 1.2
    G=$(generation)
    if [ "$G" = "1" ]; then ok "adopta la config del arranque"; else bad "no publico la generacion inicial [$G]"; fi

    write_config 2 true
    poke
    sleep 1.5
    G=$(generation)
    if [ "$G" = "2" ]; then ok "adopta una config nueva sin reiniciar"; else bad "no adopto la generacion 2 [$G]"; fi

    echo '{ roto' > $CFG.tmp && mv $CFG.tmp $CFG
    poke
    sleep 1.5
    G=$(generation)
    if [ "$G" = "2" ]; then ok "rechaza una config rota y conserva la que corre"; else bad "adopto una config invalida [$G]"; fi
    expect_contains $LOG "keeping the running config" "y lo dice en el log en vez de fallar en silencio"

    # La asercion que le da sentido a todo el mecanismo: mismo proceso de punta a punta, o sea que el
    # grab exclusivo nunca se solto y el pad nunca se hizo visible.
    if [ "$(mirror_pid)" = "$PID_BEFORE" ]; then
        ok "el pid no cambio en ningun momento (no hubo restart)"
    else
        bad "el daemon se reinicio ($PID_BEFORE -> $(mirror_pid))"
    fi
    stop_mirror
fi
rm -f $CFG $FIFO

# --- T7: capture mode ----------------------------------------------------------------------------

echo ""
echo "=== T7: la captura reporta y no reenvia ==="

CAPLOG=$TMP/capture.log
rm -f $CAPLOG $CFG $FIFO
mkfifo $FIFO 2>/dev/null
write_config 1 false

start_mirror "$SRC" "$DST" --config-file $CFG --control-fifo $FIFO --capture-file $CAPLOG --heartbeat-file $HEART
if [ -z "$(mirror_pid)" ]; then
    bad "el daemon arranco para el test de captura"
else
    poke_cmd "capture button"
    sleep 0.5

    # Con la captura abierta, un boton tiene que aparecer en el log y NO llegar al target: apretar A
    # para mapearla no puede disparar A en lo que este en pantalla.
    timeout 3 getevent -lc 4 "$DST" > $TMP/t7.out 2>&1 &
    T7GE=$!
    sleep 0.4
    press_source 304
    sleep 1.5
    kill $T7GE 2>/dev/null

    expect_contains $CAPLOG "button 304" "reporta el codigo apretado"
    if [ -s $TMP/t7.out ]; then
        bad "reenvio al target mientras capturaba"
    else
        ok "no reenvia nada mientras captura"
    fi

    # El latch: una segunda pulsacion no agrega otra linea hasta que se pida el paso siguiente.
    press_source 305
    sleep 1
    if [ "$(wc -l < $CAPLOG)" = "1" ]; then
        ok "el latch retiene hasta el proximo paso"
    else
        bad "el latch no retuvo ($(wc -l < $CAPLOG) lineas)"
    fi

    poke_cmd "capture off"
    sleep 0.5
    rm -f $TMP/t7.out
    timeout 3 getevent -lc 4 "$DST" > $TMP/t7.out 2>&1 &
    T7GE=$!
    sleep 0.4
    press_source 304
    sleep 1.5
    kill $T7GE 2>/dev/null
    expect_contains $TMP/t7.out "BTN_GAMEPAD" "vuelve a reenviar al cerrar la captura"

    stop_mirror
fi
rm -f $CAPLOG $TMP/t7.out

# --- T8: el mapeo remapea ------------------------------------------------------------------------

echo ""
echo "=== T8: un mapeo en la config cambia el codigo reenviado ==="

# 304 (BTN_SOUTH) -> 307 (BTN_NORTH); 305 queda sin mapear y tiene que pasar intacto.
cat > $CFG.tmp <<'EOF'
{
  "generation": 1,
  "home_as_back": false,
  "combo_hold_kill_app": false,
  "virtual_mouse": false,
  "mapping": { "bindings": [[0, 304, 0, 0, 307, 0]] }
}
EOF
mv $CFG.tmp $CFG

start_mirror "$SRC" "$DST" --config-file $CFG --heartbeat-file $HEART
if [ -z "$(mirror_pid)" ]; then
    bad "el daemon arranco para el test de mapeo"
else
    timeout 4 getevent -lc 8 "$DST" > $TMP/t8.out 2>&1 &
    T8GE=$!
    sleep 0.5
    press_source 304
    press_source 305
    sleep 2
    kill $T8GE 2>/dev/null

    expect_contains $TMP/t8.out "BTN_NORTH" "el codigo mapeado llega remapeado"
    expect_contains $TMP/t8.out "BTN_EAST" "el codigo sin mapear pasa intacto"
    # getevent nombra 0x130 como BTN_GAMEPAD; si aparece, el mapeo no se aplico.
    if grep -q "BTN_GAMEPAD" $TMP/t8.out 2>/dev/null; then
        bad "llego el codigo ORIGINAL: el mapeo no se aplico"
    else
        ok "el codigo original no llega"
    fi

    stop_mirror
fi
rm -f $TMP/t8.out $CFG $FIFO

# --- T9: un eje llena un slot de boton --------------------------------------------------------------

echo ""
echo "=== T9: media travesia de un eje llega como boton ==="

# Lo que la division vieja (una tabla de botones, otra de ejes, sin puente) no podia expresar: el
# gatillo de un pad que lo reporta como eje ocupando el slot de un boton.
# [kind=2 (media travesia), ABS_Z, +1] -> [kind=0 (boton), BTN_NORTH]
cat > $CFG.tmp <<'EOF'
{
  "generation": 1,
  "home_as_back": false,
  "combo_hold_kill_app": false,
  "virtual_mouse": false,
  "mapping": { "bindings": [[2, 2, 1, 0, 307, 0]] }
}
EOF
mv $CFG.tmp $CFG

start_mirror "$SRC" "$DST" --config-file $CFG --heartbeat-file $HEART
if [ -z "$(mirror_pid)" ]; then
    bad "el daemon arranco para el test de eje-a-boton"
else
    # Primero por debajo del umbral: un gatillo apenas rozado no puede contar como apretado, o el
    # boton castanetea con el ruido del sensor.
    timeout 4 getevent -lc 6 "$DST" > $TMP/t9a.out 2>&1 &
    T9GE=$!
    sleep 0.5
    move_source 2 5000
    sleep 1.5
    kill $T9GE 2>/dev/null
    if grep -q "BTN_NORTH" $TMP/t9a.out 2>/dev/null; then
        bad "un roce del eje ya disparo el boton"
    else
        ok "por debajo del umbral no dispara"
    fi

    # Y ahora hasta el fondo.
    timeout 4 getevent -lc 8 "$DST" > $TMP/t9b.out 2>&1 &
    T9GE=$!
    sleep 0.5
    move_source 2 30000
    sleep 0.6
    move_source 2 0
    sleep 1.5
    kill $T9GE 2>/dev/null

    expect_contains $TMP/t9b.out "BTN_NORTH" "pasado el umbral llega como boton"
    # El evento de eje se consume: lo que el target ve es el boton, no las dos cosas.
    if grep -q "ABS_Z" $TMP/t9b.out 2>/dev/null; then
        bad "el eje original tambien llego al target"
    else
        ok "el eje original no llega"
    fi
    # Bajada y subida: sin la de vuelta el boton queda trabado apretado para siempre.
    if [ "$(grep -c "BTN_NORTH" $TMP/t9b.out 2>/dev/null)" = "2" ]; then
        ok "suelta el boton al volver el eje a reposo"
    else
        bad "no emitio el par apretar/soltar ($(grep -c "BTN_NORTH" $TMP/t9b.out 2>/dev/null) eventos)"
    fi

    stop_mirror
fi
rm -f $TMP/t9a.out $TMP/t9b.out $CFG

# --- T10: un boton llena una direccion de stick -----------------------------------------------------

echo ""
echo "=== T10: un boton llega como deflexion completa de un eje ==="

# El cruce inverso: [kind=0 (boton), BTN_SOUTH] -> [kind=2 (media travesia), ABS_RX, +1].
cat > $CFG.tmp <<'EOF'
{
  "generation": 1,
  "home_as_back": false,
  "combo_hold_kill_app": false,
  "virtual_mouse": false,
  "mapping": { "bindings": [[0, 304, 0, 2, 3, 1]] }
}
EOF
mv $CFG.tmp $CFG

start_mirror "$SRC" "$DST" --config-file $CFG --heartbeat-file $HEART
if [ -z "$(mirror_pid)" ]; then
    bad "el daemon arranco para el test de boton-a-eje"
else
    timeout 4 getevent -lc 8 "$DST" > $TMP/t10.out 2>&1 &
    T10GE=$!
    sleep 0.5
    press_source 304
    sleep 1.5
    kill $T10GE 2>/dev/null

    # Una fuente digital no tiene medias tintas: da el tope del recorrido, 32767 = 0x7fff.
    expect_contains $TMP/t10.out "ABS_RX" "el boton llega como eje"
    expect_contains $TMP/t10.out "00007fff" "y con la deflexion al tope"
    # Y vuelve a reposo al soltar, o el stick queda clavado contra el borde.
    expect_contains $TMP/t10.out "00000000" "vuelve a reposo al soltar"
    if grep -q "BTN_GAMEPAD" $TMP/t10.out 2>/dev/null; then
        bad "el boton original tambien llego al target"
    else
        ok "el boton original no llega"
    fi

    stop_mirror
fi
rm -f $TMP/t10.out $CFG $FIFO

# --- T11: la captura no puede dejar el pad mudo -----------------------------------------------------

echo ""
echo "=== T11: una captura abandonada expira sola ==="

# Mientras hay un paso abierto el daemon no reenvia NADA. Si la app se cae ahi, el pad queda mudo y
# no hay forma de revivirlo desde el pad mismo — el timeout es la unica salida. Tarda sus 30s reales
# porque es lo que se esta probando; no hay forma honesta de acelerarlo.
rm -f $CFG $FIFO
mkfifo $FIFO 2>/dev/null
write_config 1 false

start_mirror "$SRC" "$DST" --config-file $CFG --control-fifo $FIFO --capture-file $TMP/t11.cap --heartbeat-file $HEART
if [ -z "$(mirror_pid)" ]; then
    bad "el daemon arranco para el test de expiracion"
else
    poke_cmd "capture button"
    sleep 0.5

    # Confirmar primero que efectivamente esta mudo, o el test pasaria aunque la captura ni se abrio.
    timeout 3 getevent -lc 4 "$DST" > $TMP/t11a.out 2>&1 &
    T11GE=$!
    sleep 0.4
    press_source 304
    sleep 1.5
    kill $T11GE 2>/dev/null
    if [ -s $TMP/t11a.out ]; then
        bad "la captura ni siquiera silencio el pad"
    else
        ok "con la captura abierta el pad esta mudo"
    fi

    echo "  (esperando los 30s del timeout...)"
    sleep 31

    timeout 4 getevent -lc 4 "$DST" > $TMP/t11b.out 2>&1 &
    T11GE=$!
    sleep 0.4
    press_source 304
    sleep 1.5
    kill $T11GE 2>/dev/null
    expect_contains $TMP/t11b.out "BTN_GAMEPAD" "el pad revive solo sin que nadie cierre la captura"

    stop_mirror
fi
rm -f $TMP/t11.cap $TMP/t11a.out $TMP/t11b.out $CFG $FIFO

# --- T12: virtual mouse ----------------------------------------------------------------------------
#
# The one feature whose failure is silent: the pointer lives on its own uinput device, so a mistake
# here does not break forwarding, it just means Select+R3 does nothing — or worse, leaves a pointer
# behind that nothing will ever destroy. Asserts on the device's existence in /proc/bus/input/devices
# rather than on a log line, because that is what Android itself reacts to.

echo ""
echo "=== T12: el raton virtual aparece y se va con el combo ==="

# The pointer's own node, by the name mouse.c gives it. The handlers line reads
# "H: Handlers=event7 mouse2", so the prefix has to come off before the fields mean anything.
mouse_node() {
    awk '/Name="Docking Enhancer Mouse"/{f=1}
         f && /Handlers=/ {
             sub(/.*Handlers=/, "")
             for (i = 1; i <= NF; i++) if ($i ~ /^event/) { print "/dev/input/" $i; exit }
         }' /proc/bus/input/devices 2>/dev/null
}

# Select+R3 has to be HELD past the toggle threshold (500ms); the daemon completes it on a poll
# timeout, so nothing new needs to arrive for it to fire.
hold_mouse_combo() {
    echo "key 314 1" >&3; echo "syn" >&3
    echo "key 318 1" >&3; echo "syn" >&3
    sleep 0.9
    echo "key 318 0" >&3; echo "syn" >&3
    echo "key 314 0" >&3; echo "syn" >&3
    echo "syn" >&3
    sleep 0.4
}

start_mirror "$SRC" "$DST" --virtual-mouse --heartbeat-file $HEART
if [ -z "$(mirror_pid)" ]; then
    bad "el daemon arranco en modo raton"
else
    if [ -z "$(mouse_node)" ]; then
        ok "sin el combo no hay puntero"
    else
        bad "sin el combo no hay puntero  [ya existe $(mouse_node)]"
    fi

    hold_mouse_combo
    MOUSE=$(mouse_node)

    if [ -n "$MOUSE" ]; then
        ok "el combo crea el puntero ($MOUSE)"

        getevent -lt "$MOUSE" > $TMP/t12.mouse 2>&1 &
        T12M=$!
        getevent -lt "$DST"   > $TMP/t12.dst   2>&1 &
        T12D=$!
        sleep 0.4

        # Stick deflection becomes cursor motion on the frame cadence, not per event.
        echo "abs 0 30000" >&3; echo "syn" >&3
        sleep 0.3
        echo "abs 0 -30000" >&3; echo "syn" >&3
        sleep 0.3
        echo "abs 0 0" >&3; echo "syn" >&3
        # A and B become the two clicks.
        echo "key 304 1" >&3; echo "syn" >&3
        sleep 0.2
        echo "key 304 0" >&3; echo "syn" >&3
        echo "key 305 1" >&3; echo "syn" >&3
        sleep 0.2
        echo "key 305 0" >&3; echo "syn" >&3
        sleep 0.5
        kill $T12M $T12D 2>/dev/null

        expect_contains $TMP/t12.mouse "REL_X" "el stick mueve el cursor"
        # getevent prints 0x110 as BTN_MOUSE, never BTN_LEFT — same code, different alias, exactly
        # like BTN_GAMEPAD for 0x130. Asserting on BTN_LEFT reads as a broken click that works fine.
        expect_contains $TMP/t12.mouse "BTN_MOUSE" "A hace click izquierdo"
        expect_contains $TMP/t12.mouse "BTN_RIGHT" "B hace click derecho"
        # The whole point of mouse mode: the game underneath stops receiving the pad.
        if grep -q "BTN_GAMEPAD" $TMP/t12.dst 2>/dev/null; then
            bad "el pad sigue llegando al target mientras el raton esta activo"
        else
            ok "el pad deja de llegar al target mientras el raton esta activo"
        fi

        hold_mouse_combo
        if [ -z "$(mouse_node)" ]; then
            ok "el combo se lleva el puntero"
        else
            bad "el combo se lleva el puntero  [sigue ahi $(mouse_node)]"
        fi

        # Forwarding has to come back, or the pad is left mute.
        getevent -lt "$DST" > $TMP/t12.back 2>&1 &
        T12B=$!
        sleep 0.4
        echo "key 304 1" >&3; echo "syn" >&3
        echo "key 304 0" >&3; echo "syn" >&3
        sleep 0.5
        kill $T12B 2>/dev/null
        expect_contains $TMP/t12.back "BTN_GAMEPAD" "el pad vuelve a llegar al target al salir"
    else
        bad "el combo crea el puntero"
    fi

    stop_mirror
    # Nothing may outlive the daemon: a stranded pointer would sit in the device list forever.
    if [ -z "$(mouse_node)" ]; then
        ok "no queda ningun puntero tras cerrar el daemon"
    else
        bad "quedo un puntero huerfano  [$(mouse_node)]"
    fi
fi
rm -f $TMP/t12.mouse $TMP/t12.dst $TMP/t12.back

# --- T13: hides its own source even with a foreign vendor ---------------------------------------

echo ""
echo "=== T13: oculta su propio source aunque no sea vendor 0x2020 ==="

# With two pads connected the firmware republishes only one; the other keeps its real node and real
# vendor, and games list it while it is being mirrored. The daemon may hide that node because it is
# provably its own grabbed source (same device number) — and must still refuse any OTHER foreign node.
OWNFIFO=$TMP/own.fifo
mkfifo $OWNFIFO
$VPAD --plain --name "E2E Untwinned Pad" --vendor 0x2dc8 --product 0x301c --path-file $TMP/own.path < $OWNFIFO &
exec 6> $OWNFIFO
wait_for_file $TMP/own.path
OWN=$(cat $TMP/own.path)

if [ -z "$OWN" ] || [ ! -e "$OWN" ]; then
    bad "se creo el pad sin gemelo y conserva su nodo (sin el, el test no prueba nada)"
else
    start_mirror "$OWN" "$DST" --hide-node "$OWN" --hidden-state-file $STATE --heartbeat-file $HEART
    if [ -z "$(mirror_pid)" ]; then
        bad "el daemon arranco sobre el pad sin gemelo"
    else
        sleep 0.5
        expect_missing "$OWN" "su propio source desaparece aunque el vendor sea ajeno"
        su -c "kill -TERM $(mirror_pid)" 2>/dev/null
        stop_mirror
        sleep 0.5
        expect_exists "$OWN" "y vuelve tras una parada limpia"
    fi
fi
exec 6>&-
rm -f $TMP/own.path $OWNFIFO

# --- T14: a source the firmware twinned meanwhile stays hidden ----------------------------------

echo ""
echo "=== T14: no restaura un source que el firmware gemelo mientras corria ==="

# A pad mirrored while untwinned can be twinned later (its owner reconnects it). Restoring its real
# node at stop would leave the pad listed twice — the twin AND the real node — so the daemon has to
# notice a 0x2020 device of the same name and leave the real node to the firmware.
LATEFIFO=$TMP/late.fifo
TWINFIFO=$TMP/twin.fifo
mkfifo $LATEFIFO $TWINFIFO
$VPAD --plain --name "E2E Late Twin Pad" --vendor 0x2dc8 --product 0x301c --path-file $TMP/late.path < $LATEFIFO &
exec 6> $LATEFIFO
wait_for_file $TMP/late.path
LATE=$(cat $TMP/late.path)

if [ -z "$LATE" ] || [ ! -e "$LATE" ]; then
    bad "se creo el pad sin gemelo (sin el, el test no prueba nada)"
else
    start_mirror "$LATE" "$DST" --hide-node "$LATE" --hidden-state-file $STATE --heartbeat-file $HEART
    if [ -z "$(mirror_pid)" ]; then
        bad "el daemon arranco sobre el pad sin gemelo"
    else
        sleep 0.5
        expect_missing "$LATE" "el source se oculta"
        $VPAD --name "E2E Late Twin Pad" --vendor 0x2020 --product 0x0111 --path-file $TMP/twin.path < $TWINFIFO &
        exec 7> $TWINFIFO
        wait_for_file $TMP/twin.path
        su -c "kill -TERM $(mirror_pid)" 2>/dev/null
        stop_mirror
        sleep 0.5
        expect_missing "$LATE" "con un gemelo presente el source sigue oculto tras parar"
        exec 7>&-
    fi
fi
exec 6>&-
rm -f $TMP/late.path $TMP/twin.path $LATEFIFO $TWINFIFO

# --- T15: the Nintendo face-button swap obeys the app, not the target's id ---------------------

echo ""
echo "=== T15: --nintendo-layout cruza A/B y X/Y aunque el target sea modo Xbox ==="

# Which ids mean "Nintendo layout" is handheld data the app owns now. The target here is 0x0112
# (Xbox mode), so a swap can only come from the flag.
start_mirror "$SRC" "$DST" --nintendo-layout --heartbeat-file $HEART
if [ -z "$(mirror_pid)" ]; then
    bad "el daemon arranco con --nintendo-layout"
else
    timeout 4 getevent -lc 8 "$DST" > $TMP/t15.out 2>&1 &
    T15GE=$!
    sleep 0.5
    press_source 304
    press_source 307
    sleep 2
    kill $T15GE 2>/dev/null

    expect_contains $TMP/t15.out "BTN_EAST" "A sale como B"
    expect_contains $TMP/t15.out "BTN_WEST" "X sale como Y"
    if grep -q "BTN_GAMEPAD" $TMP/t15.out 2>/dev/null; then
        bad "llego A sin cruzar: el flag no se aplico"
    else
        ok "A no llega sin cruzar"
    fi
    stop_mirror
fi
rm -f $TMP/t15.out

# --- T16: the hide vendor follows the target, and the target itself is never hidden -------------

echo ""
echo "=== T16: oculta gemelos del vendor del target, sea cual sea, y nunca el target ==="

# No handheld list in the daemon any more: a twin is whatever carries the TARGET's vendor. A target
# with a vendor no handheld uses (0x1234) must make a same-vendor decoy hideable — and must itself
# be refused even when asked, since it carries that vendor by definition. Both --plain so the
# firmware leaves their nodes alone.
PTFIFO=$TMP/pt.fifo
PDFIFO=$TMP/pd.fifo
mkfifo $PTFIFO $PDFIFO
$VPAD --plain --name "E2E Foreign Target" --vendor 0x1234 --product 0x9999 --path-file $TMP/pt.path < $PTFIFO &
exec 8> $PTFIFO
$VPAD --plain --name "E2E Foreign Twin" --vendor 0x1234 --product 0x5679 --path-file $TMP/pd.path < $PDFIFO &
exec 9> $PDFIFO
wait_for_file $TMP/pt.path
wait_for_file $TMP/pd.path
PT=$(cat $TMP/pt.path)
PD=$(cat $TMP/pd.path)

if [ -z "$PT" ] || [ -z "$PD" ] || [ ! -e "$PT" ] || [ ! -e "$PD" ]; then
    bad "se crearon el target y el gemelo ajenos (sin ellos, el test no prueba nada)"
else
    start_mirror "$SRC" "$PT" --hide-node "$PD" --hide-node "$PT" --hidden-state-file $STATE --heartbeat-file $HEART
    if [ -z "$(mirror_pid)" ]; then
        bad "el daemon arranco sobre un target de vendor ajeno"
    else
        sleep 0.6
        expect_missing "$PD" "oculta el nodo con el vendor del target"
        expect_exists "$PT" "no oculta el target aunque se lo pidan"
        expect_contains $LOG "is the mirror target" "y lo rechaza por ser el target"
        su -c "kill -TERM $(mirror_pid)" 2>/dev/null
        stop_mirror
        sleep 0.5
        expect_exists "$PD" "devuelve el gemelo al salir"
    fi
fi
exec 8>&-
exec 9>&-
rm -f $TMP/pt.path $TMP/pd.path $PTFIFO $PDFIFO
# --- T17: an unbound axis is rescaled into the target's range --------------------------------------
# A pad the firmware does not republish is read from its raw HID node, which reports the vendor's
# ranges (0..255 here) rather than the internal controller's. Copied raw, full deflection lands under
# 1% of the target's travel and the sticks and triggers look dead while every button works.

echo ""
echo "=== T17: un eje sin mapeo se reescala al rango del target ==="

NARROWFIFO=$TMP/narrow.fifo
mkfifo $NARROWFIFO
$VPAD --name "E2E Narrow Pad" --vendor 0x2020 --product 0x0111 --abs-range 0:255 \
    --path-file $TMP/narrow.path < $NARROWFIFO &
exec 5> $NARROWFIFO
wait_for_file $TMP/narrow.path
NARROW=$(cat $TMP/narrow.path)

if [ -z "$NARROW" ]; then
    bad "se creo el pad de rango 0..255"
else
    start_mirror "$NARROW" "$DST" --heartbeat-file $HEART
    getevent -l "$DST" > $TMP/t13.out 2>&1 &
    T17=$!
    sleep 0.4
    # Ends of travel, not the middle: those are what a raw copy gets wrong by two orders of magnitude.
    echo "abs 0 255" >&5; echo "syn" >&5
    echo "abs 0 0" >&5; echo "syn" >&5
    sleep 0.5
    kill $T17 2>/dev/null
    # getevent -l prints the value as 8 hex digits: 32767 and -32768.
    expect_contains $TMP/t13.out "ABS_X.*00007fff" "el tope de 0..255 llega como el tope del target"
    expect_contains $TMP/t13.out "ABS_X.*ffff8000" "el minimo de 0..255 llega como el minimo del target"
    stop_mirror
fi
exec 5>&-
rm -f $NARROWFIFO $TMP/narrow.path $TMP/t13.out

# --- T18: a kernel-layout pad is bridged onto a HID-layout target ---------------------------------
# An xpad or a DualShock read from its own node puts the right stick on RX/RY and the triggers on
# Z/RZ; the Odin's built-in pad has no RX/RY and reads Z/RZ as its right stick. Copied code for code,
# the right stick went dead and the triggers moved the right stick.

echo ""
echo "=== T18: un pad con layout del kernel se traduce al layout HID del target ==="

HIDFIFO=$TMP/hid.fifo
mkfifo $HIDFIFO
$VPAD --name "E2E HID Target" --vendor 0x2020 --product 0x0112 --layout hid \
    --path-file $TMP/hid.path < $HIDFIFO &
exec 5> $HIDFIFO
wait_for_file $TMP/hid.path
HIDDST=$(cat $TMP/hid.path)

if [ -z "$HIDDST" ]; then
    bad "se creo el target con layout HID"
else
    start_mirror "$SRC" "$HIDDST" --heartbeat-file $HEART
    getevent -l "$HIDDST" > $TMP/t18.out 2>&1 &
    T18=$!
    sleep 0.4
    # Distinct values per control, so a hit can only have come from the axis it is meant to.
    echo "abs 3 12345" >&3; echo "syn" >&3   # ABS_RX: right stick X
    echo "abs 2 23456" >&3; echo "syn" >&3   # ABS_Z: left trigger
    sleep 0.5
    kill $T18 2>/dev/null
    expect_contains $TMP/t18.out "ABS_Z.*00003039" "el stick derecho (RX) llega como el stick derecho del target (Z)"
    expect_contains $TMP/t18.out "ABS_BRAKE.*00005ba0" "el gatillo izquierdo (Z) llega como el gatillo del target (BRAKE)"
    if grep -q "ABS_Z.*00005ba0" $TMP/t18.out 2>/dev/null; then
        bad "el gatillo movio el stick derecho"
    else
        ok "el gatillo no mueve el stick derecho"
    fi
    stop_mirror
fi
exec 5>&-
rm -f $HIDFIFO $TMP/hid.path $TMP/t18.out

# --- T19: monitor mode echoes what reaches the target and keeps forwarding -----------------------

echo ""
echo "=== T19: el modo monitor repite lo reenviado y sigue reenviando ==="

MONLOG=$TMP/monitor.log
rm -f $MONLOG $CFG $FIFO
mkfifo $FIFO 2>/dev/null
write_config 1 false

start_mirror "$SRC" "$DST" --config-file $CFG --control-fifo $FIFO --capture-file $MONLOG --heartbeat-file $HEART
if [ -z "$(mirror_pid)" ]; then
    bad "el daemon arranco para el test de monitor"
else
    poke_cmd "monitor on"
    sleep 0.5
    timeout 3 getevent -lc 4 "$DST" > $TMP/t19.out 2>&1 &
    T19GE=$!
    sleep 0.4
    press_source 304
    sleep 1.5
    kill $T19GE 2>/dev/null

    expect_contains $MONLOG "out 1 304 1" "el log repite el boton que llego al target"
    expect_contains $MONLOG "range 0 " "el log dice el recorrido de los ejes del target"
    if [ -s $TMP/t19.out ]; then
        ok "sigue reenviando con el monitor prendido"
    else
        bad "dejo de reenviar con el monitor prendido"
    fi

    poke_cmd "monitor off"
    sleep 0.5
    before=$(wc -l < $MONLOG)
    press_source 305
    sleep 1
    if [ "$(wc -l < $MONLOG)" = "$before" ]; then
        ok "monitor off deja de escribir el log"
    else
        bad "monitor off siguio escribiendo el log"
    fi
fi
stop_mirror
rm -f $MONLOG $TMP/t19.out

# --- T20: game rumble ----------------------------------------------------------------------------

echo ""
echo "=== T20: la vibracion del juego va al pad externo ==="

# A source that can rumble. Hidden while mirrored, like the real pad: a node Android can still see
# would also get the system's vibrations directly, and the log would mix its effects with ours.
FFFIFO=$TMP/ff.fifo
FFLOG=$TMP/ff.log
RSTATE=$TMP/rumble.state
RCFG=$TMP/rumble.json
RFIFO=$TMP/rumble.ctl
mkfifo $FFFIFO $RFIFO
# Product 0x0111, the firmware's own twin id: with no real external pad connected, the firmware takes
# any other 0x2020 pad for one, deletes its node and republishes it, and every check below would
# see a daemon whose source vanished at start.
$VPAD --name "E2E Rumble Pad" --vendor 0x2020 --product 0x0111 --ff --ff-log $FFLOG --path-file $TMP/ff.path < $FFFIFO &
exec 5> $FFFIFO
wait_for_file $TMP/ff.path
FFSRC=$(cat $TMP/ff.path)

ORIG_VIB=$(settings get system vibrate_input_devices)
settings put system vibrate_input_devices 0
vib() { settings get system vibrate_input_devices; }
rumble_line() { sed -n 's/^rumble //p' $HEART 2>/dev/null; }
sink_listed() { grep -q 'Name="Docking Enhancer Rumble"' /proc/bus/input/devices; }
rumble_config() {
    printf '{ "generation": %s, "rumble": %s, "activation_buzz": %s }\n' "$1" "$2" "$3" > $RCFG.tmp
    mv $RCFG.tmp $RCFG
}
start_rumble() {
    : > $FFLOG
    start_mirror "$FFSRC" "$DST" --hide-node "$FFSRC" --hidden-state-file $STATE --config-file $RCFG \
        --control-fifo $RFIFO --rumble-state-file $RSTATE --heartbeat-file $HEART
    sleep 2
}

rumble_config 1 true true
start_rumble
PID_BEFORE=$(mirror_pid)
if [ -z "$PID_BEFORE" ]; then
    bad "el daemon arranco con un pad que vibra"
else
    if grep -q '^upload [0-9]* 32768 32768 250$' $FFLOG && grep -q '^play [0-9]* 1$' $FFLOG; then
        ok "zumbido de activacion de 250 ms en el pad"
    else
        bad "no llego el zumbido de activacion [$(tr '\n' ';' < $FFLOG)]"
    fi
    if [ "$(rumble_line)" = "ok" ]; then ok "heartbeat: rumble ok"; else bad "heartbeat dice rumble [$(rumble_line)]"; fi
    if [ "$(vib)" = "1" ]; then ok "vibrate_input_devices queda en 1"; else bad "vibrate_input_devices es [$(vib)]"; fi
    expect_contains $RSTATE "^0$" "guarda el valor anterior (0) antes de cambiarlo"

    CLASSES=$(dumpsys input | grep -A1 ': Docking Enhancer Rumble$' | sed -n 's/.*Classes: //p' | head -n 1)
    case "$CLASSES" in
        *VIBRATOR*GAMEPAD*|*GAMEPAD*) bad "Android ve el sink como gamepad [$CLASSES]" ;;
        *VIBRATOR*) ok "Android ve el sink como vibrador y no como gamepad [$CLASSES]" ;;
        *) bad "el sink no aparece en dumpsys input [$CLASSES]" ;;
    esac

    : > $FFLOG
    cmd vibrator_manager synced -f oneshot 300 >/dev/null 2>&1
    sleep 1
    if grep -q '^upload [0-9]* [0-9]* [0-9]* 300$' $FFLOG && grep -q '^play [0-9]* 1$' $FFLOG; then
        ok "una vibracion del sistema de 300 ms llega al pad"
    else
        bad "la vibracion no llego al pad [$(tr '\n' ';' < $FFLOG)]"
    fi

    # The user's strength scales what the game asked for, live: half, then nothing at all.
    FULL=$(sed -n 's/^upload [0-9]* \([0-9]*\) [0-9]* 300$/\1/p' $FFLOG | tail -n 1)
    strength_config() {
        printf '{ "generation": %s, "rumble": true, "rumble_strength": %s }\n' "$1" "$2" > $RCFG.tmp
        mv $RCFG.tmp $RCFG
        timeout 2 sh -c "echo reload > $RFIFO"
        sleep 1
        : > $FFLOG
        cmd vibrator_manager synced -f oneshot 310 >/dev/null 2>&1
        sleep 1
        sed -n 's/^upload [0-9]* \([0-9]*\) \([0-9]*\) 310$/\1/p' $FFLOG | tail -n 1
    }
    HALF=$(strength_config 2 50)
    if [ -n "$FULL" ] && [ -n "$HALF" ] && [ "$HALF" -ge $((FULL / 2 - 2)) ] && [ "$HALF" -le $((FULL / 2 + 2)) ]; then
        ok "fuerza al 50%: la vibracion llega a la mitad ($FULL -> $HALF)"
    else
        bad "fuerza al 50%: esperaba la mitad de [$FULL] y llego [$HALF]"
    fi
    # The app's Test button: a shake nobody's game asked for, at that same strength.
    : > $FFLOG
    timeout 2 sh -c "echo 'rumble test' > $RFIFO"
    sleep 1
    TESTED=$(sed -n 's/^upload [0-9]* \([0-9]*\) [0-9]* 500$/\1/p' $FFLOG | tail -n 1)
    if [ -n "$TESTED" ] && [ "$TESTED" -ge 32766 ] && [ "$TESTED" -le 32769 ] && grep -q '^play [0-9]* 1$' $FFLOG; then
        ok "vibracion de prueba al 50% ($TESTED)"
    else
        bad "vibracion de prueba: llego [$(tr '\n' ';' < $FFLOG)]"
    fi
    NONE=$(strength_config 3 0)
    if [ -z "$NONE" ] || [ "$NONE" = "0" ]; then ok "fuerza al 0%: no vibra"; else bad "fuerza al 0%: llego [$NONE]"; fi

    rumble_config 4 false true
    timeout 2 sh -c "echo reload > $RFIFO"
    sleep 1.5
    if sink_listed; then bad "rumble off en vivo no saco el sink"; else ok "rumble off en vivo saca el sink"; fi
    if [ "$(vib)" = "0" ]; then ok "y devuelve el ajuste a 0"; else bad "el ajuste quedo en [$(vib)]"; fi
    if [ "$(rumble_line)" = "off" ]; then ok "heartbeat: rumble off"; else bad "heartbeat dice rumble [$(rumble_line)]"; fi
    if [ "$(mirror_pid)" = "$PID_BEFORE" ]; then ok "sin reiniciar el daemon"; else bad "el daemon se reinicio"; fi

    printf '{ "generation": 5, "rumble": true, "rumble_strength": 100 }\n' > $RCFG.tmp && mv $RCFG.tmp $RCFG
    timeout 2 sh -c "echo reload > $RFIFO"
    sleep 1.5
    if sink_listed && [ "$(vib)" = "1" ]; then ok "rumble on en vivo lo vuelve a poner"; else bad "rumble on en vivo no volvio [$(vib)]"; fi

    su -c "kill -TERM $(mirror_pid)" 2>/dev/null
    wait_for_gone /proc/$PID_BEFORE 30
    if [ "$(vib)" = "0" ]; then ok "parada limpia: el ajuste vuelve a 0 exacto"; else bad "parada limpia dejo [$(vib)]"; fi
    expect_missing $RSTATE "parada limpia: borra el registro"
    if sink_listed; then bad "el sink sobrevivio al daemon"; else ok "el sink se va con el daemon"; fi
fi
stop_mirror

# Hard kill: the setting stays at 1 until --heal, which needs nothing hidden to run.
settings delete system vibrate_input_devices
rumble_config 6 true false
start_rumble
if [ -z "$(mirror_pid)" ]; then
    bad "el daemon arranco para el test de heal del ajuste"
else
    if grep -q '^upload' $FFLOG; then bad "activation_buzz false igual zumbo"; else ok "activation_buzz false: sin zumbido"; fi
    su -c "kill -KILL $(mirror_pid)" 2>/dev/null
    sleep 0.5
    if [ "$(vib)" = "1" ]; then ok "SIGKILL deja el ajuste en 1"; else bad "tras SIGKILL el ajuste es [$(vib)]"; fi
    expect_exists $RSTATE "y el registro para sanarlo"
    su -c "$MIRROR --heal --hidden-state-file $STATE" 2>/dev/null
    su -c "$MIRROR --heal --rumble-state-file $RSTATE" 2>/dev/null
    sleep 0.3
    if [ "$(vib)" = "null" ]; then ok "--heal lo borra (antes no existia)"; else bad "--heal dejo [$(vib)]"; fi
    expect_missing $RSTATE "--heal limpia el registro del ajuste"
fi
stop_mirror

# A pad that cannot rumble: the mirror still runs, says so, and leaves the setting alone.
settings put system vibrate_input_devices 0
start_mirror "$SRC" "$DST" --config-file $RCFG --rumble-state-file $RSTATE --heartbeat-file $HEART
sleep 1.5
if [ -z "$(mirror_pid)" ]; then
    bad "el mirror arranca con un pad sin FF"
else
    ok "el mirror arranca con un pad sin FF"
    if [ "$(rumble_line)" = "no_ff" ]; then ok "heartbeat: rumble no_ff"; else bad "heartbeat dice rumble [$(rumble_line)]"; fi
    if [ "$(vib)" = "0" ]; then ok "sin FF no toca el ajuste"; else bad "sin FF el ajuste quedo en [$(vib)]"; fi
    expect_missing $RSTATE "sin FF no deja registro"
fi
stop_mirror

exec 5>&-
restore_vibration
rm -f $FFFIFO $FFLOG $RSTATE $RCFG $RFIFO

# --- T21: SDL source fallback ------------------------------------------------------------------
# A uinput pad has no hidraw node and no USB interface, so SDL has nothing to open: the daemon must
# say "input kernel" and forward as before, with SDL left to try (auto) or asked for (sdl).

echo ""
echo "=== T21: un pad sintetico queda en el camino del kernel ==="
input_line() { sed -n 's/^input //p' $HEART 2>/dev/null; }

t21_forwarding() {
    getevent -lt "$DST" > $TMP/t21.txt 2>&1 &
    CAP=$!
    sleep 0.4
    echo "key 304 1" >&3; echo "syn" >&3
    echo "key 304 0" >&3; echo "syn" >&3
    sleep 0.6
    kill $CAP 2>/dev/null
    expect_contains $TMP/t21.txt "BTN_GAMEPAD" "$1: el boton llega al target"
}

start_mirror "$SRC" "$DST" --input-driver auto --heartbeat-file $HEART
sleep 1.2
if [ -z "$(mirror_pid)" ]; then
    bad "auto: el daemon arranco"
else
    if [ "$(input_line)" = "kernel" ]; then ok "auto: heartbeat input kernel"; else bad "auto: heartbeat dice input [$(input_line)]"; fi
    t21_forwarding "auto"
fi
stop_mirror

T0=$(date +%s)
start_mirror "$SRC" "$DST" --input-driver sdl --heartbeat-file $HEART
i=0
while [ "$(input_line)" != "kernel" ] && [ "$i" -lt 35 ]; do sleep 0.1; i=$((i + 1)); done
T1=$(date +%s)
if [ -z "$(mirror_pid)" ]; then
    bad "sdl: el daemon arranco"
elif [ "$(input_line)" = "kernel" ] && [ $((T1 - T0)) -le 4 ]; then
    ok "sdl: cae al kernel en $((T1 - T0)) s"
    t21_forwarding "sdl"
else
    bad "sdl: heartbeat dice input [$(input_line)] tras $((T1 - T0)) s"
fi
stop_mirror

# --- T22: --scan ---------------------------------------------------------------------------------
# The app lists pads through `input_mirror --scan`. A uinput pad is no device SDL drives (no hidraw,
# no USB interface) and the internal pad carries the firmware vendor: the scan runs, exits 0 and
# lists neither. Real pads it may list are the handheld's business, not this test's.

echo ""
echo "=== T22: --scan corre y no lista los pads sinteticos ==="
$MIRROR --scan > $TMP/t22.txt 2>$TMP/t22.err
T22_EXIT=$?
if [ "$T22_EXIT" -eq 0 ]; then ok "scan: sale 0"; else bad "scan: salio $T22_EXIT ($(head -1 $TMP/t22.err))"; fi
if grep -q "/dev/input/" $TMP/t22.txt; then bad "scan: lista un nodo evdev"; else ok "scan: ningun nodo evdev"; fi
if grep -q "	2020:" $TMP/t22.txt; then bad "scan: lista un pad del firmware"; else ok "scan: ningun pad del firmware"; fi
if grep -qv "^pad	sdl:" $TMP/t22.txt; then bad "scan: una linea fuera de formato"; else ok "scan: solo lineas pad"; fi

# --- T23: custom combos --------------------------------------------------------------------------
# The buttons for Back and for mouse mode as the user chose them in Settings, arriving live. The old
# buttons have to go back to being plain buttons: a Home that still acted as Back would be a combo
# the user cannot see anywhere.

echo ""
echo "=== T23: los combos usan los botones elegidos ==="

CFG=$TMP/t23.json
FIFO=$TMP/t23.ctl
mkfifo $FIFO
combo_config() {
    printf '{ "generation": %s, "home_as_back": true, "virtual_mouse": true, "triggers": { "back": %s, "mouse": %s } }\n' \
        "$1" "$2" "$3" > $CFG.tmp
    mv $CFG.tmp $CFG
}
focused() { dumpsys window 2>/dev/null | grep mCurrentFocus; }  # one per display
in_settings() { focused | grep -q com.android.settings; }
open_settings() {
    am start -a android.settings.SETTINGS > /dev/null 2>&1
    i=0
    while ! in_settings && [ "$i" -lt 30 ]; do sleep 0.1; i=$((i + 1)); done
    sleep 0.5
}

combo_config 1 "[316]" "[314, 318]"
start_mirror "$SRC" "$DST" --config-file $CFG --control-fifo $FIFO --heartbeat-file $HEART
if [ -z "$(mirror_pid)" ]; then
    bad "el daemon arranco para el test de combos"
else
    sleep 0.8
    combo_config 2 "[304]" "[310, 311]"
    timeout 2 sh -c "echo reload > $FIFO"
    sleep 1

    open_settings
    if in_settings; then
        getevent -lt "$DST" > $TMP/t23.txt 2>&1 &
        CAP=$!
        sleep 0.4
        press_source 316
        sleep 1.5
        # A press Back consumes never reaches the target. Android takes this one to the launcher, as any
        # Home, so Settings has to be brought back.
        expect_contains $TMP/t23.txt "BTN_MODE" "Home ya no hace Back: llega al target"
        open_settings
        press_source 304
        sleep 2
        if in_settings; then bad "el boton elegido no hizo Back"; else ok "el boton elegido hace Back"; fi
        kill $CAP 2>/dev/null
        if grep -q "BTN_GAMEPAD" $TMP/t23.txt; then bad "y ademas llega al target"; else ok "y no llega al target"; fi
    else
        bad "no pude abrir Ajustes para probar Back (pantalla apagada?) [$(focused)]"
    fi

    hold_mouse_combo
    if [ -z "$(mouse_node)" ]; then ok "Select+R3 ya no abre el raton"; else bad "Select+R3 sigue abriendo el raton"; fi
    echo "key 310 1" >&3; echo "syn" >&3
    echo "key 311 1" >&3; echo "syn" >&3
    sleep 0.9
    echo "key 311 0" >&3; echo "syn" >&3
    echo "key 310 0" >&3; echo "syn" >&3
    sleep 0.4
    if [ -n "$(mouse_node)" ]; then ok "L1+R1 lo abre"; else bad "L1+R1 no abre el raton"; fi
fi
stop_mirror
rm -f $CFG $FIFO $TMP/t23.txt

# --- T24: un arranque fallido no parece un mirror vivo -------------------------------------------

# The app takes a fresh pid and heartbeat for a running mirror: left behind by a daemon that failed,
# they made it report "Running" and give up on starting another.
echo ""
echo "=== T24: un arranque que falla no deja rastros ==="

PIDFILE=$TMP/t24.pid
rm -f $PIDFILE $HEART
su -c "$MIRROR $SRC /dev/input/event999 --pid-file $PIDFILE --heartbeat-file $HEART > $LOG 2>&1"
if [ -z "$(mirror_pid)" ]; then ok "sin target, el daemon termina"; else bad "sigue vivo sin target"; stop_mirror; fi
expect_missing "$PIDFILE" "no deja pid"
expect_missing "$HEART" "no deja heartbeat"

start_mirror "$SRC" "$DST" --pid-file $PIDFILE --heartbeat-file $HEART
sleep 1
expect_contains $HEART "^state running$" "uno que arranca bien se declara running"
stop_mirror
rm -f $PIDFILE

# --- T25: abrir la captura suelta lo que estaba apretado ------------------------------------------

echo ""
echo "=== T25: abrir la captura suelta lo apretado, y no se pierde ningun comando ==="

CAPLOG=$TMP/capture.log
rm -f $CAPLOG $CFG $FIFO
mkfifo $FIFO
write_config 1 false
start_mirror "$SRC" "$DST" --config-file $CFG --control-fifo $FIFO --capture-file $CAPLOG --heartbeat-file $HEART
if [ -z "$(mirror_pid)" ]; then
    bad "el daemon arranco para el test de captura con un boton apretado"
else
    sleep 0.5
    getevent -lt "$DST" > $TMP/t25.txt 2>&1 &
    CAP=$!
    sleep 0.4
    echo "key 304 1" >&3; echo "syn" >&3
    sleep 0.3
    # Two commands in one write: the second used to replace the first.
    write_config 2 false
    # The shell's own echo: printf is a program there and writes in pieces, which the app never does.
    timeout 2 sh -c "echo 'capture button\nreload' > $FIFO"
    sleep 1.2
    if grep -q "BTN_GAMEPAD *UP" $TMP/t25.txt; then ok "el boton apretado se suelta en el target"; else bad "el boton quedo apretado en el target [$(tail -n 2 $TMP/t25.txt | tr '\n' '|')]"; fi
    G=$(generation)
    if [ "$G" = "2" ]; then ok "el reload que venia con la captura se aplica"; else bad "se perdio el reload [$G]"; fi
    echo "key 304 0" >&3; echo "syn" >&3
    sleep 0.2
    press_source 305
    sleep 0.5
    expect_contains $CAPLOG "button 305" "la captura que venia con el reload tambien"
    kill $CAP 2>/dev/null
    stop_mirror
fi
rm -f $CAPLOG $CFG $FIFO $TMP/t25.txt

# --- teardown ------------------------------------------------------------------------------------

echo ""
echo "=== teardown ==="
trap - EXIT
cleanup
echo "  limpio"

echo ""
echo "=================================="
echo "  PASS: $PASS    FAIL: $FAIL"
echo "=================================="
[ "$FAIL" -eq 0 ] || exit 1
exit 0
