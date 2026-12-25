package com.velo.browser;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.webkit.WebResourceRequest;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Velo Shields runtime controller loading bundled + live + custom rulesets.
 */
public final class ShieldsEngine {

    private static final String TAG = "VeloShields";
    private static final String PREFS_STATS = "velo_shields_stats";
    private static final String KEY_TOTAL_BLOCKED = "total_blocked";
    private static final String KEY_BYTES_SAVED = "bytes_saved";
    private static final String KEY_DISABLED_SITES = "disabled_sites";
    private static final String KEY_LAST_UPDATE_MS = "last_update_ms";
    private static final String KEY_LAST_SYNCED_VCODE = "last_synced_vcode";

    /** Epoch timestamp of the pre-updated standard filter ruleset bundled in assets. */
    public static final long BUNDLED_RULES_TIMESTAMP_MS = 1796883956963L;
    private static final long AUTO_SYNC_INTERVAL_MS = 7L * 24L * 3600L * 1000L;

    private static final String ASSET_RULES = "shields_rules.txt";
    static final String ASSET_INDEX = "shields_index.bin";
    static final String BUNDLED_ASSET_INDEX_KEY = "velo-bundled-v" + ShieldsMatcher.INDEX_FORMAT;
    private static final String LIVE_RULES_FILE = "filters_live.txt";
    private static final String LEGACY_LIVE_RULES_FILE = "adguard_shields_live.txt";
    private static final String CUSTOM_RULES_FILE = "custom_rules.txt";

    /**
     * 1.2.7: ad networks seen hijacking taps on Vietnamese video sites (new tabs, jumps to shopping pages)
     * that the public lists do not block yet.
     */
    static final String VELO_EXTRA_RULES = "! Velo extra rules\n"
            + "||xceotlsa.in^$third-party\n"
            + "||xceotlsa.in^$popup\n"
            + "/sdk/v1/engine.js$script,third-party\n"
            + "/sdk/v1/p.js$script,third-party\n"
            + "/sdk/v1/ms.js$script,third-party\n"
            + "/pop?url=$popup\n"
            + "@@||apps.admob.com^\n"
            + "@@||ads.zalo.me^$popup\n"
            + "@@||ads.lazada.vn^$popup\n"
            + "@@||ads.tiki.vn^$popup\n"
            + "@@||ads.shopee.vn^$popup\n";

    /** 1.2.7: {@code list} followed by {@link #VELO_EXTRA_RULES} (one parse, no second index copy). */
    static InputStream withVeloExtraRules(InputStream list) {
        byte[] extra = ("\n" + VELO_EXTRA_RULES).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        return new java.io.SequenceInputStream(list, new java.io.ByteArrayInputStream(extra));
    }

    /** Live-updated filter lists, (Vietnamese standard + custom lists, EasyList family, ABPVN, NoCoin). */
    public static final String[] FILTER_UPDATE_URLS = {
            "https://coccoc.com/adblock/coccoc_standard.txt",
            "https://browser.coccoc.com/js/android_abp_custom_rules_premium.txt",
            "https://easylist-downloads.adblockplus.org/easylist.txt",
            "https://easylist-downloads.adblockplus.org/abp-filters-anti-cv.txt",
            "https://easylist-downloads.adblockplus.org/antiadblockfilters.txt",
            "https://easylist-downloads.adblockplus.org/abpvn.txt",
            "https://raw.githubusercontent.com/hoshsadiq/adblock-nocoin-list/master/nocoin.txt"
    };

    private static final ShieldsMatcher MATCHER = new ShieldsMatcher();
    private static final AtomicBoolean INITIALIZED = new AtomicBoolean(false);
    private static final java.util.concurrent.CountDownLatch INIT_LATCH = new java.util.concurrent.CountDownLatch(1);
    private static final AtomicLong TOTAL_BLOCKED = new AtomicLong(0);
    private static final AtomicLong BYTES_SAVED = new AtomicLong(0);
    private static final ConcurrentHashMap<String, Integer> SITE_BLOCKED_COUNTS = new ConcurrentHashMap<String, Integer>();

    private static volatile String cachedLastCssUrl = "";
    private static volatile boolean cachedLastCookieFlag = true;
    private static volatile String cachedLastCssB64 = "";

    private static volatile Context appContext;
    private static volatile String lastActivePageUrl = "";
    private static volatile boolean incognitoProcess = false;

    private ShieldsEngine() {
    }

    public static void setIncognitoProcess(boolean incognito) {
        incognitoProcess = incognito;
    }

    public static void init(Context ctx) {
        if (ctx == null) {
            return;
        }
        appContext = ctx.getApplicationContext();
        if (!INITIALIZED.compareAndSet(false, true)) {
            return;
        }
        SharedPreferences sp = statsPrefs(appContext);
        TOTAL_BLOCKED.set(sp.getLong(KEY_TOTAL_BLOCKED, 0L));
        BYTES_SAVED.set(sp.getLong(KEY_BYTES_SAVED, 0L));
        Set<String> disabled = sp.getStringSet(KEY_DISABLED_SITES, null);
        if (disabled != null) {
            MATCHER.setDisabledSites(disabled);
        }
        Thread loader = VeloExecutors.newThread("VeloShieldsInit", new Runnable() {
            @Override
            public void run() {
                // the first page waits for these rules: load them at normal priority
                VeloExecutors.setPriority(android.os.Process.THREAD_PRIORITY_DEFAULT);
                try {
                    reloadRulesSync(appContext, new Runnable() {
                        @Override
                        public void run() {
                            // an older saved index is serving: pages stop waiting, the fresh parse
                            // continues in the background and replaces it
                            INIT_LATCH.countDown();
                            VeloExecutors.setPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
                        }
                    });
                } finally {
                    INIT_LATCH.countDown();
                }
                // after an update the list download + re-parse used to compete with the first pages
                // (YouTube felt frozen); give them time to load first
                try {
                    Thread.sleep(AUTO_SYNC_DELAY_MS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
                autoSyncOnInstallIfNeeded(appContext);
            }
        });
        loader.setDaemon(true);
        loader.start();
    }

    /** How long a network request may wait for the filter list on a cold start (WebView I/O thread only). */
    static final long REQUEST_WAIT_FOR_RULES_MS = 4_000L;
    /** Delay before the post-update filter list download (first pages load undisturbed). */
    static final long AUTO_SYNC_DELAY_MS = 90_000L;

    private static void ensureInitialized() {
        boolean onMain = android.os.Looper.myLooper() == android.os.Looper.getMainLooper();
        // UI thread never blocks (ANR risk); WebView network threads wait so the first page after
        // launch is filtered too, instead of slipping through while ~90k rules are still loading.
        ensureInitialized(onMain ? 0L : REQUEST_WAIT_FOR_RULES_MS);
    }

    private static void ensureInitialized(long waitMs) {
        if (!INITIALIZED.get() && appContext != null) {
            init(appContext);
        }
        if (waitMs > 0L && INIT_LATCH.getCount() > 0L) {
            try {
                INIT_LATCH.await(waitMs, java.util.concurrent.TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * Builds up to 1.0.7 stored the live and custom rule files under older, prefixed names
     * ("<prefix>_shields_live.txt", "<prefix>_custom_rules.txt"). Move them to the current names once
     * so user-added rules survive the update.
     */
    static void migrateLegacyRuleFiles(File dir) {
        File[] files = dir == null ? null : dir.listFiles();
        if (files == null) {
            return;
        }
        for (File f : files) {
            String target = legacyRuleFileTarget(f.getName());
            if (target == null) {
                continue;
            }
            File dst = new File(dir, target);
            if (!dst.exists() && !f.renameTo(dst)) {
                VeloLog.w(TAG, "Could not migrate rule file " + f.getName(), null);
            }
        }
    }

    /** Current file name for a legacy rule file name, or null when the name is not a legacy one. */
    static String legacyRuleFileTarget(String name) {
        if (name == null || name.equals(LEGACY_LIVE_RULES_FILE)) {
            return null;
        }
        if (name.endsWith("_shields_live.txt")) {
            return LIVE_RULES_FILE;
        }
        if (name.endsWith("_" + CUSTOM_RULES_FILE)) {
            return CUSTOM_RULES_FILE;
        }
        return null;
    }

    /** Drops small per-page caches (memory pressure). The rules themselves stay loaded. */
    public static void trimMemory() {
        cachedLastCssUrl = "";
        cachedLastCssB64 = "";
    }

    public static boolean areRulesLoaded() {
        return INIT_LATCH.getCount() == 0L;
    }

    /** Duration of the last full rule parse (ms), shown in the ad-block screen for on-device measuring. */
    private static volatile long lastLoadMs = -1L;

    public static long getLastLoadMs() {
        return lastLoadMs;
    }

    /** Binary copy of the parsed rules (see ShieldsMatcher#writeIndex). */
    static final String INDEX_CACHE_FILE = "shields_index.bin";
    private static volatile boolean lastLoadFromCache = false;
    private static volatile String lastLoadSource = "none";

    public static String getLastLoadSource() {
        return lastLoadSource;
    }

    /** Human-readable startup suffix for {@link VeloStartupStats#shieldsPart()}. */
    public static String formatStartupSummary(long loadMs, String source) {
        if (loadMs < 0L) {
            return "";
        }
        String mode;
        if ("prebuilt-asset".equals(source)) {
            mode = "d\u1ef1ng s\u1eb5n";
        } else if ("saved-index".equals(source)) {
            mode = "l\u01b0u s\u1eb5n";
        } else {
            mode = "ph\u00e2n t\u00edch";
        }
        return " \u00B7 b\u1ed9 l\u1ecdc QC " + loadMs + " ms (" + mode + ")";
    }

    /**
     * Build-time generator writing {@code assets/shields_index.bin} from {@code shields_rules.txt}
     * plus {@link #VELO_EXTRA_RULES} so cold starts skip parsing ~100k text lines on device.
     */
    static int buildBundledIndex(File rulesFile, File outFile) throws IOException {
        ShieldsMatcher m = new ShieldsMatcher();
        try (InputStream in = withVeloExtraRules(new FileInputStream(rulesFile))) {
            m.loadRulesFromStream(in, true);
        }
        File parent = outFile.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs() && !parent.isDirectory()) {
            throw new IOException("Could not create directory: " + parent);
        }
        try (FileOutputStream out = new FileOutputStream(outFile)) {
            m.writeIndex(out, BUNDLED_ASSET_INDEX_KEY);
        }
        return m.getRuleCount();
    }

    static boolean loadBundledIndexInto(ShieldsMatcher target, InputStream bundledIndexIn,
                                        InputStream customRulesOrNull) throws IOException {
        if (target == null || bundledIndexIn == null) {
            return false;
        }
        if (!target.readIndex(bundledIndexIn, BUNDLED_ASSET_INDEX_KEY)) {
            return false;
        }
        if (customRulesOrNull != null) {
            target.loadRulesFromStream(customRulesOrNull, false);
        }
        return true;
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 3 && "--build-bundled-index".equals(args[0])) {
            File src = new File(args[1]);
            File dst = new File(args[2]);
            long t0 = System.currentTimeMillis();
            int count = buildBundledIndex(src, dst);
            long ms = System.currentTimeMillis() - t0;
            System.out.println("Built prebuilt Shields index: " + count + " rules -> "
                    + dst.getPath() + " (" + (dst.length() / 1024) + " KB in " + ms + " ms)");
            return;
        }
        throw new IllegalArgumentException("Usage: ShieldsEngine --build-bundled-index <shields_rules.txt> <shields_index.bin>");
    }

    /**
     * Identifies the rule sources an index was built from: app build (bundled asset), the downloaded
     * list and the user's custom rules. Any change makes the saved index stale.
     */
    static long liveExtraStamp() {
        return (long) VELO_EXTRA_RULES.hashCode() & 0xFFFFFFFFL;
    }

    static String indexSourceKey(Context ctx, File liveOrNull, File custom) {
        long appStamp = 0L;
        if (liveOrNull != null) {
            // Live downloaded lists do not depend on the APK install timestamp, only on VELO_EXTRA_RULES.
            appStamp = liveExtraStamp();
        } else {
            try {
                android.content.pm.PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
                appStamp = pi.lastUpdateTime ^ ((long) pi.versionCode << 40);
            } catch (Throwable skipped) {
                // keep 0: the other parts still change with the files
            }
        }
        return buildIndexSourceKey(appStamp, liveOrNull != null, liveOrNull != null ? liveOrNull.length() : 0L,
                liveOrNull != null ? liveOrNull.lastModified() : 0L,
                custom != null && custom.isFile() ? custom.length() : 0L,
                custom != null && custom.isFile() ? custom.lastModified() : 0L);
    }

    static String buildIndexSourceKey(long appStamp, boolean live, long liveLen, long liveMod, long custLen, long custMod) {
        return "f" + ShieldsMatcher.INDEX_FORMAT + "|a" + appStamp + "|" + (live ? "l" + liveLen + ":" + liveMod : "asset")
                + "|c" + custLen + ":" + custMod;
    }

    private static synchronized void saveIndexCache(File target, String key) {
        File tmp = new File(target.getAbsolutePath() + ".tmp");
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(tmp)) {
            MATCHER.writeIndex(out, key);
        } catch (IOException | RuntimeException e) {
            VeloLog.w(TAG, "Could not save the rule index", e);
            // noinspection ResultOfMethodCallIgnored
            tmp.delete();
            return;
        }
        if (!tmp.renameTo(target)) {
            // noinspection ResultOfMethodCallIgnored
            tmp.delete();
        }
    }

    public static void reloadRulesSync(Context ctx) {
        reloadRulesSync(ctx, null);
    }

    /**
     * Loads the rules. When the saved index no longer matches its sources (app update, new list) and
     * {@code onStaleServing} is given, that older index is loaded first and {@code onStaleServing} runs,
     * so requests are filtered at once while the full parse below replaces it.
     */
    static synchronized void reloadRulesSync(Context ctx, Runnable onStaleServing) {
        if (ctx == null) {
            return;
        }
        long t0 = System.currentTimeMillis();
        try {
            // Drop the retired AdGuard live ruleset once so the bundled ruleset takes over.
            File legacyLive = new File(ctx.getFilesDir(), LEGACY_LIVE_RULES_FILE);
            if (legacyLive.isFile()) {
                // noinspection ResultOfMethodCallIgnored
                legacyLive.delete();
            }
            migrateLegacyRuleFiles(ctx.getFilesDir());
            File liveFile = new File(ctx.getFilesDir(), LIVE_RULES_FILE);
            boolean useLive = liveFile.isFile() && liveFile.length() > 100_000L;
            File customFile = new File(ctx.getFilesDir(), CUSTOM_RULES_FILE);
            boolean hasCustom = customFile.isFile() && customFile.length() > 0;
            final String key = indexSourceKey(ctx, useLive ? liveFile : null, customFile);
            final File indexFile = new File(ctx.getFilesDir(), INDEX_CACHE_FILE);
            boolean fromCache = false;
            String sourceLabel = "parsed-text";
            if (indexFile.isFile()) {
                try (InputStream idxIn = new FileInputStream(indexFile)) {
                    fromCache = MATCHER.readIndex(idxIn, key);
                    if (fromCache) {
                        sourceLabel = "saved-index";
                    }
                } catch (IOException e) {
                    fromCache = false;
                }
            }
            if (!fromCache && !useLive) {
                try (InputStream assetIdxIn = ctx.getAssets().open(ASSET_INDEX);
                     InputStream custIn = hasCustom ? new FileInputStream(customFile) : null) {
                    fromCache = loadBundledIndexInto(MATCHER, assetIdxIn, custIn);
                    if (fromCache) {
                        sourceLabel = "prebuilt-asset";
                        if (hasCustom) {
                            VeloExecutors.idle(new Runnable() {
                                @Override
                                public void run() {
                                    saveIndexCache(indexFile, key);
                                }
                            });
                        } else if (indexFile.isFile()) {
                            // Reclaim stale pre-1.3.0 files/shields_index.bin now served directly from APK assets.
                            VeloExecutors.idle(new Runnable() {
                                @Override
                                public void run() {
                                    // noinspection ResultOfMethodCallIgnored
                                    indexFile.delete();
                                }
                            });
                        }
                    }
                } catch (IOException e) {
                    fromCache = false;
                }
            }
            if (!fromCache && onStaleServing != null && indexFile.isFile() && MATCHER.getRuleCount() == 0) {
                boolean stale = false;
                try (InputStream idxIn = new FileInputStream(indexFile)) {
                    stale = MATCHER.readIndex(idxIn, null);
                } catch (IOException e) {
                    stale = false;
                }
                if (stale) {
                    VeloLog.i(TAG, "Serving the previous rule index while the rules are re-parsed");
                    onStaleServing.run();
                }
            }
            if (!fromCache) {
                // 1.2.7: Velo's own rules follow whichever list is serving (the live lists replace the
                // bundled one, so rules added only to the asset would vanish after the first update)
                if (useLive) {
                    try (InputStream liveIn = withVeloExtraRules(new FileInputStream(liveFile))) {
                        MATCHER.loadRulesFromStream(liveIn, true);
                    }
                } else {
                    try (InputStream assetIn = withVeloExtraRules(ctx.getAssets().open(ASSET_RULES))) {
                        MATCHER.loadRulesFromStream(assetIn, true);
                    }
                }
                if (customFile.isFile() && customFile.length() > 0) {
                    try (InputStream custIn = new FileInputStream(customFile)) {
                        MATCHER.loadRulesFromStream(custIn, false);
                    }
                }
                VeloExecutors.idle(new Runnable() {
                    @Override
                    public void run() {
                        saveIndexCache(indexFile, key);
                    }
                });
            }
            lastLoadFromCache = fromCache;
            lastLoadSource = sourceLabel;
            lastLoadMs = System.currentTimeMillis() - t0;
            VeloLog.i(TAG, "Loaded " + MATCHER.getRuleCount() + " filter rules in " + lastLoadMs + "ms"
                    + " (" + sourceLabel + ")");
            cachedLastCssUrl = "";
            cachedLastCssB64 = "";
        } catch (IOException e) {
            VeloLog.e(TAG, "Error loading Shields rules", e);
        }
    }

    public static ShieldsMatcher.DiagnosticReport runDiagnostic() {
        ensureInitialized();
        return MATCHER.runSelfDiagnostic();
    }

    public static boolean shouldBlockRequest(WebResourceRequest req, String pageUrl) {
        if (req == null) {
            return false;
        }
        Uri uri = req.getUrl();
        if (uri == null) {
            return false;
        }
        String reqUrl = uri.toString();
        boolean isMainFrame = req.isForMainFrame();
        String effectivePage = pageUrl;
        if (isMainFrame) {
            effectivePage = reqUrl;
            if (!incognitoProcess && (reqUrl.startsWith("http://") || reqUrl.startsWith("https://"))) {
                lastActivePageUrl = reqUrl;
            }
        }
        String secFetchDest = null;
        String accept = null;
        java.util.Map<String, String> hdrs = req.getRequestHeaders();
        if (hdrs != null) {
            for (java.util.Map.Entry<String, String> e : hdrs.entrySet()) {
                String k = e.getKey();
                if ("Sec-Fetch-Dest".equalsIgnoreCase(k)) {
                    secFetchDest = e.getValue();
                } else if ("Accept".equalsIgnoreCase(k)) {
                    accept = e.getValue();
                } else if ("Referer".equalsIgnoreCase(k)
                        && (effectivePage == null || effectivePage.isEmpty() || effectivePage.startsWith("velo://"))) {
                    effectivePage = e.getValue();
                }
            }
        }
        int resType = ShieldsMatcher.inferResourceType(reqUrl, isMainFrame, secFetchDest, accept);
        return evaluateBlock(reqUrl, effectivePage, isMainFrame, false, resType);
    }

    public static boolean shouldBlockPopup(String url, String pageUrl) {
        return evaluateBlock(url, pageUrl, false, true, ShieldsMatcher.TYPE_DOCUMENT);
    }

    public static void recordExternalBlock(String pageUrl) {
        recordBlocked(pageUrl);
    }

    private static boolean evaluateBlock(String url, String pageUrl, boolean isMainFrame,
                                         boolean isPopup, int resourceType) {
        Context ctx = appContext;
        if (ctx != null && !VeloConfig.isShieldsEnabled(ctx)) {
            return false;
        }
        ensureInitialized();
        boolean aggressive = ctx == null || VeloConfig.isShieldsAggressive(ctx);
        boolean blocked = isPopup
                ? MATCHER.shouldBlockPopup(url, pageUrl, aggressive)
                : MATCHER.shouldBlock(url, pageUrl, isMainFrame, aggressive, resourceType);
        // 1.2.1: popup checks are only a verdict: the caller records the block when it really refuses the
        // window / jump (it did so already, which counted every blocked popup twice, and also counted
        // ad-looking popups that were then allowed after a tap)
        if (blocked && !isPopup) {
            recordBlocked(pageUrl);
        }
        return blocked;
    }

    public static String getCosmeticCssBase64(String pageUrl) {
        Context ctx = appContext;
        if (ctx != null && !VeloConfig.isShieldsEnabled(ctx)) {
            return "";
        }
        ensureInitialized();
        boolean cookieBlock = ctx == null || VeloConfig.isCookieBlockEnabled(ctx);
        String host = ShieldsMatcher.extractHost(pageUrl);
        if (host.isEmpty()) {
            return "";
        }
        if (host.equals(cachedLastCssUrl) && cookieBlock == cachedLastCookieFlag) {
            return cachedLastCssB64;
        }
        String css = MATCHER.buildCosmeticCss(pageUrl, cookieBlock);
        String b64 = css.isEmpty() ? ""
                : android.util.Base64.encodeToString(css.getBytes(StandardCharsets.UTF_8), android.util.Base64.NO_WRAP);
        cachedLastCssUrl = host;
        cachedLastCookieFlag = cookieBlock;
        cachedLastCssB64 = b64;
        return b64;
    }

    private static final byte[] TRANSPARENT_GIF_1X1 = {
            0x47, 0x49, 0x46, 0x38, 0x39, 0x61, 0x01, 0x00, 0x01, 0x00, (byte) 0x80, 0x00, 0x00,
            0x00, 0x00, 0x00, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, 0x21, (byte) 0xF9, 0x04,
            0x01, 0x00, 0x00, 0x00, 0x00, 0x2C, 0x00, 0x00, 0x00, 0x00, 0x01, 0x00, 0x01, 0x00,
            0x00, 0x02, 0x02, 0x44, 0x01, 0x00, 0x3B
    };

    /** 1.3.7: a refused page says so; an empty answer looked like a broken, all-white site. */
    static final String BLOCKED_PAGE = "<!doctype html><html lang=\"vi\"><head><meta charset=\"utf-8\">"
            + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
            + "<meta name=\"color-scheme\" content=\"light dark\"><title>Đã chặn</title></head>"
            + "<body style=\"font:16px/1.5 sans-serif;margin:20vh 24px 0;text-align:center\">"
            + "<h2>Lá chắn đã chặn trang này</h2><p>Địa chỉ này nằm trong danh sách quảng cáo và theo dõi. "
            + "Nếu bạn cần mở, hãy tắt Lá chắn cho trang này rồi tải lại.</p></body></html>";

    public static android.webkit.WebResourceResponse createBlockedResponse(WebResourceRequest req) {
        if (req != null && req.isForMainFrame()) {
            return new android.webkit.WebResourceResponse("text/html", "UTF-8",
                    new java.io.ByteArrayInputStream(BLOCKED_PAGE.getBytes(StandardCharsets.UTF_8)));
        }
        String path = "";
        String accept = "";
        if (req != null) {
            if (req.getUrl() != null && req.getUrl().getPath() != null) {
                path = req.getUrl().getPath().toLowerCase(java.util.Locale.ROOT);
            }
            java.util.Map<String, String> hdrs = req.getRequestHeaders();
            if (hdrs != null && hdrs.get("Accept") != null) {
                accept = hdrs.get("Accept").toLowerCase(java.util.Locale.ROOT);
            }
        }
        java.util.Map<String, String> respHeaders = new java.util.HashMap<String, String>(4);
        respHeaders.put("Access-Control-Allow-Origin", "*");
        respHeaders.put("Cache-Control", "no-store");
        if (accept.startsWith("image/") || path.endsWith(".gif") || path.endsWith(".png")
                || path.endsWith(".jpg") || path.endsWith(".jpeg") || path.endsWith(".webp")
                || path.endsWith(".ico")) {
            return new android.webkit.WebResourceResponse("image/gif", null, 200, "OK",
                    respHeaders, new java.io.ByteArrayInputStream(TRANSPARENT_GIF_1X1));
        }
        if (path.endsWith(".js") || accept.contains("javascript")) {
            return new android.webkit.WebResourceResponse("application/javascript", "UTF-8", 200, "OK",
                    respHeaders, new java.io.ByteArrayInputStream(new byte[0]));
        }
        return new android.webkit.WebResourceResponse("text/plain", "UTF-8", 200, "OK",
                respHeaders, new java.io.ByteArrayInputStream(new byte[0]));
    }

    private static void recordBlocked(String pageUrl) {
        long total = TOTAL_BLOCKED.incrementAndGet();
        long saved = BYTES_SAVED.addAndGet(14_500L);
        String host = ShieldsMatcher.extractHost(pageUrl);
        if (!host.isEmpty()) {
            String base = ShieldsMatcher.registrableDomain(host);
            // 1.1.7: requests are checked on several WebView threads at once: count atomically (get+put lost hits)
            while (true) {
                Integer prev = SITE_BLOCKED_COUNTS.putIfAbsent(base, Integer.valueOf(1));
                if (prev == null || SITE_BLOCKED_COUNTS.replace(base, prev, Integer.valueOf(prev.intValue() + 1))) {
                    break;
                }
            }
        }
        Context ctx = appContext;
        if (!incognitoProcess && ctx != null && (total % 10L == 0L || total <= 5L)) {
            statsPrefs(ctx).edit()
                    .putLong(KEY_TOTAL_BLOCKED, total)
                    .putLong(KEY_BYTES_SAVED, saved)
                    .apply();
        }
    }

    public static long getTotalBlockedCount() {
        return TOTAL_BLOCKED.get();
    }

    public static long getBytesSaved() {
        return BYTES_SAVED.get();
    }

    public static int getLoadedRuleCount() {
        return MATCHER.getRuleCount();
    }

    public static String getLastActiveDomain() {
        String host = ShieldsMatcher.extractHost(lastActivePageUrl);
        return host.isEmpty() ? "" : ShieldsMatcher.registrableDomain(host);
    }

    public static void setLastActivePageUrl(String url) {
        if (!incognitoProcess && url != null && (url.startsWith("http://") || url.startsWith("https://"))) {
            lastActivePageUrl = url;
        }
    }

    public static int getSiteBlockedCount(String domainOrUrl) {
        if (domainOrUrl == null || domainOrUrl.isEmpty()) {
            return 0;
        }
        String host = ShieldsMatcher.extractHost(domainOrUrl);
        if (host.isEmpty()) {
            return 0;
        }
        Integer c = SITE_BLOCKED_COUNTS.get(ShieldsMatcher.registrableDomain(host));
        return c != null ? c.intValue() : 0;
    }

    public static boolean isSiteShieldsEnabled(String domainOrUrl) {
        return MATCHER.isSiteShieldsEnabled(domainOrUrl);
    }

    public static void setSiteShieldsEnabled(Context ctx, String domainOrUrl, boolean enabled) {
        setSiteShieldsEnabled(ctx, domainOrUrl, enabled, incognitoProcess);
    }

    public static void setSiteShieldsEnabled(Context ctx, String domainOrUrl, boolean enabled, boolean incognito) {
        MATCHER.setSiteShieldsEnabled(domainOrUrl, enabled);
        cachedLastCssUrl = "";
        cachedLastCssB64 = "";
        if (!incognito && !incognitoProcess && ctx != null) {
            statsPrefs(ctx).edit()
                    .putStringSet(KEY_DISABLED_SITES, new HashSet<String>(MATCHER.getDisabledSitesSnapshot()))
                    .apply();
        }
    }

    public static Set<String> getDisabledSites() {
        return MATCHER.getDisabledSitesSnapshot();
    }

    public static String readCustomRules(Context ctx) {
        if (ctx == null) {
            return "";
        }
        File f = new File(ctx.getFilesDir(), CUSTOM_RULES_FILE);
        if (!f.isFile()) {
            return "";
        }
        try (FileInputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[2048];
            int r;
            while ((r = in.read(buf)) != -1) {
                baos.write(buf, 0, r);
            }
            return new String(baos.toByteArray(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            VeloLog.w(TAG, "Failed reading custom rules", e);
            return "";
        }
    }

    public static void saveCustomRules(Context ctx, String rules) {
        if (ctx == null) {
            return;
        }
        File f = new File(ctx.getFilesDir(), CUSTOM_RULES_FILE);
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write((rules != null ? rules : "").getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            VeloLog.w(TAG, "Failed saving custom rules", e);
        }
        reloadRulesSync(ctx);
    }

    public static long getLastUpdateTimeMs(Context ctx) {
        long saved = ctx != null ? statsPrefs(ctx).getLong(KEY_LAST_UPDATE_MS, 0L) : 0L;
        return Math.max(BUNDLED_RULES_TIMESTAMP_MS, saved);
    }

    public static boolean shouldAutoSyncOnInstall(int currentVersionCode, int lastSyncedVersionCode,
                                                  long lastSyncMs, long nowMs) {
        if (currentVersionCode > lastSyncedVersionCode) {
            return true;
        }
        return lastSyncMs <= 0L || (nowMs - lastSyncMs) >= AUTO_SYNC_INTERVAL_MS;
    }

    @SuppressWarnings("deprecation")
    private static boolean isNetworkConnected(Context ctx) {
        try {
            android.net.ConnectivityManager cm =
                    (android.net.ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) {
                return false;
            }
            android.net.NetworkInfo ni = cm.getActiveNetworkInfo();
            return ni != null && ni.isConnected();
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "Network state check skipped", e);
            return false;
        }
    }

    private static void autoSyncOnInstallIfNeeded(Context ctx) {
        if (ctx == null || incognitoProcess || !VeloConfig.isShieldsEnabled(ctx)) {
            return;
        }
        int curVCode = 10008;
        try {
            curVCode = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0).versionCode;
        } catch (RuntimeException | android.content.pm.PackageManager.NameNotFoundException e) {
            VeloLog.w(TAG, "VersionCode lookup fallback", e);
        }
        SharedPreferences sp = statsPrefs(ctx);
        int lastSyncedVCode = sp.getInt(KEY_LAST_SYNCED_VCODE, 0);
        long savedMs = sp.getLong(KEY_LAST_UPDATE_MS, 0L);
        long nowMs = System.currentTimeMillis();
        if (!shouldAutoSyncOnInstall(curVCode, lastSyncedVCode, savedMs, nowMs) || !isNetworkConnected(ctx)) {
            return;
        }
        try {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "Background thread priority skipped", e);
        }
        if (updateListsOnlineSync(ctx) > 0) {
            sp.edit().putInt(KEY_LAST_SYNCED_VCODE, curVCode).apply();
        }
    }

    public static int updateListsOnlineSync(Context ctx) {
        if (ctx == null) {
            return -1;
        }
        StringBuilder combined = new StringBuilder(262144);
        int fetchedSources = 0;
        for (String urlStr : FILTER_UPDATE_URLS) {
            HttpURLConnection conn = null;
            try {
                conn = (HttpURLConnection) new URL(urlStr).openConnection();
                conn.setConnectTimeout(7000);
                conn.setReadTimeout(10000);
                conn.setRequestProperty("User-Agent", "Velo/1.0.8 Android");
                if (conn.getResponseCode() == 200) {
                    try (InputStream in = new BufferedInputStream(conn.getInputStream(), 16384)) {
                        ByteArrayOutputStream baos = new ByteArrayOutputStream();
                        byte[] buf = new byte[4096];
                        int r;
                        while ((r = in.read(buf)) != -1 && baos.size() < 3_500_000) {
                            baos.write(buf, 0, r);
                        }
                        combined.append(new String(baos.toByteArray(), StandardCharsets.UTF_8)).append('\n');
                        fetchedSources++;
                    }
                }
            } catch (IOException e) {
                VeloLog.w(TAG, "Failed updating list: " + urlStr, e);
            } finally {
                if (conn != null) {
                    conn.disconnect();
                }
            }
        }
        if (fetchedSources == 0) {
            return -1;
        }
        File liveFile = new File(ctx.getFilesDir(), LIVE_RULES_FILE);
        try (FileOutputStream out = new FileOutputStream(liveFile)) {
            out.write(combined.toString().getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            VeloLog.w(TAG, "Failed writing live rules file", e);
            return -1;
        }
        statsPrefs(ctx).edit().putLong(KEY_LAST_UPDATE_MS, System.currentTimeMillis()).apply();
        reloadRulesSync(ctx);
        return MATCHER.getRuleCount();
    }

    private static SharedPreferences statsPrefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS_STATS, Context.MODE_PRIVATE);
    }
}
