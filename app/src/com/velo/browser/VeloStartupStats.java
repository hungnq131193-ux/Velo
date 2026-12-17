package com.velo.browser;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.Locale;

/**
 * 1.3.0: how fast Velo opens. The first frame of the browser after the process started (cold start) is
 * measured once per process and the last few are kept, so "Cài đặt › Tốc độ mở ứng dụng" shows real
 * numbers from the phone (before / after an update can be compared).
 */
final class VeloStartupStats {

    static final String PREFS = "velo_startup_stats";
    static final String KEY_RECENT = "recent_cold_ms";
    static final int KEEP = 5;

    private static boolean recorded;
    private static long lastColdMs = -1;

    private VeloStartupStats() {
    }

    /**
     * Called on the browser's first drawn frame. Only the first call of a process counts, and only when
     * the process started for this launch (started under 10 s ago), so a warm resume is not a cold start.
     */
    static void onFirstFrame(Context ctx) {
        if (recorded) {
            return;
        }
        recorded = true;
        long start = android.os.Process.getStartUptimeMillis();
        long now = android.os.SystemClock.uptimeMillis();
        long ms = now - start;
        if (start <= 0 || ms <= 0 || ms > 10_000L) {
            return;
        }
        lastColdMs = ms;
        SharedPreferences p = ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        p.edit().putString(KEY_RECENT, push(p.getString(KEY_RECENT, ""), ms)).apply();
        VeloLog.i("VeloStartup", "cold start first frame " + ms + " ms" + shieldsPart());
    }

    /** Appends {@code ms} to a comma list, keeping the last {@link #KEEP}. */
    static String push(String list, long ms) {
        String all = (list == null || list.isEmpty()) ? String.valueOf(ms) : list + "," + ms;
        String[] parts = all.split(",");
        int from = Math.max(0, parts.length - KEEP);
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < parts.length; i++) {
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append(parts[i].trim());
        }
        return sb.toString();
    }

    /** Median of a comma list, or -1. */
    static long median(String list) {
        if (list == null || list.isEmpty()) {
            return -1;
        }
        String[] parts = list.split(",");
        long[] v = new long[parts.length];
        int n = 0;
        for (String s : parts) {
            try {
                v[n++] = Long.parseLong(s.trim());
            } catch (NumberFormatException bad) {
                VeloLog.w("VeloStartup", "bad sample", bad);
            }
        }
        if (n == 0) {
            return -1;
        }
        long[] w = java.util.Arrays.copyOf(v, n);
        java.util.Arrays.sort(w);
        return w[n / 2];
    }

    /** Settings line: "Lần gần nhất 420 ms · trung bình 450 ms (5 lần)". */
    static String summary(Context ctx) {
        String list = ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_RECENT, "");
        if (list.isEmpty()) {
            return "Chưa đo · mở lại Velo sau khi đóng hẳn để đo";
        }
        String[] parts = list.split(",");
        String last = parts[parts.length - 1].trim();
        return String.format(Locale.ROOT, "Lần gần nhất %s ms · trung vị %d ms (%d lần)%s", last,
                median(list), parts.length, shieldsPart());
    }

    /** Ad-filter load time / source, when the filter engine reports it. */
    static String shieldsPart() {
        return ShieldsEngine.formatStartupSummary(ShieldsEngine.getLastLoadMs(),
                ShieldsEngine.getLastLoadSource());
    }
}
