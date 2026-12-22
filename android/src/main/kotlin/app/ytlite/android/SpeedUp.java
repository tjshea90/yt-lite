package app.ytlite.android;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.Application;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Enumeration;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Full speed straight after an install. Android 10 (the tablet) installs an app without turning it into machine code: it is interpreted,
 * many times slower, until it has warmed up again or the tablet has been idle on its charger. This class does what the Play Store's installs
 * do: it hands Android the app's own profile (assets/speed/primary.prof, the whole app, made by tools/SpeedProfile.java at build time) and
 * has Android compile the app from it. That takes seconds, runs in Android's own low-priority process, and is needed once per install.
 *
 * Android 14 and newer (the phone) refuse this from an app and do not need it: they compile from the profile in the APK while they install.
 * No permission, no library; when anything here fails the app simply runs as it did before.
 */
final class SpeedUp {
    private static final String TAG = "SpeedUp";
    private static final int TRIES = 3;

    /** A screen of the app was opened in this process since {@link #afterUpdate} (it may have left work running when it closed). */
    private static volatile boolean opened;

    private SpeedUp() {}

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("speedup", Context.MODE_PRIVATE);
    }

    private static long installed(Context c) {
        try {
            return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).lastUpdateTime;
        } catch (PackageManager.NameNotFoundException e) {
            return 0L;
        }
    }

    /** This install has not been compiled yet, as far as we know. Cheap enough for a screen's start. */
    static boolean needed(Context c) {
        if (Build.VERSION.SDK_INT < 28 || Build.VERSION.SDK_INT > 33 || (c.getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            return false;
        }
        SharedPreferences p = prefs(c);
        long at = installed(c);
        return p.getLong("done", -1L) != at && !(p.getLong("tried", -1L) == at && p.getInt("tries", 0) >= TRIES);
    }

    /**
     * Compiles this app if this install still needs it. Blocks for some seconds: never on the main thread. The running process keeps its
     * slow code; the next one has the fast code.
     *
     * @return true: compiled just now (a new process is worth it). False: nothing to do, or it did not work.
     */
    static synchronized boolean run(Context c) {
        if (!needed(c)) {
            return false;
        }
        SharedPreferences p = prefs(c);
        long at = installed(c);
        long size = compiledSize(c);
        if (size > 0) { // the installer handed the profile over, or the tablet's nightly job was faster
            p.edit().putLong("done", at).commit();
            Log.i(TAG, "already compiled: " + size / 1024 + " KB");
            return false;
        }
        int tries = p.getLong("tried", -1L) == at ? p.getInt("tries", 0) : 0;
        p.edit().putLong("tried", at).putInt("tries", tries + 1).commit(); // written first: a crash here can never repeat for ever
        long t = SystemClock.elapsedRealtime();
        boolean profile = handOver(c);
        String said = compile(c.getPackageName(), profile ? "speed-profile" : "speed");
        size = compiledSize(c);
        if (size == 0 && profile) { // the profile was not taken: compile everything without one
            said += " / " + compile(c.getPackageName(), "speed");
            size = compiledSize(c);
        }
        boolean ok = size > 0;
        if (ok) {
            p.edit().putLong("done", at).commit();
        }
        Log.i(TAG, (ok ? "compiled in " : "not compiled after ") + (SystemClock.elapsedRealtime() - t) + " ms, " + size / 1024 + " KB, "
                + (profile ? "with" : "without") + " the profile, try " + (tries + 1) + ": " + said);
        return ok;
    }

    /**
     * For a receiver of MY_PACKAGE_REPLACED (pending = goAsync()): compiles in the background, then tells {@code then} (in that background
     * thread, the broadcast still open) whether it was compiled just now, which means that this process, started before that, still runs the
     * slow code and may end when it is {@link #unused}. The broadcast is given back after 45 s at the latest (Android allows 60); the compile
     * itself runs in Android's own process and goes on.
     */
    static void afterUpdate(Context c, BroadcastReceiver.PendingResult pending, Consumer<Boolean> then) {
        if (c.getApplicationContext() instanceof Application) {
            ((Application) c.getApplicationContext()).registerActivityLifecycleCallbacks(new Screens());
        }
        Handler main = new Handler(Looper.getMainLooper());
        AtomicBoolean open = new AtomicBoolean(true);
        Runnable close = () -> {
            if (open.getAndSet(false)) {
                pending.finish();
            }
        };
        main.postDelayed(close, 45_000L);
        new Thread(() -> {
            boolean compiled = false;
            try {
                compiled = run(c);
            } catch (RuntimeException e) {
                Log.w(TAG, "not compiled: " + e);
            }
            try {
                then.accept(compiled);
            } finally {
                main.removeCallbacks(close);
                close.run();
            }
        }, "speed-up").start();
    }

    /**
     * After a start of the app: compiles a little later, out of the way (a first install, where nothing runs before the first start), then calls
     * {@code then} (may be null) in the background, with true when it was compiled just now.
     */
    static void later(Context context, Consumer<Boolean> then) {
        Context c = context.getApplicationContext();
        if (then == null && !needed(c)) {
            return;
        }
        Thread t = new Thread(() -> {
            SystemClock.sleep(4000L);
            boolean compiled = false;
            try {
                compiled = run(c);
            } catch (RuntimeException e) {
                Log.w(TAG, "not compiled: " + e);
            }
            if (then != null) {
                then.accept(compiled);
            }
        }, "speed-up");
        t.setPriority(Thread.MIN_PRIORITY);
        t.start();
    }

    /** One line for the app's own log or screen: does Android have machine code for the whole app? Reads files: not on the main thread. */
    static String status(Context c) {
        long size = compiledSize(c);
        return size > 0 ? String.format(Locale.US, "speed: the whole app is compiled (%.1f MB of machine code)", size / 1048576.0)
                : "speed: not compiled yet; Android does it by itself when idle on the charger";
    }

    /** After {@link #afterUpdate}: nobody has used this process yet, no screen of the app and no lasting service (an open receiver does not count). */
    static boolean unused() {
        return !opened && importance() >= ActivityManager.RunningAppProcessInfo.IMPORTANCE_SERVICE;
    }

    private static int importance() {
        ActivityManager.RunningAppProcessInfo i = new ActivityManager.RunningAppProcessInfo();
        ActivityManager.getMyMemoryState(i);
        return i.importance;
    }

    /**
     * Compiled while the app was in use: its process still runs the slow code. Once every screen has been closed for a minute and Android counts
     * the process as cached (no screen, no service, nothing playing: Android itself may end it at any moment), it ends, so that the next start is
     * the fast one. Happens at most once per install.
     */
    static void endWhenCached(Context c) {
        if (!(c.getApplicationContext() instanceof Application)) {
            return;
        }
        Handler main = new Handler(Looper.getMainLooper());
        Runnable check = () -> {
            if (importance() >= ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED) {
                Log.i(TAG, "fresh start with the compiled code");
                Process.killProcess(Process.myPid());
            }
        };
        main.post(() -> {
            ((Application) c.getApplicationContext()).registerActivityLifecycleCallbacks(new Screens() {
                @Override public void onActivityStarted(Activity a) {
                    main.removeCallbacks(check);
                }

                @Override public void onActivityStopped(Activity a) {
                    main.removeCallbacks(check);
                    main.postDelayed(check, 60_000L);
                }
            });
            main.postDelayed(check, 60_000L); // the screens may be closed already
        });
    }

    private static class Screens implements Application.ActivityLifecycleCallbacks {
        @Override public void onActivityCreated(Activity a, Bundle b) { opened = true; }
        @Override public void onActivityStarted(Activity a) { opened = true; }
        @Override public void onActivityResumed(Activity a) { }
        @Override public void onActivityPaused(Activity a) { }
        @Override public void onActivityStopped(Activity a) { }
        @Override public void onActivitySaveInstanceState(Activity a, Bundle b) { }
        @Override public void onActivityDestroyed(Activity a) { }
    }

    /** Puts the profile where Android 9 and newer keep what they learn about an app; this app may write its own. */
    private static boolean handOver(Context c) {
        File f = new File("/data/misc/profiles/cur/" + Process.myUid() / 100000 + "/" + c.getPackageName() + "/primary.prof");
        String asset = Build.VERSION.SDK_INT >= 31 ? "art-profile/baseline.prof" : "speed/primary.prof";
        try (InputStream in = c.getAssets().open(asset); OutputStream out = new FileOutputStream(f)) {
            copy(in, out);
            return true;
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "profile not handed over: " + e);
            return false;
        }
    }

    private static String compile(String pkg, String how) {
        java.lang.Process p = null;
        try {
            p = new ProcessBuilder("/system/bin/cmd", "package", "compile", "-m", how, "-f", pkg).redirectErrorStream(true).start();
            p.getOutputStream().close();
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            copy(p.getInputStream(), b);
            boolean ended = p.waitFor(5, TimeUnit.SECONDS);
            String s = b.toString().trim();
            return how + ": " + (s.length() > 200 ? s.substring(0, 200) : s) + (ended ? "" : " (still running)");
        } catch (IOException | RuntimeException e) {
            return how + ": " + e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return how + ": interrupted";
        } finally {
            if (p != null) {
                p.destroy();
            }
        }
    }

    /** Bytes of machine code Android has for this install; 0 when it has none to speak of (it always keeps a small file). */
    private static long compiledSize(Context c) {
        try {
            File apk = new File(c.getApplicationInfo().sourceDir);
            long dex = 0L;
            try (ZipFile z = new ZipFile(apk)) {
                for (Enumeration<? extends ZipEntry> e = z.entries(); e.hasMoreElements(); ) {
                    ZipEntry x = e.nextElement();
                    if (x.getName().startsWith("classes") && x.getName().endsWith(".dex")) {
                        dex += x.getSize();
                    }
                }
            }
            for (String isa : new String[] {"arm", "arm64", "x86", "x86_64"}) {
                long odex = new File(apk.getParentFile(), "oat/" + isa + "/base.odex").length();
                if (odex > dex / 2) { // the whole app is 2 to 4 times its dex size, an app without a profile a few percent
                    return odex;
                }
            }
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "size not known: " + e);
        }
        return 0L;
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] b = new byte[8192];
        for (int n = in.read(b); n > 0; n = in.read(b)) {
            out.write(b, 0, n);
        }
    }
}
