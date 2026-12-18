package com.velo.browser;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.text.TextUtils;
import android.webkit.CookieManager;
import android.webkit.WebStorage;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Pure-Android Google Account session manager & Two-Way Cloud Sync controller:
 * 1. Bulletproof Google Sign-In / Sign-Out / Account Switch (RFC 6265bis __Host-/__Secure- & HttpOnly wipe).
 * 2. Real-time Google Web & App Activity Search History sync using authenticated Google suggest cookies.
 * 3. Automatic two-way cross-device Browsing History, Search Queries, Bookmarks & Shortcuts sync
 *    backed directly by the user's Google Drive through persistable DocumentProvider URI permissions.
 */
public final class VeloGoogleSyncManager {

    private static final String TAG = "VeloGoogleSync";
    private static final String PREFS_NAME = "velo_google_sync_prefs";
    private static final String KEY_ACCOUNT_EMAIL = "google_account_email";
    private static final String KEY_SYNC_SEARCH = "google_sync_search";
    private static final String KEY_SYNC_HISTORY = "google_sync_history";
    private static final String KEY_LAST_SYNC_MS = "google_last_sync_ms";
    private static final String KEY_EXPLICIT_SIGNED_OUT = "google_explicit_signed_out";
    private static final String KEY_CLOUD_DRIVE_URI = "google_cloud_drive_uri";
    private static final String KEY_LAST_CLOUD_SYNC_MS = "google_last_cloud_sync_ms";

    public static final String GOOGLE_SIGNIN_URL =
            "https://accounts.google.com/ServiceLogin?hl=vi&continue=https%3A%2F%2Fmyaccount.google.com%2F%3Fvelo_login%3D1";
    public static final String GOOGLE_SWITCH_ACCOUNT_URL =
            "https://accounts.google.com/Logout?hl=vi&continue=https%3A%2F%2Faccounts.google.com%2FServiceLogin%3Fhl%3Dvi%26continue%3Dhttps%253A%252F%252Fmyaccount.google.com%252F%253Fvelo_login%253D1";
    public static final String GOOGLE_LOGOUT_URL =
            "https://accounts.google.com/Logout?hl=vi";
    public static final String GOOGLE_MY_ACTIVITY_SEARCH_URL =
            "https://myactivity.google.com/myactivity?hl=vi&product=19";

    private static final AtomicBoolean CLOUD_SYNC_BUSY = new AtomicBoolean(false);

    private VeloGoogleSyncManager() {
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public static boolean hasGoogleAuthCookies(String rawCookieHeader) {
        if (rawCookieHeader == null || rawCookieHeader.isEmpty()) {
            return false;
        }
        String[] parts = rawCookieHeader.split(";");
        for (String part : parts) {
            int eq = part.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String name = part.substring(0, eq).trim();
            String val = part.substring(eq + 1).trim();
            if (val.isEmpty()) {
                continue;
            }
            if ("SID".equals(name) || "SAPISID".equals(name)
                    || "__Secure-1PSID".equals(name) || "__Secure-3PSID".equals(name)
                    || "LSID".equals(name) || "__Host-1PLSID".equals(name)
                    || "__Host-3PLSID".equals(name)) {
                return true;
            }
        }
        return false;
    }

    public static String readGoogleCookieHeader() {
        try {
            CookieManager cm = CookieManager.getInstance();
            String[] checkOrigins = {
                    "https://www.google.com",
                    "https://accounts.google.com",
                    "https://myaccount.google.com",
                    "https://www.google.com.vn"
            };
            String firstNonEmpty = null;
            for (String origin : checkOrigins) {
                String c = cm.getCookie(origin);
                if (c != null && !c.isEmpty()) {
                    if (firstNonEmpty == null) {
                        firstNonEmpty = c;
                    }
                    if (hasGoogleAuthCookies(c)) {
                        return c;
                    }
                }
            }
            return firstNonEmpty;
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "CookieManager query skipped", e);
            return null;
        }
    }

    public static boolean isExplicitlySignedOut(Context ctx) {
        return ctx != null && prefs(ctx).getBoolean(KEY_EXPLICIT_SIGNED_OUT, false);
    }

    public static void markFreshGoogleSignIn(Context ctx, String email) {
        if (ctx == null) {
            return;
        }
        SharedPreferences.Editor ed = prefs(ctx).edit().putBoolean(KEY_EXPLICIT_SIGNED_OUT, false);
        if (email != null && !email.trim().isEmpty()) {
            ed.putString(KEY_ACCOUNT_EMAIL, email.trim());
        }
        ed.apply();
    }

    /**
     * Signed in = the Google session cookies really exist. A remembered e-mail alone (cookies cleared,
     * session expired) used to show "signed in" while every Google page asked to log in again.
     */
    public static boolean isGoogleSignedIn(Context ctx) {
        if (isExplicitlySignedOut(ctx)) {
            return false;
        }
        return hasGoogleAuthCookies(readGoogleCookieHeader());
    }

    public static final String LIST_ACCOUNTS_URL =
            "https://accounts.google.com/ListAccounts?gpsia=1&source=ChromiumBrowser&json=standard";

    private static final java.util.regex.Pattern EMAIL_RE =
            java.util.regex.Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");

    /** First signed-in account e-mail in a ListAccounts response, or "" when none. */
    public static String parseListAccountsEmail(String body) {
        if (body == null) {
            return "";
        }
        java.util.regex.Matcher m = EMAIL_RE.matcher(body);
        return m.find() ? m.group() : "";
    }

    /**
     * Reads the signed-in account straight from Google (same endpoint desktop browsers use for their
     * account chip) with the WebView cookies. Blocking: call from a worker thread.
     */
    public static String fetchSignedInEmailBlocking(String userAgent) {
        String cookie;
        try {
            cookie = CookieManager.getInstance().getCookie("https://accounts.google.com");
        } catch (RuntimeException e) {
            return "";
        }
        if (!hasGoogleAuthCookies(cookie)) {
            return "";
        }
        java.net.HttpURLConnection c = null;
        try {
            c = (java.net.HttpURLConnection) new java.net.URL(LIST_ACCOUNTS_URL).openConnection();
            c.setConnectTimeout(8000);
            c.setReadTimeout(8000);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("Cookie", cookie);
            c.setRequestProperty("Origin", "https://www.google.com");
            c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
            if (userAgent != null && !userAgent.isEmpty()) {
                c.setRequestProperty("User-Agent", userAgent);
            }
            c.setFixedLengthStreamingMode(0);
            c.getOutputStream().close();
            if (c.getResponseCode() != 200) {
                return "";
            }
            InputStream is = c.getInputStream();
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) > 0 && bos.size() < 256 * 1024) {
                bos.write(buf, 0, n);
            }
            is.close();
            return parseListAccountsEmail(new String(bos.toByteArray(), StandardCharsets.UTF_8));
        } catch (IOException | RuntimeException e) {
            VeloLog.w(TAG, "ListAccounts probe failed", e);
            return "";
        } finally {
            if (c != null) {
                c.disconnect();
            }
        }
    }

    // ---- Sign-in identity -------------------------------------------------------------------------
    // Google refuses some embedded browsers ("This browser or app may not be secure"). The sign-in
    // screen first presents Velo as a normal mobile browser; if Google still refuses, it retries with a
    // Gecko identity, which Google checks differently, and remembers what worked.

    public static final int SIGNIN_MODE_CHROMIUM = 0;
    public static final int SIGNIN_MODE_GECKO = 1;
    private static final String KEY_SIGNIN_MODE = "google_signin_mode";

    public static int getSignInMode(Context ctx) {
        return ctx != null ? prefs(ctx).getInt(KEY_SIGNIN_MODE, SIGNIN_MODE_CHROMIUM) : SIGNIN_MODE_CHROMIUM;
    }

    public static void setSignInMode(Context ctx, int mode) {
        if (ctx != null) {
            prefs(ctx).edit().putInt(KEY_SIGNIN_MODE, mode).apply();
        }
    }

    /** Current Gecko release number, estimated from the 4-week release train (never older than 140). */
    public static int geckoMajorFor(long nowMs) {
        long base = 1720483200000L; // 2024-07-09, release 128
        long weeks4 = 28L * 24L * 3600L * 1000L;
        int v = 128 + (int) Math.max(0L, (nowMs - base) / weeks4) - 1;
        return Math.max(140, v);
    }

    public static String buildGeckoMobileUserAgent(long nowMs) {
        int v = geckoMajorFor(nowMs);
        return "Mozilla/5.0 (Android 10; Mobile; rv:" + v + ".0) Gecko/" + v + ".0 Firefox/" + v + ".0";
    }

    /** Page-side shim matching a Gecko UA: no Chromium-only navigator APIs. */
    public static String buildGeckoShim() {
        return "(function(){try{var P=Navigator.prototype;"
                + "Object.defineProperty(P,'userAgentData',{get:function(){return undefined;},configurable:true});"
                + "Object.defineProperty(P,'vendor',{get:function(){return '';},configurable:true});"
                + "Object.defineProperty(P,'productSub',{get:function(){return '20100101';},configurable:true});"
                + "try{delete window.chrome;}catch(e){}"
                + "}catch(e){}})()";
    }

    /** Google's "couldn't sign you in / browser may not be secure" page. */
    public static boolean isSignInRejectedUrl(String url) {
        if (url == null || !"accounts.google.com".equals(UrlClassifier.extractHost(url))) {
            return false;
        }
        String lower = url.toLowerCase(Locale.ROOT);
        int q = lower.indexOf('?');
        String path = q >= 0 ? lower.substring(0, q) : lower;
        return path.contains("rejected") || path.contains("/signin/disallowed")
                || lower.contains("disallowed_useragent");
    }

    /** Extracts a safe https:// return URL from an accounts.google.com continue/followup/redirect_uri query. */
    public static String extractContinueUrl(String url) {
        String cur = url;
        for (int depth = 0; depth < 3 && cur != null && !cur.isEmpty(); depth++) {
            int q = cur.indexOf('?');
            if (q < 0) {
                break;
            }
            int hash = cur.indexOf('#', q);
            String query = hash >= 0 ? cur.substring(q + 1, hash) : cur.substring(q + 1);
            String found = null;
            for (String key : new String[]{"continue", "followup", "redirect_uri"}) {
                for (String pair : query.split("&")) {
                    int eq = pair.indexOf('=');
                    if (eq > 0 && key.equalsIgnoreCase(pair.substring(0, eq))) {
                        try {
                            found = java.net.URLDecoder.decode(pair.substring(eq + 1), "UTF-8").trim();
                        } catch (java.io.UnsupportedEncodingException | IllegalArgumentException e) {
                            VeloLog.w(TAG, "Malformed continue parameter", e);
                        }
                        break;
                    }
                }
                if (found != null && !found.isEmpty()) {
                    break;
                }
            }
            if (found == null || !found.regionMatches(true, 0, "https://", 0, 8)) {
                break;
            }
            if (!"accounts.google.com".equals(UrlClassifier.extractHost(found))) {
                return found;
            }
            cur = found;
        }
        return "";
    }

    /** JS returning "1" when the current page is Google's insecure-browser refusal. */
    public static final String REJECTED_PAGE_PROBE_JS = "(function(){try{var t=(document.body&&document.body.innerText||'')"
            + ".toLowerCase();return (t.indexOf('may not be secure')>=0||t.indexOf('kh\u00f4ng an to\u00e0n')>=0"
            + "||t.indexOf('disallowed_useragent')>=0)?'1':'0';}catch(e){return '0';}})()";

    /** JS returning the first e-mail address shown on the page (account page after sign-in). */
    public static final String PAGE_EMAIL_PROBE_JS = "(function(){try{var h=document.documentElement.textContent||'';var a=document.querySelectorAll('[aria-label],[data-email]');for(var i=0;i<a.length&&i<400;i++){h+=' '+(a[i].getAttribute('data-email')||'')+' '+a[i].getAttribute('aria-label');}"
            + "var m=h.match(/[A-Za-z0-9._%+-]+@(gmail\\.com|googlemail\\.com|[A-Za-z0-9-]+(\\.[A-Za-z0-9-]+)*\\.[A-Za-z]{2,})/);"
            + "return m?m[0]:'';}catch(e){return '';}})()";

    /** First plausible e-mail in a JS string result ("\"a@b.com\"" or "a@b.com"). */
    public static String parseEmailFromJsResult(String raw) {
        if (raw == null) {
            return "";
        }
        java.util.regex.Matcher m = EMAIL_RE.matcher(raw);
        while (m.find()) {
            String e = m.group();
            String lower = e.toLowerCase(Locale.ROOT);
            if (!lower.endsWith(".png") && !lower.endsWith(".js") && !lower.contains("example.")) {
                return e;
            }
        }
        return "";
    }

    private static final AtomicBoolean EMAIL_PROBE_BUSY = new AtomicBoolean(false);
    private static volatile long lastEmailProbeMs = 0L;

    public interface EmailCallback {
        void onEmail(String email);
    }

    /**
     * Refreshes the stored account e-mail from Google in the background (rate limited). The callback runs
     * on the main thread with the e-mail, or "" when no account is signed in.
     */
    public static void refreshAccountEmailAsync(final Context ctx, final String userAgent, final boolean force,
                                                final EmailCallback cb) {
        if (ctx == null) {
            return;
        }
        long now = System.currentTimeMillis();
        if ((!force && now - lastEmailProbeMs < 60_000L) || !EMAIL_PROBE_BUSY.compareAndSet(false, true)) {
            // Skipped: still answer, so a caller waiting for the result (sign-in screen) never hangs.
            if (cb != null) {
                final String known = getAccountEmail(ctx);
                new android.os.Handler(android.os.Looper.getMainLooper()).post(new Runnable() {
                    @Override
                    public void run() {
                        cb.onEmail(known);
                    }
                });
            }
            return;
        }
        lastEmailProbeMs = now;
        final Context app = ctx.getApplicationContext();
        Thread t = VeloExecutors.newThread("VeloGoogleAccountProbe", new Runnable() {
            @Override
            public void run() {
                final String email;
                try {
                    email = fetchSignedInEmailBlocking(userAgent);
                } finally {
                    EMAIL_PROBE_BUSY.set(false);
                }
                if (!email.isEmpty()) {
                    markFreshGoogleSignIn(app, email);
                }
                if (cb != null) {
                    new android.os.Handler(android.os.Looper.getMainLooper()).post(new Runnable() {
                        @Override
                        public void run() {
                            cb.onEmail(email);
                        }
                    });
                }
            }
        });
        t.setDaemon(true);
        t.start();
    }

    /** Host of a Google account / search page where a fresh sign-in may have happened. */
    public static boolean isGoogleAccountHost(String url) {
        String host = UrlClassifier.extractHost(url);
        return host.equals("accounts.google.com") || host.equals("myaccount.google.com")
                || host.equals("www.google.com") || host.equals("google.com")
                || host.equals("www.google.com.vn") || host.equals("m.youtube.com")
                || host.equals("www.youtube.com") || host.equals("mail.google.com");
    }

    /**
     * Page-side shim for Google sign-in pages: WebView reports itself as "Android WebView" through
     * navigator.userAgentData even when the UA string is a normal mobile browser one; make both agree.
     */
    public static String buildUaDataShim(String userAgent) {
        String major = UrlClassifier.chromeMajor(userAgent);
        return "(function(){try{if(!window.chrome){window.chrome={app:{isInstalled:false,"
                + "InstallState:{DISABLED:'disabled',INSTALLED:'installed',NOT_INSTALLED:'not_installed'}},"
                + "loadTimes:function(){return {};},csi:function(){return {};}};}}catch(e){}"
                + "try{var n=navigator,d=n.userAgentData,mob=!/X11;\\s*Linux/i.test(n.userAgent||'');"
                + "var pl=mob?'Android':'Linux',pv=mob?'13.0.0':'';"
                + "var bad=!d||!d.brands||!d.brands.length||d.mobile!==mob"
                + "||d.brands.some(function(b){return /WebView/i.test(b.brand);});"
                + "if(!bad&&n.__veloUaData===pl)return;n.__veloUaData=pl;"
                + "var br=[{brand:'Chromium',version:'" + major + "'},{brand:'Google Chrome',version:'" + major + "'},{brand:'Not?A_Brand',version:'99'}];"
                + "var fv=[{brand:'Chromium',version:'" + major + ".0.0.0'},{brand:'Google Chrome',version:'" + major + ".0.0.0'},{brand:'Not?A_Brand',version:'99.0.0.0'}];"
                + "var o={brands:br,mobile:mob,platform:pl,"
                + "getHighEntropyValues:function(h){return Promise.resolve({brands:br,mobile:mob,platform:pl,"
                + "platformVersion:pv,architecture:'',bitness:'',model:'',uaFullVersion:'" + major + ".0.0.0',"
                + "fullVersionList:fv,wow64:false});},toJSON:function(){return {brands:br,mobile:mob,platform:pl};}};"
                + "Object.defineProperty(Navigator.prototype,'userAgentData',{get:function(){return o;},configurable:true});"
                + "}catch(e){}})()";
    }

    public static String getAccountEmail(Context ctx) {
        return ctx != null ? prefs(ctx).getString(KEY_ACCOUNT_EMAIL, "") : "";
    }

    public static boolean isSyncSearchEnabled(Context ctx) {
        return ctx == null || prefs(ctx).getBoolean(KEY_SYNC_SEARCH, true);
    }

    public static void setSyncSearchEnabled(Context ctx, boolean enabled) {
        if (ctx != null) {
            prefs(ctx).edit().putBoolean(KEY_SYNC_SEARCH, enabled).apply();
        }
    }

    public static boolean isSyncHistoryEnabled(Context ctx) {
        return ctx == null || prefs(ctx).getBoolean(KEY_SYNC_HISTORY, true);
    }

    public static void setSyncHistoryEnabled(Context ctx, boolean enabled) {
        if (ctx != null) {
            prefs(ctx).edit().putBoolean(KEY_SYNC_HISTORY, enabled).apply();
        }
    }

    public static long getLastSyncTimeMs(Context ctx) {
        if (ctx == null) {
            return 0L;
        }
        long local = prefs(ctx).getLong(KEY_LAST_SYNC_MS, 0L);
        long cloud = prefs(ctx).getLong(KEY_LAST_CLOUD_SYNC_MS, 0L);
        return Math.max(local, cloud);
    }

    public static long getLastCloudSyncTimeMs(Context ctx) {
        return ctx != null ? prefs(ctx).getLong(KEY_LAST_CLOUD_SYNC_MS, 0L) : 0L;
    }

    public static String getBoundCloudDriveUri(Context ctx) {
        return ctx != null ? prefs(ctx).getString(KEY_CLOUD_DRIVE_URI, "") : "";
    }

    public static boolean hasBoundCloudDriveUri(Context ctx) {
        String u = getBoundCloudDriveUri(ctx);
        return u != null && !u.isEmpty();
    }

    public static void bindCloudDriveUri(Context ctx, Uri uri) {
        if (ctx == null || uri == null) {
            return;
        }
        int takeFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
        try {
            ctx.getContentResolver().takePersistableUriPermission(uri, takeFlags);
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "Persistable Drive URI grant fallback", e);
        }
        prefs(ctx).edit().putString(KEY_CLOUD_DRIVE_URI, uri.toString()).apply();
    }

    public static String suggestCloudFileName(Context ctx) {
        String email = getAccountEmail(ctx);
        if (email != null && email.contains("@")) {
            String prefix = email.substring(0, email.indexOf('@'))
                    .toLowerCase(Locale.ROOT)
                    .replaceAll("[^a-z0-9._-]", "_");
            if (!prefix.isEmpty()) {
                return "velo-google-sync-" + prefix + ".json";
            }
        }
        return "velo-google-sync.json";
    }

    public static String getSettingsSubtitle(Context ctx) {
        if (!isGoogleSignedIn(ctx)) {
            if (hasBoundCloudDriveUri(ctx)) {
                return "Đang đồng bộ đám mây Google Drive • Chạm để đăng nhập tìm kiếm";
            }
            return "Đăng nhập để đồng bộ tìm kiếm, lịch sử duyệt web & dấu trang khi đổi máy";
        }
        String email = getAccountEmail(ctx);
        String who = !TextUtils.isEmpty(email) ? email : "Đã đăng nhập Google";
        if (hasBoundCloudDriveUri(ctx)) {
            return who + " • Đã bật tự động đồng bộ Google Drive";
        }
        boolean s1 = isSyncSearchEnabled(ctx);
        boolean s2 = isSyncHistoryEnabled(ctx);
        if (s1 && s2) {
            return who + " • Đồng bộ tìm kiếm & lịch sử";
        }
        if (s1) {
            return who + " • Đồng bộ tìm kiếm";
        }
        if (s2) {
            return who + " • Đồng bộ lịch sử";
        }
        return who + " • Tạm dừng đồng bộ";
    }

    public static String getGoogleSuggestCookie(Context ctx, boolean incognito) {
        if (incognito || ctx == null || !isSyncSearchEnabled(ctx) || isExplicitlySignedOut(ctx)) {
            return null;
        }
        String raw = readGoogleCookieHeader();
        return hasGoogleAuthCookies(raw) ? raw : null;
    }

    public static void onPageLoadedCheckSync(Context ctx, BrowserStorage storage, String url, boolean incognito) {
        if (incognito || ctx == null || storage == null) {
            return;
        }
        // Signing in from any normal tab (Gmail, YouTube, google.com...) counts as a Velo sign-in too.
        if (isGoogleAccountHost(url) && hasGoogleAuthCookies(readGoogleCookieHeader())) {
            boolean wasOut = isExplicitlySignedOut(ctx) || TextUtils.isEmpty(getAccountEmail(ctx));
            if (wasOut && url != null && UrlClassifier.extractHost(url).equals("accounts.google.com")) {
                prefs(ctx).edit().putBoolean(KEY_EXPLICIT_SIGNED_OUT, false).apply();
            }
            if (!isExplicitlySignedOut(ctx)) {
                refreshAccountEmailAsync(ctx, null, wasOut, null);
            }
        }
        if (!isSyncHistoryEnabled(ctx)) {
            return;
        }
        // Reading + rewriting the whole sync file on Drive is expensive (network + battery), so page loads
        // only trigger it every few minutes. Check the interval first to skip synchronous CookieManager reads.
        long now = System.currentTimeMillis();
        long prev = getLastSyncTimeMs(ctx);
        if (!shouldAutoSyncAfterPageLoad(prev, now)) {
            return;
        }
        boolean cloudBound = hasBoundCloudDriveUri(ctx);
        if (!cloudBound && !isGoogleSignedIn(ctx)) {
            return;
        }
        syncCloudDriveAsync(ctx, storage);
    }

    public static final long AUTO_SYNC_MIN_INTERVAL_MS = 10L * 60L * 1000L;

    public static boolean shouldAutoSyncAfterPageLoad(long lastSyncMs, long nowMs) {
        return lastSyncMs <= 0L || nowMs < lastSyncMs || nowMs - lastSyncMs >= AUTO_SYNC_MIN_INTERVAL_MS;
    }

    /** Pushes local changes when Velo goes to the background (no-op when sync is not set up). */
    public static void syncOnAppBackground(Context ctx, BrowserStorage storage, boolean incognito) {
        if (incognito || ctx == null || storage == null || !isSyncHistoryEnabled(ctx)) {
            return;
        }
        if (isGoogleSignedIn(ctx) || hasBoundCloudDriveUri(ctx)) {
            syncCloudDriveAsync(ctx, storage);
        }
    }

    public static void syncCloudDriveAsync(final Context ctx, final BrowserStorage storage) {
        if (ctx == null || storage == null) {
            return;
        }
        if (!CLOUD_SYNC_BUSY.compareAndSet(false, true)) {
            return;
        }
        final Context appCtx = ctx.getApplicationContext();
        VeloExecutors.io(new Runnable() {
            @Override
            public void run() {
                try {
                    syncNowBlocking(appCtx, storage);
                } finally {
                    CLOUD_SYNC_BUSY.set(false);
                }
            }
        });
    }

    public static synchronized boolean syncNowBlocking(Context ctx, BrowserStorage storage) {
        if (ctx == null || storage == null) {
            return false;
        }
        saveLocalAccountSnapshot(ctx, storage);
        String uriStr = getBoundCloudDriveUri(ctx);
        if (uriStr == null || uriStr.isEmpty()) {
            return false;
        }
        Uri uri = Uri.parse(uriStr);
        String remoteJson = null;
        try (InputStream in = ctx.getContentResolver().openInputStream(uri)) {
            if (in != null) {
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int r;
                boolean truncated = false;
                while ((r = in.read(buf)) != -1) {
                    if (baos.size() >= 8 * 1024 * 1024) {
                        truncated = true;
                        break;
                    }
                    baos.write(buf, 0, r);
                }
                if (!truncated) {
                    remoteJson = new String(baos.toByteArray(), StandardCharsets.UTF_8);
                }
            }
        } catch (IOException | RuntimeException e) {
            VeloLog.i(TAG, "Cloud Drive read unavailable: " + e.getMessage());
        }
        if (!isSafeToOverwriteCloudFile(remoteJson)) {
            // Could not read the backup (offline, Drive error) or it is not a Velo backup: writing now would
            // replace it with this phone's data only. Keep it untouched and try again later.
            VeloLog.i(TAG, "Cloud Drive sync skipped: backup unreadable or not a Velo sync file");
            return false;
        }

        String mergedJson = mergeTwoWaySyncJson(getAccountEmail(ctx), remoteJson, storage);
        OutputStream os = null;
        try {
            try {
                os = ctx.getContentResolver().openOutputStream(uri, "wt");
            } catch (IOException | RuntimeException modeErr) {
                os = ctx.getContentResolver().openOutputStream(uri);
            }
            if (os == null) {
                return false;
            }
            os.write(mergedJson.getBytes(StandardCharsets.UTF_8));
            os.flush();
            long now = System.currentTimeMillis();
            prefs(ctx).edit()
                    .putLong(KEY_LAST_CLOUD_SYNC_MS, now)
                    .putLong(KEY_LAST_SYNC_MS, now)
                    .apply();
            saveLocalAccountSnapshot(ctx, storage);
            return true;
        } catch (IOException | RuntimeException e) {
            VeloLog.w(TAG, "Cloud Drive two-way write failed", e);
            return false;
        } finally {
            if (os != null) {
                try {
                    os.close();
                } catch (IOException ce) {
                    VeloLog.w(TAG, "Cloud Drive stream close warning", ce);
                }
            }
        }
    }

    /**
     * Pure-Java two-way merge between a Google Drive sync JSON file (e.g. from an old phone)
     * and the current device's {@link BrowserStorage}: preserves newest visit timestamps,
     * merges bookmarks and shortcuts without duplicates, updates {@code localStorage},
     * and returns the unified JSON payload ready to write back to Google Drive.
     */
    /**
     * The bound Drive file may be rewritten only when it was read completely and is either empty (a new
     * backup file) or an existing Velo sync file. {@code null} = read failed.
     */
    public static boolean isSafeToOverwriteCloudFile(String remoteJson) {
        if (remoteJson == null) {
            return false;
        }
        String t = remoteJson.trim();
        return t.isEmpty() || (t.startsWith("{") && t.contains("\"schema\":\"velo_google_sync_"));
    }

    public static String mergeTwoWaySyncJson(String accountEmail, String remoteCloudJson, BrowserStorage localStorage) {
        if (localStorage == null) {
            return "";
        }
        if (remoteCloudJson != null && !remoteCloudJson.trim().isEmpty()) {
            importSyncPayloadJson(remoteCloudJson, localStorage);
        }
        String resolvedEmail = (accountEmail != null && !accountEmail.trim().isEmpty())
                ? accountEmail.trim()
                : extractScalarField(remoteCloudJson, "account");
        return exportSyncPayloadJson(resolvedEmail, localStorage);
    }

    private static String extractScalarField(String json, String key) {
        if (json == null || json.isEmpty()) {
            return "";
        }
        String needle = "\"" + key + "\"";
        int idx = json.indexOf(needle);
        if (idx < 0) {
            return "";
        }
        int colon = json.indexOf(':', idx + needle.length());
        if (colon < 0) {
            return "";
        }
        int quote = json.indexOf('"', colon + 1);
        if (quote < 0) {
            return "";
        }
        int[] pos = new int[]{quote};
        return readJsonStr(json, pos);
    }

    public static synchronized void saveLocalAccountSnapshot(Context ctx, BrowserStorage storage) {
        if (ctx == null || storage == null) {
            return;
        }
        try {
            String email = getAccountEmail(ctx);
            String payload = exportSyncPayloadJson(email, storage);
            File snap = getSnapshotFile(ctx, email);
            try (FileOutputStream fos = new FileOutputStream(snap, false)) {
                fos.write(payload.getBytes(StandardCharsets.UTF_8));
            }
            prefs(ctx).edit().putLong(KEY_LAST_SYNC_MS, System.currentTimeMillis()).apply();
        } catch (IOException | RuntimeException e) {
            VeloLog.w(TAG, "Failed saving Google sync snapshot", e);
        }
    }

    public static synchronized int restoreLocalAccountSnapshotIfAvailable(Context ctx, BrowserStorage storage) {
        if (ctx == null || storage == null) {
            return 0;
        }
        File snap = getSnapshotFile(ctx, getAccountEmail(ctx));
        if (!snap.isFile()) {
            return 0;
        }
        try (FileInputStream fis = new FileInputStream(snap)) {
            byte[] buf = new byte[(int) Math.min(snap.length(), 4 * 1024 * 1024L)];
            int off = 0;
            while (off < buf.length) {
                int r = fis.read(buf, off, buf.length - off);
                if (r <= 0) break;
                off += r;
            }
            String json = new String(buf, 0, off, StandardCharsets.UTF_8);
            int count = importSyncPayloadJson(json, storage);
            prefs(ctx).edit().putLong(KEY_LAST_SYNC_MS, System.currentTimeMillis()).apply();
            return count;
        } catch (IOException | RuntimeException e) {
            VeloLog.w(TAG, "Failed restoring Google sync snapshot", e);
            return 0;
        }
    }

    private static File getSnapshotFile(Context ctx, String email) {
        String key = (email == null || email.trim().isEmpty())
                ? "default_google"
                : email.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9._-]", "_");
        return new File(ctx.getFilesDir(), "velo_google_sync_" + key + ".json");
    }

    public static String exportSyncPayloadJson(String accountEmail, BrowserStorage storage) {
        StringBuilder sb = new StringBuilder(1024);
        sb.append("{\"schema\":\"velo_google_sync_v3\",\"account\":\"")
                .append(jsonEsc(accountEmail != null ? accountEmail : ""))
                .append("\",\"exportedAtMs\":").append(System.currentTimeMillis());

        sb.append(",\"history\":[");
        if (storage != null) {
            List<BrowserStorage.HistoryItem> hList = storage.loadHistory();
            for (int i = 0; i < hList.size(); i++) {
                if (i > 0) sb.append(',');
                BrowserStorage.HistoryItem h = hList.get(i);
                sb.append("{\"title\":\"").append(jsonEsc(h.title))
                        .append("\",\"url\":\"").append(jsonEsc(h.url))
                        .append("\",\"ts\":").append(h.timestampMs).append('}');
            }
        }
        sb.append("],\"bookmarks\":[");
        if (storage != null) {
            List<BrowserStorage.BookmarkItem> bList = storage.loadBookmarks();
            for (int i = 0; i < bList.size(); i++) {
                if (i > 0) sb.append(',');
                BrowserStorage.BookmarkItem b = bList.get(i);
                sb.append("{\"title\":\"").append(jsonEsc(b.title))
                        .append("\",\"url\":\"").append(jsonEsc(b.url))
                        .append("\",\"added\":").append(b.addedAtMs).append('}');
            }
        }
        sb.append("],\"searches\":[");
        if (storage != null) {
            List<BrowserStorage.SearchItem> qList = storage.loadSearches();
            for (int i = 0; i < qList.size(); i++) {
                if (i > 0) sb.append(',');
                BrowserStorage.SearchItem q = qList.get(i);
                sb.append("{\"title\":\"").append(jsonEsc(q.query))
                        .append("\",\"ts\":").append(q.timestampMs).append('}');
            }
        }
        sb.append("],\"shortcuts\":[");
        if (storage != null) {
            List<BrowserStorage.ShortcutItem> sList = storage.loadShortcuts();
            for (int i = 0; i < sList.size(); i++) {
                if (i > 0) sb.append(',');
                BrowserStorage.ShortcutItem s = sList.get(i);
                sb.append("{\"title\":\"").append(jsonEsc(s.title))
                        .append("\",\"url\":\"").append(jsonEsc(s.url)).append("\"}");
            }
        }
        sb.append("],\"deleted\":[");
        if (storage != null) {
            List<BrowserStorage.Tombstone> tList = storage.loadTombstones();
            for (int i = 0; i < tList.size(); i++) {
                if (i > 0) sb.append(',');
                BrowserStorage.Tombstone t = tList.get(i);
                sb.append("{\"kind\":\"").append(jsonEsc(t.kind))
                        .append("\",\"url\":\"").append(jsonEsc(t.url))
                        .append("\",\"ts\":").append(t.deletedAtMs).append('}');
            }
        }
        sb.append("]}");
        return sb.toString();
    }

    public static int importSyncPayloadJson(String rawJson, BrowserStorage storage) {
        if (rawJson == null || rawJson.trim().isEmpty() || storage == null) {
            return 0;
        }
        int imported = 0;
        // 1) Deletions first, so neither side resurrects what the other removed.
        List<BrowserStorage.Tombstone> tombs = new ArrayList<BrowserStorage.Tombstone>();
        for (String[] rec : extractArrayObjects(rawJson, "deleted")) {
            if (!rec[3].isEmpty()) {
                tombs.add(new BrowserStorage.Tombstone(rec[3], rec[1], parseLongOr(rec[2], 0L)));
            }
        }
        storage.mergeTombstones(tombs);
        imported += storage.applyHistoryTombstones();

        // 2) Bookmarks: union, minus anything deleted after it was added.
        List<BrowserStorage.BookmarkItem> remoteBm = new ArrayList<BrowserStorage.BookmarkItem>();
        for (String[] rec : extractArrayObjects(rawJson, "bookmarks")) {
            if (!rec[1].isEmpty()) {
                remoteBm.add(new BrowserStorage.BookmarkItem(rec[0], rec[1], parseLongOr(rec[4], 0L)));
            }
        }
        imported += storage.mergeBookmarksBatch(remoteBm);

        // 3) History: newest visit per URL, merged in a single write.
        List<BrowserStorage.HistoryItem> remoteHist = new ArrayList<BrowserStorage.HistoryItem>();
        for (String[] rec : extractArrayObjects(rawJson, "history")) {
            if (!rec[1].isEmpty()) {
                remoteHist.add(new BrowserStorage.HistoryItem(rec[0], rec[1], parseLongOr(rec[2], 0L)));
            }
        }
        imported += storage.mergeHistoryBatch(remoteHist);

        // 4) Search queries typed in Velo: newest time per query.
        storage.applySearchTombstones();
        List<BrowserStorage.SearchItem> remoteSearches = new ArrayList<BrowserStorage.SearchItem>();
        for (String[] rec : extractArrayObjects(rawJson, "searches")) {
            if (!rec[0].isEmpty()) {
                remoteSearches.add(new BrowserStorage.SearchItem(rec[0], parseLongOr(rec[2], 0L)));
            }
        }
        imported += storage.mergeSearchesBatch(remoteSearches);

        List<String[]> scItems = extractArrayObjects(rawJson, "shortcuts");
        if (!scItems.isEmpty()) {
            List<BrowserStorage.ShortcutItem> merged =
                    new ArrayList<BrowserStorage.ShortcutItem>(storage.loadShortcuts());
            boolean changed = false;
            for (int i = 0; i < scItems.size(); i++) {
                String[] rec = scItems.get(i);
                String t = rec[0];
                String u = rec[1];
                if (u.isEmpty()) continue;
                boolean exists = false;
                for (BrowserStorage.ShortcutItem ex : merged) {
                    if (ex.url.equals(u)) {
                        exists = true;
                        break;
                    }
                }
                if (!exists && merged.size() < 7) {
                    merged.add(new BrowserStorage.ShortcutItem(t, u));
                    changed = true;
                }
            }
            if (changed) {
                storage.saveShortcuts(merged);
            }
        }
        return imported;
    }

    /**
     * Generates RFC 6265bis-compliant Set-Cookie deletion headers for Google auth cookies:
     * - {@code __Host-*} cookies MUST NOT specify {@code Domain=} and MUST include {@code Path=/; Secure}.
     * - {@code __Secure-*} and standard Google cookies include {@code Secure; HttpOnly} across host + parent domains.
     */
    public static List<String> buildCookieClearHeaders(String cookieName, String originUrl) {
        List<String> out = new ArrayList<String>();
        if (cookieName == null) {
            return out;
        }
        String name = cookieName.trim();
        if (name.isEmpty()) {
            return out;
        }
        String base = name + "=; Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:01 GMT; Path=/";
        out.add(base + "; Secure");
        out.add(base + "; Secure; HttpOnly");
        out.add(base + "; Secure; HttpOnly; SameSite=None");
        if (name.startsWith("__Host-")) {
            return out;
        }
        out.add(base);
        String lowerOrigin = originUrl != null ? originUrl.toLowerCase(Locale.ROOT) : "";
        if (lowerOrigin.contains("youtube.com")) {
            out.add(base + "; Domain=.youtube.com; Secure");
            out.add(base + "; Domain=.youtube.com; Secure; HttpOnly");
        } else {
            out.add(base + "; Domain=.google.com; Secure");
            out.add(base + "; Domain=.google.com; Secure; HttpOnly");
            out.add(base + "; Domain=.google.com; Secure; HttpOnly; SameSite=None");
            out.add(base + "; Domain=.accounts.google.com; Secure; HttpOnly");
            out.add(base + "; Domain=.google.com.vn; Secure; HttpOnly");
        }
        return out;
    }

    public static void signOutGoogle(Context ctx) {
        if (ctx != null) {
            prefs(ctx).edit()
                    .putString(KEY_ACCOUNT_EMAIL, "")
                    .putString(KEY_CLOUD_DRIVE_URI, "")
                    .putBoolean(KEY_EXPLICIT_SIGNED_OUT, true)
                    .apply();
        }
        try {
            CookieManager cm = CookieManager.getInstance();
            String[] origins = {
                    "https://accounts.google.com",
                    "https://www.google.com",
                    "https://google.com",
                    "https://myaccount.google.com",
                    "https://myactivity.google.com",
                    "https://www.google.com.vn",
                    "https://google.com.vn",
                    "https://m.youtube.com",
                    "https://www.youtube.com",
                    "https://youtube.com"
            };
            String[] knownAuthNames = {
                    "SID", "HSID", "SSID", "APISID", "SAPISID", "LSID", "OSID", "NID",
                    "__Secure-1PSID", "__Secure-3PSID", "__Secure-1PAPISID", "__Secure-3PAPISID",
                    "__Secure-1PSIDTS", "__Secure-3PSIDTS", "__Secure-1PSIDCC", "__Secure-3PSIDCC",
                    "__Host-1PLSID", "__Host-3PLSID", "__Host-GAPS", "ACCOUNT_CHOOSER", "GAPS"
            };
            for (String origin : origins) {
                for (String known : knownAuthNames) {
                    for (String hdr : buildCookieClearHeaders(known, origin)) {
                        cm.setCookie(origin, hdr);
                    }
                }
                String raw = cm.getCookie(origin);
                if (raw != null && !raw.isEmpty()) {
                    for (String pair : raw.split(";")) {
                        int eq = pair.indexOf('=');
                        String name = (eq > 0 ? pair.substring(0, eq) : pair).trim();
                        if (!name.isEmpty()) {
                            for (String hdr : buildCookieClearHeaders(name, origin)) {
                                cm.setCookie(origin, hdr);
                            }
                        }
                    }
                }
            }
            cm.flush();
            // Guarantee 100% logout if Chromium's native cookie store kept an un-overwritable HttpOnly session cookie
            if (hasGoogleAuthCookies(readGoogleCookieHeader())) {
                cm.removeAllCookies(null);
                cm.flush();
            }
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "Google cookie clear warning", e);
        }
        try {
            WebStorage ws = WebStorage.getInstance();
            ws.deleteOrigin("https://accounts.google.com");
            ws.deleteOrigin("https://www.google.com");
            ws.deleteOrigin("https://myaccount.google.com");
            ws.deleteOrigin("https://m.youtube.com");
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "Google WebStorage clear warning", e);
        }
    }

    private static String jsonEsc(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default: sb.append(c); break;
            }
        }
        return sb.toString();
    }

    private static List<String[]> extractArrayObjects(String json, String arrayKey) {
        List<String[]> out = new ArrayList<String[]>();
        String needle = "\"" + arrayKey + "\"";
        int brk = -1;
        int from = 0;
        while (brk < 0) {
            int idx = json.indexOf(needle, from);
            if (idx < 0) return out;
            // Only accept `"key" : [` so a title/url that happens to equal the key is not mistaken for it.
            int k = idx + needle.length();
            while (k < json.length() && json.charAt(k) <= ' ') k++;
            if (k < json.length() && json.charAt(k) == ':') {
                k++;
                while (k < json.length() && json.charAt(k) <= ' ') k++;
                if (k < json.length() && json.charAt(k) == '[') {
                    brk = k;
                }
            }
            from = idx + 1;
        }
        int i = brk + 1;
        int len = json.length();
        int depth = 1;
        while (i < len && depth > 0) {
            char c = json.charAt(i);
            if (c == '"') {
                int[] pos = new int[]{i};
                readJsonStr(json, pos);
                i = pos[0];
                continue;
            }
            if (c == '[') {
                depth++;
                i++;
            } else if (c == ']') {
                depth--;
                i++;
            } else if (c == '{' && depth == 1) {
                int[] pos = new int[]{i};
                out.add(parseEntryObject(json, pos));
                i = pos[0];
            } else {
                i++;
            }
        }
        return out;
    }

    private static long parseLongOr(String s, long fallback) {
        if (s == null || s.isEmpty()) {
            return fallback;
        }
        try {
            return Long.parseLong(s.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    /** Returns {title, url, ts, kind, added} for one JSON object of a sync array. */
    private static String[] parseEntryObject(String json, int[] posRef) {
        String title = "";
        String url = "";
        String ts = "";
        String kind = "";
        String added = "";
        int i = posRef[0] + 1;
        int len = json.length();
        while (i < len) {
            char c = json.charAt(i);
            if (c == '}') {
                i++;
                break;
            }
            if (c == '"') {
                int[] kp = new int[]{i};
                String k = readJsonStr(json, kp);
                i = kp[0];
                while (i < len && (json.charAt(i) <= ' ' || json.charAt(i) == ':')) i++;
                String v;
                if (i < len && json.charAt(i) == '"') {
                    int[] vp = new int[]{i};
                    v = readJsonStr(json, vp);
                    i = vp[0];
                } else {
                    int start = i;
                    while (i < len && json.charAt(i) != ',' && json.charAt(i) != '}' && json.charAt(i) > ' ') i++;
                    v = json.substring(start, i);
                }
                if ("title".equals(k)) title = v;
                else if ("url".equals(k)) url = v;
                else if ("ts".equals(k)) ts = v;
                else if ("kind".equals(k)) kind = v;
                else if ("added".equals(k)) added = v;
            } else {
                i++;
            }
        }
        posRef[0] = i;
        return new String[]{title, url, ts, kind, added};
    }

    private static String readJsonStr(String s, int[] posRef) {
        int i = posRef[0];
        if (i >= s.length() || s.charAt(i) != '"') return "";
        i++;
        StringBuilder sb = new StringBuilder();
        while (i < s.length()) {
            char c = s.charAt(i++);
            if (c == '"') break;
            if (c == '\\' && i < s.length()) {
                char e = s.charAt(i++);
                if (e == 'n') sb.append('\n');
                else if (e == 'r') sb.append('\r');
                else if (e == 't') sb.append('\t');
                else if (e == 'u' && i + 4 <= s.length()) {
                    try {
                        sb.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                    } catch (NumberFormatException nfe) {
                        sb.append('?');
                    }
                    i += 4;
                } else sb.append(e);
            } else {
                sb.append(c);
            }
        }
        posRef[0] = i;
        return sb.toString();
    }
}
