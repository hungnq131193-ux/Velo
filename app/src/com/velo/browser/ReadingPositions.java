package com.velo.browser;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.Map;

/**
 * (1.1.6) "Đọc tiếp": how far each page was read (‰ of its height), so a page opened again — a tab
 * that slept, Velo restarted, a chapter reopened from history — continues where you stopped.
 * Normal tabs only; at most {@link #MAX} pages, the oldest go first; positions older than 30 days,
 * near the top or at the very end are not offered.
 */
final class ReadingPositions {

    static final String PREFS = "velo_reading_positions";
    static final int MAX = 300;
    static final long MAX_AGE_MS = 30L * 24L * 3600L * 1000L;
    static final int MIN_PERMILLE = 60;
    static final int MAX_PERMILLE = 985;

    private ReadingPositions() {
    }

    /** Key of a page: the URL without fragment and tracking parameters, case of host ignored. */
    static String key(String url) {
        if (url == null) {
            return null;
        }
        String u = url.trim();
        int h = u.indexOf('#');
        if (h >= 0) {
            u = u.substring(0, h);
        }
        if (!(u.startsWith("http://") || u.startsWith("https://")) || u.length() > 1500) {
            return null;
        }
        int q = u.indexOf('?');
        if (q >= 0) {
            StringBuilder b = new StringBuilder(u.substring(0, q));
            String sep = "?";
            for (String p : u.substring(q + 1).split("&")) {
                String n = p.contains("=") ? p.substring(0, p.indexOf('=')) : p;
                if (p.isEmpty() || n.startsWith("utm_") || n.equals("fbclid") || n.equals("gclid") || n.equals("t")) {
                    continue;
                }
                b.append(sep).append(p);
                sep = "&";
            }
            u = b.toString();
        }
        return u;
    }

    /** Stored value "permille|timeMs". */
    static String encode(int permille, long timeMs) {
        return permille + "|" + timeMs;
    }

    /** {permille, time}, or null when broken. */
    static long[] decode(String v) {
        if (v == null) {
            return null;
        }
        int bar = v.indexOf('|');
        if (bar <= 0) {
            return null;
        }
        try {
            return new long[]{Long.parseLong(v.substring(0, bar)), Long.parseLong(v.substring(bar + 1))};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Worth offering: read past the first screens, not finished, not too old. */
    static boolean worthResuming(int permille, long savedAt, long nowMs) {
        return permille >= MIN_PERMILLE && permille <= MAX_PERMILLE && savedAt > 0L
                && nowMs - savedAt <= MAX_AGE_MS && nowMs >= savedAt;
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** 1.3.0: "Xoá dữ liệu duyệt web" › history forgets these too. */
    static void clearAll(Context ctx) {
        prefs(ctx).edit().clear().apply();
    }

    static void save(Context ctx, String url, int permille) {
        String k = key(url);
        if (ctx == null || k == null || permille < 0) {
            return;
        }
        SharedPreferences p = prefs(ctx);
        SharedPreferences.Editor e = p.edit();
        if (permille < MIN_PERMILLE) {
            e.remove(k); // back near the top: nothing to continue
        } else {
            e.putString(k, encode(Math.min(1000, permille), System.currentTimeMillis()));
        }
        Map<String, ?> all = p.getAll();
        if (all.size() > MAX) {
            String oldest = null;
            long oldestAt = Long.MAX_VALUE;
            for (Map.Entry<String, ?> en : all.entrySet()) {
                long[] d = decode(String.valueOf(en.getValue()));
                long at = d == null ? 0L : d[1];
                if (at < oldestAt) {
                    oldestAt = at;
                    oldest = en.getKey();
                }
            }
            if (oldest != null && !oldest.equals(k)) {
                e.remove(oldest);
            }
        }
        e.apply();
    }

    /** Saved ‰ worth resuming for this page, or -1. */
    static int lookup(Context ctx, String url) {
        String k = key(url);
        if (ctx == null || k == null) {
            return -1;
        }
        long[] d = decode(prefs(ctx).getString(k, null));
        if (d == null || !worthResuming((int) d[0], d[1], System.currentTimeMillis())) {
            return -1;
        }
        return (int) d[0];
    }

    static void forget(Context ctx, String url) {
        String k = key(url);
        if (ctx != null && k != null) {
            prefs(ctx).edit().remove(k).apply();
        }
    }

    /** Scrolls the page's main scroller to {@code permille} once its content is there, unless the user moved. */
    static String resumeScript(int permille) {
        return "(function(f){var n=0;function go(){try{var se=document.scrollingElement||document.documentElement;"
                + "var ih=window.innerHeight||0,sh=se.scrollHeight-ih;"
                + "if((window.scrollY||se.scrollTop||0)>ih*0.3)return;"
                + "if(sh<ih*0.5){if(++n<6)setTimeout(go,400);return;}"
                + "window.scrollTo(0,Math.round(sh*f));}catch(e){}}setTimeout(go,300);})("
                + (Math.max(0, Math.min(1000, permille)) / 1000f) + ");";
    }
}
