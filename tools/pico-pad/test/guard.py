"""The Pico presses only while the tests' own screen is in front of the handheld.

NeutralScreen (.claude/skills/mirror-e2e/scripts, pushed by build-harness.ps1) eats every key and says "ok"
ten times a second. When it stops saying so (another app came up, somebody touched the screen, the link
died) everything the Pico holds is let go, it leaves the bus, and the run ends.
"""
import subprocess
import threading
import time

from pad import Pad

FRESH = 1.5  # seconds an "ok" is good for: WiFi can hold one back
FILES = "/data/local/tmp/e2e-guard-pico /data/local/tmp/e2e-neutral-keys"
SCREEN = ("input keyevent 224; wm dismiss-keyguard; home=$(cmd package resolve-activity --brief -a android.intent.action.MAIN "
          "-c android.intent.category.HOME | sed -n 's#^\\([^ /]*\\)/.*#\\1#p'); CLASSPATH=/data/local/tmp/neutral.jar "
          f"exec app_process / NeutralScreen {FILES} com.odininputmirror com.android.launcher3 $home")


class Stopped(SystemExit):
    pass


class GuardedPad(Pad):
    said, why, over = 0, "", False

    def watch(self, serial):
        self.lock = threading.Lock()
        self.screen = subprocess.Popen(["adb", "-s", serial, "shell", SCREEN], stdin=subprocess.PIPE,
                                       stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
        threading.Thread(target=self._listen, args=(self.screen.stdout,), daemon=True).start()
        end = time.monotonic() + 8
        while not self.said and not self.why and time.monotonic() < end:
            time.sleep(0.05)
        if not self.clear():
            raise Stopped(f"The test screen is not in front: {self.why or 'no answer'}")
        threading.Thread(target=self._patrol, daemon=True).start()

    def _listen(self, lines):
        for line in lines:
            line = line.decode(errors="replace").strip()
            if line == "ok":
                self.said = time.monotonic()
            elif line.startswith("stop"):
                self.why = line[5:]
                return
        self.why = self.why or "the screen is gone"

    def clear(self):
        return not self.why and self.said > 0 and time.monotonic() - self.said < FRESH

    def _patrol(self):
        while not self.over:
            if not self.clear():
                self._let_go()
                return
            time.sleep(0.05)

    def _let_go(self):
        with self.lock:
            if self.over:
                return
            self.over, self.why = True, self.why or "it stopped answering"
            super().order("state 0 0 0 0 0 0 0")
            super().order("unplug")
        print(f"  STOPPED: {self.why}", flush=True)

    def order(self, text):
        if self.said and not self.clear():
            self._let_go()
        if self.over:
            raise Stopped(f"Stopped: {self.why}")
        if not self.said:  # before watch(): only what moves nothing
            if text.split()[0] in ("state", "swipe", "plug", "mode"):
                raise Stopped("The test screen is not up")
            return super().order(text)
        with self.lock:
            if self.over:
                raise Stopped(f"Stopped: {self.why}")
            return super().order(text)

    def done(self):
        """Everything at rest, then the screen away."""
        if not self.over and self.said:
            with self.lock:
                super().order("state 0 0 0 0 0 0 0")
            self.over = True
        if getattr(self, "screen", None):
            self.screen.kill()
