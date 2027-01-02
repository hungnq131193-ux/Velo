package com.velo.browser;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.PorterDuff;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.provider.Settings;
import android.text.TextUtils;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.ZipFile;

/**
 * Pure-Java GitHub Releases OTA updater for {@code hungnq131193-ux/Velo}.
 * No service and no polling loop (a check twice a day by {@link VeloUpdateJob}), depth-aware JSON parser, strict HTTPS GitHub
 * origin validation, ZIP/APK structure verification, and seamless Android 8+ install permission resume.
 */
public final class VeloUpdateManager {

    private static final String TAG = "VeloOta";
    public static final String GITHUB_LATEST_RELEASE_API =
            "https://api.github.com/repos/hungnq131193-ux/Velo/releases/latest";

    private static final String TRUSTED_PREFIX_REPO = "https://github.com/hungnq131193-ux/Velo/";
    private static final String TRUSTED_PREFIX_OBJECTS = "https://objects.githubusercontent.com/";
    private static final String TRUSTED_PREFIX_RELEASE_ASSETS = "https://release-assets.githubusercontent.com/";

    public static final class ReleaseInfo {
        public final String version;
        public final String tagName;
        public final String releaseNotes;
        public final String htmlUrl;
        public final String apkName;
        public final String downloadUrl;
        public final long apkSizeBytes;
        public final boolean hasUpdate;
        /** (1.1.6) Lower-case hex SHA-256 GitHub publishes for the APK ("digest"), or "" if none. */
        public String sha256 = "";

        public ReleaseInfo(String version, String tagName, String releaseNotes, String htmlUrl,
                           String apkName, String downloadUrl, long apkSizeBytes, boolean hasUpdate) {
            this.version = version != null ? version : "";
            this.tagName = tagName != null ? tagName : "";
            this.releaseNotes = releaseNotes != null ? releaseNotes : "";
            this.htmlUrl = htmlUrl != null ? htmlUrl : "";
            this.apkName = apkName != null ? apkName : "";
            this.downloadUrl = downloadUrl;
            this.apkSizeBytes = apkSizeBytes;
            this.hasUpdate = hasUpdate;
        }
    }

    private static volatile File pendingInstallApk = null;

    private VeloUpdateManager() {
    }

    public static String normalizeVersion(String raw) {
        if (raw == null) {
            return "0.0.0";
        }
        String s = raw.trim();
        if (s.startsWith("v") || s.startsWith("V")) {
            s = s.substring(1).trim();
        }
        int dash = s.indexOf('-');
        if (dash > 0) {
            s = s.substring(0, dash);
        }
        int plus = s.indexOf('+');
        if (plus > 0) {
            s = s.substring(0, plus);
        }
        return s.isEmpty() ? "0.0.0" : s;
    }

    public static int compareVersions(String currentVer, String candidateTag) {
        String[] a = normalizeVersion(currentVer).split("\\.");
        String[] b = normalizeVersion(candidateTag).split("\\.");
        int max = Math.max(a.length, b.length);
        for (int i = 0; i < max; i++) {
            int va = i < a.length ? parseIntSafe(a[i]) : 0;
            int vb = i < b.length ? parseIntSafe(b[i]) : 0;
            if (va != vb) {
                return va < vb ? -1 : 1;
            }
        }
        return 0;
    }

    private static int parseIntSafe(String part) {
        if (part == null || part.isEmpty()) {
            return 0;
        }
        int end = 0;
        while (end < part.length() && Character.isDigit(part.charAt(end))) {
            end++;
        }
        if (end == 0) {
            return 0;
        }
        try {
            return Integer.parseInt(part.substring(0, end));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    public static boolean isTrustedGithubDownloadUrl(String url) {
        if (url == null) {
            return false;
        }
        String trimmed = url.trim();
        return trimmed.startsWith(TRUSTED_PREFIX_REPO)
                || trimmed.startsWith(TRUSTED_PREFIX_OBJECTS)
                || trimmed.startsWith(TRUSTED_PREFIX_RELEASE_ASSETS);
    }

    public static boolean isValidDownloadedApkFile(File file, long expectedSizeBytes) {
        if (file == null || !file.isFile() || file.length() < 32L) {
            return false;
        }
        if (expectedSizeBytes > 0L && file.length() != expectedSizeBytes) {
            return false;
        }
        try (ZipFile zf = new ZipFile(file)) {
            return zf.getEntry("AndroidManifest.xml") != null
                    && zf.getEntry("classes.dex") != null;
        } catch (IOException | RuntimeException e) {
            VeloLog.w(TAG, "Invalid downloaded APK archive", e);
            return false;
        }
    }

    /**
     * Depth-aware pure-Java GitHub Releases JSON parser (works identically on JVM tests & Android API 24-36).
     */
    public static ReleaseInfo parseLatestReleaseJson(String json, String currentVersion) {
        if (json == null || json.isEmpty()) {
            return null;
        }
        String tagName = "";
        String body = "";
        String htmlUrl = "";
        boolean draft = false;
        boolean prerelease = false;

        String chosenApkName = "";
        String chosenApkUrl = null;
        long chosenApkSize = -1L;
        String chosenApkDigest = "";

        String curAssetName = "";
        String curAssetUrl = "";
        long curAssetSize = -1L;
        String curAssetDigest = "";

        int len = json.length();
        int i = 0;
        int objDepth = 0;
        int arrDepth = 0;
        boolean inAssetsArray = false;
        int assetsArrBaseObjDepth = -1;

        while (i < len) {
            char c = json.charAt(i);
            if (c <= ' ' || c == ',') {
                i++;
                continue;
            }
            if (c == '{') {
                objDepth++;
                if (inAssetsArray && objDepth == assetsArrBaseObjDepth + 1) {
                    curAssetName = "";
                    curAssetUrl = "";
                    curAssetSize = -1L;
                    curAssetDigest = "";
                }
                i++;
                continue;
            }
            if (c == '}') {
                if (inAssetsArray && objDepth == assetsArrBaseObjDepth + 1) {
                    if (curAssetName.toLowerCase(Locale.ROOT).endsWith(".apk")
                            && isTrustedGithubDownloadUrl(curAssetUrl)) {
                        chosenApkName = curAssetName;
                        chosenApkUrl = curAssetUrl;
                        chosenApkSize = curAssetSize;
                        chosenApkDigest = curAssetDigest;
                    }
                }
                objDepth = Math.max(0, objDepth - 1);
                i++;
                continue;
            }
            if (c == '[') {
                arrDepth++;
                i++;
                continue;
            }
            if (c == ']') {
                if (inAssetsArray && arrDepth == 1) {
                    inAssetsArray = false;
                    assetsArrBaseObjDepth = -1;
                }
                arrDepth = Math.max(0, arrDepth - 1);
                i++;
                continue;
            }
            if (c == '"') {
                int[] nextPos = new int[]{i};
                String token = readJsonString(json, nextPos);
                i = skipWs(json, nextPos[0]);
                if (i < len && json.charAt(i) == ':') {
                    i = skipWs(json, i + 1);
                    if (objDepth == 1 && arrDepth == 0) {
                        if ("assets".equals(token) && i < len && json.charAt(i) == '[') {
                            inAssetsArray = true;
                            assetsArrBaseObjDepth = objDepth;
                            arrDepth++;
                            i++;
                            continue;
                        }
                        int[] vp = new int[]{i};
                        String val = readJsonScalarAsString(json, vp);
                        i = vp[0];
                        if ("tag_name".equals(token)) tagName = val;
                        else if ("body".equals(token)) body = val;
                        else if ("html_url".equals(token)) htmlUrl = val;
                        else if ("draft".equals(token)) draft = "true".equalsIgnoreCase(val);
                        else if ("prerelease".equals(token)) prerelease = "true".equalsIgnoreCase(val);
                        continue;
                    } else if (inAssetsArray && arrDepth == 1 && objDepth == assetsArrBaseObjDepth + 1) {
                        if (i < len && (json.charAt(i) == '{' || json.charAt(i) == '[')) {
                            continue;
                        }
                        int[] vp = new int[]{i};
                        String val = readJsonScalarAsString(json, vp);
                        i = vp[0];
                        if ("name".equals(token)) curAssetName = val;
                        else if ("browser_download_url".equals(token)) curAssetUrl = val;
                        else if ("digest".equals(token)) curAssetDigest = sha256FromDigest(val);
                        else if ("size".equals(token)) {
                            try {
                                curAssetSize = Long.parseLong(val);
                            } catch (NumberFormatException e) {
                                curAssetSize = -1L;
                            }
                        }
                        continue;
                    }
                }
                continue;
            }
            i++;
        }

        if (tagName.isEmpty() || draft || prerelease) {
            return null;
        }
        String normLatest = normalizeVersion(tagName);
        boolean newer = chosenApkUrl != null && compareVersions(currentVersion, normLatest) < 0;
        ReleaseInfo ri = new ReleaseInfo(normLatest, tagName, body, htmlUrl, chosenApkName,
                chosenApkUrl, chosenApkSize, newer);
        ri.sha256 = chosenApkDigest;
        return ri;
    }

    /** "sha256:ABCD…" (64 hex) → "abcd…"; anything else → "" (older releases carry no digest). */
    static String sha256FromDigest(String digest) {
        if (digest == null) {
            return "";
        }
        String d = digest.trim().toLowerCase(Locale.ROOT);
        if (!d.startsWith("sha256:")) {
            return "";
        }
        String hex = d.substring(7);
        if (hex.length() != 64) {
            return "";
        }
        for (int k = 0; k < hex.length(); k++) {
            char ch = hex.charAt(k);
            if (!((ch >= '0' && ch <= '9') || (ch >= 'a' && ch <= 'f'))) {
                return "";
            }
        }
        return hex;
    }

    /** SHA-256 of a file as lower-case hex, or "" when it cannot be read. */
    static String sha256Hex(File f) {
        try (InputStream in = new java.io.FileInputStream(f)) {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[16384];
            int r;
            while ((r = in.read(buf)) != -1) {
                md.update(buf, 0, r);
            }
            StringBuilder b = new StringBuilder(64);
            for (byte x : md.digest()) {
                b.append(Character.forDigit((x >> 4) & 0xF, 16)).append(Character.forDigit(x & 0xF, 16));
            }
            return b.toString();
        } catch (IOException | java.security.NoSuchAlgorithmException e) {
            VeloLog.w(TAG, "OTA hash failed", e);
            return "";
        }
    }

    /** No published digest: size + archive checks only (as before). Published: it must match. */
    static boolean digestMatches(String expectedHex, String actualHex) {
        return expectedHex == null || expectedHex.isEmpty() || expectedHex.equals(actualHex);
    }

    private static int skipWs(String s, int idx) {
        while (idx < s.length() && s.charAt(idx) <= ' ') {
            idx++;
        }
        return idx;
    }

    private static String readJsonScalarAsString(String json, int[] posRef) {
        int i = skipWs(json, posRef[0]);
        if (i >= json.length()) {
            posRef[0] = i;
            return "";
        }
        char c = json.charAt(i);
        if (c == '"') {
            posRef[0] = i;
            return readJsonString(json, posRef);
        }
        if (c == '{' || c == '[') {
            posRef[0] = i;
            return "";
        }
        int start = i;
        while (i < json.length()) {
            char ch = json.charAt(i);
            if (ch == ',' || ch == '}' || ch == ']' || ch <= ' ') {
                break;
            }
            i++;
        }
        posRef[0] = i;
        String raw = json.substring(start, i);
        return "null".equals(raw) ? "" : raw;
    }

    private static String readJsonString(String json, int[] posRef) {
        int i = posRef[0];
        if (i >= json.length() || json.charAt(i) != '"') {
            return "";
        }
        i++;
        StringBuilder sb = new StringBuilder();
        while (i < json.length()) {
            char c = json.charAt(i++);
            if (c == '"') {
                break;
            }
            if (c == '\\' && i < json.length()) {
                char esc = json.charAt(i++);
                switch (esc) {
                    case '"': sb.append('"'); break;
                    case '\\': sb.append('\\'); break;
                    case '/': sb.append('/'); break;
                    case 'n': sb.append('\n'); break;
                    case 'r': sb.append('\r'); break;
                    case 't': sb.append('\t'); break;
                    case 'b': sb.append('\b'); break;
                    case 'f': sb.append('\f'); break;
                    case 'u':
                        if (i + 4 <= json.length()) {
                            try {
                                sb.append((char) Integer.parseInt(json.substring(i, i + 4), 16));
                            } catch (NumberFormatException e) {
                                VeloLog.w(TAG, "Malformed unicode escape in JSON", e);
                            }
                            i += 4;
                        }
                        break;
                    default:
                        sb.append(esc);
                        break;
                }
            } else {
                sb.append(c);
            }
        }
        posRef[0] = i;
        return sb.toString();
    }

    public static String getCurrentInstalledVersion(Context ctx) {
        if (ctx != null) {
            try {
                String v = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0).versionName;
                if (!TextUtils.isEmpty(v)) {
                    return v;
                }
            } catch (PackageManager.NameNotFoundException | RuntimeException e) {
                VeloLog.w(TAG, "Version lookup fallback", e);
            }
        }
        return "1.0.7";
    }

    public static void checkForUpdatesInteractive(final Activity act) {
        if (act == null || act.isFinishing()) {
            return;
        }
        final String curVer = getCurrentInstalledVersion(act);
        Toast.makeText(act, "Đang kiểm tra bản cập nhật từ GitHub...", Toast.LENGTH_SHORT).show();
        final Handler ui = new Handler(Looper.getMainLooper());

        Thread t = VeloExecutors.newThread("VeloOtaCheck", new Runnable() {
            @Override
            public void run() {
                try {
                    Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
                } catch (RuntimeException e) {
                    VeloLog.w(TAG, "Thread priority skipped", e);
                }
                final ReleaseInfo info = fetchLatestReleaseSync(curVer);
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (act.isFinishing()) {
                            return;
                        }
                        if (info == null) {
                            Toast.makeText(act, "Không thể kết nối GitHub để kiểm tra cập nhật", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        if (!info.hasUpdate || TextUtils.isEmpty(info.downloadUrl)) {
                            Toast.makeText(act, "Bạn đang dùng phiên bản mới nhất (v" + normalizeVersion(curVer) + ")",
                                    Toast.LENGTH_SHORT).show();
                            return;
                        }
                        showUpdateAvailableDialog(act, curVer, info);
                    }
                });
            }
        });
        t.setDaemon(true);
        t.start();
    }

    private static ReleaseInfo fetchLatestReleaseSync(String currentVersion) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(GITHUB_LATEST_RELEASE_API).openConnection();
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(10000);
            conn.setRequestProperty("Accept", "application/vnd.github+json");
            conn.setRequestProperty("User-Agent", "Velo/" + normalizeVersion(currentVersion) + " Android");
            if (conn.getResponseCode() != 200) {
                return null;
            }
            try (InputStream in = new BufferedInputStream(conn.getInputStream(), 8192)) {
                ByteArrayOutputStream baos = new ByteArrayOutputStream(8192);
                byte[] buf = new byte[4096];
                int r;
                while ((r = in.read(buf)) != -1 && baos.size() < 512_000) {
                    baos.write(buf, 0, r);
                }
                String json = new String(baos.toByteArray(), StandardCharsets.UTF_8);
                return parseLatestReleaseJson(json, currentVersion);
            }
        } catch (IOException | RuntimeException e) {
            VeloLog.w(TAG, "GitHub OTA check failed", e);
            return null;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static final String OTA_PREFS = "velo_ota_prefs";
    private static final String KEY_LAST_AUTO_CHECK = "last_auto_check_ms";
    private static final String KEY_LAST_AUTO_FAIL = "last_auto_fail_ms";
    /** After a failed background check (offline, rate limit), wait this long before trying again. */
    public static final long AUTO_RETRY_AFTER_FAIL_MS = 30L * 60L * 1000L;
    private static final String KEY_SKIPPED_VERSION = "skipped_version";
    private static final String KEY_LAST_PROMPT_VERSION = "last_prompt_version";
    private static final String KEY_LAST_PROMPT_MS = "last_prompt_ms";
    /** Background check at most every 6 hours, on app start/return (no service, no polling). */
    public static final long AUTO_CHECK_INTERVAL_MS = 6L * 3600L * 1000L;
    /** "Để sau" hides the same version for a day. */
    public static final long REMIND_LATER_MS = 24L * 3600L * 1000L;
    private static final AtomicBoolean AUTO_CHECK_BUSY = new AtomicBoolean(false);

    /** Pure decision for the automatic popup, unit tested. */
    public static boolean shouldPromptAutomatically(String newVersion, String skippedVersion,
                                                    String lastPromptVersion, long lastPromptMs, long nowMs) {
        if (newVersion == null || newVersion.isEmpty()) {
            return false;
        }
        String v = normalizeVersion(newVersion);
        if (skippedVersion != null && !skippedVersion.isEmpty() && v.equals(normalizeVersion(skippedVersion))) {
            return false;
        }
        if (lastPromptVersion != null && !lastPromptVersion.isEmpty() && v.equals(normalizeVersion(lastPromptVersion))) {
            return nowMs < lastPromptMs || nowMs - lastPromptMs >= REMIND_LATER_MS;
        }
        return true;
    }

    static final String CHANNEL_UPDATES = "velo_updates";
    /** On the intent of the notification: show the update popup now. */
    static final String EXTRA_SHOW_UPDATE = "velo_show_update";
    private static final int NOTIF_UPDATE = 9139;
    private static final String KEY_NOTIFIED_VERSION = "notified_version";
    private static final String KEY_ASKED_PERMISSION = "asked_notification_permission";

    /** One notification per version, none for a skipped one; unit tested. */
    static boolean shouldNotify(String newVersion, String skippedVersion, String notifiedVersion) {
        if (newVersion == null || newVersion.isEmpty()) {
            return false;
        }
        String v = normalizeVersion(newVersion);
        return !v.equals(normalizeVersion(skippedVersion)) && !v.equals(normalizeVersion(notifiedVersion));
    }

    /** (1.3.9) From {@link VeloUpdateJob}, on a background thread: Velo is usually closed now. */
    static void checkInBackground(Context app) {
        ReleaseInfo info = fetchLatestReleaseSync(getCurrentInstalledVersion(app));
        android.content.SharedPreferences p = app.getSharedPreferences(OTA_PREFS, Context.MODE_PRIVATE);
        if (info == null || !info.hasUpdate || TextUtils.isEmpty(info.downloadUrl)
                || !shouldNotify(info.version, p.getString(KEY_SKIPPED_VERSION, ""), p.getString(KEY_NOTIFIED_VERSION, ""))) {
            return;
        }
        android.app.NotificationManager nm =
                (android.app.NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null || !nm.areNotificationsEnabled()) {
            return; // not marked as told: it comes once the user allows notifications
        }
        android.app.Notification.Builder b;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            android.app.NotificationChannel ch = new android.app.NotificationChannel(CHANNEL_UPDATES,
                    "Bản cập nhật Velo", android.app.NotificationManager.IMPORTANCE_DEFAULT);
            ch.setDescription("Báo khi có phiên bản Velo mới");
            nm.createNotificationChannel(ch);
            b = new android.app.Notification.Builder(app, CHANNEL_UPDATES);
        } else {
            b = new android.app.Notification.Builder(app);
        }
        Intent open = new Intent(app, VeloBrowserActivity.class).putExtra(EXTRA_SHOW_UPDATE, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        String notes = releaseNotesToPlain(info.releaseNotes);
        String text = "Chạm để xem và cập nhật";
        b.setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle("Đã có Velo " + info.version)
                .setContentText(text)
                .setStyle(new android.app.Notification.BigTextStyle().bigText(notes.isEmpty() ? text
                        : (notes.length() > 400 ? notes.substring(0, 400) + "…" : notes)))
                .setAutoCancel(true)
                .setContentIntent(android.app.PendingIntent.getActivity(app, NOTIF_UPDATE, open,
                        android.app.PendingIntent.FLAG_UPDATE_CURRENT | android.app.PendingIntent.FLAG_IMMUTABLE));
        try {
            nm.notify(NOTIF_UPDATE, b.build());
            p.edit().putString(KEY_NOTIFIED_VERSION, info.version).apply();
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "update notification skipped", e);
        }
    }

    /** Android 13+: without this permission no update notification can appear. Asked once, never again. */
    private static void askForNotificationsOnce(Activity act, android.content.SharedPreferences p) {
        if (Build.VERSION.SDK_INT >= 33 && !p.getBoolean(KEY_ASKED_PERMISSION, false)) {
            p.edit().putBoolean(KEY_ASKED_PERMISSION, true).apply();
            VeloDownloadNotifier.ensureNotificationPermissionIfNeeded(act);
        }
    }

    /** Quietly checks GitHub (rate limited) and shows the update popup when a newer version exists. */
    public static void autoCheckForUpdates(final Activity act) {
        if (act == null || act.isFinishing()) {
            return;
        }
        final android.content.SharedPreferences p = act.getSharedPreferences(OTA_PREFS, Context.MODE_PRIVATE);
        Intent why = act.getIntent();
        if (why != null && why.getBooleanExtra(EXTRA_SHOW_UPDATE, false)) {
            why.removeExtra(EXTRA_SHOW_UPDATE); // once: the same intent comes back when the activity is rebuilt
            if ((why.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) == 0) { // nor from the recents list
                checkForUpdatesInteractive(act);
                return;
            }
        }
        VeloUpdateJob.schedule(act.getApplicationContext());
        askForNotificationsOnce(act, p);
        long now = System.currentTimeMillis();
        long last = p.getLong(KEY_LAST_AUTO_CHECK, 0L);
        if (now >= last && now - last < AUTO_CHECK_INTERVAL_MS) {
            return;
        }
        long lastFail = p.getLong(KEY_LAST_AUTO_FAIL, 0L);
        if (now >= lastFail && now - lastFail < AUTO_RETRY_AFTER_FAIL_MS) {
            return; // offline or GitHub rate limit: don't hit the network on every return to the app
        }
        if (!AUTO_CHECK_BUSY.compareAndSet(false, true)) {
            return;
        }
        final String curVer = getCurrentInstalledVersion(act);
        final Handler ui = new Handler(Looper.getMainLooper());
        Thread t = VeloExecutors.newThread("VeloOtaAutoCheck", new Runnable() {
            @Override
            public void run() {
                try {
                    Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
                } catch (RuntimeException e) {
                    VeloLog.w(TAG, "Thread priority skipped", e);
                }
                final ReleaseInfo info;
                try {
                    info = fetchLatestReleaseSync(curVer);
                } finally {
                    AUTO_CHECK_BUSY.set(false);
                }
                if (info == null) {
                    // Offline / rate limited: retry after a short pause, not on every onResume.
                    p.edit().putLong(KEY_LAST_AUTO_FAIL, System.currentTimeMillis()).apply();
                    return;
                }
                p.edit().putLong(KEY_LAST_AUTO_CHECK, System.currentTimeMillis()).apply();
                if (!info.hasUpdate || TextUtils.isEmpty(info.downloadUrl)) {
                    return;
                }
                if (!shouldPromptAutomatically(info.version, p.getString(KEY_SKIPPED_VERSION, ""),
                        p.getString(KEY_LAST_PROMPT_VERSION, ""), p.getLong(KEY_LAST_PROMPT_MS, 0L),
                        System.currentTimeMillis())) {
                    return;
                }
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (act.isFinishing() || (Build.VERSION.SDK_INT >= 17 && act.isDestroyed())) {
                            return;
                        }
                        p.edit().putString(KEY_LAST_PROMPT_VERSION, info.version)
                                .putLong(KEY_LAST_PROMPT_MS, System.currentTimeMillis()).apply();
                        showUpdateAvailableDialog(act, curVer, info);
                    }
                });
            }
        });
        t.setDaemon(true);
        t.start();
    }

    /** GitHub release notes (Markdown) as plain bullet text for the popup. */
    public static String releaseNotesToPlain(String md) {
        if (md == null) {
            return "";
        }
        StringBuilder out = new StringBuilder();
        boolean seenVersionHeading = false;
        for (String raw : md.replace("\r", "").split("\n")) {
            String line = raw.trim();
            if (line.isEmpty()) {
                continue;
            }
            // The release body is the whole CHANGELOG: show only the newest version's section.
            if (line.matches("#{1,6}\\s*v?\\d+\\.\\d+.*")) {
                if (seenVersionHeading) {
                    break;
                }
                seenVersionHeading = true;
                continue;
            }
            while (line.startsWith("#")) {
                line = line.substring(1).trim();
            }
            if (line.startsWith("- ") || line.startsWith("* ") || line.startsWith("+ ")) {
                line = "• " + line.substring(2).trim();
            }
            line = line.replace("**", "").replace("__", "").replace("`", "");
            line = line.replaceAll("\\[([^\\]]+)\\]\\([^)]*\\)", "$1");
            String low = line.toLowerCase(Locale.ROOT);
            if (line.isEmpty() || line.equals("---") || low.equals("có gì mới") || low.equals("what's new")
                    || low.equals("changelog")) {
                continue; // the popup already has its own "Có gì mới" heading
            }
            if (out.length() > 0) {
                out.append('\n');
            }
            out.append(line);
        }
        return out.toString();
    }

    private static void showUpdateAvailableDialog(final Activity act, String curVer, final ReleaseInfo info) {
        final boolean dark = VeloTheme.isDark(act, false);
        final int accent = VeloTheme.accent(act, false);
        final android.app.Dialog dlg = new android.app.Dialog(act);
        dlg.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);

        LinearLayout card = new LinearLayout(act);
        card.setOrientation(LinearLayout.VERTICAL);
        if (VeloGlass.on(act)) {
            VeloGlass.room(card, VeloGlass.mode(act, false), 28f).from(0f, 200f);
        } else {
            card.setBackground(VeloTheme.rounded(act, VeloTheme.surfaceElevated(act, false), 28f, dark ? 1 : 0, 0x22FFFFFF));
        }
        card.setClipToOutline(true);

        // Hero: gradient band with the app icon and a "new" badge.
        android.widget.FrameLayout hero = new android.widget.FrameLayout(act);
        float r = VeloTheme.dp(act, 28);
        android.graphics.drawable.GradientDrawable heroBg = new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                new int[]{accent, blend(accent, dark ? 0xFF000000 : 0xFF7C4DFF, 0.45f)});
        heroBg.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        hero.setBackground(heroBg);
        LinearLayout heroCol = new LinearLayout(act);
        heroCol.setOrientation(LinearLayout.VERTICAL);
        heroCol.setGravity(android.view.Gravity.CENTER_HORIZONTAL);
        heroCol.setPadding(0, VeloTheme.dp(act, 26), 0, VeloTheme.dp(act, 20));

        android.widget.ImageView icon = new android.widget.ImageView(act);
        try (InputStream is = act.getAssets().open("velo_icon.png")) {
            icon.setImageBitmap(android.graphics.BitmapFactory.decodeStream(is));
        } catch (IOException | RuntimeException e) {
            VeloLog.w(TAG, "Update icon missing", e);
        }
        icon.setBackground(VeloTheme.panel(act, 0x33FFFFFF, 22f, 0, 0));
        int ip = VeloTheme.dp(act, 6);
        icon.setPadding(ip, ip, ip, ip);
        if (Build.VERSION.SDK_INT >= 21) {
            icon.setElevation(VeloTheme.dp(act, 6));
        }
        heroCol.addView(icon, new LinearLayout.LayoutParams(VeloTheme.dp(act, 76), VeloTheme.dp(act, 76)));

        TextView badge = VeloTheme.text(act, "PHIÊN BẢN MỚI", 11.5f, 0xFFFFFFFF, true);
        badge.setLetterSpacing(0.08f);
        badge.setBackground(VeloTheme.panel(act, 0x33FFFFFF, 12f, 0, 0));
        badge.setPadding(VeloTheme.dp(act, 12), VeloTheme.dp(act, 5), VeloTheme.dp(act, 12), VeloTheme.dp(act, 5));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        blp.topMargin = VeloTheme.dp(act, 14);
        heroCol.addView(badge, blp);
        hero.addView(heroCol, new android.widget.FrameLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        card.addView(hero);

        LinearLayout body = new LinearLayout(act);
        body.setOrientation(LinearLayout.VERTICAL);
        int pad = VeloTheme.dp(act, 22);
        body.setPadding(pad, VeloTheme.dp(act, 18), pad, VeloTheme.dp(act, 16));

        TextView title = VeloTheme.text(act, "Velo v" + info.version + " đã sẵn sàng", 20f,
                VeloTheme.textPrimary(act, false), true);
        title.setGravity(android.view.Gravity.CENTER);
        body.addView(title, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        String sizeLabel = info.apkSizeBytes > 0L
                ? ("  •  " + VeloDownloadsActivity.formatFileSize(info.apkSizeBytes)) : "";
        TextView sub = VeloTheme.text(act, "Đang dùng v" + normalizeVersion(curVer) + "  →  v" + info.version + sizeLabel,
                13f, VeloTheme.textSecondary(act, false), false);
        sub.setGravity(android.view.Gravity.CENTER);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        slp.topMargin = VeloTheme.dp(act, 6);
        body.addView(sub, slp);

        String notes = releaseNotesToPlain(info.releaseNotes);
        if (notes.length() > 1500) {
            notes = notes.substring(0, 1500) + "…";
        }
        if (!notes.isEmpty()) {
            TextView nh = VeloTheme.text(act, "Có gì mới", 13.5f, accent, true);
            LinearLayout.LayoutParams nhlp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            nhlp.topMargin = VeloTheme.dp(act, 18);
            body.addView(nh, nhlp);
            android.widget.ScrollView sv = new android.widget.ScrollView(act);
            sv.setBackground(VeloTheme.panel(act, VeloTheme.surface(act, false), 16f, 0, 0));
            TextView nt = VeloTheme.text(act, notes, 13.5f, VeloTheme.textPrimary(act, false), false);
            nt.setLineSpacing(VeloTheme.dp(act, 4), 1f);
            int np = VeloTheme.dp(act, 14);
            nt.setPadding(np, np, np, np);
            sv.addView(nt);
            int maxH = (int) (act.getResources().getDisplayMetrics().heightPixels * 0.30f);
            nt.measure(android.view.View.MeasureSpec.makeMeasureSpec(
                            act.getResources().getDisplayMetrics().widthPixels - VeloTheme.dp(act, 100),
                            android.view.View.MeasureSpec.AT_MOST),
                    android.view.View.MeasureSpec.makeMeasureSpec(0, android.view.View.MeasureSpec.UNSPECIFIED));
            LinearLayout.LayoutParams svlp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                    Math.min(maxH, nt.getMeasuredHeight() + VeloTheme.dp(act, 4)));
            svlp.topMargin = VeloTheme.dp(act, 8);
            body.addView(sv, svlp);
        }

        TextView update = VeloTheme.text(act, "Cập nhật ngay", 15f, dark ? 0xFF041E49 : 0xFFFFFFFF, true);
        update.setGravity(android.view.Gravity.CENTER);
        update.setPadding(0, VeloTheme.dp(act, 14), 0, VeloTheme.dp(act, 14));
        update.setBackground(VeloTheme.ripple(act, accent, 26f, dark));
        LinearLayout.LayoutParams ulp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        ulp.topMargin = VeloTheme.dp(act, 20);
        body.addView(update, ulp);

        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        TextView later = VeloTheme.text(act, "Để sau", 14f, VeloTheme.textPrimary(act, false), true);
        TextView skip = VeloTheme.text(act, "Bỏ qua bản này", 14f, VeloTheme.textSecondary(act, false), false);
        for (TextView b : new TextView[]{later, skip}) {
            b.setGravity(android.view.Gravity.CENTER);
            b.setPadding(0, VeloTheme.dp(act, 12), 0, VeloTheme.dp(act, 12));
            b.setBackground(VeloTheme.ripple(act, 0, 22f, dark));
            row.addView(b, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        }
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = VeloTheme.dp(act, 6);
        body.addView(row, rlp);
        card.addView(body);

        update.setOnClickListener(new android.view.View.OnClickListener() {
            @Override
            public void onClick(android.view.View v) {
                dlg.dismiss();
                downloadAndInstallUpdate(act, info);
            }
        });
        later.setOnClickListener(new android.view.View.OnClickListener() {
            @Override
            public void onClick(android.view.View v) {
                dlg.dismiss();
            }
        });
        skip.setOnClickListener(new android.view.View.OnClickListener() {
            @Override
            public void onClick(android.view.View v) {
                act.getSharedPreferences(OTA_PREFS, Context.MODE_PRIVATE).edit()
                        .putString(KEY_SKIPPED_VERSION, info.version).apply();
                Toast.makeText(act, "Đã bỏ qua v" + info.version + ". Vẫn có thể cập nhật trong Cài đặt.",
                        Toast.LENGTH_SHORT).show();
                dlg.dismiss();
            }
        });

        android.widget.FrameLayout wrap = new android.widget.FrameLayout(act);
        int m = VeloTheme.dp(act, 24);
        wrap.setPadding(m, m, m, m);
        wrap.addView(card, new android.widget.FrameLayout.LayoutParams(
                Math.min(act.getResources().getDisplayMetrics().widthPixels - 2 * m, VeloTheme.dp(act, 420)),
                LinearLayout.LayoutParams.WRAP_CONTENT, android.view.Gravity.CENTER));
        dlg.setContentView(wrap);
        android.view.Window w = dlg.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0x00000000));
            w.setLayout(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            w.setDimAmount(0.55f);
            w.setWindowAnimations(android.R.style.Animation_Dialog);
        }
        dlg.setCanceledOnTouchOutside(true);
        try {
            dlg.show();
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "Update popup not shown", e);
            return;
        }
        card.setScaleX(0.9f);
        card.setScaleY(0.9f);
        card.setAlpha(0f);
        card.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(260)
                .setInterpolator(new android.view.animation.OvershootInterpolator(1.1f)).start();
    }

    private static int blend(int a, int b, float t) {
        int ar = (a >> 16) & 0xFF, ag = (a >> 8) & 0xFF, ab = a & 0xFF;
        int br = (b >> 16) & 0xFF, bg = (b >> 8) & 0xFF, bb = b & 0xFF;
        return 0xFF000000 | ((int) (ar + (br - ar) * t) << 16) | ((int) (ag + (bg - ag) * t) << 8)
                | (int) (ab + (bb - ab) * t);
    }

    private static void downloadAndInstallUpdate(final Activity act, final ReleaseInfo info) {
        if (act == null || act.isFinishing()) {
            return;
        }
        final AtomicBoolean cancelled = new AtomicBoolean(false);
        final Handler ui = new Handler(Looper.getMainLooper());

        LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = VeloTheme.dp(act, 20);
        box.setPadding(pad, VeloTheme.dp(act, 16), pad, VeloTheme.dp(act, 8));

        final TextView statusTv = VeloTheme.text(act,
                "Đang tải Velo v" + info.version + " từ GitHub...",
                13.5f, VeloTheme.textPrimary(act, false), false);
        box.addView(statusTv);

        final ProgressBar bar = new ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        bar.setIndeterminate(info.apkSizeBytes <= 0L);
        if (bar.getProgressDrawable() != null) {
            bar.getProgressDrawable().setColorFilter(VeloTheme.accent(act, false), PorterDuff.Mode.SRC_IN);
        }
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, VeloTheme.dp(act, 6));
        blp.topMargin = VeloTheme.dp(act, 14);
        box.addView(bar, blp);

        final AlertDialog progressDlg = new AlertDialog.Builder(act, VeloTheme.dialogTheme(act))
                .setTitle("Đang tải bản cập nhật OTA")
                .setView(box)
                .setCancelable(false)
                .setNegativeButton("Hủy", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        cancelled.set(true);
                    }
                })
                .create();
        progressDlg.show();

        Thread dlThread = VeloExecutors.newThread("VeloOtaDownload", new Runnable() {
            @Override
            public void run() {
                File targetFile = VeloOtaFileProvider.getTargetApkFile(act.getApplicationContext());
                File partFile = new File(targetFile.getAbsolutePath() + ".part");
                boolean ok = downloadApkVerified(info.downloadUrl, info.apkSizeBytes, partFile, cancelled, ui, bar, statusTv);
                if (ok && !cancelled.get()) {
                    if (targetFile.exists() && !targetFile.delete()) {
                        VeloLog.i(TAG, "Replacing previous OTA APK");
                    }
                    ok = partFile.renameTo(targetFile) && isValidDownloadedApkFile(targetFile, info.apkSizeBytes);
                    // 1.1.6: the file must be exactly the one GitHub published (broken / swapped download)
                    if (ok && !digestMatches(info.sha256, sha256Hex(targetFile))) {
                        VeloLog.i(TAG, "OTA APK SHA-256 mismatch");
                        ok = false;
                        if (!targetFile.delete()) {
                            VeloLog.i(TAG, "Mismatched OTA APK left behind");
                        }
                    }
                }
                if (!ok && partFile.exists() && !partFile.delete()) {
                    VeloLog.i(TAG, "Cleaned partial OTA file");
                }
                final boolean finalOk = ok && !cancelled.get();
                final File readyApk = targetFile;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (progressDlg.isShowing()) {
                            try {
                                progressDlg.dismiss();
                            } catch (IllegalArgumentException e) {
                                VeloLog.w(TAG, "OTA progress dialog already closed", e);
                            }
                        }
                        if (cancelled.get() || act.isFinishing()) {
                            return;
                        }
                        if (!finalOk) {
                            Toast.makeText(act, "Tải hoặc xác thực gói APK thất bại", Toast.LENGTH_LONG).show();
                            return;
                        }
                        promptInstallApk(act, readyApk);
                    }
                });
            }
        });
        dlThread.setDaemon(true);
        dlThread.start();
    }

    private static boolean downloadApkVerified(String startUrl, final long expectedBytes, File outPart,
                                               AtomicBoolean cancelled, Handler ui,
                                               final ProgressBar bar, final TextView statusTv) {
        String currentUrl = startUrl;
        for (int hops = 0; hops < 5; hops++) {
            if (!isTrustedGithubDownloadUrl(currentUrl)) {
                VeloLog.i(TAG, "Blocked untrusted OTA redirect host: " + currentUrl);
                return false;
            }
            HttpURLConnection conn = null;
            try {
                conn = (HttpURLConnection) new URL(currentUrl).openConnection();
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(10_000);
                conn.setReadTimeout(20_000);
                conn.setRequestProperty("User-Agent", "Velo/OTA Android");
                int code = conn.getResponseCode();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    String loc = conn.getHeaderField("Location");
                    if (TextUtils.isEmpty(loc)) {
                        return false;
                    }
                    currentUrl = new URL(new URL(currentUrl), loc).toString();
                    continue;
                }
                if (code != 200) {
                    return false;
                }
                final long total = expectedBytes > 0L ? expectedBytes : conn.getContentLengthLong();
                try (InputStream in = new BufferedInputStream(conn.getInputStream(), 16384);
                     FileOutputStream fos = new FileOutputStream(outPart, false)) {
                    byte[] buf = new byte[8192];
                    long downloaded = 0L;
                    int lastPct = -1;
                    int r;
                    while ((r = in.read(buf)) != -1) {
                        if (cancelled.get()) {
                            return false;
                        }
                        fos.write(buf, 0, r);
                        downloaded += r;
                        if (downloaded > 30L * 1024L * 1024L) {
                            return false;
                        }
                        if (total > 0L) {
                            final int pct = (int) Math.min(100L, (downloaded * 100L) / total);
                            if (pct != lastPct) {
                                lastPct = pct;
                                final long curBytes = downloaded;
                                ui.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        bar.setIndeterminate(false);
                                        bar.setProgress(pct);
                                        statusTv.setText("Đang tải: "
                                                + VeloDownloadsActivity.formatFileSize(curBytes)
                                                + " / " + VeloDownloadsActivity.formatFileSize(total)
                                                + " (" + pct + "%)");
                                    }
                                });
                            }
                        }
                    }
                    fos.getFD().sync();
                }
                return isValidDownloadedApkFile(outPart, expectedBytes);
            } catch (IOException | RuntimeException e) {
                VeloLog.w(TAG, "OTA APK download error", e);
                return false;
            } finally {
                if (conn != null) {
                    conn.disconnect();
                }
            }
        }
        return false;
    }

    public static void promptInstallApk(final Activity act, final File apkFile) {
        if (act == null || act.isFinishing() || apkFile == null || !apkFile.isFile()) {
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                && !act.getPackageManager().canRequestPackageInstalls()) {
            pendingInstallApk = apkFile;
            new AlertDialog.Builder(act, VeloTheme.dialogTheme(act))
                    .setTitle("Cấp quyền cài đặt cập nhật")
                    .setMessage("Android yêu cầu cho phép Velo cài đặt gói cập nhật từ nguồn này một lần duy nhất. Bật công tắc rồi quay lại để cài đặt tự động.")
                    .setPositiveButton("Mở cài đặt quyền", new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface d, int w) {
                            try {
                                Intent perm = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                        Uri.parse("package:" + act.getPackageName()));
                                act.startActivity(perm);
                            } catch (ActivityNotFoundException e) {
                                VeloLog.w(TAG, "Unknown sources settings screen fallback", e);
                                act.startActivity(new Intent(Settings.ACTION_SECURITY_SETTINGS));
                            }
                        }
                    })
                    .setNegativeButton("Hủy", new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface d, int w) {
                            pendingInstallApk = null;
                        }
                    })
                    .show();
            return;
        }
        pendingInstallApk = null;
        try {
            Uri contentUri = VeloOtaFileProvider.getUriForOtaApk(act);
            Intent install = new Intent(Intent.ACTION_VIEW);
            install.setDataAndType(contentUri, VeloOtaFileProvider.APK_MIME);
            install.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            act.startActivity(install);
        } catch (ActivityNotFoundException | SecurityException e) {
            VeloLog.e(TAG, "Failed launching system PackageInstaller", e);
            Toast.makeText(act, "Không thể mở trình cài đặt gói của hệ thống", Toast.LENGTH_LONG).show();
        }
    }

    public static void resumePendingInstallIfPermitted(Activity act) {
        File pending = pendingInstallApk;
        if (pending == null || act == null || act.isFinishing()) {
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                && act.getPackageManager().canRequestPackageInstalls()) {
            pendingInstallApk = null;
            if (pending.isFile()) {
                promptInstallApk(act, pending);
            }
        }
    }
}
