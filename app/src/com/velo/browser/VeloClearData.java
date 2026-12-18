package com.velo.browser;

import android.app.Activity;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.GeolocationPermissions;
import android.webkit.ValueCallback;
import android.webkit.WebStorage;
import android.webkit.WebView;
import android.webkit.WebViewDatabase;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 1.3.0: "Xoá dữ liệu duyệt web" done properly.
 * <ul>
 * <li>pick what to clear (history, cookies &amp; site data, cached images &amp; files, open tabs, site
 * permissions &amp; form data), each row shows how much there is; the choice is remembered;</li>
 * <li>a time range for history (1 hour … all time);</li>
 * <li>cache is cleared even when no tab has a WebView (old code only cleared through live tabs);</li>
 * <li>"Xoá khi thoát": history / cookies &amp; cache / everything when Velo is closed, and on the next
 * start when Android killed Velo before it could do it;</li>
 * <li>per-site cookie removal that also gets Secure, domain-wide and path cookies, plus a cookie list
 * for the site.</li>
 * </ul>
 * Pure helpers are static and unit-tested (Velo130ClearDataTest).
 */
final class VeloClearData {

    private static final String TAG = "VeloClearData";

    static final int HISTORY = 1;
    static final int COOKIES = 2;
    static final int CACHE = 4;
    static final int TABS = 8;
    static final int PERMS = 16;
    static final int DEFAULT_MASK = HISTORY | CACHE;

    static final String[] RANGE_LABELS = {"1 giờ", "24 giờ", "7 ngày", "4 tuần", "Mọi lúc"};
    private static final long HOUR = 3600_000L;
    static final long[] RANGE_MS = {HOUR, 24 * HOUR, 7 * 24 * HOUR, 28 * 24 * HOUR, 0L};
    static final int RANGE_ALL = 4;

    static final String[] EXIT_LABELS = {"Tắt", "Lịch sử", "Cookie, đệm", "Tất cả"};
    static final int EXIT_OFF = 0;
    static final int EXIT_HISTORY = 1;
    static final int EXIT_COOKIES_CACHE = 2;
    static final int EXIT_ALL = 3;

    static final String PREFS = "velo_clear_data";
    private static final String K_MASK = "mask";
    private static final String K_RANGE = "range";
    private static final String K_EXIT = "exit_mode";
    private static final String K_DIRTY = "exit_dirty";
    private static final String K_CLOSE_TABS = "pending_close_tabs";

    /** First browser window of this process seen (a rotation must not look like a new start). */
    private static boolean sessionSeen;

    /** What the browser window lends the sheet. Null when the sheet is opened from Settings. */
    interface Host {
        WebView anyWebView();

        int openTabCount();

        void closeAllTabsForClear();

        /** After clearing: rebuild the New Tab page tiles, suggestions… */
        void onBrowsingDataCleared(int mask);
    }

    private VeloClearData() {
    }

    // ------------------------------------------------------------------ pure helpers (tested)

    private static boolean empty(String s) {
        return s == null || s.isEmpty();
    }

    /** Start of the history range; 0 = all time. */
    static long sinceFor(int range, long nowMs) {
        if (range < 0 || range >= RANGE_MS.length || RANGE_MS[range] <= 0L) {
            return 0L;
        }
        return Math.max(1L, nowMs - RANGE_MS[range]);
    }

    /** What "Xoá khi thoát" clears for each mode. Open tabs are never closed on exit. */
    static int exitMask(int mode) {
        switch (mode) {
            case EXIT_HISTORY:
                return HISTORY;
            case EXIT_COOKIES_CACHE:
                return COOKIES | CACHE;
            case EXIT_ALL:
                return HISTORY | COOKIES | CACHE;
            default:
                return 0;
        }
    }

    static String itemLabel(int bit) {
        switch (bit) {
            case HISTORY:
                return "Lịch sử duyệt web";
            case COOKIES:
                return "Cookie và dữ liệu trang";
            case CACHE:
                return "Ảnh và tệp trong bộ nhớ đệm";
            case TABS:
                return "Tab đang mở";
            case PERMS:
                return "Quyền trang và dữ liệu biểu mẫu";
            default:
                return "";
        }
    }

    /** "Lịch sử • Cookie • Bộ nhớ đệm" for the toast after clearing. */
    static String summary(int mask) {
        List<String> parts = new ArrayList<>();
        if ((mask & HISTORY) != 0) parts.add("Lịch sử");
        if ((mask & COOKIES) != 0) parts.add("Cookie");
        if ((mask & CACHE) != 0) parts.add("Bộ nhớ đệm");
        if ((mask & TABS) != 0) parts.add("Tab");
        if ((mask & PERMS) != 0) parts.add("Quyền trang");
        StringBuilder sb = new StringBuilder();
        for (String part : parts) {
            if (sb.length() > 0) {
                sb.append(" • ");
            }
            sb.append(part);
        }
        return sb.toString();
    }

    /** Domain attributes that may hold a cookie the page sees: host-only, the host, and each parent down to the site. */
    static List<String> cookieDomains(String host) {
        List<String> out = new ArrayList<>();
        out.add(""); // host-only cookie
        if (empty(host)) {
            return out;
        }
        String h = host.toLowerCase(java.util.Locale.ROOT);
        if (h.startsWith("[") || h.matches("[0-9.]+")) {
            return out; // IP literal: host-only only
        }
        String site = ShieldsMatcher.registrableDomain(h);
        if (empty(site)) {
            site = h;
        }
        String d = h;
        while (true) {
            out.add(d);
            out.add("." + d);
            if (d.equals(site)) {
                break;
            }
            int dot = d.indexOf('.');
            if (dot < 0 || d.length() <= site.length()) {
                break;
            }
            d = d.substring(dot + 1);
        }
        return out;
    }

    /** "/", then each directory of the page path ("/a", "/a/b") — cookies set on a path only go with it. */
    static List<String> cookiePaths(String path) {
        List<String> out = new ArrayList<>();
        out.add("/");
        if (empty(path) || "/".equals(path)) {
            return out;
        }
        int at = 0;
        while ((at = path.indexOf('/', at + 1)) > 0) {
            out.add(path.substring(0, at));
        }
        String last = path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
        if (!out.contains(last) && last.length() > 1) {
            out.add(last);
        }
        return out;
    }

    /** One Set-Cookie line that removes {@code name} (Secure needed: a plain line cannot replace a Secure cookie). */
    static String expireLine(String name, String domain, String path, boolean secure) {
        StringBuilder sb = new StringBuilder(name).append("=; Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Path=")
                .append(path);
        if (!empty(domain)) {
            sb.append("; Domain=").append(domain);
        }
        if (secure) {
            sb.append("; Secure");
        }
        return sb.toString();
    }

    /** Cookie names in a {@code CookieManager.getCookie} string, in order, without duplicates. */
    static List<String> cookieNames(String raw) {
        List<String> out = new ArrayList<>();
        if (empty(raw)) {
            return out;
        }
        for (String pair : raw.split(";")) {
            int eq = pair.indexOf('=');
            String name = (eq >= 0 ? pair.substring(0, eq) : pair).trim();
            if (!name.isEmpty() && !out.contains(name)) {
                out.add(name);
            }
        }
        return out;
    }

    /** "12,4 MB" style size. */
    static String size(long bytes) {
        return VeloCacheJanitor.formatBytes(Math.max(0L, bytes));
    }

    // ------------------------------------------------------------------ prefs

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static int exitMode(Context ctx) {
        int m = prefs(ctx).getInt(K_EXIT, EXIT_OFF);
        return m < EXIT_OFF || m > EXIT_ALL ? EXIT_OFF : m;
    }

    static void setExitMode(Context ctx, int mode) {
        prefs(ctx).edit().putInt(K_EXIT, mode).apply();
    }

    static String exitSubtitle(Context ctx) {
        switch (exitMode(ctx)) {
            case EXIT_HISTORY:
                return "Đóng Velo sẽ xoá lịch sử duyệt web.";
            case EXIT_COOKIES_CACHE:
                return "Đóng Velo sẽ xoá cookie, dữ liệu trang và bộ nhớ đệm (bạn sẽ bị đăng xuất khỏi các trang).";
            case EXIT_ALL:
                return "Đóng Velo sẽ xoá lịch sử, cookie, dữ liệu trang và bộ nhớ đệm. Tab đang mở được giữ.";
            default:
                return "Không tự xoá gì khi đóng Velo.";
        }
    }

    // ------------------------------------------------------------------ the sheet

    /** Opens the "Xoá dữ liệu duyệt web" sheet. {@code host} null = from Settings (tabs close on return). */
    static void show(final Activity act, final boolean incognito, final Host host) {
        if (act == null || act.isFinishing()) {
            return;
        }
        final SharedPreferences p = prefs(act);
        final int[] mask = {p.getInt(K_MASK, DEFAULT_MASK) & (incognito ? ~TABS : ~0)}; // no tab row in incognito
        final int[] range = {Math.max(0, Math.min(RANGE_ALL, p.getInt(K_RANGE, RANGE_ALL)))};
        final Dialog d = VeloSheets.bottomDialog(act);
        LinearLayout sheet = VeloSheets.sheetRoot(act, incognito);
        final int primary = VeloTheme.textPrimary(act, incognito);
        final int secondary = VeloTheme.textSecondary(act, incognito);

        sheet.addView(VeloTheme.text(act, "Xoá dữ liệu duyệt web", 18f, primary, true));
        TextView hint = VeloTheme.text(act, "Khoảng thời gian áp dụng cho lịch sử. Cookie, bộ nhớ đệm và quyền trang luôn xoá toàn bộ.",
                12.5f, secondary, false);
        hint.setPadding(0, dp(act, 4), 0, dp(act, 12));
        sheet.addView(hint);

        final long[][] histTimes = new long[1][];
        final TextView[] subs = new TextView[5];
        SettingsKit.Segmented ranges = new SettingsKit.Segmented(act, incognito, RANGE_LABELS, range[0],
                new SettingsKit.OnPick() {
                    @Override
                    public void pick(int i) {
                        range[0] = i;
                        setHistorySub(subs[0], histTimes[0], range[0]); // the count follows the range
                    }
                });
        sheet.addView(ranges, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(act, 38)));

        final BrowserStorage storage = new BrowserStorage(act.getFilesDir());
        final LinearLayout list = new LinearLayout(act);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(0, dp(act, 8), 0, 0);
        final View[] checks = new View[5];
        final TextView go = VeloTheme.text(act, "Xoá dữ liệu", 15f, 0xFFFFFFFF, true);
        final Runnable refreshGo = new Runnable() {
            @Override
            public void run() {
                boolean any = mask[0] != 0;
                go.setEnabled(any);
                go.setAlpha(any ? 1f : 0.45f);
            }
        };
        int[] bits = {HISTORY, COOKIES, CACHE, TABS, PERMS};
        String[] icons = {VeloIcons.CLOCK, COOKIE_ICON, VeloIcons.PAGE, VeloIcons.TABS, VeloIcons.LOCK};
        for (int i = 0; i < bits.length; i++) {
            final int bit = bits[i];
            if (bit == TABS && incognito) {
                continue;
            }
            final int idx = i;
            TextView[] sub = new TextView[1];
            View[] check = new View[1];
            View row = checkRow(act, incognito, icons[i], itemLabel(bit), "Đang đếm…", (mask[0] & bit) != 0, sub, check);
            subs[idx] = sub[0];
            checks[idx] = check[0];
            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                    mask[0] ^= bit;
                    setChecked(act, incognito, checks[idx], (mask[0] & bit) != 0);
                    refreshGo.run();
                }
            });
            list.addView(row);
        }
        ScrollView scroll = new ScrollView(act);
        scroll.addView(list);
        sheet.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        go.setGravity(Gravity.CENTER);
        go.setBackground(VeloTheme.rounded(act, 0xFFE5484D, 16f, 0, 0));
        go.setPadding(0, dp(act, 13), 0, dp(act, 13));
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        glp.topMargin = dp(act, 14);
        sheet.addView(go, glp);
        refreshGo.run();
        go.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                final int m = mask[0];
                if (m == 0) {
                    return;
                }
                p.edit().putInt(K_MASK, m).putInt(K_RANGE, range[0]).apply();
                go.setEnabled(false);
                go.setText("Đang xoá…");
                run(act, m, sinceFor(range[0], System.currentTimeMillis()), host, new Runnable() {
                    @Override
                    public void run() {
                        try {
                            d.dismiss();
                        } catch (RuntimeException goneWindow) {
                            VeloLog.w(TAG, "sheet window already gone", goneWindow);
                        }
                        Toast.makeText(act.getApplicationContext(), "Đã xoá: " + summary(m), Toast.LENGTH_SHORT).show();
                    }
                });
            }
        });
        VeloSheets.showSheet(d, sheet);
        fillCounts(act, storage, host, subs, range, histTimes);
    }

    private static void fillCounts(final Activity act, final BrowserStorage storage, final Host host,
                                   final TextView[] subs, final int[] range, final long[][] histTimes) {
        final android.content.Context app = act.getApplicationContext();
        VeloExecutors.io(new Runnable() {
            @Override
            public void run() {
                List<BrowserStorage.HistoryItem> h = storage.loadHistory();
                List<BrowserStorage.SearchItem> q = storage.loadSearches();
                // [0] = number of pages; then page times, then search times
                final long[] times = new long[1 + h.size() + q.size()];
                times[0] = h.size();
                for (int i = 0; i < h.size(); i++) {
                    times[1 + i] = h.get(i).timestampMs;
                }
                for (int i = 0; i < q.size(); i++) {
                    times[1 + h.size() + i] = q.get(i).timestampMs;
                }
                final long cache = cacheBytes(app);
                final int tabs = host != null ? -1 : storage.loadTabs().size();
                VeloExecutors.main(new Runnable() {
                    @Override
                    public void run() {
                        if (act.isFinishing()) {
                            return;
                        }
                        histTimes[0] = times;
                        setHistorySub(subs[0], times, range[0]);
                        setSub(subs[2], cache > 0 ? size(cache) : "Trống");
                        int t = host != null ? host.openTabCount() : tabs;
                        setSub(subs[3], t + " tab · đóng hết, mở lại trang Tab mới");
                        setSub(subs[4], "Vị trí, mật khẩu HTTP, gợi ý biểu mẫu");
                        try {
                            WebStorage.getInstance().getOrigins(new ValueCallback<Map>() {
                                @Override
                                public void onReceiveValue(Map origins) {
                                    int n = origins == null ? 0 : origins.size();
                                    long bytes = 0L;
                                    if (origins != null) {
                                        for (Object o : origins.values()) {
                                            if (o instanceof WebStorage.Origin) {
                                                bytes += Math.max(0L, ((WebStorage.Origin) o).getUsage());
                                            }
                                        }
                                    }
                                    setSub(subs[1], (n > 0 ? n + " trang · " + size(bytes) + " · " : "")
                                            + "đăng xuất khỏi hầu hết các trang");
                                }
                            });
                        } catch (RuntimeException e) {
                            setSub(subs[1], "Đăng xuất khỏi hầu hết các trang");
                        }
                    }
                });
            }
        });
    }

    /** "12 trang đã xem, 3 lượt tìm" within the chosen range. */
    static String historyLine(long[] times, long sinceMs) {
        if (times == null || times.length == 0) {
            return "Đang đếm…";
        }
        int pagesTotal = (int) times[0];
        int pages = 0;
        int searches = 0;
        for (int i = 1; i < times.length; i++) {
            if (sinceMs <= 0L || times[i] >= sinceMs) {
                if (i <= pagesTotal) {
                    pages++;
                } else {
                    searches++;
                }
            }
        }
        if (pages == 0 && searches == 0) {
            return "Trống";
        }
        return pages + " trang đã xem" + (searches > 0 ? ", " + searches + " lượt tìm" : "");
    }

    private static void setHistorySub(TextView tv, long[] times, int range) {
        if (times != null) {
            setSub(tv, historyLine(times, sinceFor(range, System.currentTimeMillis())));
        }
    }

    private static void setSub(TextView tv, String s) {
        if (tv != null) {
            tv.setText(s);
        }
    }

    // ------------------------------------------------------------------ clearing

    /**
     * Clears {@code mask}. History from {@code sinceMs} (0 = all). Call on the main thread; {@code done}
     * runs on the main thread once cookies and site storage are really gone.
     */
    static void run(final Context ctx, final int mask, final long sinceMs, final Host host, final Runnable done) {
        final Context app = ctx.getApplicationContext();
        if ((mask & CACHE) != 0) {
            clearHttpCache(ctx, host);
        }
        if ((mask & PERMS) != 0) {
            VeloSiteRules.clearAll(app);
            try {
                GeolocationPermissions.getInstance().clearAll();
                WebViewDatabase db = WebViewDatabase.getInstance(app);
                db.clearFormData();
                db.clearHttpAuthUsernamePassword();
            } catch (RuntimeException e) {
                VeloLog.w(TAG, "permission clear", e);
            }
        }
        if ((mask & TABS) != 0) {
            if (host != null) {
                host.closeAllTabsForClear();
            } else {
                prefs(app).edit().putBoolean(K_CLOSE_TABS, true).apply();
            }
        }
        // cookies start right away (main thread), in parallel with the file work: on the catch-up clear at
        // start-up they must be gone before the restored tab loads its page
        final int[] pending = {(mask & COOKIES) != 0 ? 2 : 1};
        final Runnable oneDone = new Runnable() {
            @Override
            public void run() {
                if (--pending[0] == 0) {
                    finish(host, mask, done);
                }
            }
        };
        if ((mask & COOKIES) != 0) {
            clearCookiesAndStorage(oneDone);
        }
        VeloExecutors.io(new Runnable() {
            @Override
            public void run() {
                if ((mask & HISTORY) != 0) {
                    new BrowserStorage(app.getFilesDir()).clearHistorySince(sinceMs);
                    if (sinceMs <= 0L) {
                        ReadingPositions.clearAll(app); // "Đọc tiếp"
                        ContinueWatching.clearAll(app); // "Xem tiếp" cards on the New Tab page
                    }
                }
                if ((mask & CACHE) != 0) {
                    deleteLooseCache(app);
                }
                VeloExecutors.main(oneDone);
            }
        });
    }

    private static void finish(Host host, int mask, Runnable done) {
        if (host != null) {
            host.onBrowsingDataCleared(mask);
        }
        if (done != null) {
            done.run();
        }
    }

    /** removeAllCookies is asynchronous: wait for it (and flush) before saying it is done. */
    private static void clearCookiesAndStorage(final Runnable then) {
        try {
            WebStorage.getInstance().deleteAllData();
            final CookieManager cm = CookieManager.getInstance();
            cm.removeAllCookies(new ValueCallback<Boolean>() {
                @Override
                public void onReceiveValue(Boolean ok) {
                    cm.flush();
                    then.run();
                }
            });
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "cookie clear", e);
            then.run();
        }
    }

    /** The WebView page cache is app-wide: any WebView clears it; with none (Settings) a short-lived one does. */
    private static void clearHttpCache(Context ctx, Host host) {
        WebView wv = host != null ? host.anyWebView() : null;
        boolean temp = false;
        try {
            if (wv == null && ctx instanceof Activity) {
                wv = new WebView(ctx);
                temp = true;
            }
            if (wv != null) {
                wv.clearCache(true);
            }
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "clearCache", e);
        } finally {
            if (temp && wv != null) {
                wv.destroy();
            }
        }
    }

    private static boolean isEngineDir(String name) {
        return "WebView".equals(name) || "org.chromium.android_webview".equals(name);
    }

    /** Everything else in cache/ (shared images, temp downloads, update files) + the GPU shader cache. */
    private static void deleteLooseCache(Context app) {
        File[] kids = app.getCacheDir().listFiles();
        if (kids != null) {
            for (File f : kids) {
                if (!isEngineDir(f.getName())) {
                    deleteTree(f);
                }
            }
        }
    }

    static long cacheBytes(Context app) {
        return VeloCacheJanitor.dirSize(app.getCacheDir()); // the WebView page cache lives in cache/WebView
    }

    private static void deleteTree(File f) {
        File[] kids = f.listFiles();
        if (kids != null) {
            for (File k : kids) {
                deleteTree(k);
            }
        }
        if (!f.delete() && f.exists()) {
            VeloLog.w(TAG, "could not delete " + f.getName(), null);
        }
    }

    // ------------------------------------------------------------------ on exit

    /**
     * Called from the browser window's onCreate (normal mode, before any tab loads): when "Xoá khi thoát"
     * is on and the last session ended without clearing (Android killed Velo), clear now. Then marks this
     * session as needing a clear.
     */
    static void onBrowserCreate(Activity act, Host host) {
        int mode = exitMode(act);
        boolean first = !sessionSeen;
        sessionSeen = true;
        SharedPreferences p = prefs(act);
        if (mode == EXIT_OFF) {
            if (p.getBoolean(K_DIRTY, false)) {
                p.edit().putBoolean(K_DIRTY, false).apply();
            }
            return;
        }
        if (first && p.getBoolean(K_DIRTY, false)) {
            VeloLog.i(TAG, "clearing what the last session left (mode " + mode + ")");
            run(act, exitMask(mode), 0L, host, null);
        }
        p.edit().putBoolean(K_DIRTY, true).apply();
    }

    /** Called from onDestroy when the browser window really closes (not a rotation). Uses the still-live tabs. */
    static void onBrowserExit(Activity act, Host host) {
        int mode = exitMode(act);
        if (mode == EXIT_OFF) {
            return;
        }
        final Context app = act.getApplicationContext();
        // the "dirty" mark goes only when everything is really gone: if Android ends the process first,
        // the next start clears again
        run(act, exitMask(mode), 0L, host, new Runnable() {
            @Override
            public void run() {
                prefs(app).edit().putBoolean(K_DIRTY, false).commit();
            }
        });
    }

    /** True once: tabs were asked to close from Settings. */
    static boolean consumePendingCloseTabs(Context ctx) {
        SharedPreferences p = prefs(ctx);
        if (!p.getBoolean(K_CLOSE_TABS, false)) {
            return false;
        }
        p.edit().putBoolean(K_CLOSE_TABS, false).apply();
        return true;
    }

    // ------------------------------------------------------------------ one site

    /**
     * Removes every cookie the page sees (also Secure, domain-wide and path ones) and the site's storage.
     * Returns how many cookies were found.
     */
    static int clearSite(String pageUrl) {
        String host = UrlClassifier.extractHost(pageUrl);
        if (TextUtils.isEmpty(host)) {
            return 0;
        }
        int n = 0;
        try {
            CookieManager cm = CookieManager.getInstance();
            boolean https = pageUrl.startsWith("https://");
            String path = "/";
            try {
                String p = android.net.Uri.parse(pageUrl).getPath();
                if (!TextUtils.isEmpty(p)) {
                    path = p;
                }
            } catch (RuntimeException badUri) {
                path = "/";
            }
            List<String> names = new ArrayList<>(cookieNames(cm.getCookie(pageUrl)));
            for (String nm : cookieNames(cm.getCookie((https ? "https://" : "http://") + host + "/"))) {
                if (!names.contains(nm)) {
                    names.add(nm);
                }
            }
            n = names.size();
            for (String name : names) {
                expire(cm, pageUrl, host, name, path, https);
            }
            cm.flush();
            WebStorage ws = WebStorage.getInstance();
            ws.deleteOrigin("https://" + host);
            ws.deleteOrigin("http://" + host);
            GeolocationPermissions.getInstance().clear("https://" + host);
            GeolocationPermissions.getInstance().clear("http://" + host);
            String norm = UrlClassifier.extractNormalizedOrigin(pageUrl);
            if (!norm.isEmpty()) {
                ws.deleteOrigin(norm);
            }
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "site clear", e);
        }
        return n;
    }

    private static void expire(CookieManager cm, String pageUrl, String host, String name, String path, boolean https) {
        String base = (https ? "https://" : "http://") + host + "/";
        for (String dom : cookieDomains(host)) {
            for (String pth : cookiePaths(path)) {
                cm.setCookie(base, expireLine(name, dom, pth, https));
                if (https) {
                    cm.setCookie(base, expireLine(name, dom, pth, false));
                }
            }
        }
    }

    /** "Cookie của trang": list, delete one, delete all, copy all. */
    static void showSiteCookies(final Activity act, final String pageUrl, final boolean incognito) {
        final String host = UrlClassifier.extractHost(pageUrl);
        if (act == null || TextUtils.isEmpty(host)) {
            return;
        }
        final Dialog d = VeloSheets.bottomDialog(act);
        LinearLayout sheet = VeloSheets.sheetRoot(act, incognito);
        final int primary = VeloTheme.textPrimary(act, incognito);
        final int secondary = VeloTheme.textSecondary(act, incognito);
        sheet.addView(VeloTheme.text(act, "Cookie của " + host, 18f, primary, true));
        final LinearLayout list = new LinearLayout(act);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(0, dp(act, 8), 0, dp(act, 8));
        final Runnable[] render = new Runnable[1];
        render[0] = new Runnable() {
            @Override
            public void run() {
                list.removeAllViews();
                String raw = CookieManager.getInstance().getCookie(pageUrl);
                List<String> pairs = new ArrayList<>();
                if (!TextUtils.isEmpty(raw)) {
                    for (String s : raw.split(";")) {
                        if (!s.trim().isEmpty()) {
                            pairs.add(s.trim());
                        }
                    }
                }
                if (pairs.isEmpty()) {
                    TextView empty = VeloTheme.text(act, "Trang này chưa lưu cookie nào.", 14f, secondary, false);
                    empty.setPadding(0, dp(act, 14), 0, dp(act, 14));
                    list.addView(empty);
                    return;
                }
                for (final String pair : pairs) {
                    int eq = pair.indexOf('=');
                    final String name = eq >= 0 ? pair.substring(0, eq) : pair;
                    String val = eq >= 0 ? pair.substring(eq + 1) : "";
                    list.addView(cookieRow(act, incognito, name, val.length() > 60 ? val.substring(0, 60) + "…" : val,
                            new View.OnClickListener() {
                                @Override
                                public void onClick(View v) {
                                    CookieManager cm = CookieManager.getInstance();
                                    String path = "/";
                                    try {
                                        String p = android.net.Uri.parse(pageUrl).getPath();
                                        if (!TextUtils.isEmpty(p)) {
                                            path = p;
                                        }
                                    } catch (RuntimeException badUri) {
                                        path = "/";
                                    }
                                    expire(cm, pageUrl, host, name, path, pageUrl.startsWith("https://"));
                                    cm.flush();
                                    render[0].run();
                                }
                            }));
                }
            }
        };
        render[0].run();
        ScrollView scroll = new ScrollView(act);
        scroll.addView(list);
        int maxH = Math.round(act.getResources().getDisplayMetrics().heightPixels * 0.5f);
        sheet.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, maxH));

        LinearLayout buttons = new LinearLayout(act);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        TextView copy = pillButton(act, incognito, "Chép tất cả", false);
        TextView clear = pillButton(act, incognito, "Xoá tất cả", true);
        LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        buttons.addView(copy, half);
        LinearLayout.LayoutParams half2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        half2.leftMargin = dp(act, 10);
        buttons.addView(clear, half2);
        sheet.addView(buttons);
        copy.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String raw = CookieManager.getInstance().getCookie(pageUrl);
                ClipboardManager cm = (ClipboardManager) act.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null && !TextUtils.isEmpty(raw)) {
                    cm.setPrimaryClip(ClipData.newPlainText("Cookie", raw));
                    Toast.makeText(act, "Đã chép cookie", Toast.LENGTH_SHORT).show();
                }
            }
        });
        clear.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                int n = clearSite(pageUrl);
                Toast.makeText(act, "Đã xoá " + n + " cookie và dữ liệu của " + host, Toast.LENGTH_SHORT).show();
                render[0].run();
            }
        });
        VeloSheets.showSheet(d, sheet);
    }

    // ------------------------------------------------------------------ views

    /** Simple stroked cookie: a disc with a bite and three crumbs. */
    static final String COOKIE_ICON = "M20.4 12.4A8.4 8.4 0 1 1 11.6 3.6a2.8 2.8 0 0 0 3.2 3.2 2.8 2.8 0 0 0 3 3.2 2.8 2.8 0 0 0 2.6 2.4zM8.8 9.6h.01M13.2 15.2h.01M8.6 15.4h.01";

    private static View checkRow(Context ctx, boolean incognito, String icon, String title, String sub, boolean on,
                                 TextView[] subOut, View[] checkOut) {
        boolean dark = VeloTheme.isDark(ctx, incognito);
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(ctx, 56));
        row.setPadding(dp(ctx, 8), dp(ctx, 8), dp(ctx, 8), dp(ctx, 8));
        row.setBackground(VeloTheme.ripple(ctx, VeloTheme.surfaceElevated(ctx, incognito), 12f, dark));
        ImageView ic = new ImageView(ctx);
        ic.setImageDrawable(VeloIcons.stroke(ctx, icon, 20, VeloTheme.textPrimary(ctx, incognito)));
        row.addView(ic, new LinearLayout.LayoutParams(dp(ctx, 22), dp(ctx, 22)));
        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(ctx, 14), 0, dp(ctx, 10), 0);
        col.addView(VeloTheme.text(ctx, title, 15f, VeloTheme.textPrimary(ctx, incognito), false));
        TextView s = VeloTheme.text(ctx, sub, 12f, VeloTheme.textSecondary(ctx, incognito), false);
        s.setMaxLines(2);
        col.addView(s);
        subOut[0] = s;
        row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        FrameLayout box = new FrameLayout(ctx);
        ImageView tick = new ImageView(ctx);
        tick.setScaleType(ImageView.ScaleType.CENTER);
        box.addView(tick, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        row.addView(box, new LinearLayout.LayoutParams(dp(ctx, 24), dp(ctx, 24)));
        checkOut[0] = box;
        setChecked(ctx, incognito, box, on);
        return row;
    }

    private static void setChecked(Context ctx, boolean incognito, View box, boolean on) {
        if (!(box instanceof FrameLayout)) {
            return;
        }
        int acc = VeloTheme.accent(ctx, incognito);
        box.setBackground(on ? VeloTheme.rounded(ctx, acc, 7f, 0, 0)
                : VeloTheme.rounded(ctx, 0, 7f, dp(ctx, 2), VeloTheme.textSecondary(ctx, incognito)));
        ImageView tick = (ImageView) ((FrameLayout) box).getChildAt(0);
        tick.setImageDrawable(on ? VeloIcons.stroke(ctx, VeloIcons.CHECK, 16, 0xFFFFFFFF, 2.4f) : null);
    }

    private static View cookieRow(Context ctx, boolean incognito, String name, String value, View.OnClickListener del) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(ctx, 4), dp(ctx, 6), 0, dp(ctx, 6));
        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView t1 = VeloTheme.text(ctx, name, 14f, VeloTheme.textPrimary(ctx, incognito), true);
        t1.setSingleLine(true);
        t1.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(t1);
        TextView t2 = VeloTheme.text(ctx, value, 12f, VeloTheme.textSecondary(ctx, incognito), false);
        t2.setSingleLine(true);
        t2.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(t2);
        row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        ImageView x = new ImageView(ctx);
        x.setImageDrawable(VeloIcons.stroke(ctx, VeloIcons.CLOSE, 17, VeloTheme.textSecondary(ctx, incognito)));
        int p = dp(ctx, 12);
        x.setPadding(p, p, p, p);
        x.setContentDescription("Xoá cookie " + name);
        x.setOnClickListener(del);
        row.addView(x, new LinearLayout.LayoutParams(dp(ctx, 44), dp(ctx, 44)));
        return row;
    }

    private static TextView pillButton(Context ctx, boolean incognito, String label, boolean danger) {
        int acc = VeloTheme.accent(ctx, incognito);
        TextView b = VeloTheme.text(ctx, label, 14.5f, danger ? 0xFFFFFFFF : acc, true);
        b.setGravity(Gravity.CENTER);
        b.setPadding(0, dp(ctx, 12), 0, dp(ctx, 12));
        b.setBackground(VeloTheme.rounded(ctx, danger ? 0xFFE5484D : (acc & 0x00FFFFFF) | 0x1F000000, 14f, 0, 0));
        return b;
    }

    private static int dp(Context ctx, float v) {
        return VeloTheme.dp(ctx, v);
    }
}
