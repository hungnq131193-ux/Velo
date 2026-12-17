package com.velo.browser;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * (1.1.6) "Xem tiếp": videos left half-watched (YouTube, film sites…), shown as cards on the home page.
 * Fed by the page's media reports (position / duration); normal tabs only, muted previews ignored.
 * A video counts from 3 minutes long and 30 s watched; it leaves the list when finished (last minute),
 * after 14 days, or when removed by hand. At most {@link #MAX} entries, newest first.
 */
final class ContinueWatching {

    static final String PREFS = "velo_continue_watching";
    static final String K_LIST = "list_v116";
    static final int MAX = 8;
    static final double MIN_DURATION_S = 180;
    static final double MIN_WATCHED_S = 30;
    static final double END_MARGIN_S = 60;
    static final long MAX_AGE_MS = 14L * 24L * 3600L * 1000L;

    /** One half-watched video. */
    static final class Entry {
        final String key;
        final String url;
        final String title;
        final int positionS;
        final int durationS;
        final long updatedMs;

        Entry(String key, String url, String title, int positionS, int durationS, long updatedMs) {
            this.key = key;
            this.url = url;
            this.title = title;
            this.positionS = positionS;
            this.durationS = durationS;
            this.updatedMs = updatedMs;
        }

        float progress() {
            return durationS > 0 ? Math.min(1f, positionS / (float) durationS) : 0f;
        }
    }

    private ContinueWatching() {
    }

    // ------------------------------------------------------------------ pure

    /** YouTube video id from watch / youtu.be / embed links (not Shorts), else null. */
    static String youtubeId(String url) {
        if (url == null) {
            return null;
        }
        String u = url.toLowerCase(Locale.ROOT);
        if (!(u.contains("youtube.com/") || u.contains("youtu.be/")) || u.contains("/shorts/")) {
            return null;
        }
        String id = null;
        // 1.1.7: the real "v=" parameter, not the first "v=" inside another one (e.g. "?lv=1&v=…", "&dv=…")
        int v = url.indexOf("?v=");
        if (v < 0) {
            v = url.indexOf("&v=");
        }
        if (v >= 0) {
            id = url.substring(v + 3);
        } else {
            for (String p : new String[]{"youtu.be/", "/embed/", "/live/"}) {
                int i = u.indexOf(p);
                if (i >= 0) {
                    id = url.substring(i + p.length());
                    break;
                }
            }
        }
        if (id == null) {
            return null;
        }
        int end = 0;
        while (end < id.length() && end < 16) {
            char c = id.charAt(end);
            if (!(Character.isLetterOrDigit(c) || c == '-' || c == '_')) {
                break;
            }
            end++;
        }
        return end >= 6 ? id.substring(0, end) : null;
    }

    /** Same video = same key: "yt:<id>" for YouTube, else the page address without tracking bits. */
    static String key(String url) {
        String id = youtubeId(url);
        if (id != null) {
            return "yt:" + id;
        }
        return ReadingPositions.key(url);
    }

    /** -1: finished (drop it) · 0: too short / barely started (ignore) · 1: worth keeping. */
    static int classify(double positionS, double durationS) {
        if (durationS < MIN_DURATION_S || positionS < 0) {
            return 0;
        }
        if (positionS > durationS - END_MARGIN_S) {
            return -1;
        }
        return positionS >= MIN_WATCHED_S ? 1 : 0;
    }

    /** Address that starts at the saved place: YouTube gets {@code t=<s>s}; other pages open as they were. */
    static String resumeUrl(Entry e) {
        String id = youtubeId(e.url);
        if (id == null) {
            return e.url;
        }
        return "https://m.youtube.com/watch?v=" + id + "&t=" + Math.max(0, e.positionS - 3) + "s";
    }

    /** "còn 12 phút" / "còn 1 giờ 5 phút" / "còn 40 giây". */
    static String remaining(Entry e) {
        int left = Math.max(0, e.durationS - e.positionS);
        if (left < 60) {
            return "còn " + left + " giây";
        }
        int m = left / 60;
        if (m < 60) {
            return "còn " + m + " phút";
        }
        return "còn " + (m / 60) + " giờ" + (m % 60 > 0 ? " " + (m % 60) + " phút" : "");
    }

    static String clean(String s) {
        if (s == null) {
            return "";
        }
        String c = s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim();
        return c.length() > 160 ? c.substring(0, 160) : c;
    }

    static String encode(List<Entry> list) {
        StringBuilder b = new StringBuilder();
        for (Entry e : list) {
            b.append(clean(e.key)).append('\t').append(clean(e.url)).append('\t').append(clean(e.title)).append('\t')
                    .append(e.positionS).append('\t').append(e.durationS).append('\t').append(e.updatedMs).append('\n');
        }
        return b.toString();
    }

    static List<Entry> decode(String s) {
        List<Entry> out = new ArrayList<Entry>();
        if (s == null) {
            return out;
        }
        for (String line : s.split("\n")) {
            String[] p = line.split("\t", -1);
            if (p.length < 6 || p[0].isEmpty() || p[1].isEmpty()) {
                continue;
            }
            try {
                out.add(new Entry(p[0], p[1], p[2], Integer.parseInt(p[3]), Integer.parseInt(p[4]), Long.parseLong(p[5])));
            } catch (NumberFormatException e) {
                VeloLog.w("ContinueWatching", "bad entry", e);
            }
        }
        return out;
    }

    /**
     * New list after a report: the video moves to the front (or leaves when finished); old entries and
     * those past {@link #MAX} drop. Returns null when nothing worth writing changed (throttle).
     */
    static List<Entry> apply(List<Entry> cur, String pageUrl, String title, double posS, double durS, long nowMs) {
        String k = key(pageUrl);
        if (k == null) {
            return null;
        }
        int kind = classify(posS, durS);
        Entry old = null;
        for (Entry e : cur) {
            if (e.key.equals(k)) {
                old = e;
                break;
            }
        }
        if (kind == 0 || (kind == -1 && old == null)) {
            return null;
        }
        if (kind == 1 && old != null && Math.abs(old.positionS - posS) < 15 && nowMs - old.updatedMs < 20_000L) {
            return null; // still playing: write at most every 15 s of video / 20 s of time
        }
        List<Entry> out = new ArrayList<Entry>(cur.size() + 1);
        if (kind == 1) {
            String t = title == null || title.trim().isEmpty() ? (old != null ? old.title : "") : title;
            out.add(new Entry(k, pageUrl, t, (int) posS, (int) durS, nowMs));
        }
        for (Entry e : cur) {
            if (!e.key.equals(k) && nowMs - e.updatedMs <= MAX_AGE_MS && out.size() < MAX) {
                out.add(e);
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ Android

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** 1.3.0: "Xoá dữ liệu duyệt web" › history forgets these too. */
    static void clearAll(Context ctx) {
        prefs(ctx).edit().clear().apply();
    }

    static void record(Context ctx, String pageUrl, String title, double posS, double durS) {
        if (ctx == null) {
            return;
        }
        List<Entry> next = apply(list(ctx), pageUrl, title, posS, durS, System.currentTimeMillis());
        if (next != null) {
            prefs(ctx).edit().putString(K_LIST, encode(next)).apply();
        }
    }

    /** Newest first, without entries older than 14 days. */
    static List<Entry> list(Context ctx) {
        List<Entry> all = decode(prefs(ctx).getString(K_LIST, ""));
        List<Entry> out = new ArrayList<Entry>(all.size());
        long now = System.currentTimeMillis();
        for (Entry e : all) {
            if (now - e.updatedMs <= MAX_AGE_MS) {
                out.add(e);
            }
        }
        return out;
    }

    static void remove(Context ctx, String key) {
        List<Entry> out = new ArrayList<Entry>();
        for (Entry e : list(ctx)) {
            if (!e.key.equals(key)) {
                out.add(e);
            }
        }
        prefs(ctx).edit().putString(K_LIST, encode(out)).apply();
    }

    /** Changes whenever the cards would look different (home page rebuild check). */
    static String signature(Context ctx) {
        StringBuilder b = new StringBuilder();
        for (Entry e : list(ctx)) {
            b.append(e.key).append(':').append(e.positionS / 60).append(';');
        }
        return b.toString();
    }
}
