package com.velo.browser;

import android.content.Context;
import android.content.SharedPreferences;
import android.webkit.ValueCallback;
import android.webkit.WebStorage;
import android.webkit.WebView;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * (1.1.6) Smart cache cleaning. Runs when Velo goes to the background (never while you browse),
 * at most every 12 h, and only does what is needed:
 * <ol>
 *   <li>Leftovers: half-finished YouTube download pieces and an installed update package.</li>
 *   <li>Page cache (HTTP cache): emptied only when it grew past a limit that follows the free space
 *       of the phone (48 MB when the phone is almost full … 256 MB when there is room). Never while
 *       something is playing in the background.</li>
 *   <li>Site storage: a site that piled up ≥ 25 MB and was not opened for 45 days loses that storage.
 *       Cookies (logins) are never touched; open tabs, bookmarks, home-page shortcuts and Google /
 *       YouTube are always kept.</li>
 * </ol>
 * Everything that can be decided without Android is a pure static method (unit-tested).
 */
final class VeloCacheJanitor {

    static final String TAG = "VeloCacheJanitor";
    static final String PREFS = "velo_cache_janitor";
    static final String K_ENABLED = "enabled";
    static final String K_LAST_RUN = "last_run_ms";
    static final String K_FREED_TOTAL = "freed_total";
    static final String K_LAST_FREED = "last_freed";

    static final long MB = 1024L * 1024L;
    static final long GB = 1024L * MB;
    static final long RUN_EVERY_MS = 12L * 3600L * 1000L;
    static final long TEMP_MIN_AGE_MS = 6L * 3600L * 1000L;
    static final long OTA_MIN_AGE_MS = 24L * 3600L * 1000L;
    static final long SITE_MIN_USAGE = 25L * MB;
    static final long SITE_IDLE_MS = 45L * 24L * 3600L * 1000L;

    /** Hosts whose storage is never cleared (sign-in and the most used video site). */
    static final String[] ALWAYS_KEEP = {"google.com", "youtube.com", "gstatic.com", "googleusercontent.com"};

    interface Host {
        /** Any live WebView of the browser (HTTP cache clearing needs one), or null. */
        WebView anyWebView();

        /** Something plays (or is about to resume) in the background: leave the cache alone. */
        boolean mediaBusy();

        /** Hosts that must keep their storage: open tabs, bookmarks, shortcuts. Background thread. */
        Set<String> keepHosts();

        /** host → last visit (ms), see {@link #visitsFrom}; null = unknown. Background thread. */
        Map<String, Long> lastVisits();
    }

    /** What a run measured and did (all sizes in bytes). */
    static final class Report {
        long httpCache;
        long cap;
        long freeSpace;
        long siteData;
        long freed;
        int sitesCleared;
        boolean httpCleared;
    }

    interface Done {
        /** Main thread. */
        void onDone(Report r);
    }

    private VeloCacheJanitor() {
    }

    // ------------------------------------------------------------------ pure policy

    /** Page-cache limit for the free space left on the phone. */
    static long capBytes(long freeBytes) {
        if (freeBytes < GB) {
            return 48L * MB;
        }
        if (freeBytes < 4L * GB) {
            return 128L * MB;
        }
        return 256L * MB;
    }

    static boolean due(long lastRunMs, long nowMs) {
        return lastRunMs <= 0L || nowMs - lastRunMs >= RUN_EVERY_MS || nowMs < lastRunMs;
    }

    /** A file in the cache folder that an interrupted download or an installed update left behind. */
    static boolean isStaleTemp(String name, long ageMs) {
        if (name == null) {
            return false;
        }
        if ("velo-update.apk".equals(name)) {
            return ageMs >= OTA_MIN_AGE_MS;
        }
        boolean temp = name.startsWith("yt_v_") || name.startsWith("yt_a_") || name.startsWith("yt_mux_")
                || name.startsWith("hls_v_") || name.startsWith("hls_a_") || name.startsWith("hls_mux_")
                || (name.startsWith("velo_fast_") && name.endsWith(".tmp"));
        return temp && ageMs >= TEMP_MIN_AGE_MS;
    }

    /** "https://m.example.com:8443" → "m.example.com"; null when it is not a web origin. */
    static String hostOfOrigin(String origin) {
        if (origin == null) {
            return null;
        }
        String o = origin.trim().toLowerCase(Locale.US);
        int s = o.indexOf("://");
        if (s <= 0) {
            return null;
        }
        String scheme = o.substring(0, s);
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            return null;
        }
        String h = o.substring(s + 3);
        int cut = h.length();
        for (int i = 0; i < h.length(); i++) {
            char c = h.charAt(i);
            if (c == '/' || c == ':' || c == '?' || c == '#') {
                cut = i;
                break;
            }
        }
        h = h.substring(0, cut);
        return h.isEmpty() ? null : h;
    }

    /** "m.example.com" and "example.com" are the same site for keeping / last-visit purposes. */
    static boolean sameSite(String a, String b) {
        if (a == null || b == null || a.isEmpty() || b.isEmpty()) {
            return false;
        }
        String x = strip(a);
        String y = strip(b);
        return x.equals(y) || x.endsWith("." + y) || y.endsWith("." + x);
    }

    private static String strip(String h) {
        String s = h.toLowerCase(Locale.US);
        for (String p : new String[]{"www.", "m.", "mobile."}) {
            if (s.startsWith(p) && s.length() > p.length() + 3) {
                return s.substring(p.length());
            }
        }
        return s;
    }

    /** Last visit of a site (any of its subdomains), 0 when never seen in history. */
    static long lastVisitFor(String host, Map<String, Long> visits) {
        long best = 0L;
        if (host == null || visits == null) {
            return 0L;
        }
        for (Map.Entry<String, Long> e : visits.entrySet()) {
            if (e.getValue() != null && e.getValue() > best && sameSite(host, e.getKey())) {
                best = e.getValue();
            }
        }
        return best;
    }

    static boolean isKept(String host, Set<String> keepHosts) {
        for (String k : ALWAYS_KEEP) {
            if (host.equals(k) || host.endsWith("." + k)) {
                return true;
            }
        }
        if (keepHosts != null) {
            for (String k : keepHosts) {
                if (sameSite(host, k)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Site storage that may go: big, not opened for a long time, not kept. */
    static boolean shouldClearSite(String host, long usage, long lastVisitMs, long nowMs, Set<String> keepHosts) {
        if (host == null || usage < SITE_MIN_USAGE || isKept(host, keepHosts)) {
            return false;
        }
        return lastVisitMs <= 0L || nowMs - lastVisitMs >= SITE_IDLE_MS;
    }

    /** Vietnamese size text: "0 MB", "84 MB", "1,2 GB". */
    static String formatBytes(long b) {
        if (b < GB) {
            return Math.max(0L, Math.round(b / (double) MB)) + " MB";
        }
        double g = b / (double) GB;
        long tenth = Math.round(g * 10);
        return (tenth / 10) + (tenth % 10 != 0 ? "," + (tenth % 10) : "") + " GB";
    }

    /** Status line under "Bộ nhớ đệm" in Settings. */
    static String storageLine(Report r, long freedTotal, boolean auto) {
        StringBuilder b = new StringBuilder();
        b.append(formatBytes(r.httpCache)).append(" / giới hạn ").append(formatBytes(r.cap));
        if (r.siteData > 0) {
            b.append(" • dữ liệu trang ").append(formatBytes(r.siteData));
        }
        if (auto && freedTotal > 0) {
            b.append(" • đã tự dọn ").append(formatBytes(freedTotal));
        } else if (!auto) {
            b.append(" • tự dọn đang tắt");
        }
        return b.toString();
    }

    /** Fill colour of the storage gauge: green, then amber past 60 %, red past 85 % of the limit. */
    static int levelColor(float fill) {
        if (fill >= 0.85f) {
            return 0xFFEF4444;
        }
        if (fill >= 0.60f) {
            return 0xFFF59E0B;
        }
        return 0xFF22C55E;
    }

    // ------------------------------------------------------------------ Android

    static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static boolean isEnabled(Context ctx) {
        return prefs(ctx).getBoolean(K_ENABLED, true);
    }

    static void setEnabled(Context ctx, boolean on) {
        prefs(ctx).edit().putBoolean(K_ENABLED, on).apply();
    }

    static long freedTotal(Context ctx) {
        return prefs(ctx).getLong(K_FREED_TOTAL, 0L);
    }

    static long dirSize(File f) {
        if (f == null || !f.exists()) {
            return 0L;
        }
        if (f.isFile()) {
            return f.length();
        }
        long sum = 0L;
        File[] kids = f.listFiles();
        if (kids != null) {
            for (File k : kids) {
                sum += dirSize(k);
            }
        }
        return sum;
    }

    /** The WebView page cache lives under cache/WebView (older WebViews: cache/org.chromium.android_webview). */
    static long httpCacheBytes(Context ctx) {
        File c = ctx.getCacheDir();
        return dirSize(new File(c, "WebView")) + dirSize(new File(c, "org.chromium.android_webview"));
    }

    private static long deleteStaleTemps(Context ctx, long nowMs) {
        long freed = 0L;
        File c = ctx.getCacheDir();
        List<File> candidates = new ArrayList<File>();
        File[] top = c.listFiles();
        if (top != null) {
            for (File f : top) {
                candidates.add(f);
            }
        }
        File[] pieces = VeloHlsDownloader.workDir(ctx).listFiles(); // since 1.3.9 downloads work there
        if (pieces != null) {
            candidates.addAll(java.util.Arrays.asList(pieces));
        }
        File ota = new File(c, "ota");
        File[] otaFiles = ota.listFiles();
        if (otaFiles != null) {
            for (File f : otaFiles) {
                candidates.add(f);
            }
        }
        for (File f : candidates) {
            if (!f.isFile() || !isStaleTemp(f.getName(), nowMs - f.lastModified())) {
                continue;
            }
            long len = f.length();
            if (f.delete()) {
                freed += len;
            } else {
                VeloLog.w(TAG, "could not delete " + f.getName(), null);
            }
        }
        return freed;
    }

    /** Measures only (Settings gauge). {@code done} on the main thread; siteData is filled too. */
    static void measure(final Context ctx, final Done done) {
        final Context app = ctx.getApplicationContext();
        VeloExecutors.io(new Runnable() {
            @Override
            public void run() {
                final Report r = new Report();
                r.httpCache = httpCacheBytes(app);
                r.freeSpace = app.getCacheDir().getUsableSpace();
                r.cap = capBytes(r.freeSpace);
                VeloExecutors.main(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            WebStorage.getInstance().getOrigins(new ValueCallback<Map>() {
                                @Override
                                public void onReceiveValue(Map origins) {
                                    r.siteData = totalUsage(origins);
                                    done.onDone(r);
                                }
                            });
                        } catch (RuntimeException e) {
                            VeloLog.w(TAG, "site storage unavailable", e);
                            done.onDone(r);
                        }
                    }
                });
            }
        });
    }

    private static long totalUsage(Map origins) {
        long sum = 0L;
        if (origins != null) {
            for (Object o : origins.values()) {
                if (o instanceof WebStorage.Origin) {
                    sum += Math.max(0L, ((WebStorage.Origin) o).getUsage());
                }
            }
        }
        return sum;
    }

    /** Background run, when due (or {@code force} from "Dọn ngay"). {@code done} may be null. */
    static void runIfDue(Context ctx, final Host host, final boolean force, final Done done) {
        final Context app = ctx.getApplicationContext();
        final long now = System.currentTimeMillis();
        if (!force && (!isEnabled(app) || !due(prefs(app).getLong(K_LAST_RUN, 0L), now))) {
            return;
        }
        prefs(app).edit().putLong(K_LAST_RUN, now).apply();
        VeloExecutors.io(new Runnable() {
            @Override
            public void run() {
                final Report r = new Report();
                r.freed = deleteStaleTemps(app, now);
                r.httpCache = httpCacheBytes(app);
                r.freeSpace = app.getCacheDir().getUsableSpace();
                r.cap = capBytes(r.freeSpace);
                final Map<String, Long> visits = host.lastVisits();
                final Set<String> keep = host.keepHosts();
                VeloExecutors.main(new Runnable() {
                    @Override
                    public void run() {
                        cleanOnMain(app, host, force, now, visits, keep, r, done);
                    }
                });
            }
        });
    }

    private static void cleanOnMain(final Context app, Host host, boolean force, final long now,
                                    final Map<String, Long> visits, final Set<String> keep, final Report r,
                                    final Done done) {
        if ((force || r.httpCache > r.cap) && !host.mediaBusy()) {
            WebView wv = host.anyWebView();
            if (wv != null) {
                try {
                    wv.clearCache(true); // the page cache is shared by every WebView of the app
                    r.freed += r.httpCache;
                    r.httpCleared = true;
                } catch (RuntimeException e) {
                    VeloLog.w(TAG, "clearCache failed", e);
                }
            }
        }
        try {
            WebStorage.getInstance().getOrigins(new ValueCallback<Map>() {
                @Override
                public void onReceiveValue(Map origins) {
                    long total = 0L;
                    if (origins != null) {
                        for (Object o : origins.values()) {
                            if (!(o instanceof WebStorage.Origin)) {
                                continue;
                            }
                            WebStorage.Origin or = (WebStorage.Origin) o;
                            long usage = Math.max(0L, or.getUsage());
                            String h = hostOfOrigin(or.getOrigin());
                            if (visits != null && shouldClearSite(h, usage, lastVisitFor(h, visits), now, keep)) {
                                WebStorage.getInstance().deleteOrigin(or.getOrigin());
                                r.freed += usage;
                                r.sitesCleared++;
                            } else {
                                total += usage;
                            }
                        }
                    }
                    r.siteData = total;
                    finish(app, r, done);
                }
            });
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "site storage unavailable", e);
            finish(app, r, done);
        }
    }

    private static void finish(Context app, Report r, Done done) {
        SharedPreferences p = prefs(app);
        p.edit().putLong(K_FREED_TOTAL, p.getLong(K_FREED_TOTAL, 0L) + r.freed)
                .putLong(K_LAST_FREED, r.freed).apply();
        VeloLog.i(TAG, "freed " + formatBytes(r.freed) + " (http " + r.httpCleared + ", sites " + r.sitesCleared + ")");
        if (done != null) {
            done.onDone(r);
        }
    }

    /**
     * host → newest visit, from the history list; null when history does not reach back far enough to
     * tell that a site was really left alone (cleared history, or 500 entries younger than 45 days):
     * then no site storage is cleared at all.
     */
    static Map<String, Long> visitsFrom(List<BrowserStorage.HistoryItem> history, long nowMs) {
        if (history == null || history.isEmpty()) {
            return null;
        }
        long oldest = Long.MAX_VALUE;
        for (BrowserStorage.HistoryItem h : history) {
            oldest = Math.min(oldest, h.timestampMs);
        }
        if (oldest <= 0L || nowMs - oldest < SITE_IDLE_MS) {
            return null;
        }
        Map<String, Long> out = new HashMap<String, Long>();
        for (BrowserStorage.HistoryItem h : history) {
            String host = UrlClassifier.extractHost(h.url);
            if (host.isEmpty()) {
                continue;
            }
            Long prev = out.get(host);
            if (prev == null || h.timestampMs > prev) {
                out.put(host, h.timestampMs);
            }
        }
        return out;
    }

    /**
     * The usual host: open-tab hosts captured on the main thread, bookmarks / shortcuts / history read
     * from {@code storage} in the background.
     */
    static Host standardHost(final BrowserStorage storage, final Set<String> openHosts, final WebView webView,
                             final boolean mediaBusy) {
        return new Host() {
            @Override
            public WebView anyWebView() {
                return webView;
            }

            @Override
            public boolean mediaBusy() {
                return mediaBusy;
            }

            @Override
            public Set<String> keepHosts() {
                Set<String> keep = new java.util.HashSet<String>();
                if (openHosts != null) {
                    keep.addAll(openHosts);
                }
                if (storage != null) {
                    for (BrowserStorage.TabState t : storage.loadTabs()) {
                        addHost(keep, t.url);
                    }
                    for (BrowserStorage.BookmarkItem b : storage.loadBookmarks()) {
                        addHost(keep, b.url);
                    }
                    for (BrowserStorage.ShortcutItem sc : storage.loadShortcuts()) {
                        addHost(keep, sc.url);
                    }
                }
                return keep;
            }

            @Override
            public Map<String, Long> lastVisits() {
                return storage == null ? null : visitsFrom(storage.loadHistory(), System.currentTimeMillis());
            }
        };
    }

    static void addHost(Set<String> out, String url) {
        String h = UrlClassifier.extractHost(url);
        if (!h.isEmpty()) {
            out.add(h);
        }
    }
}
