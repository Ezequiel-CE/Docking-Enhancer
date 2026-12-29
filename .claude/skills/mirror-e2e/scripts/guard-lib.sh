# Shared by e2e.sh, pads.sh and app.sh: the tests' own screen in front, and everything stops without it.
# The virtual pads read E2E_GUARD by themselves (guard.h); this starts the screen and ends the run.

E2E_GUARD=/data/local/tmp/e2e-guard
NEUTRAL_KEYS=/data/local/tmp/e2e-neutral-keys
NEUTRAL_PID=""
GUARD_WATCH=""
# The home screens and this app may be below the screen. Anything else is the user's.
NEUTRAL_ALLOWED="com.odininputmirror $(cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME 2>/dev/null | sed -n 's#^\([^ /]*\)/.*#\1#p') com.android.launcher3"

guard_start() {
    rm -f $E2E_GUARD $NEUTRAL_KEYS; : > $NEUTRAL_KEYS
    input keyevent 224; wm dismiss-keyguard  # only a lock screen without a PIN goes
    CLASSPATH=/data/local/tmp/neutral.jar app_process / NeutralScreen $E2E_GUARD $NEUTRAL_KEYS $NEUTRAL_ALLOWED > /dev/null 2>/data/local/tmp/e2e-neutral.err &
    NEUTRAL_PID=$!
    i=0
    while ! grep -q "^ok" $E2E_GUARD 2>/dev/null && [ "$i" -lt 60 ]; do
        grep -q "^stop" $E2E_GUARD 2>/dev/null && break
        sleep 0.1; i=$((i + 1))
    done
    if ! grep -q "^ok" $E2E_GUARD 2>/dev/null; then
        echo "  ABORT: la pantalla de prueba no quedo adelante [$(cat $E2E_GUARD 2>/dev/null)$(head -n 2 /data/local/tmp/e2e-neutral.err)]"
        exit 1
    fi
    export E2E_GUARD
    MAIN=$$
    ( while grep -q "^ok" $E2E_GUARD 2>/dev/null && [ -d /proc/$NEUTRAL_PID ]; do sleep 0.2; done
      echo "  ABORT: $(cat $E2E_GUARD 2>/dev/null)"; kill -TERM $MAIN ) &
    GUARD_WATCH=$!
}

guard_stop() {
    [ -n "$GUARD_WATCH" ] && kill $GUARD_WATCH 2>/dev/null
    [ -n "$NEUTRAL_PID" ] && kill $NEUTRAL_PID 2>/dev/null
    GUARD_WATCH=""; NEUTRAL_PID=""
    rm -f $E2E_GUARD
}
