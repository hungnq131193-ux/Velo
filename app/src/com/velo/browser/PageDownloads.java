package com.velo.browser;

import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.text.TextUtils;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.URLUtil;
import android.webkit.WebView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Downloads started by a page: regular links go to {@link VeloFileDownloader}; {@code data:} URLs are
 * saved directly; {@code blob:} URLs are read by a page script and handed back through the
 * {@code __veloBlobDl} bridge with a one-shot token. Decoding and writing run off the UI thread.
 */
final class PageDownloads {

    private static final String TAG = "PageDownloads";
    static final String BRIDGE_NAME = "__veloBlobDl";

    private final Context ctx;
    private final boolean incognito;
    private final Map<String, String> pendingBlobTokens = new ConcurrentHashMap<String, String>();
    private final Bridge bridge = new Bridge();

    PageDownloads(Context ctx, boolean incognito) {
        this.ctx = ctx;
        this.incognito = incognito;
    }

    Object bridge() {
        return bridge;
    }

    /** Starts a download for {@code url} (no confirmation; the caller asked already when needed). */
    void start(WebView wv, String url, String ua, String contentDisposition, String mimeType, long contentLength,
               String referer) {
        if (TextUtils.isEmpty(url)) {
            return;
        }
        String fileName = URLUtil.guessFileName(url, contentDisposition, mimeType);
        if (url.regionMatches(true, 0, "data:", 0, 5)) {
            saveDataUri(ctx, url, fileName, incognito);
            return;
        }
        if (url.regionMatches(true, 0, "blob:", 0, 5)) {
            if (wv == null) {
                return;
            }
            String oneShot = JsBridgeGuard.newSessionToken();
            pendingBlobTokens.put(oneShot, fileName);
            wv.evaluateJavascript(buildBlobFetchJs(oneShot, url), null);
            return;
        }
        // Velo downloads with its own sockets: the system DownloadManager cannot use the Secure DNS
        // VPN (EPERM) and is restricted on some OEM builds.
        String cookie = null;
        if (!incognito || Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                cookie = CookieManager.getInstance().getCookie(url);
            } catch (RuntimeException e) {
                VeloLog.w(TAG, "cookie lookup", e);
            }
        }
        VeloFileDownloader.start(ctx, url, ua, referer, cookie, contentDisposition, mimeType,
                contentLength, incognito);
    }

    static String buildBlobFetchJs(String token, String blobUrl) {
        String safeBlob = blobUrl.replace("\\", "\\\\").replace("'", "\\'");
        return "(function(){var tok='" + token + "';"
                + "try{var n=window.__veloDlNames&&window.__veloDlNames['" + safeBlob + "'];"
                + "if(n&&window." + BRIDGE_NAME + ")window." + BRIDGE_NAME + ".onBlobName(tok,String(n));}catch(e){}"
                + "fetch('" + safeBlob + "').then(function(r){return r.blob();}).then(function(b){"
                + "var fr=new FileReader();fr.onloadend=function(){"
                + "if(window." + BRIDGE_NAME + "&&typeof fr.result==='string')window." + BRIDGE_NAME
                + ".onBlobData(tok,fr.result);};"
                + "fr.readAsDataURL(b);}).catch(function(e){"
                + "if(window." + BRIDGE_NAME + ")window." + BRIDGE_NAME + ".onBlobError(tok,String(e&&e.message||e));});})();";
    }

    private final class Bridge {
        @JavascriptInterface
        public void onBlobData(final String oneShotToken, final String dataUri) {
            final String fileName = oneShotToken != null ? pendingBlobTokens.remove(oneShotToken) : null;
            if (fileName != null) {
                saveDataUri(ctx, dataUri, fileName, incognito);
            }
        }

        @JavascriptInterface
        public void onBlobName(String oneShotToken, String name) {
            if (oneShotToken == null || name == null || name.trim().isEmpty()) {
                return;
            }
            String clean = VeloFileDownloader.sanitizeName(name);
            if (pendingBlobTokens.containsKey(oneShotToken)) {
                pendingBlobTokens.put(oneShotToken, clean);
            }
        }

        @JavascriptInterface
        public void onBlobError(final String oneShotToken, final String message) {
            final String fileName = oneShotToken != null ? pendingBlobTokens.remove(oneShotToken) : null;
            if (fileName == null) {
                return;
            }
            VeloLog.w(TAG, "blob download failed: " + message, null);
            toast(ctx, "Không thể tải " + fileName + " (trang đã hủy dữ liệu tệp). Hãy bấm tải lại.", true);
        }
    }

    /** Decodes and saves a {@code data:} URL to Downloads (on the IO pool), then notifies. */
    static void saveDataUri(final Context ctx, final String dataUri, final String suggestedName, final boolean incognito) {
        if (ctx == null) {
            return;
        }
        final Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        VeloExecutors.io(new Runnable() {
            @Override
            public void run() {
                saveDataUriBlocking(app, dataUri, suggestedName, incognito);
            }
        });
    }

    static void saveDataUriBlocking(Context ctx, String dataUri, String suggestedName, boolean incognito) {
        BrowserStorage.DecodedDataUri decoded = BrowserStorage.decodeDataUri(dataUri);
        if (decoded == null) {
            toast(ctx, "Không thể giải mã tệp tải xuống", false);
            return;
        }
        String base = (suggestedName != null && !suggestedName.trim().isEmpty())
                ? suggestedName.trim().replaceAll("[\\\\/:*?\"<>|\\s]+", "_")
                : ("velo_download_" + (System.currentTimeMillis() % 100000));
        // 1.2.6: the bytes and the declared type decide the extension (blobs are often typed
        // application/octet-stream, and a "file.bin" guess must not stay .bin or become "file.bin.png")
        base = dataFileName(base, decoded.mimeType, decoded.bytes);
        String mime = VeloFileType.mimeOr(base, decoded.mimeType);
        try {
            String savedUriStr;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.Downloads.DISPLAY_NAME, base);
                cv.put(MediaStore.Downloads.MIME_TYPE, mime);
                cv.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                Uri outUri = ctx.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                if (outUri != null) {
                    try (OutputStream os = ctx.getContentResolver().openOutputStream(outUri)) {
                        if (os == null) {
                            throw new IOException("Không mở được thư mục Download");
                        }
                        os.write(decoded.bytes);
                    } catch (IOException | RuntimeException e) {
                        ctx.getContentResolver().delete(outUri, null, null);
                        throw e;
                    }
                    savedUriStr = outUri.toString();
                } else {
                    savedUriStr = writeAppDownloadFile(ctx, base, decoded.bytes).getAbsolutePath();
                }
            } else {
                savedUriStr = writeAppDownloadFile(ctx, base, decoded.bytes).getAbsolutePath();
            }
            long ts = System.currentTimeMillis();
            new BrowserStorage(ctx.getFilesDir()).recordDownload(
                    new BrowserStorage.DownloadItem(base, "data:" + mime,
                            ts, -1L, decoded.bytes.length, savedUriStr),
                    incognito);
            VeloDownloadNotifier.notifyCompleted(ctx, VeloDownloadNotifier.notifIdForTask(ts),
                    base, decoded.bytes.length, incognito);
            toast(ctx, "Đã tải xuống: " + base, false);
        } catch (IOException | RuntimeException e) {
            VeloLog.e(TAG, "Failed saving data/blob download", e);
            toast(ctx, "Không thể lưu tệp xuống", false);
        }
    }

    /** Final name of a data:/blob: save: type from the first bytes, then the declared MIME type. */
    static String dataFileName(String base, String declaredMime, byte[] bytes) {
        String declared = "text/plain".equals(declaredMime) ? null : declaredMime;
        String name = VeloFileType.fixName(base, declared,
                VeloFileType.sniff(bytes, bytes != null ? bytes.length : 0));
        if (VeloFileType.extOf(name) == null) {
            String ext = VeloFileType.extForMime(declaredMime);
            name = name + (ext != null ? ext : ".bin");
        }
        return name;
    }

    private static File writeAppDownloadFile(Context ctx, String fileName, byte[] bytes) throws IOException {
        File dir = ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
        if (dir == null) {
            dir = ctx.getFilesDir();
        }
        if (!dir.exists() && !dir.mkdirs()) {
            VeloLog.i(TAG, "Download dir check: " + dir);
        }
        File out = new File(dir, fileName);
        try (FileOutputStream fos = new FileOutputStream(out)) {
            fos.write(bytes);
        }
        return out;
    }

    private static void toast(final Context ctx, final String msg, final boolean longToast) {
        VeloExecutors.main(new Runnable() {
            @Override
            public void run() {
                Toast.makeText(ctx, msg, longToast ? Toast.LENGTH_LONG : Toast.LENGTH_SHORT).show();
            }
        });
    }
}
