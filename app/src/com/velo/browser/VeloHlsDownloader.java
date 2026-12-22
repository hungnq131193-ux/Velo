package com.velo.browser;

import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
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
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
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
    private static final int MAX_SEGMENTS = 20_000; // 1.3.5: 2400 cut a film in 2-second pieces at 80 minutes
    private static final long MAX_TOTAL_BYTES = 1_600L * 1024L * 1024L;

    public static final class SegmentSpec {
        public final String url;
        public final String keyUrl;
        public final byte[] explicitIv;
        public final long sequenceNumber;
        /** (1.1.8) #EXT-X-BYTERANGE: first byte and length inside {@link #url}, or -1 for the whole file. */
        public final long rangeStart;
        public final long rangeLength;

        SegmentSpec(String url, String keyUrl, byte[] explicitIv, long sequenceNumber) {
            this(url, keyUrl, explicitIv, sequenceNumber, -1L, -1L);
        }

        SegmentSpec(String url, String keyUrl, byte[] explicitIv, long sequenceNumber, long rangeStart,
                    long rangeLength) {
            this.url = url;
            this.keyUrl = keyUrl;
            this.explicitIv = explicitIv;
            this.sequenceNumber = sequenceNumber;
            this.rangeStart = rangeStart;
            this.rangeLength = rangeLength;
        }
    }

    public static final class ParsedMediaPlaylist {
        public final String initMapUrl;
        public final long mediaSequence;
        public final List<SegmentSpec> segments;
        /** (1.1.8) BYTERANGE of the init map, {start, length} or null. */
        public long[] initMapRange;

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
        /** (1.3.5) What happens now when there is no percentage ("Đang ghép hình và tiếng"); "" while downloading. */
        public volatile String stage = "";
    }

    /** (1.3.5) Starts at the clock: ids are saved with the list, and a new run must not reuse those of the last. */
    private static final AtomicLong ID_SEQ = new AtomicLong(-1000L - System.currentTimeMillis());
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

    /**
     * (1.1.8) Best variant plus its separate audio rendition: {videoPlaylistUrl, audioPlaylistUrlOrNull}, or
     * null for a media playlist. Without the audio playlist such streams downloaded silent.
     */
    public static String[] selectBestVariantWithAudio(String basePlaylistUrl, String masterText) {
        String video = selectBestVariantUrl(basePlaylistUrl, masterText);
        if (video == null) {
            return null;
        }
        String[] lines = masterText.split("\r?\n");
        String group = null;
        boolean nextIsUri = false;
        String pendingGroup = null;
        long bestBw = -1L;
        for (String raw : lines) {
            String line = raw.trim();
            if (line.startsWith("#EXT-X-STREAM-INF:")) {
                long bw = parseLongAttr(line, "BANDWIDTH");
                pendingGroup = bw >= bestBw ? parseAttrToken(line, "AUDIO") : null;
                nextIsUri = bw >= bestBw;
                if (bw >= bestBw) {
                    bestBw = bw;
                }
            } else if (nextIsUri && !line.isEmpty() && line.charAt(0) != '#') {
                if (video.equals(resolveUri(basePlaylistUrl, line))) {
                    group = pendingGroup;
                }
                nextIsUri = false;
            }
        }
        String audio = null;
        if (group != null) {
            String fallback = null;
            for (String raw : lines) {
                String line = raw.trim();
                if (!line.startsWith("#EXT-X-MEDIA:") || !"AUDIO".equalsIgnoreCase(parseAttrToken(line, "TYPE"))
                        || !group.equals(parseAttrToken(line, "GROUP-ID"))) {
                    continue;
                }
                String uri = parseQuotedAttr(line, "URI");
                if (uri == null || uri.isEmpty()) {
                    continue;
                }
                String resolved = resolveUri(basePlaylistUrl, uri);
                if ("YES".equalsIgnoreCase(parseAttrToken(line, "DEFAULT"))) {
                    audio = resolved;
                    break;
                }
                if (fallback == null) {
                    fallback = resolved;
                }
            }
            if (audio == null) {
                audio = fallback;
            }
        }
        return new String[]{video, audio};
    }

    public static ParsedMediaPlaylist parseMediaPlaylist(String playlistUrl, String text) {
        if (text == null || !text.trim().startsWith("#EXTM3U")) {
            return null;
        }
        String[] lines = text.split("\r?\n");
        String initMapUrl = null;
        long[] initMapRange = null;
        long mediaSeq = 0L;
        String activeKeyUrl = null;
        byte[] activeKeyIv = null;
        List<SegmentSpec> segs = new ArrayList<SegmentSpec>();
        long segIndex = 0L;
        long pendingRangeLen = -1L;
        long pendingRangeStart = -1L;
        String lastRangeUrl = null;
        long lastRangeEnd = 0L;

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
                    long[] br = parseByteRange(parseQuotedAttr(line, "BYTERANGE"), 0L);
                    initMapRange = br;
                }
            } else if (line.startsWith("#EXT-X-BYTERANGE:")) {
                long[] br = parseByteRange(line.substring(17).trim(), -1L);
                if (br != null) {
                    pendingRangeLen = br[1];
                    pendingRangeStart = br[0];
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
                    long rs = -1L;
                    long rl = -1L;
                    if (pendingRangeLen > 0L) {
                        rl = pendingRangeLen;
                        // No "@offset": continues right after the previous range of the same resource.
                        rs = pendingRangeStart >= 0L ? pendingRangeStart
                                : (segUrl.equals(lastRangeUrl) ? lastRangeEnd : 0L);
                        lastRangeUrl = segUrl;
                        lastRangeEnd = rs + rl;
                    }
                    segs.add(new SegmentSpec(segUrl, activeKeyUrl, activeKeyIv, mediaSeq + segIndex, rs, rl));
                    segIndex++;
                }
                pendingRangeLen = -1L;
                pendingRangeStart = -1L;
            }
        }
        if (segs.isEmpty()) {
            return null;
        }
        ParsedMediaPlaylist out = new ParsedMediaPlaylist(initMapUrl, mediaSeq, segs);
        out.initMapRange = initMapRange;
        return out;
    }

    /** "len@start" or "len" → {start, len}; a missing start becomes {@code defaultStart}. */
    static long[] parseByteRange(String v, long defaultStart) {
        if (v == null || v.isEmpty()) {
            return null;
        }
        try {
            int at = v.indexOf('@');
            long len = Long.parseLong((at >= 0 ? v.substring(0, at) : v).trim());
            long start = at >= 0 ? Long.parseLong(v.substring(at + 1).trim()) : defaultStart;
            return len > 0L ? new long[]{start, len} : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * (1.1.8) Offset of the real MPEG-TS data. Some sites disguise segments as images by prepending a
     * PNG/JPEG/GIF header; merged as-is the video does not play. Returns 0 when it already starts with the
     * sync byte or when no TS sync run (0x47 every 188 bytes) is found.
     */
    static int tsSyncOffset(byte[] b) {
        if (b == null || b.length < 188 * 3 || (b[0] == 0x47 && b[188] == 0x47)) {
            return 0;
        }
        int limit = Math.min(b.length - 188 * 2, 256 * 1024);
        for (int i = 1; i < limit; i++) {
            if (b[i] == 0x47 && b[i + 188] == 0x47 && b[i + 376] == 0x47) {
                return i;
            }
        }
        return 0;
    }

    static byte[] stripTsDisguise(byte[] b) {
        int off = tsSyncOffset(b);
        if (off <= 0) {
            return b;
        }
        byte[] out = new byte[b.length - off];
        System.arraycopy(b, off, out, 0, out.length);
        return out;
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
        File cache = appCtx.getCacheDir();
        File tmpVideo = new File(cache, "hls_v_" + ts + ".bin");
        File tmpAudio = new File(cache, "hls_a_" + ts + ".bin");
        File tmpMp4 = new File(cache, "hls_mux_" + ts + ".mp4");
        String finalName = initialName;
        try {
            String m3u8Text = new String(fetchBytes(playlistUrl, referer, ua, cookie, 2 * 1024 * 1024, -1L, -1L),
                    StandardCharsets.UTF_8);
            String videoPlaylist = playlistUrl;
            String audioPlaylist = null;
            String[] variant = selectBestVariantWithAudio(playlistUrl, m3u8Text);
            if (variant != null) {
                videoPlaylist = variant[0];
                audioPlaylist = variant[1];
                m3u8Text = new String(fetchBytes(videoPlaylist, referer, ua, cookie, 2 * 1024 * 1024, -1L, -1L),
                        StandardCharsets.UTF_8);
            }
            ParsedMediaPlaylist media = parseMediaPlaylist(videoPlaylist, m3u8Text);
            if (media == null || media.segments.isEmpty()) {
                throw new IOException("Unsupported or empty HLS playlist");
            }
            ParsedMediaPlaylist audio = null;
            if (audioPlaylist != null && !audioPlaylist.equals(videoPlaylist)) {
                try {
                    audio = parseMediaPlaylist(audioPlaylist, new String(fetchBytes(audioPlaylist, referer, ua,
                            cookie, 2 * 1024 * 1024, -1L, -1L), StandardCharsets.UTF_8));
                } catch (IOException e) {
                    VeloLog.w(TAG, "HLS audio rendition unavailable", e);
                }
            }
            status.totalSegments = media.segments.size() + (audio != null ? audio.segments.size() : 0);
            String base = stripExtension(initialName);

            writeSegments(appCtx, status, notifId, base + ".mp4", media, tmpVideo, referer, ua, cookie,
                    incognito, 0);
            if (audio != null) {
                writeSegments(appCtx, status, notifId, base + ".mp4", audio, tmpAudio, referer, ua, cookie,
                        incognito, media.segments.size());
            }
            VeloDownloadNotifier.notifyStage(appCtx, notifId, base + ".mp4", status, "Đang tạo tệp MP4", incognito);

            // MP4 plays everywhere (gallery, share). Keep the raw stream when the phone cannot remux it.
            File ready;
            String mime;
            if (remuxToMp4(tmpVideo, audio != null ? tmpAudio : tmpVideo, tmpMp4)) {
                ready = tmpMp4;
                finalName = base + ".mp4";
                mime = "video/mp4";
            } else {
                boolean fmp4 = media.initMapUrl != null && !media.initMapUrl.isEmpty();
                ready = tmpVideo;
                finalName = base + (fmp4 ? ".mp4" : ".ts");
                mime = fmp4 ? "video/mp4" : "video/mp2t";
                if (audio != null) {
                    final String n = finalName;
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            Toast.makeText(appCtx, "Không ghép được âm thanh riêng: đã lưu phần hình " + n,
                                    Toast.LENGTH_LONG).show();
                        }
                    });
                }
            }
            long bytes = ready.length();
            VeloDownloadNotifier.notifyStage(appCtx, notifId, finalName, status, "Đang lưu vào máy", incognito);
            String savedUri = VeloYoutubeExtractor.saveFileToDownloads(appCtx, ready, finalName, mime);
            status.downloadedBytes = bytes;
            status.completedSegments = status.totalSegments;
            status.localUri = savedUri;
            status.running = false;
            storage.updateDownloadCompletion(ts, initialName, finalName, bytes, savedUri, incognito);
            VeloDownloadNotifier.notifyCompleted(appCtx, notifId, finalName, bytes, incognito);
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
            final boolean blocked = e instanceof HttpStatusException
                    && (((HttpStatusException) e).code == 403 || ((HttpStatusException) e).code == 401);
            VeloDownloadNotifier.notifyFailed(appCtx, notifId, initialName,
                    blocked ? "Trang chặn tải luồng video (403)" : "Tải luồng video HLS thất bại", incognito);
            ui.post(new Runnable() {
                @Override
                public void run() {
                    Toast.makeText(appCtx, blocked ? "Trang không cho tải luồng này (bị chặn 403)"
                            : "Tải luồng HLS thất bại (mạng ngắt, DRM hoặc playlist lạ)", Toast.LENGTH_SHORT).show();
                }
            });
        } finally {
            for (File f : new File[]{tmpVideo, tmpAudio, tmpMp4}) {
                if (f.exists() && !f.delete()) {
                    VeloLog.i(TAG, "HLS temp cleanup pending: " + f.getName());
                }
            }
        }
    }

    static String stripExtension(String name) {
        if (name == null || name.isEmpty()) {
            return "video";
        }
        int dot = name.lastIndexOf('.');
        return dot > 0 && name.length() - dot <= 5 ? name.substring(0, dot) : name;
    }

    /**
     * Downloads every segment of {@code media} (4 workers, 8 segments in flight, AES-128, BYTERANGE, disguise
     * stripping) and writes them in order to {@code outFile}. {@code doneBefore} counts segments of earlier
     * playlists for the overall progress.
     */
    private static void writeSegments(final Context appCtx, final TaskStatus status, int notifId, String shownName,
                                      ParsedMediaPlaylist media, File outFile, String referer, String ua,
                                      String cookie, boolean incognito, int doneBefore)
            throws IOException, GeneralSecurityException {
        final boolean isFmp4 = media.initMapUrl != null && !media.initMapUrl.isEmpty();
        OutputStream out = new BufferedOutputStream(new FileOutputStream(outFile, false), 131072);
        try {
            if (isFmp4) {
                long[] mr = media.initMapRange;
                byte[] initBytes = fetchBytes(media.initMapUrl, referer, ua, cookie, 16 * 1024 * 1024,
                        mr != null ? mr[0] : -1L, mr != null ? mr[1] : -1L);
                out.write(initBytes);
                status.downloadedBytes += initBytes.length;
            }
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
                                byte[] segBytes = fetchBytes(seg.url, fRef, fUa, fCk, 32 * 1024 * 1024,
                                        seg.rangeStart, seg.rangeLength);
                                if (seg.keyUrl != null) {
                                    byte[] key = keyCache.get(seg.keyUrl);
                                    if (key == null) {
                                        key = fetchBytes(seg.keyUrl, fRef, fUa, fCk, 256, -1L, -1L);
                                        keyCache.put(seg.keyUrl, key);
                                    }
                                    segBytes = decryptAes128(segBytes, key, seg.explicitIv, seg.sequenceNumber);
                                }
                                return isFmp4 ? segBytes : stripTsDisguise(segBytes);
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
                    status.completedSegments = doneBefore + writeIdx + 1;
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
                                ? ("Đang tải video • " + speedText)
                                : "Đang tải video HLS";
                        VeloDownloadNotifier.notifyProgress(appCtx, notifId, shownName, pct,
                                status.downloadedBytes, -1L, phase, incognito);
                    }
                }
            } finally {
                pool.shutdownNow();
            }
            out.flush();
        } finally {
            out.close();
        }
    }

    /**
     * (1.1.8) Copies the video track of {@code videoSrc} and, when present, the audio track of
     * {@code audioSrc} (may be the same file) into a regular MP4. Timestamps start at 0 and jumps back of
     * more than a second (#EXT-X-DISCONTINUITY, inserted clips) are folded forward. Returns false when the
     * phone cannot read or write these codecs; the caller then keeps the raw stream.
     */
    static boolean remuxToMp4(File videoSrc, File audioSrc, File outFile) {
        MediaExtractor v = new MediaExtractor();
        MediaExtractor a = null;
        MediaMuxer muxer = null;
        boolean started = false;
        try {
            v.setDataSource(videoSrc.getAbsolutePath());
            int vt = trackWithPrefix(v, "video/");
            if (vt < 0) {
                return false;
            }
            int at = -1;
            if (audioSrc != null && audioSrc.exists() && audioSrc.length() > 0) {
                a = new MediaExtractor();
                a.setDataSource(audioSrc.getAbsolutePath());
                at = trackWithPrefix(a, "audio/");
            }
            v.selectTrack(vt);
            muxer = new MediaMuxer(outFile.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            MediaFormat vf = v.getTrackFormat(vt);
            int vd = muxer.addTrack(vf);
            int ad = -1;
            if (at >= 0) {
                a.selectTrack(at);
                ad = muxer.addTrack(a.getTrackFormat(at));
            }
            muxer.start();
            started = true;
            int maxIn = 2 * 1024 * 1024;
            if (vf.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                maxIn = Math.max(maxIn, vf.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE));
            }
            ByteBuffer buf = ByteBuffer.allocate(Math.min(maxIn, 16 * 1024 * 1024));
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            long vBase = v.getSampleTime();
            long aBase = at >= 0 ? a.getSampleTime() : -1L;
            long base = Math.max(0L, aBase >= 0L ? Math.min(vBase, aBase) : vBase);
            TimeFolder vFold = new TimeFolder(base);
            TimeFolder aFold = new TimeFolder(base);
            boolean vDone = false;
            boolean aDone = at < 0;
            long samples = 0;
            while (!vDone || !aDone) {
                long vtNext = vDone ? Long.MAX_VALUE : vFold.peek(v.getSampleTime());
                long atNext = aDone ? Long.MAX_VALUE : aFold.peek(a.getSampleTime());
                if (!vDone && v.getSampleTime() < 0) {
                    vDone = true;
                    continue;
                }
                if (!aDone && a.getSampleTime() < 0) {
                    aDone = true;
                    continue;
                }
                boolean takeVideo = vtNext <= atNext;
                MediaExtractor ext = takeVideo ? v : a;
                TimeFolder fold = takeVideo ? vFold : aFold;
                int size = ext.readSampleData(buf, 0);
                if (size < 0) {
                    if (takeVideo) {
                        vDone = true;
                    } else {
                        aDone = true;
                    }
                    continue;
                }
                int flags = (ext.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_SYNC) != 0
                        ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
                info.set(0, size, fold.take(ext.getSampleTime()), flags);
                muxer.writeSampleData(takeVideo ? vd : ad, buf, info);
                samples++;
                ext.advance();
            }
            muxer.stop();
            started = false;
            return samples > 0 && outFile.length() > 1024;
        } catch (IOException | RuntimeException e) {
            VeloLog.w(TAG, "MP4 remux not possible, keeping the raw stream", e);
            return false;
        } finally {
            v.release();
            if (a != null) {
                a.release();
            }
            if (muxer != null) {
                try {
                    if (started) {
                        muxer.stop();
                    }
                } catch (RuntimeException e) {
                    VeloLog.i(TAG, "muxer stop after failure: " + e.getMessage());
                }
                try {
                    muxer.release();
                } catch (RuntimeException e) {
                    VeloLog.w(TAG, "muxer release", e);
                }
            }
        }
    }

    /**
     * Maps stream timestamps to MP4 time: subtracts the first timestamp and, after a jump back of more than
     * one second (a discontinuity), continues from where the track was. Small reorderings (B-frames) pass.
     */
    static final class TimeFolder {
        private final long base;
        private long offset;
        private long last = Long.MIN_VALUE;

        TimeFolder(long base) {
            this.base = base;
        }

        long peek(long t) {
            long m = t - base + offset;
            if (last != Long.MIN_VALUE && m < last - 1_000_000L) {
                m += (last - m) + 33_000L;
            }
            return Math.max(0L, m);
        }

        long take(long t) {
            long m = t - base + offset;
            if (last != Long.MIN_VALUE && m < last - 1_000_000L) {
                offset += (last - m) + 33_000L;
                m = t - base + offset;
            }
            m = Math.max(0L, m);
            if (m > last) {
                last = m;
            }
            return m;
        }
    }

    private static int trackWithPrefix(MediaExtractor ext, String prefix) {
        for (int i = 0; i < ext.getTrackCount(); i++) {
            String mime = ext.getTrackFormat(i).getString(MediaFormat.KEY_MIME);
            if (mime != null && mime.startsWith(prefix)) {
                return i;
            }
        }
        return -1;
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
    private static byte[] fetchBytes(String urlStr, String referer, String ua, String cookie, int maxBytes,
                                     long rangeStart, long rangeLength) throws IOException {
        IOException last = null;
        boolean withOrigin = true;
        for (int attempt = 1; attempt <= MAX_FETCH_ATTEMPTS; attempt++) {
            try {
                return fetchBytesOnce(urlStr, referer, ua, cookie, maxBytes, rangeStart, rangeLength, withOrigin);
            } catch (HttpStatusException e) {
                if ((e.code == 403 || e.code == 401) && withOrigin && !TextUtils.isEmpty(referer)) {
                    // (1.1.8) some CDNs refuse an Origin header on media GETs: try once without it
                    withOrigin = false;
                    last = e;
                    continue;
                }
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

    private static byte[] fetchBytesOnce(String urlStr, String referer, String ua, String cookie, int maxBytes,
                                         long rangeStart, long rangeLength, boolean withOrigin)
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
                if (withOrigin && !origin.isEmpty()) {
                    conn.setRequestProperty("Origin", origin);
                }
            }
            // (1.1.8) cookies of this exact URL (playlist, key and segments often live on different hosts);
            // a null cookie means incognito: send none.
            String ck = cookie != null ? cookieFor(urlStr) : null;
            if (!TextUtils.isEmpty(ck)) {
                conn.setRequestProperty("Cookie", ck);
            }
            if (rangeStart >= 0L && rangeLength > 0L) {
                conn.setRequestProperty("Range", "bytes=" + rangeStart + "-" + (rangeStart + rangeLength - 1L));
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

    private static String cookieFor(String url) {
        try {
            return android.webkit.CookieManager.getInstance().getCookie(url);
        } catch (RuntimeException e) {
            return null;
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
