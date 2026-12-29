#!/system/bin/sh
# Docking Enhancer — the app's own supervisor against virtual controllers.
#
# e2e.sh and pads.sh drive the daemon by hand. This one leaves the app in charge, as a user would,
# and watches what it decides when pads come and go:
#
#   - a pad plugged in with the app open is mirrored once, and the mirror then stays up;
#   - opening the app with a pad already in starts the mirror once;
#   - a second pad arriving, with no favourite set, does not take the mirror over (no ping-pong);
#   - the mirrored pad pulled out stops the mirror cleanly, and the mirror goes to the pad left;
#   - a fast unplug/replug comes back with one start;
#   - a favourite set to one of two pads is the one mirrored, and is found again after a replug;
#   - only a pad that leaves nothing to mirror is announced as disconnected;
#   - every start reaches Running in time (no "Processing..." left hanging).
#
# It CHANGES THE APP'S SETTINGS to do it: auto-mirror on, no favourite, then a favourite of its own.
# The settings file is copied first and put back at the end, also when the run fails or is killed
# (a copy left by a killed run is restored by the next run before it starts).
#
# Needs the handheld docked, or a debug build with FORCE_DOCK_MODE_FOR_DEV. Unplug any real external
# pad first: the app would pick it like any other.
#
# Run from the host: adb shell sh /data/local/tmp/app.sh

P=/data/local/tmp
TMP=$P/e2e-app
VHID=$P/vhid
PROFILES=$P/e2e-profiles
. $P/vhid-lib.sh
. $P/guard-lib.sh

PKG=com.odininputmirror
APPDIR=/data/data/$PKG
PREFS=$APPDIR/shared_prefs/input_mirror.xml
BACKUP=$P/e2e-app-prefs.bak
APPLOG=$APPDIR/files/logs/app.log
DLOG=$APPDIR/files/input_mirror.log

PASS=0
FAIL=0
ok()  { echo "  PASS  $1"; PASS=$((PASS + 1)); }
bad() { echo "  FAIL  $1"; FAIL=$((FAIL + 1)); }

root() { su -c "$*"; }

# --- the user's settings -------------------------------------------------------------------------

# `cat >` rather than cp or mv: the file keeps its owner, mode and SELinux label.
restore_prefs() {
    if [ -s $BACKUP ]; then
        am force-stop $PKG
        root "cat $BACKUP > $PREFS" && root "rm -f $BACKUP"
        echo "  ajustes del usuario restaurados"
    fi
}

# edit_prefs SED_SCRIPT: the settings file with the app stopped, edited in place.
edit_prefs() {
    am force-stop $PKG
    root "sed -i '$1' $PREFS"
}

# Auto-mirror on, no pick, nothing remembered from a previous start.
clean_prefs() {
    edit_prefs '/name="manual_external_/d; /name="favorite_external_/d; /name="source/d; /name="target/d; /name="started_/d; /name="expected_running"/d; /name="auto_mirror_enabled"/d; s#</map>#    <boolean name="auto_mirror_enabled" value="true" />\n</map>#'
}

# favourite ID NAME GUID: the app's manual pick, as its picker stores it.
favourite() {
    edit_prefs "/name=\"manual_external_/d; s#</map>#    <string name=\"manual_external_id\">$1</string>\\n    <string name=\"manual_external_name\">$2</string>\\n    <string name=\"manual_external_guid\">$3</string>\\n</map>#"
}

open_app() { am start -n $PKG/.MainActivity > /dev/null 2>&1; }

# --- virtual pads --------------------------------------------------------------------------------

# plug FD PROFILE: a virtual pad from PROFILE, its stdin on file descriptor FD (5 or 6), at rest.
plug() {
    rm -f $TMP/pad$1.fifo $TMP/pad$1.ready
    mkfifo $TMP/pad$1.fifo
    $VHID --profile $PROFILES/$2.hid --uniq "e2e-app-$2" --ready-file $TMP/pad$1.ready < $TMP/pad$1.fifo 2>>$TMP/vhid.err &
    echo $! > $TMP/pad$1.pid
    eval "exec $1> $TMP/pad$1.fifo"
    i=0
    while [ ! -s $TMP/pad$1.ready ] && [ "$i" -lt 30 ]; do sleep 0.1; i=$((i + 1)); done
    echo "report $(sed -n 's/^T: rest //p' $PROFILES/$2.hid)" >&$1
}

unplug() {
    echo quit >&$1 2>/dev/null
    eval "exec $1>&-"
    PID=$(cat $TMP/pad$1.pid 2>/dev/null)
    i=0
    while [ -n "$PID" ] && [ -d /proc/$PID ] && [ "$i" -lt 30 ]; do sleep 0.1; i=$((i + 1)); done
    rm -f $TMP/pad$1.pid
}

# --- what the app did ----------------------------------------------------------------------------

# mark: remembers where the app's log ends, so the next checks read only what happened after.
# Starts are counted from the supervisor's decisions: the daemon's own log is trimmed as it grows.
# By time, not by line: the log may move on to a new file at any moment.
app_log() { root "cat $APPLOG.1 $APPLOG 2>/dev/null"; }
mark() { APP_MARK=$(app_log | grep '^20' | tail -n 1 | cut -c1-23); }
app_since() { app_log | awk -v m="$APP_MARK" '/^20/ { on = substr($0, 1, 23) > m } on'; }
starts_since() { app_since | grep -cE "Decision: (Start|Restart)\\("; }

mirror_alive() { [ -n "$(pidof input_mirror)" ]; }

# wait_running SECONDS: until the supervisor says Running. 0 when it did, 1 when time ran out.
wait_running() {
    i=0
    while [ "$i" -lt $(($1 * 2)) ]; do
        if app_since | grep -q "Decision: Running" && mirror_alive; then return 0; fi
        sleep 0.5; i=$((i + 1))
    done
    return 1
}

# The source of the last start, as the daemon's log names it.
last_source() { root "grep '^=== .* start ' $DLOG" | tail -n 1 | sed 's/^=== [^ ]* [^ ]* start \([^ ]*\) .*/\1/'; }

# The id and guid the app gave the pad whose name is $1, from its latest "Controllers:" list.
listed() { app_since | grep "external \"$1\"" | tail -n 1; }

# --- setup ---------------------------------------------------------------------------------------

echo "=== setup ==="
if [ -s $BACKUP ]; then
    echo "  una corrida anterior quedo a medias: restauro sus ajustes primero"
    restore_prefs
fi
root "rm -rf $TMP"; mkdir -p $TMP
am force-stop $PKG
if ! root "cp $PREFS $BACKUP"; then echo "  ABORT: no pude copiar los ajustes"; exit 1; fi
trap 'unplug 5; unplug 6; restore_prefs; guard_stop; open_app' EXIT
trap 'exit 1' INT TERM HUP
guard_start
echo "  ajustes guardados en $BACKUP"
clean_prefs

GS="Performance Designed Products Controller"
GEN="E2E Generic Pad"

# --- A: a pad plugged in with the app open -------------------------------------------------------

echo ""
echo "=== A: enchufar con la app abierta ==="
open_app
sleep 4
mark
plug 5 gamesir-ps4
if wait_running 30; then ok "A: el mirror arranca y llega a Running"; else bad "A: no llega a Running en 30 s"; fi
sleep 15
if [ "$(starts_since)" -eq 1 ]; then ok "A: un solo arranque"; else bad "A: $(starts_since) arranques"; fi
if mirror_alive; then ok "A: el mirror sigue arriba 15 s despues"; else bad "A: el mirror se cayo"; fi
case "$(last_source)" in sdl:/dev/hidraw*) ok "A: lo lee SDL ($(last_source))" ;; *) bad "A: arranco con [$(last_source)]" ;; esac

# --- B: a second pad, no favourite ---------------------------------------------------------------

echo ""
echo "=== B: un segundo pad sin favorito ==="
mark
plug 6 generic
sleep 20
if [ "$(starts_since)" -eq 0 ]; then ok "B: el segundo pad no le saca el mirror al primero"; else bad "B: $(starts_since) arranques al llegar el segundo pad"; fi
if mirror_alive; then ok "B: el mirror sigue arriba"; else bad "B: el mirror se cayo"; fi

# --- C: the mirrored pad pulled out ---------------------------------------------------------------

echo ""
echo "=== C: se desenchufa el pad espejado ==="
mark
unplug 5
if wait_running 30 && [ "$(starts_since)" -ge 1 ]; then ok "C: pasa al pad que queda"; else bad "C: no paso al pad que queda"; fi
sleep 10
N=$(starts_since)
if [ "$N" -eq 1 ]; then ok "C: un solo arranque"; else bad "C: $N arranques"; fi
if root "grep -q 'went away' $DLOG"; then ok "C: el daemon viejo se apaga limpio"; else bad "C: el daemon viejo no dijo went away"; fi

if app_since | grep -q "Mirror notice: Disconnected"; then bad "C: avisa una desconexion y quedaba otro pad"; else ok "C: no avisa desconexion, quedaba otro pad"; fi

# --- D: fast unplug/replug ------------------------------------------------------------------------

echo ""
echo "=== D: desenchufar y enchufar rapido ==="
mark
unplug 6
sleep 0.3
plug 6 generic
if wait_running 30; then ok "D: vuelve a Running"; else bad "D: no vuelve a Running en 30 s"; fi
sleep 10
N=$(starts_since)
if [ "$N" -ge 1 ] && [ "$N" -le 2 ]; then ok "D: $N arranque(s), sin bucle"; else bad "D: $N arranques"; fi
if mirror_alive; then ok "D: el mirror sigue arriba"; else bad "D: el mirror se cayo"; fi

# --- E: opening the app with pads already in --------------------------------------------------------

echo ""
echo "=== E: abrir la app con los pads ya enchufados ==="
plug 5 gamesir-ps4
# The daemon outlives a force-stop (PServer runs it, not the app), and an app that opens to a mirror
# already running rightly adopts it. Stop it too, as after a reboot.
am force-stop $PKG
[ -n "$(pidof input_mirror)" ] && root "kill -TERM $(pidof input_mirror)"
i=0; while mirror_alive && [ "$i" -lt 30 ]; do sleep 0.1; i=$((i + 1)); done
sleep 1
mark
open_app
if wait_running 30; then ok "E: arranca al abrir la app ($(last_source))"; else bad "E: no arranca al abrir la app"; fi
sleep 10
N=$(starts_since)
if [ "$N" -eq 1 ]; then ok "E: un solo arranque"; else bad "E: $N arranques"; fi

# --- F: a favourite --------------------------------------------------------------------------------

echo ""
echo "=== F: favorito ==="
LINE=$(root "grep 'external \"$GEN\"' $APPLOG" | tail -n 1)
GEN_GUID=$(echo "$LINE" | sed -n 's/.* guid=\([^ ]*\).*/\1/p')
GEN_ID=$(echo "$LINE" | sed -n 's/.* id=\([^ ]*\).*/\1/p')
if [ -z "$GEN_GUID" ]; then
    bad "F: la app lista el pad generico ($LINE)"
else
    favourite "$GEN_ID" "$GEN" "$GEN_GUID"
    mark
    open_app
    if wait_running 30; then ok "F: arranca con favorito"; else bad "F: no arranca con favorito"; fi
    sleep 8
    case "$(last_source)" in /dev/input/*) ok "F: espeja el favorito, no el GameSir ($(last_source))" ;; *) bad "F: espeja [$(last_source)], no el favorito" ;; esac
    # The running daemon may already be on the favourite (it was mirroring it): then none is right.
    N=$(starts_since)
    if [ "$N" -le 1 ]; then ok "F: $N arranque(s), sin bucle"; else bad "F: $N arranques"; fi

    mark
    unplug 6
    sleep 0.3
    plug 6 generic
    if wait_running 30; then ok "F: reenchufado, vuelve a Running"; else bad "F: reenchufado, no vuelve"; fi
    sleep 8
    case "$(last_source)" in /dev/input/*) ok "F: reenchufado, sigue en el favorito" ;; *) bad "F: reenchufado, se fue a [$(last_source)]" ;; esac
fi

# --- G: the pad it waits for leaves ----------------------------------------------------------------

echo ""
echo "=== G: se va el pad espejado y no queda otro que usar ==="
mark
unplug 6
unplug 5
i=0; while ! app_since | grep -q "Mirror notice: " && [ "$i" -lt 60 ]; do sleep 0.5; i=$((i + 1)); done
if app_since | grep -q "Mirror notice: Disconnected"; then ok "G: avisa que se desconecto"; else bad "G: aviso [$(app_since | grep 'Mirror notice' | tail -n 1)]"; fi

# --- teardown --------------------------------------------------------------------------------------

echo ""
echo "=== teardown ==="
unplug 5
unplug 6
trap - EXIT
restore_prefs
guard_stop
open_app
root "rm -rf $TMP"

echo ""
echo "=================================="
echo "  PASS: $PASS    FAIL: $FAIL"
echo "=================================="
[ "$FAIL" -eq 0 ] || exit 1
exit 0
