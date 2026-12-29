import android.app.AppOpsManager;
import android.app.Application;
import android.app.Instrumentation;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.system.Os;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileWriter;
import java.io.InputStreamReader;
import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.List;

/**
 * The screen the on-device tests press their buttons into, so that none reaches the user's apps.
 *
 * A window over everything, holding the focus: gamepad keys go to the focused window, and this one eats
 * them. Run by app_process as the shell user, so nothing is installed and stopping the app leaves it up.
 *
 *   CLASSPATH=neutral.jar app_process / NeutralScreen GUARD_FILE KEY_LOG ALLOWED_PACKAGE...
 *
 * While it is safe to press, GUARD_FILE says "ok <ms since boot>", renewed ten times a second. It says
 * "stop <why>" for good, and the window leaves half a second later, once the focus is lost, an app that is
 * not in the list comes to the front below, or somebody touches the screen.
 */
public class NeutralScreen {
    static final long BEAT_MS = 100, LEAVE_MS = 500;
    static final String DAEMON_TOUCH = "Wireless Controller Touchpad";
    static String guard, keyLog;
    static List<String> allowed;
    static WindowManager windows;
    static Screen screen;
    static Handler main;
    static Paint ink;
    static boolean focused, stopped;
    static volatile String front = "";
    static volatile long frontSeen;

    public static class App extends Application {
        @Override public Context getApplicationContext() { return this; }
    }

    static class Screen extends View {
        Screen(Context c) { super(c); }

        @Override protected void onDraw(Canvas c) {
            if (ink == null) return;
            ink.setColor(Color.LTGRAY);
            ink.setTextSize(48);
            ink.setTextAlign(Paint.Align.CENTER);
            c.drawText("Docking Enhancer is testing. Touch the screen to stop.", getWidth() / 2f, getHeight() / 2f, ink);
        }

        @Override public void onWindowFocusChanged(boolean has) {
            super.onWindowFocusChanged(has);
            if (focused && !has) stop("lost the focus");
            focused = has;
        }

        @Override public boolean dispatchKeyEvent(KeyEvent e) {
            write(keyLog, true, "key " + e.getKeyCode() + (e.getAction() == KeyEvent.ACTION_DOWN ? " down" : " up"));
            return true;
        }

        @Override public boolean dispatchGenericMotionEvent(MotionEvent e) { return true; }

        @Override public boolean dispatchTouchEvent(MotionEvent e) {
            String by = e.getDevice() == null ? "?" : e.getDevice().getName();
            // The daemon hides the pointer with a touch of its own when mouse mode ends (mouse.c).
            if (e.isFromSource(InputDevice.SOURCE_TOUCHSCREEN) && !by.equals(DAEMON_TOUCH)) stop("somebody touched the screen (" + by + ")");
            return true;
        }
    }

    static void write(String path, boolean append, String line) {
        try {
            File to = new File(append ? path : path + ".tmp");
            try (FileWriter w = new FileWriter(to, append)) { w.write(line + "\n"); }
            if (!append) Os.rename(to.getPath(), path);
        } catch (Exception e) {
            System.err.println("neutral: " + e);
        }
    }

    static void stop(String why) {
        if (stopped) return;
        stopped = true;
        write(guard, false, "stop " + why);
        System.out.println("stop " + why);
        // The pads let go first, still into this window.
        main.postDelayed(() -> { windows.removeViewImmediate(screen); System.exit(3); }, LEAVE_MS);
    }

    static void beat() {
        if (stopped) return;
        long now = SystemClock.elapsedRealtime();
        if (Os.getppid() == 1) {
            stop("the test is gone");
        } else if (!front.isEmpty() && !allowed.contains(front)) {
            stop(front + " came to the front");
        } else if (focused && !front.isEmpty() && now - frontSeen < 2000) {
            write(guard, false, "ok " + now);
            System.out.println("ok");
        }
        main.postDelayed(NeutralScreen::beat, BEAT_MS);
    }

    /** The package of the activity in front, below this window. */
    static void watchFront() {
        while (true) {
            try {
                Process p = new ProcessBuilder("dumpsys", "activity", "activities").start();
                String found = "";
                try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                    for (String l; (l = r.readLine()) != null; ) {
                        if (!found.isEmpty() || !l.contains("topResumedActivity=ActivityRecord{")) continue;
                        for (String word : l.trim().split(" ")) if (word.contains("/")) found = word.substring(0, word.indexOf('/'));
                    }
                }
                if (!found.isEmpty()) { front = found; frontSeen = SystemClock.elapsedRealtime(); }
                Thread.sleep(200);
            } catch (Exception e) {
                System.err.println("neutral: " + e);
                return;  // nothing renews frontSeen: the guard goes stale and the pads stop
            }
        }
    }

    public static void main(String[] args) throws Exception {
        guard = args[0];
        keyLog = args[1];
        allowed = Arrays.asList(args).subList(2, args.length);
        Looper.prepareMainLooper();
        main = new Handler(Looper.getMainLooper());
        Class<?> thread = Class.forName("android.app.ActivityThread");
        Object activityThread = thread.getMethod("systemMain").invoke(null);
        Context system = (Context) thread.getMethod("getSystemContext").invoke(activityThread);
        Context shell = system.createPackageContext("com.android.shell", 0);
        // Adding a window makes Android sample this process's use of permissions, which only works in a real app:
        // say a sampling is already set, and good for ever.
        Class<?> sampling = Class.forName("com.android.internal.app.MessageSamplingConfig");
        Field config = AppOpsManager.class.getDeclaredField("sConfig");
        config.setAccessible(true);
        config.set(null, sampling.getConstructor(int.class, int.class, long.class).newInstance(-1, 0, Long.MAX_VALUE));
        // Android asks the process who it is when the window is added; an app is told so when it starts.
        Field application = thread.getDeclaredField("mInitialApplication");
        application.setAccessible(true);
        application.set(activityThread, Instrumentation.newApplication(App.class, shell));
        try {  // the zygote does this for an app; without it there is no text to draw
            Class.forName("android.graphics.Typeface").getMethod("loadPreinstalledSystemFontMap").invoke(null);
            ink = new Paint(Paint.ANTI_ALIAS_FLAG);
        } catch (Throwable e) {
            System.err.println("neutral: no text: " + e);
        }
        screen = new Screen(shell);
        screen.setBackgroundColor(Color.rgb(18, 18, 20));
        screen.setFocusableInTouchMode(true);
        WindowManager.LayoutParams at = new WindowManager.LayoutParams(WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.OPAQUE);
        at.setTitle("DockingEnhancerNeutral");
        at.packageName = "com.android.shell";
        windows = (WindowManager) shell.getSystemService(Context.WINDOW_SERVICE);
        windows.addView(screen, at);
        screen.requestFocus();
        Thread watcher = new Thread(NeutralScreen::watchFront);
        watcher.setDaemon(true);
        watcher.start();
        beat();
        Looper.loop();
    }
}
