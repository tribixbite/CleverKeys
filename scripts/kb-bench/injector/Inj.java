// Copied from docs/eval/2026-12-06-device-benchmarks-data/tools/Inj.java (2026-12-06 bench);
// kb-bench adds "trace LABEL T X Y ..." (timed gestures for replayed and synthetic swipes) and
// "exec LABEL CMD..." (run a command, e.g. am broadcast to the host app, between items) and
// "guard LABEL PKG" (abort the script unless PKG has input focus).
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.MotionEvent;
import java.io.BufferedReader;
import java.io.FileReader;
import java.lang.reflect.Method;

/**
 * Benchmark touch injector, run on the phone through app_process as the shell user:
 *   CLASSPATH=/data/local/tmp/inj.dex app_process / Inj <script-file>
 *
 * Script lines (coordinates in px of the display):
 *   tap LABEL X Y                       DOWN, 50 ms hold, UP
 *   swipe LABEL STEPMS X1 Y1 X2 Y2 ...  DOWN at the first point, MOVEs every STEPMS ms along
 *                                       straight segments (one step per ~12 px), UP at the last
 *   sleep MS
 *   mark LABEL
 *   tapshown LABEL X Y SINCE            start `logcat -v epoch -T SINCE -s ImeTracker:I` streaming,
 *                                       tap X Y, then block until an "onShown" line arrives
 *                                       (15 s cap); prints the UP line and "SHOWN LABEL <wall>
 *                                       <mono> <logcat-epoch-of-the-line>"
 *   execshown LABEL SINCE CMD...         like tapshown, but instead of a tap runs CMD (e.g. `ime set`
 *                                       with a field already focused); prints "EXEC LABEL <wall>"
 *                                       right before CMD and the SHOWN line
 *   execvis LABEL MARGINMS CMD...        for Android < 14 (no ImeTracker): run CMD, poll
 *                                       `dumpsys window InputMethod` until isVisible=true, print
 *                                       "VIS LABEL <wall> <mono> <polls>", then sleep MARGINMS
 *   waitvis LABEL                      poll `dumpsys window InputMethod` until isVisible=true
 *                                       (10 s cap); prints "VIS LABEL <wall> <mono> <polls>"
 * For every tap/swipe it prints "UP LABEL <wall-ms>" with the wall time (ms, 3 decimals) taken
 * right after the UP injection returned; "mark" prints "MARK LABEL <wall-ms>". Wall time is
 * currentTimeMillis at start plus elapsed nanoTime, i.e. the same clock Chrome's
 * performance.timeOrigin + performance.now() reads, at sub-ms resolution.
 *
 * One process injects a whole script, so per-event cost is microseconds instead of the ~70 ms
 * process start of each `input motionevent` call.
 */
public class Inj {
    private static Object im;
    private static Method inject;
    private static final long WALL0 = System.currentTimeMillis();
    private static final long NANO0 = System.nanoTime();

    static String wall() {
        long n = System.nanoTime();
        double w = WALL0 + (n - NANO0) / 1e6;
        // wall ms, then CLOCK_MONOTONIC ns (the clock of dumpsys gfxinfo framestats)
        return String.format(java.util.Locale.ROOT, "%.3f %d", w, n);
    }

    static void init() throws Exception {
        Class<?> c;
        try {
            c = Class.forName("android.hardware.input.InputManagerGlobal");
        } catch (ClassNotFoundException e) {
            c = Class.forName("android.hardware.input.InputManager");
        }
        im = c.getMethod("getInstance").invoke(null);
        inject = c.getMethod("injectInputEvent", InputEvent.class, int.class);
    }

    static void send(long down, int action, float x, float y) throws Exception {
        long now = SystemClock.uptimeMillis();
        MotionEvent e = MotionEvent.obtain(down, now, action, x, y, 1.0f, 1.0f, 0, 1.0f, 1.0f, 0, 0);
        e.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        // 1 = INJECT_INPUT_EVENT_MODE_WAIT_FOR_RESULT: returns once the dispatcher accepted it
        inject.invoke(im, e, 1);
        e.recycle();
    }

    static void pause(long ms) {
        if (ms > 0) SystemClock.sleep(ms);
    }

    public static void main(String[] args) throws Exception {
        init();
        BufferedReader r = new BufferedReader(new FileReader(args[0]));
        String line;
        while ((line = r.readLine()) != null) {
            line = line.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            String[] p = line.split("\\s+");
            switch (p[0]) {
                case "sleep":
                    pause(Long.parseLong(p[1]));
                    break;
                case "execshown":
                case "tapshown": {
                    final Process lc = Runtime.getRuntime().exec(new String[]{
                            "logcat", "-v", "epoch", "-T", p[0].equals("execshown") ? p[2] : p[4], "-s", "ImeTracker:I"});
                    final BufferedReader lin = new BufferedReader(new java.io.InputStreamReader(lc.getInputStream()));
                    final String[] hit = new String[1];
                    Thread th = new Thread(() -> {
                        try {
                            String l;
                            while ((l = lin.readLine()) != null) {
                                if (l.contains("onShown")) { hit[0] = l.trim(); return; }
                            }
                        } catch (Exception ignored) { }
                    });
                    th.start();
                    pause(300); // let logcat attach before the tap
                    if (p[0].equals("execshown")) {
                        String[] cmd = java.util.Arrays.copyOfRange(p, 3, p.length);
                        System.out.println("EXEC " + p[1] + " " + wall());
                        Runtime.getRuntime().exec(cmd).waitFor();
                        System.out.println("EXECDONE " + p[1] + " " + wall());
                    } else {
                        float x = Float.parseFloat(p[2]), y = Float.parseFloat(p[3]);
                        long down = SystemClock.uptimeMillis();
                        send(down, MotionEvent.ACTION_DOWN, x, y);
                        pause(50);
                        send(down, MotionEvent.ACTION_UP, x, y);
                        System.out.println("UP " + p[1] + " " + wall());
                    }
                    th.join(15000);
                    String w = wall();
                    lc.destroy();
                    String ts = hit[0] == null ? "TIMEOUT" : hit[0].split("\\s+")[0];
                    System.out.println("SHOWN " + p[1] + " " + w + " " + ts);
                    break;
                }
                case "execvis":
                case "waitvis": {
                    if (p[0].equals("execvis")) {
                        String[] cmd = java.util.Arrays.copyOfRange(p, 3, p.length);
                        System.out.println("EXEC " + p[1] + " " + wall());
                        Runtime.getRuntime().exec(cmd).waitFor();
                        System.out.println("EXECDONE " + p[1] + " " + wall());
                    }
                    int polls = 0;
                    boolean vis = false;
                    while (!vis && polls < 100) {
                        polls++;
                        Process pr = Runtime.getRuntime().exec(new String[]{"dumpsys", "window", "InputMethod"});
                        BufferedReader in = new BufferedReader(new java.io.InputStreamReader(pr.getInputStream()));
                        String l;
                        // the window must belong to CleverKeys: right after `ime set` the
                        // InputMethod window is still the previous keyboard's (Note10+)
                        boolean ours = false, visible = false;
                        while ((l = in.readLine()) != null) {
                            if (l.contains("package=tribixbite.cleverkeys")) ours = true;
                            if (l.contains("isVisible=true")) visible = true;
                        }
                        vis = ours && visible;
                        pr.waitFor();
                    }
                    System.out.println("VIS " + p[1] + " " + wall() + " " + polls + (vis ? "" : " TIMEOUT"));
                    if (p[0].equals("execvis")) pause(Long.parseLong(p[2]));
                    break;
                }
                case "trace": {
                    // trace LABEL T0 X0 Y0 T1 X1 Y1 ... : a timed gesture (kb-bench). Ti are ms
                    // relative to the DOWN; each point is injected at its own time (absolute
                    // schedule on the uptime clock, so injection cost does not accumulate).
                    int n = (p.length - 2) / 3;
                    long t0 = SystemClock.uptimeMillis();
                    long down = t0;
                    for (int i = 0; i < n; i++) {
                        long ti = Long.parseLong(p[2 + 3 * i]);
                        float x = Float.parseFloat(p[3 + 3 * i]), y = Float.parseFloat(p[4 + 3 * i]);
                        long wait = t0 + ti - SystemClock.uptimeMillis();
                        if (wait > 0) SystemClock.sleep(wait);
                        int act = i == 0 ? MotionEvent.ACTION_DOWN
                                : (i == n - 1 ? MotionEvent.ACTION_UP : MotionEvent.ACTION_MOVE);
                        send(down, act, x, y);
                        if (i == 0) System.out.println("DOWN " + p[1] + " " + wall());
                    }
                    System.out.println("UP " + p[1] + " " + wall());
                    break;
                }
                case "guard": {
                    // guard LABEL PKG : stop the whole script unless PKG holds input focus, so a
                    // tap that changed the foreground app (a nav-bar hit, a dialog) can never
                    // send the following input into another app (kb-bench, 2026-12-20).
                    Process pr = Runtime.getRuntime().exec(new String[]{"dumpsys", "window"});
                    BufferedReader in = new BufferedReader(new java.io.InputStreamReader(pr.getInputStream()));
                    String l, focus = "";
                    while ((l = in.readLine()) != null) {
                        if (l.contains("mCurrentFocus")) { focus = l.trim(); break; }
                    }
                    pr.destroy();
                    if (!focus.contains(p[2])) {
                        System.out.println("GUARDFAIL " + p[1] + " " + wall() + " " + focus);
                        System.out.flush();
                        System.exit(3);
                    }
                    break;
                }
                case "exec": {
                    // exec LABEL CMD... : run a command to completion (kb-bench: am broadcast to
                    // the host app between items), printing "EXEC LABEL <wall> <mono>" first.
                    String[] cmd = java.util.Arrays.copyOfRange(p, 2, p.length);
                    System.out.println("EXEC " + p[1] + " " + wall());
                    Runtime.getRuntime().exec(cmd).waitFor();
                    break;
                }
                case "mark":
                    System.out.println("MARK " + p[1] + " " + wall());
                    break;
                case "tap": {
                    float x = Float.parseFloat(p[2]), y = Float.parseFloat(p[3]);
                    long down = SystemClock.uptimeMillis();
                    send(down, MotionEvent.ACTION_DOWN, x, y);
                    pause(50);
                    send(down, MotionEvent.ACTION_UP, x, y);
                    System.out.println("UP " + p[1] + " " + wall());
                    break;
                }
                case "swipe": {
                    long step = Long.parseLong(p[2]);
                    int n = (p.length - 3) / 2;
                    float[] xs = new float[n], ys = new float[n];
                    for (int i = 0; i < n; i++) {
                        xs[i] = Float.parseFloat(p[3 + 2 * i]);
                        ys[i] = Float.parseFloat(p[4 + 2 * i]);
                    }
                    long down = SystemClock.uptimeMillis();
                    send(down, MotionEvent.ACTION_DOWN, xs[0], ys[0]);
                    System.out.println("DOWN " + p[1] + " " + wall());
                    for (int i = 1; i < n; i++) {
                        double dx = xs[i] - xs[i - 1], dy = ys[i] - ys[i - 1];
                        int k = Math.max(2, (int) Math.ceil(Math.hypot(dx, dy) / 12.0));
                        for (int j = 1; j <= k; j++) {
                            pause(step);
                            send(down, MotionEvent.ACTION_MOVE,
                                    (float) (xs[i - 1] + dx * j / k), (float) (ys[i - 1] + dy * j / k));
                        }
                    }
                    pause(step);
                    send(down, MotionEvent.ACTION_UP, xs[n - 1], ys[n - 1]);
                    System.out.println("UP " + p[1] + " " + wall());
                    break;
                }
                default:
                    System.out.println("ERR unknown " + p[0]);
            }
        }
        System.out.flush();
    }
}
