package com.netease.cloudmusic;

import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.provider.MediaStore;
import android.text.TextUtils;
import android.widget.Toast;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicLong;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Pure-Java HLS ({@code .m3u8} / disguised {@code #EXTM3U}) downloader & segment merger:
 * selects highest-bandwidth variant, supports fMP4 {@code #EXT-X-MAP} and {@code AES-128} decryption,
 * and saves a standalone playable video file ({@code .mp4} or {@code .ts}) into Downloads.
 */
public final class VeloHlsDownloader {

    private static final String TAG = "VeloHlsDl";
    private static final int MAX_SEGMENTS = 2400;
    private static final long MAX_TOTAL_BYTES = 1_600L * 1024L * 1024L;

    public static final class SegmentSpec {
        public final String url;
        public final String keyUrl;
        public final byte[] explicitIv;
        public final long sequenceNumber;

        SegmentSpec(String url, String keyUrl, byte[] explicitIv, long sequenceNumber) {
            this.url = url;
            this.keyUrl = keyUrl;
            this.explicitIv = explicitIv;
            this.sequenceNumber = sequenceNumber;
        }
    }

    public static final class ParsedMediaPlaylist {
        public final String initMapUrl;
        public final long mediaSequence;
        public final List<SegmentSpec> segments;

        ParsedMediaPlaylist(String initMapUrl, long mediaSequence, List<SegmentSpec> segments) {
            this.initMapUrl = initMapUrl;
            this.mediaSequence = mediaSequence;
            this.segments = segments;
        }
    }

    public static final class TaskStatus {
        public volatile boolean running = true;
        public volatile boolean failed = false;
        public volatile int totalSegments = 0;
        public volatile int completedSegments = 0;
        public volatile long downloadedBytes = 0L;
        public volatile String localUri = "";
    }

    private static final AtomicLong ID_SEQ = new AtomicLong(-1000L);
    private static final ConcurrentHashMap<Long, TaskStatus> TASKS = new ConcurrentHashMap<Long, TaskStatus>();

    private VeloHlsDownloader() {
    }

    public static boolean isHlsTaskId(long systemDownloadId) {
        return systemDownloadId <= -1000L;
    }

    public static long allocateCustomTaskId() {
        return ID_SEQ.decrementAndGet();
    }

    public static TaskStatus registerCustomTask(long taskId) {
        TaskStatus st = new TaskStatus();
        TASKS.put(Long.valueOf(taskId), st);
        return st;
    }

    public static TaskStatus getTaskStatus(long systemDownloadId) {
        return TASKS.get(Long.valueOf(systemDownloadId));
    }

    public static String selectBestVariantUrl(String basePlaylistUrl, String masterText) {
        if (masterText == null || !masterText.contains("#EXT-X-STREAM-INF")) {
            return null;
        }
        String[] lines = masterText.split("\r?\n");
        String bestUri = null;
        long bestBandwidth = -1L;
        boolean expectVariantLine = false;
        long pendingBw = 0L;

        for (String raw : lines) {
            String line = raw.trim();
            if (line.isEmpty()) {
                continue;
            }
            if (line.startsWith("#EXT-X-STREAM-INF:")) {
                pendingBw = parseLongAttr(line, "BANDWIDTH");
                if (pendingBw <= 0L) {
                    pendingBw = parseLongAttr(line, "AVERAGE-BANDWIDTH");
                }
                expectVariantLine = true;
            } else if (expectVariantLine && line.charAt(0) != '#') {
                String resolved = resolveUri(basePlaylistUrl, line);
                if (resolved != null && pendingBw >= bestBandwidth) {
                    bestBandwidth = pendingBw;
                    bestUri = resolved;
                }
                expectVariantLine = false;
            } else if (line.charAt(0) == '#') {
                // Other comment tag before URI; keep expectVariantLine as-is
            }
        }
        return bestUri;
    }

    public static ParsedMediaPlaylist parseMediaPlaylist(String playlistUrl, String text) {
        if (text == null || !text.trim().startsWith("#EXTM3U")) {
            return null;
        }
        String[] lines = text.split("\r?\n");
        String initMapUrl = null;
        long mediaSeq = 0L;
        String activeKeyUrl = null;
        byte[] activeKeyIv = null;
        List<SegmentSpec> segs = new ArrayList<SegmentSpec>();
        long segIndex = 0L;

        for (String raw : lines) {
            String line = raw.trim();
            if (line.isEmpty()) {
                continue;
            }
            if (line.startsWith("#EXT-X-MEDIA-SEQUENCE:")) {
                try {
                    mediaSeq = Long.parseLong(line.substring(22).trim());
                } catch (NumberFormatException e) {
                    VeloLog.w(TAG, "Invalid EXT-X-MEDIA-SEQUENCE", e);
                }
            } else if (line.startsWith("#EXT-X-MAP:")) {
                String mapUri = parseQuotedAttr(line, "URI");
                if (mapUri != null && !mapUri.isEmpty()) {
                    initMapUrl = resolveUri(playlistUrl, mapUri);
                }
            } else if (line.startsWith("#EXT-X-KEY:")) {
                String method = parseAttrToken(line, "METHOD");
                if ("NONE".equalsIgnoreCase(method)) {
                    activeKeyUrl = null;
                    activeKeyIv = null;
                } else if ("AES-128".equalsIgnoreCase(method)) {
                    String kuri = parseQuotedAttr(line, "URI");
                    activeKeyUrl = (kuri != null && !kuri.isEmpty()) ? resolveUri(playlistUrl, kuri) : null;
                    activeKeyIv = parseHexIv(parseAttrToken(line, "IV"));
                } else {
                    // SAMPLE-AES / DRM unsupported in pure HTTP merger
                    return null;
                }
            } else if (line.charAt(0) != '#') {
                String segUrl = resolveUri(playlistUrl, line);
                if (segUrl != null && segs.size() < MAX_SEGMENTS) {
                    segs.add(new SegmentSpec(segUrl, activeKeyUrl, activeKeyIv, mediaSeq + segIndex));
                    segIndex++;
                }
            }
        }
        if (segs.isEmpty()) {
            return null;
        }
        return new ParsedMediaPlaylist(initMapUrl, mediaSeq, segs);
    }

    public static void startDownload(final Context ctx, final String playlistUrl, final String referer,
                                     final String userAgent, final String cookie,
                                     final String suggestedTitle, final boolean incognito) {
        if (ctx == null || TextUtils.isEmpty(playlistUrl)) {
            return;
        }
        VeloDownloadNotifier.ensureNotificationPermissionIfNeeded(ctx);
        final Context appCtx = ctx.getApplicationContext();
        final Handler ui = new Handler(Looper.getMainLooper());
        final long taskId = ID_SEQ.decrementAndGet();
        final int notifId = VeloDownloadNotifier.notifIdForTask(taskId);
        final long ts = System.currentTimeMillis();
        final String initialName = VeloVideoSniffer.suggestFileName(playlistUrl, suggestedTitle, true);
        final TaskStatus status = new TaskStatus();
        TASKS.put(Long.valueOf(taskId), status);

        final BrowserStorage storage = new BrowserStorage(appCtx.getFilesDir());
        storage.recordDownload(new BrowserStorage.DownloadItem(
                initialName, playlistUrl, ts, taskId, -1L, ""), incognito);
        VeloDownloadNotifier.notifyProgress(appCtx, notifId, initialName, -1, 0L, -1L,
                "Đang chuẩn bị luồng video", incognito);
        Toast.makeText(ctx, "Đang tải & ghép luồng video: " + initialName, Toast.LENGTH_SHORT).show();

        Thread worker = VeloExecutors.newThread("VeloHlsMerger", new Runnable() {
            @Override
            public void run() {
                try {
                    Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
                } catch (RuntimeException e) {
                    VeloLog.w(TAG, "Thread priority skipped", e);
                }
                executeHlsMerge(appCtx, ui, storage, status, notifId, playlistUrl, referer, userAgent,
                        cookie, initialName, ts, incognito);
            }
        });
        worker.setDaemon(true);
        worker.start();
    }

    private static void executeHlsMerge(final Context appCtx, Handler ui, BrowserStorage storage,
                                        final TaskStatus status, int notifId, String playlistUrl, String referer,
                                        String ua, String cookie, final String initialName,
                                        long ts, boolean incognito) {
        OutputStream out = null;
        Uri pendingMediaUri = null;
        File fallbackFile = null;
        try {
            String m3u8Text = new String(fetchBytes(playlistUrl, referer, ua, cookie, 2 * 1024 * 1024),
                    StandardCharsets.UTF_8);
            String activePlaylistUrl = playlistUrl;
            String bestVariant = selectBestVariantUrl(playlistUrl, m3u8Text);
            if (bestVariant != null) {
                activePlaylistUrl = bestVariant;
                m3u8Text = new String(fetchBytes(activePlaylistUrl, referer, ua, cookie, 2 * 1024 * 1024),
                        StandardCharsets.UTF_8);
            }
            ParsedMediaPlaylist media = parseMediaPlaylist(activePlaylistUrl, m3u8Text);
            if (media == null || media.segments.isEmpty()) {
                throw new IOException("Unsupported or empty HLS playlist");
            }
            status.totalSegments = media.segments.size();
            boolean isFmp4 = media.initMapUrl != null && !media.initMapUrl.isEmpty();
            String finalName = initialName;
            if (isFmp4 && finalName.endsWith(".ts")) {
                finalName = finalName.substring(0, finalName.length() - 3) + ".mp4";
            }
            String mime = isFmp4 ? "video/mp4" : "video/mp2t";

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.Downloads.DISPLAY_NAME, finalName);
                cv.put(MediaStore.Downloads.MIME_TYPE, mime);
                cv.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                cv.put(MediaStore.Downloads.IS_PENDING, Integer.valueOf(1));
                pendingMediaUri = appCtx.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                if (pendingMediaUri != null) {
                    out = appCtx.getContentResolver().openOutputStream(pendingMediaUri);
                }
            }
            if (out == null) {
                File dir = appCtx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
                if (dir == null) {
                    dir = appCtx.getFilesDir();
                }
                if (!dir.exists() && !dir.mkdirs()) {
                    VeloLog.i(TAG, "HLS output dir check: " + dir);
                }
                fallbackFile = new File(dir, finalName);
                out = new FileOutputStream(fallbackFile);
            }

            out = new BufferedOutputStream(out, 131072);
            if (isFmp4) {
                byte[] initBytes = fetchBytes(media.initMapUrl, referer, ua, cookie, 16 * 1024 * 1024);
                out.write(initBytes);
                status.downloadedBytes += initBytes.length;
            }

            // 4-thread parallel sliding-window HLS segment fetcher & AES-128 decryptor (max 8 segments in RAM)
            final Map<String, byte[]> keyCache = new ConcurrentHashMap<String, byte[]>(4);
            final String fRef = referer;
            final String fUa = ua;
            final String fCk = cookie;
            final int totalSegs = media.segments.size();
            final int poolThreads = Math.min(4, Math.max(1, totalSegs));
            final int maxWindow = 8;
            ExecutorService pool = Executors.newFixedThreadPool(poolThreads, new ThreadFactory() {
                @Override
                public Thread newThread(Runnable r) {
                    Thread t = VeloExecutors.newThread("VeloHlsSegW", r);
                    t.setDaemon(true);
                    return t;
                }
            });
            try {
                ArrayDeque<Future<byte[]>> window = new ArrayDeque<Future<byte[]>>(maxWindow);
                int nextSubmit = 0;
                long lastEmitMs = 0L;
                long speedStartMs = System.currentTimeMillis();
                long speedStartBytes = status.downloadedBytes;
                String speedText = "";
                int lastNotifPct = -2;

                for (int writeIdx = 0; writeIdx < totalSegs; writeIdx++) {
                    while (nextSubmit < totalSegs && window.size() < maxWindow) {
                        final SegmentSpec seg = media.segments.get(nextSubmit++);
                        window.addLast(pool.submit(new Callable<byte[]>() {
                            @Override
                            public byte[] call() throws Exception {
                                byte[] segBytes = fetchBytes(seg.url, fRef, fUa, fCk, 32 * 1024 * 1024);
                                if (seg.keyUrl != null) {
                                    byte[] key = keyCache.get(seg.keyUrl);
                                    if (key == null) {
                                        key = fetchBytes(seg.keyUrl, fRef, fUa, fCk, 256);
                                        keyCache.put(seg.keyUrl, key);
                                    }
                                    segBytes = decryptAes128(segBytes, key, seg.explicitIv, seg.sequenceNumber);
                                }
                                return segBytes;
                            }
                        }));
                    }
                    if (status.downloadedBytes > MAX_TOTAL_BYTES) {
                        throw new IOException("HLS size exceeded safety cap");
                    }
                    byte[] readySeg;
                    try {
                        readySeg = window.removeFirst().get();
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw new IOException("HLS segment interrupted", ie);
                    } catch (ExecutionException ee) {
                        Throwable cause = ee.getCause();
                        if (cause instanceof IOException) throw (IOException) cause;
                        if (cause instanceof GeneralSecurityException) throw (GeneralSecurityException) cause;
                        throw new IOException("HLS segment worker error", cause);
                    }
                    out.write(readySeg);
                    status.downloadedBytes += readySeg.length;
                    status.completedSegments = writeIdx + 1;
                    int pct = Math.min(99, (status.completedSegments * 100) / Math.max(1, status.totalSegments));
                    long now = System.currentTimeMillis();
                    if (VeloDownloadNotifier.shouldEmitProgressUpdate(lastEmitMs, now, lastNotifPct, pct)) {
                        long dt = now - speedStartMs;
                        if (dt >= 450L) {
                            speedText = VeloDownloadNotifier.formatSpeedBytesPerSec(
                                    status.downloadedBytes - speedStartBytes, dt);
                            speedStartMs = now;
                            speedStartBytes = status.downloadedBytes;
                        }
                        lastEmitMs = now;
                        lastNotifPct = pct;
                        String phase = !speedText.isEmpty()
                                ? ("Đang ghép video • " + speedText)
                                : "Đang ghép video HLS";
                        VeloDownloadNotifier.notifyProgress(appCtx, notifId, finalName, pct,
                                status.downloadedBytes, -1L, phase, incognito);
                    }
                }
            } finally {
                pool.shutdownNow();
            }
            out.flush();
            out.close();
            out = null;

            String savedUri = "";
            if (pendingMediaUri != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ContentValues done = new ContentValues();
                done.put(MediaStore.Downloads.IS_PENDING, Integer.valueOf(0));
                appCtx.getContentResolver().update(pendingMediaUri, done, null, null);
                savedUri = pendingMediaUri.toString();
            } else if (fallbackFile != null) {
                savedUri = fallbackFile.getAbsolutePath();
            }
            status.localUri = savedUri;
            status.running = false;
            storage.updateDownloadCompletion(ts, initialName, status.downloadedBytes, savedUri, incognito);
            VeloDownloadNotifier.notifyCompleted(appCtx, notifId, finalName, status.downloadedBytes, incognito);
            final String toastName = finalName;
            ui.post(new Runnable() {
                @Override
                public void run() {
                    Toast.makeText(appCtx, "Đã tải xong video: " + toastName, Toast.LENGTH_SHORT).show();
                }
            });
        } catch (IOException | GeneralSecurityException | RuntimeException e) {
            VeloLog.w(TAG, "HLS download failed", e);
            status.failed = true;
            status.running = false;
            VeloDownloadNotifier.notifyFailed(appCtx, notifId, initialName,
                    "Tải luồng video HLS thất bại", incognito);
            if (out != null) {
                try {
                    out.close();
                } catch (IOException closeErr) {
                    VeloLog.w(TAG, "Closing HLS output stream", closeErr);
                }
            }
            if (pendingMediaUri != null) {
                try {
                    appCtx.getContentResolver().delete(pendingMediaUri, null, null);
                } catch (RuntimeException delErr) {
                    VeloLog.w(TAG, "Cleanup pending MediaStore entry", delErr);
                }
            }
            if (fallbackFile != null && fallbackFile.exists() && !fallbackFile.delete()) {
                VeloLog.i(TAG, "Temp HLS file cleanup pending");
            }
            ui.post(new Runnable() {
                @Override
                public void run() {
                    Toast.makeText(appCtx, "Tải luồng HLS thất bại hoặc bị chặn DRM", Toast.LENGTH_SHORT).show();
                }
            });
        }
    }

    private static byte[] decryptAes128(byte[] cipherBytes, byte[] key, byte[] explicitIv, long seq)
            throws GeneralSecurityException {
        if (key == null || key.length != 16) {
            throw new GeneralSecurityException("Invalid AES-128 key length");
        }
        byte[] iv = explicitIv;
        if (iv == null || iv.length != 16) {
            iv = new byte[16];
            long v = seq;
            for (int i = 15; i >= 8; i--) {
                iv[i] = (byte) (v & 0xFFL);
                v >>>= 8;
            }
        }
        Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
        return cipher.doFinal(cipherBytes);
    }

    private static final int MAX_FETCH_ATTEMPTS = 4;

    /** Fetches with retries: a single dropped segment must not abort a download of hundreds of segments. */
    private static byte[] fetchBytes(String urlStr, String referer, String ua, String cookie, int maxBytes)
            throws IOException {
        IOException last = null;
        for (int attempt = 1; attempt <= MAX_FETCH_ATTEMPTS; attempt++) {
            try {
                return fetchBytesOnce(urlStr, referer, ua, cookie, maxBytes);
            } catch (HttpStatusException e) {
                if (!VeloYoutubeExtractor.isRetryableHttp(e.code)) {
                    throw e;
                }
                last = e;
            } catch (IOException e) {
                if (e.getMessage() != null && e.getMessage().startsWith("Segment exceeds")) {
                    throw e;
                }
                last = e;
            }
            try {
                Thread.sleep(600L * attempt);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                throw new IOException("Interrupted while retrying " + urlStr, ie);
            }
        }
        throw last != null ? last : new IOException("Fetch failed: " + urlStr);
    }

    private static final class HttpStatusException extends IOException {
        final int code;

        HttpStatusException(int code, String url) {
            super("HTTP " + code + " for " + url);
            this.code = code;
        }
    }

    private static byte[] fetchBytesOnce(String urlStr, String referer, String ua, String cookie, int maxBytes)
            throws IOException {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setInstanceFollowRedirects(true);
            conn.setConnectTimeout(10_000);
            conn.setReadTimeout(15_000);
            if (!TextUtils.isEmpty(ua)) {
                conn.setRequestProperty("User-Agent", ua);
            }
            if (!TextUtils.isEmpty(referer)) {
                conn.setRequestProperty("Referer", referer);
                String origin = extractOriginHeader(referer);
                if (!origin.isEmpty()) {
                    conn.setRequestProperty("Origin", origin);
                }
            }
            if (!TextUtils.isEmpty(cookie)) {
                conn.setRequestProperty("Cookie", cookie);
            }
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                conn.disconnect();
                throw new HttpStatusException(code, urlStr);
            }
            // Do NOT call conn.disconnect() on 2xx: closing InputStream cleanly returns the warm TLS socket to Android's keep-alive pool
            try (InputStream in = new BufferedInputStream(conn.getInputStream(), 32768)) {
                ByteArrayOutputStream baos = new ByteArrayOutputStream(65536);
                byte[] buf = new byte[16384];
                int r;
                while ((r = in.read(buf)) != -1) {
                    if (baos.size() + r > maxBytes) {
                        throw new IOException("Segment exceeds maxBytes");
                    }
                    baos.write(buf, 0, r);
                }
                return baos.toByteArray();
            }
        } catch (IOException e) {
            if (conn != null) {
                conn.disconnect();
            }
            throw e;
        }
    }

    private static String extractOriginHeader(String referer) {
        if (referer == null) return "";
        int scheme = referer.indexOf("://");
        if (scheme <= 0) return "";
        int slash = referer.indexOf('/', scheme + 3);
        return slash > 0 ? referer.substring(0, slash) : referer;
    }

    private static String resolveUri(String baseUrl, String ref) {
        if (ref == null || ref.isEmpty()) {
            return null;
        }
        if (ref.startsWith("http://") || ref.startsWith("https://")) {
            return ref;
        }
        try {
            return new URI(baseUrl).resolve(ref).toString();
        } catch (Exception e) {
            VeloLog.w(TAG, "Relative HLS URI fallback: " + ref, e);
            int slash = baseUrl != null ? baseUrl.lastIndexOf('/') : -1;
            if (slash > 7) {
                return baseUrl.substring(0, slash + 1) + (ref.startsWith("/") ? ref.substring(1) : ref);
            }
            return null;
        }
    }

    private static long parseLongAttr(String tagLine, String key) {
        String tok = parseAttrToken(tagLine, key);
        if (tok == null) {
            return -1L;
        }
        try {
            return Long.parseLong(tok);
        } catch (NumberFormatException e) {
            return -1L;
        }
    }

    private static String parseQuotedAttr(String tagLine, String key) {
        String needle = key + "=\"";
        int idx = tagLine.indexOf(needle);
        if (idx < 0) {
            return null;
        }
        int start = idx + needle.length();
        int end = tagLine.indexOf('"', start);
        return end > start ? tagLine.substring(start, end) : null;
    }

    private static String parseAttrToken(String tagLine, String key) {
        String needle = key + "=";
        int idx = tagLine.indexOf(needle);
        if (idx < 0) {
            return null;
        }
        int start = idx + needle.length();
        if (start < tagLine.length() && tagLine.charAt(start) == '"') {
            int end = tagLine.indexOf('"', start + 1);
            return end > start ? tagLine.substring(start + 1, end) : null;
        }
        int comma = tagLine.indexOf(',', start);
        return (comma >= 0 ? tagLine.substring(start, comma) : tagLine.substring(start)).trim();
    }

    private static byte[] parseHexIv(String rawIv) {
        if (rawIv == null) {
            return null;
        }
        String hex = rawIv.trim();
        if (hex.startsWith("0x") || hex.startsWith("0X")) {
            hex = hex.substring(2);
        }
        if (hex.length() == 0 || hex.length() > 32) {
            return null;
        }
        while (hex.length() < 32) {
            hex = "0" + hex;
        }
        byte[] out = new byte[16];
        try {
            for (int i = 0; i < 16; i++) {
                out[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
            }
            return out;
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
