package com.netease.cloudmusic;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.os.Build;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * On-device crash "black box". An uncaught exception is written to {@code files/crash/last.txt} (with app
 * version, device, Android and WebView version) before the system handler runs; the next launch offers to
 * share it. Background-task failures caught by {@link VeloExecutors} go to a small rolling
 * {@code handled.txt}. Nothing leaves the phone unless the user shares it.
 */
public final class VeloCrashLog {

    private static final String DIR = "crash";
    private static final String LAST = "last.txt";
    private static final String HANDLED = "handled.txt";
    private static final long HANDLED_MAX_BYTES = 24 * 1024;

    private static volatile File dir;
    private static volatile String header = "";

    private VeloCrashLog() {
    }

    public static void install(Context ctx) {
        if (ctx == null || dir != null) {
            return;
        }
        Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        File d = new File(app.getFilesDir(), DIR);
        if (!d.isDirectory() && !d.mkdirs()) {
            return;
        }
        dir = d;
        header = buildHeader(app);
        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            @Override
            public void uncaughtException(Thread t, Throwable e) {
                try {
                    write(new File(dir, LAST), format("CRASH", t != null ? t.getName() : "?", e), false);
                } catch (Throwable skipped) {
                    // never mask the original crash
                }
                if (previous != null) {
                    previous.uncaughtException(t, e);
                }
            }
        });
    }

    /** A failure that was caught (background task); kept for the report, never shown on its own. */
    public static void recordHandled(String where, Throwable e) {
        File d = dir;
        if (d == null || e == null) {
            return;
        }
        File f = new File(d, HANDLED);
        boolean append = f.length() < HANDLED_MAX_BYTES;
        write(f, format("HANDLED", where, e), append);
    }

    /** The crash report saved by the previous run, or null. Consumed: returns it only once. */
    public static String takePendingReport(Context ctx) {
        File d = dir != null ? dir : (ctx != null ? new File(ctx.getFilesDir(), DIR) : null);
        if (d == null) {
            return null;
        }
        File f = new File(d, LAST);
        if (!f.isFile() || f.length() == 0) {
            return null;
        }
        String text = read(f);
        File h = new File(d, HANDLED);
        if (h.isFile() && h.length() > 0) {
            text = text + "\n\n--- recent background errors ---\n" + read(h);
        }
        File shown = new File(d, "last-shown.txt");
        if (shown.exists()) {
            // noinspection ResultOfMethodCallIgnored
            shown.delete();
        }
        if (!f.renameTo(shown)) {
            // noinspection ResultOfMethodCallIgnored
            f.delete();
        }
        return text;
    }

    static String format(String kind, String where, Throwable e) {
        StringWriter sw = new StringWriter();
        PrintWriter pw = new PrintWriter(sw);
        pw.println("=== " + kind + " " + new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(new Date())
                + " thread=" + where);
        pw.println(header);
        if (e != null) {
            e.printStackTrace(pw);
        }
        pw.flush();
        String s = sw.toString();
        return s.length() > 16000 ? s.substring(0, 16000) + "\n…" : s;
    }

    private static String buildHeader(Context ctx) {
        StringBuilder sb = new StringBuilder();
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            sb.append("Velo ").append(pi.versionName).append(" (").append(pi.versionCode).append(")");
        } catch (Throwable skipped) {
            sb.append("Velo ?");
        }
        sb.append(" · ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                .append(" · Android ").append(Build.VERSION.RELEASE).append(" (API ").append(Build.VERSION.SDK_INT).append(')');
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                PackageInfo wv = android.webkit.WebView.getCurrentWebViewPackage();
                if (wv != null) {
                    sb.append(" · WebView ").append(wv.versionName);
                }
            }
        } catch (Throwable skipped) {
            // WebView provider missing or updating
        }
        return sb.toString();
    }

    private static void write(File f, String text, boolean append) {
        try (FileOutputStream out = new FileOutputStream(f, append)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
            out.write('\n');
        } catch (IOException skipped) {
            // disk full: nothing sensible to do
        }
    }

    private static String read(File f) {
        try {
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream((int) Math.min(f.length(), 65536));
            try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    bo.write(buf, 0, n);
                }
            }
            return new String(bo.toByteArray(), StandardCharsets.UTF_8);
        } catch (Throwable e) {
            return "";
        }
    }
}
