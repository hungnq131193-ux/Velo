package com.velo.browser;

import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.text.TextUtils;
import android.webkit.MimeTypeMap;
import android.webkit.URLUtil;
import android.widget.Toast;
import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Locale;

/**
 * Regular file downloads done by Velo itself instead of the system DownloadManager.
 *
 * DownloadManager runs in another app (com.android.providers.downloads) on the browser's behalf: it
 * cannot enter Velo's Secure DNS VPN (EPERM on the socket bind) and some OEM builds restrict it per
 * package. Velo's own sockets always work wherever the page itself loaded.
 *
 * The first request is always one plain GET. Large files (4 MB+) are then split over 4–8 connections
 * when the server confirms byte ranges ({@link VeloParallelFetch}); otherwise that first GET downloads
 * everything, so one-time / signed links still work. The file is written straight into Download/
 * (MediaStore, pending until complete) on Android 10+.
 */
public final class VeloFileDownloader {

    private static final String TAG = "VeloFileDl";
    private static final int MAX_REDIRECTS = 8;

    private VeloFileDownloader() {
    }

    public static void start(final Context ctx, final String url, final String ua, final String referer,
                             final String cookie, final String contentDisposition, final String mimeType,
                             final long contentLength, final boolean incognito) {
        if (ctx == null || TextUtils.isEmpty(url)) {
            return;
        }
        begin(ctx, url, ua, referer, cookie, mimeType, contentLength, incognito,
                sanitizeName(URLUtil.guessFileName(url, contentDisposition, mimeType)), null);
    }

    /**
     * (1.3.9) A video file found on a page. It used to be collected in the cache folder and copied afterwards, which
     * took twice the space and lost everything when that folder was cleared; now it is written in place like any
     * other file. {@code title} names it.
     */
    static void startVideo(Context ctx, String url, String ua, String referer, String cookie, String title,
                           boolean incognito) {
        if (ctx == null || TextUtils.isEmpty(url)) {
            return;
        }
        begin(ctx, url, ua, referer, cookie, null, -1L, incognito,
                sanitizeName(VeloVideoSniffer.suggestFileName(url, title)), title == null ? "" : title);
    }

    /** {@code videoTitle} is null for an ordinary file. */
    private static void begin(final Context ctx, final String url, final String ua, final String referer,
                              final String cookie, final String mimeType, final long contentLength,
                              final boolean incognito, final String guessedName, final String videoTitle) {
        VeloDownloadNotifier.ensureNotificationPermissionIfNeeded(ctx);
        final Context appCtx = ctx.getApplicationContext();
        final long ts = System.currentTimeMillis();
        final long taskId = VeloHlsDownloader.allocateCustomTaskId();
        final VeloHlsDownloader.TaskStatus status = VeloHlsDownloader.registerCustomTask(taskId);
        status.totalSegments = 100;
        final int notifId = VeloDownloadNotifier.notifIdForTask(taskId);
        final BrowserStorage storage = new BrowserStorage(appCtx.getFilesDir());
        storage.recordDownload(new BrowserStorage.DownloadItem(
                guessedName, url, ts, taskId, contentLength > 0L ? contentLength : -1L, ""), incognito);
        VeloDownloadNotifier.notifyProgress(appCtx, notifId, guessedName, -1, 0L, contentLength,
                "Đang bắt đầu tải", incognito);
        Toast.makeText(ctx, "Đang tải xuống: " + guessedName, Toast.LENGTH_SHORT).show();

        final Handler ui = new Handler(Looper.getMainLooper());
        Thread worker = VeloExecutors.newThread("VeloFileDl", new Runnable() {
            @Override
            public void run() {
                try {
                    Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
                } catch (RuntimeException e) {
                    VeloLog.w(TAG, "priority skipped", e);
                }
                String error;
                try {
                    Result r = download(appCtx, url, ua, referer, cookie, guessedName, mimeType,
                            contentLength, notifId, status, incognito, videoTitle != null);
                    status.downloadedBytes = r.bytes;
                    status.completedSegments = 100;
                    status.localUri = r.uri;
                    status.running = false;
                    storage.updateDownloadCompletion(ts, guessedName, r.name, r.bytes, r.uri, incognito);
                    VeloDownloadNotifier.notifyCompleted(appCtx, notifId, r.name, r.bytes, incognito);
                    VeloLog.i(TAG, "done " + r.bytes + " bytes -> " + r.uri + " as " + r.name);
                    final String name = r.name;
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            Toast.makeText(appCtx, "Đã tải xong: " + name, Toast.LENGTH_SHORT).show();
                        }
                    });
                    return;
                } catch (PlaylistException e) {
                    // the stream download makes its own row and notification; it shows a toast, so main thread only
                    VeloHlsDownloader.forget(appCtx, storage, status, notifId, ts, guessedName, incognito);
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            VeloHlsDownloader.startDownload(appCtx, url, referer, ua,
                                    incognito ? null : (cookie != null ? cookie : ""), videoTitle, incognito);
                        }
                    });
                    return;
                } catch (IOException | RuntimeException | OutOfMemoryError e) {
                    if (status.cancelled) {
                        VeloHlsDownloader.forget(appCtx, storage, status, notifId, ts, guessedName, incognito);
                        return;
                    }
                    error = failureText(e, videoTitle != null);
                    VeloLog.w(TAG, "download failed " + url, e);
                }
                status.failed = true;
                status.running = false;
                VeloDownloadNotifier.notifyFailed(appCtx, notifId, guessedName, error, incognito);
                final String msg = "Không thể tải " + guessedName + "\n" + error;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        Toast.makeText(appCtx, msg, Toast.LENGTH_LONG).show();
                    }
                });
            }
        });
        worker.setDaemon(true);
        worker.start();
    }

    static final class Result {
        final long bytes;
        final String uri;
        String name;

        Result(long bytes, String uri) {
            this.bytes = bytes;
            this.uri = uri;
        }
    }

    /** First bytes of the body without consuming them (the stream must support mark). */
    static byte[] peek(InputStream in, int want) throws IOException {
        in.mark(want + 1);
        byte[] buf = new byte[want];
        int n = 0;
        try {
            while (n < want) {
                int r = in.read(buf, n, want - n);
                if (r < 0) break;
                n += r;
            }
        } finally {
            in.reset();
        }
        if (n == want) return buf;
        byte[] out = new byte[n];
        System.arraycopy(buf, 0, out, 0, n);
        return out;
    }

    /**
     * 1.2.6: the saved name follows what the server really sent: the response's own Content-Disposition
     * (after redirects), then the type proven by the first bytes, then the Content-Type header.
     */
    static String finalName(String guessed, String finalUrl, String headerDisposition, String headerType,
                            byte[] head) {
        String name = guessed;
        if (headerDisposition != null && headerDisposition.toLowerCase(Locale.ROOT).contains("filename")) {
            try {
                name = sanitizeName(URLUtil.guessFileName(finalUrl, headerDisposition,
                        VeloFileType.cleanMime(headerType)));
            } catch (RuntimeException e) {
                name = guessed;
            }
        }
        return sanitizeName(VeloFileType.fixName(name, headerType,
                VeloFileType.sniff(head, head != null ? head.length : 0)));
    }

    /** The "video file" is a list of pieces (#EXTM3U or a DASH manifest behind an ordinary address). */
    private static final class PlaylistException extends IOException {
        PlaylistException() {
            super("disguised playlist");
        }
    }

    /** What the user reads when a download fails. */
    static String failureText(Throwable e, boolean video) {
        if (e instanceof VeloNetRetry.Told) {
            return e.getMessage();
        }
        String m = String.valueOf(e.getMessage());
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (String.valueOf(t.getMessage()).contains("ENOSPC")) {
                return "Bộ nhớ máy đã đầy, hãy xóa bớt tệp rồi tải lại";
            }
        }
        if (e instanceof VeloNetRetry.HttpError) {
            return video ? VeloYoutubeExtractor.directFailureText(m)
                    : "Máy chủ trả về lỗi HTTP " + ((VeloNetRetry.HttpError) e).code;
        }
        return video ? VeloYoutubeExtractor.directFailureText(null)
                : "Lỗi: " + e.getClass().getSimpleName() + (e.getMessage() != null ? " – " + m : "");
    }

    /** Fails before the first byte when the file cannot fit ({@code need} <= 0: size unknown). */
    static void requireSpace(long need, long free) throws VeloNetRetry.Told {
        if (need > 0L && free > 0L && free < need + 32L * 1024L * 1024L) {
            throw new VeloNetRetry.Told("Không đủ bộ nhớ: cần " + VeloDownloadsActivity.formatFileSize(need)
                    + ", máy còn " + VeloDownloadsActivity.formatFileSize(free));
        }
    }

    static long freeSpace(Context ctx) {
        File dir = ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
        return (dir != null ? dir : ctx.getFilesDir()).getUsableSpace();
    }

    private static Result download(Context appCtx, String url, String ua, String referer, String cookie,
                                   String fileName, String mimeHint, long lengthHint, int notifId,
                                   VeloHlsDownloader.TaskStatus status, boolean incognito, boolean video)
            throws IOException {
        final String[] way = {PLAIN};
        HttpURLConnection conn = video ? openVideo(url, ua, referer, cookie, way) : open(url, ua, referer, cookie, PLAIN);
        try {
            long exactTotal = conn.getContentLengthLong();
            long total = exactTotal;
            if (total <= 0L) {
                total = lengthHint;
            }
            InputStream body = new BufferedInputStream(conn.getInputStream(), 65536);
            String finalUrl = conn.getURL() != null ? conn.getURL().toString() : url;
            String headerType = conn.getContentType();
            byte[] head = peek(body, 1024);
            if (video) {
                checkVideoHead(head);
            }
            requireSpace(exactTotal, freeSpace(appCtx));
            fileName = finalName(fileName, finalUrl, video ? null : conn.getHeaderField("Content-Disposition"),
                    headerType != null ? headerType : mimeHint, head);
            String mime = pickMime(headerType, mimeHint, fileName);
            int parts = exactTotal > 0L ? VeloParallelFetch.planParts(exactTotal,
                    conn.getHeaderField("Accept-Ranges"), conn.getHeaderField("Content-Encoding")) : 1;
            OutputStream out;
            Uri pendingUri = null;
            File plainFile = null;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.Downloads.DISPLAY_NAME, fileName);
                cv.put(MediaStore.Downloads.MIME_TYPE, mime);
                cv.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                cv.put(MediaStore.Downloads.IS_PENDING, Integer.valueOf(1));
                pendingUri = appCtx.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
            }
            if (parts > 1) {
                Result pr = downloadParallel(appCtx, conn, body, url, ua, referer, cookie, fileName, exactTotal,
                        parts, pendingUri, notifId, status, incognito, way[0]);
                if (pr.name == null) {
                    pr.name = fileName;
                }
                return pr;
            }
            if (pendingUri != null) {
                out = appCtx.getContentResolver().openOutputStream(pendingUri);
                if (out == null) {
                    appCtx.getContentResolver().delete(pendingUri, null, null);
                    throw new IOException("Không mở được thư mục Download");
                }
            } else {
                File dir = appCtx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
                if (dir == null) {
                    dir = appCtx.getFilesDir();
                }
                if (!dir.exists() && !dir.mkdirs()) {
                    VeloLog.i(TAG, "dir check " + dir);
                }
                plainFile = uniqueFile(dir, fileName);
                out = new FileOutputStream(plainFile, false);
            }
            long written = 0L;
            boolean ok = false;
            try {
                InputStream in = body;
                try {
                    byte[] buf = new byte[65536];
                    long lastEmit = 0L;
                    int lastPct = -2;
                    int r;
                    while ((r = in.read(buf)) != -1) {
                        VeloNetRetry.check(status);
                        out.write(buf, 0, r);
                        written += r;
                        status.downloadedBytes = written;
                        int pct = total > 0L ? (int) Math.min(99L, written * 100L / total) : -1;
                        status.completedSegments = Math.max(0, pct);
                        status.stage = pct < 0 ? "Đang tải" : "";
                        long now = SystemClock.elapsedRealtime();
                        if (VeloDownloadNotifier.shouldEmitProgressUpdate(lastEmit, now, lastPct, pct)) {
                            lastEmit = now;
                            lastPct = pct;
                            VeloDownloadNotifier.notifyProgress(appCtx, notifId, fileName, pct, written, total,
                                    "Đang tải", incognito);
                        }
                    }
                } finally {
                    in.close();
                }
                out.flush();
                if (exactTotal > 0L && written < exactTotal) { // the size WebView guessed is no proof
                    throw new IOException("Kết nối bị ngắt (" + written + "/" + exactTotal + " byte)");
                }
                ok = true;
            } finally {
                try {
                    out.close();
                } catch (IOException e) {
                    VeloLog.w(TAG, "close", e);
                }
                if (!ok) {
                    if (pendingUri != null) {
                        try {
                            appCtx.getContentResolver().delete(pendingUri, null, null);
                        } catch (RuntimeException e) {
                            VeloLog.w(TAG, "cleanup", e);
                        }
                    } else if (plainFile != null && plainFile.exists() && !plainFile.delete()) {
                        VeloLog.i(TAG, "partial file left " + plainFile);
                    }
                }
            }
            if (pendingUri != null) {
                ContentValues done = new ContentValues();
                done.put(MediaStore.Downloads.IS_PENDING, Integer.valueOf(0));
                appCtx.getContentResolver().update(pendingUri, done, null, null);
                Result r = new Result(written, pendingUri.toString());
                r.name = fileName;
                return r;
            }
            Result r = new Result(written, plainFile.getAbsolutePath());
            r.name = plainFile.getName();
            return r;
        } finally {
            conn.disconnect();
        }
    }

    /** Several connections writing at their own offsets (see {@link VeloParallelFetch}). */
    private static Result downloadParallel(final Context appCtx, final HttpURLConnection conn,
                                           final InputStream body, String url,
                                           final String ua, final String referer, String cookie,
                                           final String fileName, final long total, int parts, Uri pendingUri,
                                           final int notifId, final VeloHlsDownloader.TaskStatus status,
                                           final boolean incognito, final String way) throws IOException {
        // (1.3.9) the address behind the redirect can expire long before a file of several GB is complete
        final LiveAddress address = new LiveAddress(url, conn.getURL() != null ? conn.getURL().toString() : url,
                ua, referer, cookie, way, total);
        File plainFile = null;
        android.os.ParcelFileDescriptor pfd = null;
        java.io.RandomAccessFile raf = null;
        java.nio.channels.FileChannel ch;
        if (pendingUri != null) {
            pfd = appCtx.getContentResolver().openFileDescriptor(pendingUri, "rw");
            if (pfd == null) {
                appCtx.getContentResolver().delete(pendingUri, null, null);
                throw new IOException("Không mở được thư mục Download");
            }
            // the stream owns the descriptor: closing the channel closes the stream and the pfd once (fdsan-safe)
            ch = new android.os.ParcelFileDescriptor.AutoCloseOutputStream(pfd).getChannel();
            pfd = null;
        } else {
            File dir = appCtx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
            if (dir == null) {
                dir = appCtx.getFilesDir();
            }
            if (!dir.exists() && !dir.mkdirs()) {
                VeloLog.i(TAG, "dir check " + dir);
            }
            plainFile = uniqueFile(dir, fileName);
            raf = new java.io.RandomAccessFile(plainFile, "rw");
            ch = raf.getChannel();
        }
        final long[] lastEmit = {0L};
        final int[] lastPct = {-2};
        boolean ok = false;
        long written;
        try {
            VeloLog.i(TAG, "parallel " + parts + " parts, " + total + " bytes");
            written = VeloParallelFetch.run(ch, body, total, parts,
                    new VeloParallelFetch.RangeOpener() {
                        @Override
                        public InputStream openRange(long start, long end) throws IOException {
                            return address.openRange(start, end);
                        }
                    },
                    new VeloParallelFetch.Progress() {
                        @Override
                        public void onProgress(long done, long all, int liveParts) {
                            status.downloadedBytes = done;
                            int pct = (int) Math.min(99L, done * 100L / Math.max(1L, all));
                            status.completedSegments = pct;
                            long now = SystemClock.elapsedRealtime();
                            synchronized (lastEmit) {
                                if (!VeloDownloadNotifier.shouldEmitProgressUpdate(lastEmit[0], now, lastPct[0], pct)) {
                                    return;
                                }
                                lastEmit[0] = now;
                                lastPct[0] = pct;
                            }
                            VeloDownloadNotifier.notifyProgress(appCtx, notifId, fileName, pct, done, all,
                                    "Đang tải • " + liveParts + " luồng", incognito);
                        }
                    }, status);
            ch.force(false);
            ok = true;
        } finally {
            conn.disconnect();
            try {
                ch.close();
                if (pfd != null) {
                    pfd.close();
                }
                if (raf != null) {
                    raf.close();
                }
            } catch (IOException e) {
                VeloLog.w(TAG, "close", e);
            }
            if (!ok) {
                if (pendingUri != null) {
                    try {
                        appCtx.getContentResolver().delete(pendingUri, null, null);
                    } catch (RuntimeException e) {
                        VeloLog.w(TAG, "cleanup", e);
                    }
                } else if (plainFile != null && plainFile.exists() && !plainFile.delete()) {
                    VeloLog.i(TAG, "partial file left " + plainFile);
                }
            }
        }
        if (pendingUri != null) {
            ContentValues done = new ContentValues();
            done.put(MediaStore.Downloads.IS_PENDING, Integer.valueOf(0));
            appCtx.getContentResolver().update(pendingUri, done, null, null);
            return new Result(written, pendingUri.toString());
        }
        Result r = new Result(written, plainFile.getAbsolutePath());
        r.name = plainFile.getName();
        return r;
    }

    /** The real address of a file; asked again from the original link when it stops being valid. */
    static final class LiveAddress {
        private final String url;
        private final String ua;
        private final String referer;
        private final String cookie;
        private final String way;
        private final long total;
        private String current;

        LiveAddress(String url, String current, String ua, String referer, String cookie, String way, long total) {
            this.url = url;
            this.current = current;
            this.ua = ua;
            this.referer = referer;
            this.cookie = cookie;
            this.way = way;
            this.total = total;
        }

        private synchronized String current() {
            return current;
        }

        private InputStream at(String address, long start, long end) throws IOException {
            return openRangeStream(address, ua, referer, address.equals(url) ? cookie : cookieFor(address),
                    start, end, total, way);
        }

        InputStream openRange(long start, long end) throws IOException {
            String used = current();
            try {
                return at(used, start, end);
            } catch (VeloNetRetry.HttpError e) {
                if (used.equals(url) || !(e.code == 401 || e.code == 403 || e.code == 404 || e.code == 410)) {
                    throw e;
                }
                return at(renew(used), start, end);
            }
        }

        private synchronized String renew(String used) throws IOException {
            if (current.equals(used)) { // else another part has just done it
                HttpURLConnection c = open(url, ua, referer, cookie, way);
                current = c.getURL().toString();
                c.disconnect();
            }
            return current;
        }
    }

    /** A stalled part reconnects after this long (it resumes from its last byte). */
    static int rangeReadTimeoutMs = 15_000;

    /** One ranged GET on the final (post-redirect) URL; only an exact 206 for that range is accepted. */
    static InputStream openRangeStream(String url, String ua, String referer, String cookie,
                                       long start, long end, long total) throws IOException {
        return openRangeStream(url, ua, referer, cookie, start, end, total, PLAIN);
    }

    private static InputStream openRangeStream(String url, String ua, String referer, String cookie,
                                               long start, long end, long total, String way) throws IOException {
        final HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setInstanceFollowRedirects(false);
        c.setConnectTimeout(20_000);
        c.setReadTimeout(rangeReadTimeoutMs);
        c.setRequestProperty("Accept-Encoding", "identity");
        c.setRequestProperty("Range", "bytes=" + start + "-" + end);
        if (ua != null && !ua.isEmpty()) c.setRequestProperty("User-Agent", ua);
        if (referer != null && (referer.startsWith("http://") || referer.startsWith("https://"))) {
            c.setRequestProperty("Referer", referer);
            if (WITH_ORIGIN.equals(way)) c.setRequestProperty("Origin", originOf(referer));
        }
        if (cookie != null && !cookie.isEmpty()) c.setRequestProperty("Cookie", cookie);
        int code = c.getResponseCode();
        String cr = c.getHeaderField("Content-Range");
        if (code != 206 || !isExactRange(cr, start, end, total)) {
            c.disconnect();
            throw new VeloNetRetry.HttpError(code == 206 ? 416 : code);
        }
        return new java.io.FilterInputStream(new BufferedInputStream(c.getInputStream(), 65536)) {
            @Override
            public void close() throws IOException {
                try {
                    super.close();
                } finally {
                    c.disconnect();
                }
            }
        };
    }

    /** "bytes 100-199/1000" must match the requested range and the size of the first response. */
    static boolean isExactRange(String contentRange, long start, long end, long total) {
        if (contentRange == null) {
            return false;
        }
        String v = contentRange.trim().toLowerCase(Locale.ROOT);
        return v.equals("bytes " + start + "-" + end + "/" + total);
    }

    private static final String PLAIN = "plain";
    private static final String WITH_ORIGIN = "origin";
    private static final String FROM_ZERO = "from-zero";

    private static String originOf(String page) {
        int slash = page.indexOf('/', page.indexOf("://") + 3);
        return slash > 0 ? page.substring(0, slash) : page;
    }

    /**
     * Video servers differ in what they accept: some refuse an Origin header, others want it, and some answer only
     * to a request for a range, as a video element sends it. A short network break gets more tries.
     */
    static HttpURLConnection openVideo(String url, String ua, String referer, String cookie, String[] wayOut)
            throws IOException {
        String[] ways = {PLAIN, WITH_ORIGIN, FROM_ZERO};
        IOException first = null;
        int breaks = 0;
        for (int i = 0; i < ways.length; ) {
            try {
                HttpURLConnection c = open(url, ua, referer, cookie, ways[i]);
                wayOut[0] = ways[i];
                return c;
            } catch (VeloNetRetry.HttpError e) {
                first = first == null ? e : first;
                if (!VeloNetRetry.isFinal(e) || e.code == 404 || e.code == 410) {
                    break;
                }
                i++;
            } catch (IOException e) {
                if (++breaks >= 3) {
                    throw e;
                }
                try {
                    Thread.sleep(2L * VeloNetRetry.stepMs * breaks);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw e;
                }
            }
        }
        throw first;
    }

    /** The first bytes of a "video": a playlist goes to the stream downloader, a web page is an error page. */
    static void checkVideoHead(byte[] head) throws IOException {
        String t = new String(head, java.nio.charset.StandardCharsets.ISO_8859_1);
        if (VeloYoutubeExtractor.looksLikeHlsPlaylist(head) || VeloDash.looksLike(t)) {
            throw new PlaylistException();
        }
        if ("text/html".equals(VeloFileType.sniff(head, head.length))) {
            throw new VeloNetRetry.Told("Link này là trang web, không phải tệp video. Phát video rồi tải lại.");
        }
    }

    /** GET with the page's headers; follows redirects itself (HttpURLConnection will not cross http/https). */
    private static HttpURLConnection open(String url, String ua, String referer, String cookie, String way)
            throws IOException {
        String cur = url;
        String curCookie = cookie;
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            HttpURLConnection c = (HttpURLConnection) new URL(cur).openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(20_000);
            c.setReadTimeout(60_000);
            c.setRequestProperty("Accept-Encoding", "identity");
            if (ua != null && !ua.isEmpty()) c.setRequestProperty("User-Agent", ua);
            if (referer != null && !referer.isEmpty() && (referer.startsWith("http://") || referer.startsWith("https://"))) {
                c.setRequestProperty("Referer", referer);
                if (WITH_ORIGIN.equals(way)) c.setRequestProperty("Origin", originOf(referer));
            }
            if (FROM_ZERO.equals(way)) c.setRequestProperty("Range", "bytes=0-");
            if (curCookie != null && !curCookie.isEmpty()) c.setRequestProperty("Cookie", curCookie);
            int code = c.getResponseCode();
            if (code >= 300 && code < 400 && code != 304) {
                String loc = c.getHeaderField("Location");
                c.disconnect();
                if (loc == null || loc.isEmpty()) {
                    throw new VeloNetRetry.HttpError(code);
                }
                cur = new URL(new URL(cur), loc).toString();
                curCookie = cookieFor(cur);
                continue;
            }
            if (code < 200 || code >= 300) {
                c.disconnect();
                throw new VeloNetRetry.HttpError(code);
            }
            return c;
        }
        throw new IOException("Quá nhiều lần chuyển hướng");
    }

    private static String cookieFor(String url) {
        try {
            return android.webkit.CookieManager.getInstance().getCookie(url);
        } catch (RuntimeException e) {
            return null;
        }
    }

    static String pickMime(String header, String hint, String fileName) {
        String byName = VeloFileType.mimeForName(fileName);
        if (byName != null) {
            return byName;
        }
        String m = header;
        if (m != null) {
            int semi = m.indexOf(';');
            if (semi >= 0) m = m.substring(0, semi);
            m = m.trim().toLowerCase(Locale.ROOT);
        }
        if (TextUtils.isEmpty(m) || "application/octet-stream".equals(m) || "binary/octet-stream".equals(m)) {
            String ext = MimeTypeMap.getFileExtensionFromUrl(fileName.replace(' ', '_'));
            String byExt = TextUtils.isEmpty(ext) ? null
                    : MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext.toLowerCase(Locale.ROOT));
            if (!TextUtils.isEmpty(byExt)) return byExt;
            if (!TextUtils.isEmpty(hint) && hint.indexOf('/') > 0) return hint;
            return "application/octet-stream";
        }
        return m;
    }

    static String sanitizeName(String name) {
        String n = name == null ? "" : name.replaceAll("[\\\\/:*?\"<>|\\x00-\\x1f]+", "_").trim();
        if (n.isEmpty() || ".".equals(n) || "..".equals(n)) {
            n = "velo_download_" + (System.currentTimeMillis() % 100000);
        }
        return n.length() > 150 ? n.substring(n.length() - 150) : n;
    }

    static File uniqueFile(File dir, String name) {
        File f = new File(dir, name);
        if (!f.exists()) return f;
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        for (int i = 1; i < 1000; i++) {
            f = new File(dir, base + " (" + i + ")" + ext);
            if (!f.exists()) return f;
        }
        return new File(dir, System.currentTimeMillis() + "_" + name);
    }
}
