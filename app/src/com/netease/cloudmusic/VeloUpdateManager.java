package com.netease.cloudmusic;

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
 * Zero background polling (0% idle battery drain), depth-aware JSON parser, strict HTTPS GitHub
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

        String curAssetName = "";
        String curAssetUrl = "";
        long curAssetSize = -1L;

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
        return new ReleaseInfo(normLatest, tagName, body, htmlUrl, chosenApkName,
                chosenApkUrl, chosenApkSize, newer);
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

        Thread t = new Thread(new Runnable() {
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
        }, "VeloOtaCheck");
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

    private static void showUpdateAvailableDialog(final Activity act, String curVer, final ReleaseInfo info) {
        String sizeLabel = info.apkSizeBytes > 0L
                ? (" • " + VeloDownloadsActivity.formatFileSize(info.apkSizeBytes))
                : "";
        String notes = info.releaseNotes.trim();
        if (notes.length() > 900) {
            notes = notes.substring(0, 900) + "...";
        }
        String msg = "Phiên bản hiện tại: v" + normalizeVersion(curVer)
                + "\nPhiên bản mới: v" + info.version + sizeLabel
                + (notes.isEmpty() ? "" : ("\n\nĐiểm mới:\n" + notes));

        new AlertDialog.Builder(act)
                .setTitle("Cập nhật Velo Browser v" + info.version)
                .setMessage(msg)
                .setPositiveButton("Tải & cài đặt", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        downloadAndInstallUpdate(act, info);
                    }
                })
                .setNegativeButton("Để sau", null)
                .show();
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

        final AlertDialog progressDlg = new AlertDialog.Builder(act)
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

        Thread dlThread = new Thread(new Runnable() {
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
        }, "VeloOtaDownload");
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
            new AlertDialog.Builder(act)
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
