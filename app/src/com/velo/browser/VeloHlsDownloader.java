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
    /** One piece is held in memory; the pieces in flight together stay near {@link #WINDOW_BYTES}. */
    private static final int MAX_SEGMENT_BYTES = 64 * 1024 * 1024;
    private static final long WINDOW_BYTES = 40L * 1024L * 1024L;
    /**
     * MediaMuxer writes 32-bit offsets on many phones: past this it would stop without an error.
     * ponytail: above it an HLS film is kept as .ts/.mp4 pieces as they came; an own MP4 writer would lift that.
     */
    static final long MAX_MUX_BYTES = 3_900L * 1024L * 1024L;
    private static final long WHOLE_FILE_STEP = 4L * 1024L * 1024L;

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
        /** (1.3.9) MP4 pieces even without an init map (one whole file, from a DASH manifest). */
        boolean fragmentedMp4;
        double seconds;
        int height;

        boolean isMp4() {
            return fragmentedMp4 || (initMapUrl != null && !initMapUrl.isEmpty());
        }

        ParsedMediaPlaylist(String initMapUrl, long mediaSequence, List<SegmentSpec> segments) {
            this.initMapUrl = initMapUrl;
            this.mediaSequence = mediaSequence;
            this.segments = segments;
        }
    }

    public static final class TaskStatus implements VeloNetRetry.Stop {
        /** (1.3.9) "Hủy" was pressed; the download ends at its next step and leaves nothing behind. */
        volatile boolean cancelled = false;
        public volatile boolean running = true;
        public volatile boolean failed = false;
        public volatile int totalSegments = 0;
        public volatile int completedSegments = 0;
        public volatile long downloadedBytes = 0L;
        public volatile String localUri = "";
        /** (1.3.5) What happens now when there is no percentage ("Đang ghép hình và tiếng"); "" while downloading. */
        public volatile String stage = "";

        @Override
        public boolean stopped() {
            return cancelled;
        }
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

    static boolean isRunning(int notifId) {
        for (Map.Entry<Long, TaskStatus> e : TASKS.entrySet()) {
            if (e.getValue().running && VeloDownloadNotifier.notifIdForTask(e.getKey()) == notifId) {
                return true;
            }
        }
        return false;
    }

    /** Stops the running download with this notification; false when there is none. */
    static boolean cancelByNotification(int notifId) {
        for (Map.Entry<Long, TaskStatus> e : TASKS.entrySet()) {
            if (e.getValue().running && VeloDownloadNotifier.notifIdForTask(e.getKey()) == notifId) {
                e.getValue().cancelled = true;
                return true;
            }
        }
        return false;
    }

    /** A cancelled download, or one that goes on as another task: no row, no notification. */
    static void forget(Context appCtx, BrowserStorage storage, TaskStatus status, int notifId, long ts, String name,
                       boolean incognito) {
        status.running = false;
        storage.deleteDownloadItem(ts, name, incognito);
        VeloDownloadNotifier.cancelProgress(appCtx, notifId);
    }

    /**
     * (1.3.9) Unfinished pieces live outside the cache folder: Android empties that folder when space is short and
     * "Xóa dữ liệu" empties it too, both in the middle of a download.
     */
    static File workDir(Context ctx) {
        File d = new File(ctx.getNoBackupFilesDir(), "downloads");
        return d.isDirectory() || d.mkdirs() ? d : ctx.getCacheDir();
    }

    private static final String INLINE_PREFIX = "https://inline.velo.invalid/";
    private static final Map<String, String> INLINE = java.util.Collections.synchronizedMap(
            new java.util.LinkedHashMap<String, String>() {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, String> e) {
                    return size() > 6;
                }
            });

    /** (1.3.9) A playlist a page builds itself and plays from a blob: address has no link; its text is kept here. */
    static String keepInline(String text) {
        String t = text == null ? "" : text.trim();
        if (!t.startsWith("#EXTM3U") || t.length() > 4 * 1024 * 1024) {
            return null;
        }
        String url = INLINE_PREFIX + Integer.toHexString(t.hashCode()) + ".m3u8";
        INLINE.put(url, t);
        return url;
    }

    static boolean isInline(String url) {
        return url != null && url.startsWith(INLINE_PREFIX);
    }

    public static TaskStatus getTaskStatus(long systemDownloadId) {
        return TASKS.get(Long.valueOf(systemDownloadId));
    }

    public static String selectBestVariantUrl(String basePlaylistUrl, String masterText) {
        return selectVariantUrl(basePlaylistUrl, masterText, Long.MAX_VALUE);
    }

    /** The best variant of at most {@code limit} bits per second. */
    private static String selectVariantUrl(String basePlaylistUrl, String masterText, long limit) {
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
                if (resolved != null && pendingBw >= bestBandwidth && pendingBw <= limit) {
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
        return selectVariantWithAudio(basePlaylistUrl, masterText, 0L);
    }

    /** {@code wanted}: the rate the user chose, 0 for the best. */
    static String[] selectVariantWithAudio(String basePlaylistUrl, String masterText, long wanted) {
        String video = wanted > 0L ? selectVariantUrl(basePlaylistUrl, masterText, wanted) : null;
        if (video == null) {
            video = selectBestVariantUrl(basePlaylistUrl, masterText);
        }
        if (video == null) {
            return null;
        }
        String[] lines = masterText.split("\r?\n");
        String group = null;
        boolean plainSound = false;
        String variant = null;
        for (String raw : lines) {
            String line = raw.trim();
            if (line.startsWith("#EXT-X-STREAM-INF:")) {
                variant = line;
            } else if (variant != null && !line.isEmpty() && line.charAt(0) != '#') {
                // (1.3.9) the same picture is often listed with AAC and with Dolby sound: phones cannot put the
                // latter into an MP4, and the film was saved without sound
                String codecs = String.valueOf(parseQuotedAttr(variant, "CODECS"));
                boolean plain = !codecs.contains("ac-3") && !codecs.contains("ec-3");
                if (!plainSound && video.equals(resolveUri(basePlaylistUrl, line)) && (group == null || plain)) {
                    group = parseAttrToken(variant, "AUDIO");
                    plainSound = plain;
                }
                variant = null;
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
        double seconds = 0;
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
            } else if (line.startsWith("#EXTINF:")) {
                int comma = line.indexOf(',');
                try {
                    seconds += Double.parseDouble(line.substring(8, comma > 8 ? comma : line.length()).trim());
                } catch (NumberFormatException e) {
                    VeloLog.i(TAG, "unreadable " + line);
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
        out.seconds = seconds;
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
        final String shownUrl = VeloQuality.address(playlistUrl);
        final String initialName = VeloVideoSniffer.suggestFileName(shownUrl, suggestedTitle, true);
        final TaskStatus status = new TaskStatus();
        TASKS.put(Long.valueOf(taskId), status);

        final BrowserStorage storage = new BrowserStorage(appCtx.getFilesDir());
        storage.recordDownload(new BrowserStorage.DownloadItem(
                initialName, shownUrl, ts, taskId, -1L, ""), incognito);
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
        File work = workDir(appCtx);
        File tmpVideo = new File(work, "hls_v_" + ts + ".bin");
        File tmpAudio = new File(work, "hls_a_" + ts + ".bin");
        String finalName = initialName;
        try {
            ParsedMediaPlaylist[] both = loadPlaylists(playlistUrl, referer, ua, cookie, status);
            ParsedMediaPlaylist media = both[0];
            ParsedMediaPlaylist audio = both[1];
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
            // (1.3.9) written straight into Download: a film no longer needs its size three times over
            long raw = tmpVideo.length() + tmpAudio.length();
            VeloDownloadTarget target = null;
            if (raw < MAX_MUX_BYTES && VeloFileDownloader.freeSpace(appCtx) > raw) {
                target = VeloDownloadTarget.create(appCtx, base + ".mp4", "video/mp4");
                if (remuxToMp4(tmpVideo, audio != null ? tmpAudio : tmpVideo, target, status, raw)) {
                    finalName = base + ".mp4";
                } else {
                    target.discard();
                    target = null;
                }
            }
            VeloNetRetry.check(status);
            long bytes;
            String savedUri;
            if (target != null) {
                bytes = target.length();
                savedUri = target.finish();
            } else {
                boolean fmp4 = media.isMp4();
                finalName = base + (fmp4 ? ".mp4" : ".ts");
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
                bytes = tmpVideo.length();
                VeloFileDownloader.requireSpace(bytes, VeloFileDownloader.freeSpace(appCtx));
                VeloDownloadNotifier.notifyStage(appCtx, notifId, finalName, status, "Đang lưu vào máy", incognito);
                savedUri = VeloYoutubeExtractor.saveFileToDownloads(appCtx, tmpVideo, finalName,
                        fmp4 ? "video/mp4" : "video/mp2t");
            }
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
        } catch (IOException | GeneralSecurityException | RuntimeException | OutOfMemoryError e) {
            if (status.cancelled) {
                forget(appCtx, storage, status, notifId, ts, initialName, incognito);
                return;
            }
            VeloLog.w(TAG, "HLS download failed", e);
            status.failed = true;
            status.running = false;
            final String why = streamFailureText(e);
            VeloDownloadNotifier.notifyFailed(appCtx, notifId, initialName, why, incognito);
            ui.post(new Runnable() {
                @Override
                public void run() {
                    Toast.makeText(appCtx, why, Toast.LENGTH_LONG).show();
                }
            });
        } finally {
            for (File f : new File[]{tmpVideo, tmpAudio}) {
                if (f.exists() && !f.delete()) {
                    VeloLog.i(TAG, "HLS temp cleanup pending: " + f.getName());
                }
            }
        }
    }

    static String streamFailureText(Throwable e) {
        if (e instanceof VeloNetRetry.HttpError) {
            int code = ((VeloNetRetry.HttpError) e).code;
            if (code == 403 || code == 401) {
                return "Trang chặn tải luồng video này (403)";
            }
            return "Máy chủ video báo lỗi " + code + ". Tải lại trang rồi thử lại.";
        }
        String told = VeloFileDownloader.failureText(e, true);
        return e instanceof VeloNetRetry.Told || told.startsWith("Bộ nhớ") ? told
                : "Tải luồng video thất bại (mạng ngắt, DRM hoặc playlist lạ)";
    }

    /** Fills {@code out} with the resolutions of a stream and returns its length in seconds, 0 when unknown. */
    static double readQualities(String playlistUrl, String referer, String ua, String cookie,
                                VeloNetRetry.Stop stop, List<VeloQuality> out) throws IOException {
        String text = fetchText(playlistUrl, referer, ua, cookie, stop);
        if (VeloDash.looksLike(text)) {
            out.addAll(VeloDash.qualities(text));
            return VeloDash.parse(playlistUrl, text)[0].seconds;
        }
        out.addAll(hlsQualities(text));
        if (out.size() < 2) {
            return 0;
        }
        try {
            String first = selectBestVariantUrl(playlistUrl, text);
            ParsedMediaPlaylist m = parseMediaPlaylist(first, fetchText(first, referer, ua, cookie, stop));
            return m == null ? 0 : m.seconds;
        } catch (IOException e) {
            return 0; // the sizes stay unknown, the choice does not
        }
    }

    static List<VeloQuality> hlsQualities(String master) {
        List<VeloQuality> all = new ArrayList<VeloQuality>();
        for (String raw : master.split("\r?\n")) {
            String line = raw.trim();
            if (line.startsWith("#EXT-X-STREAM-INF:")) {
                long average = parseLongAttr(line, "AVERAGE-BANDWIDTH");
                long peak = parseLongAttr(line, "BANDWIDTH");
                all.add(new VeloQuality(heightOf(line), peak > 0L ? peak : average, average,
                        parseQuotedAttr(line, "CODECS")));
            }
        }
        return VeloQuality.tidy(all);
    }

    /** RESOLUTION=1920x1080 → 1080; the short side, so an upright 1080x1920 is 1080p too. */
    private static int heightOf(String streamInf) {
        String res = parseAttrToken(streamInf, "RESOLUTION");
        int x = res == null ? -1 : res.toLowerCase(java.util.Locale.ROOT).indexOf('x');
        try {
            return x > 0 ? Math.min(Integer.parseInt(res.substring(0, x).trim()),
                    Integer.parseInt(res.substring(x + 1).trim())) : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** {video, audio or null} of an HLS or DASH address, in the quality marked there or else the best. */
    static ParsedMediaPlaylist[] loadPlaylists(String markedUrl, String referer, String ua, String cookie,
                                               VeloNetRetry.Stop stop) throws IOException {
        String playlistUrl = VeloQuality.address(markedUrl);
        long wanted = VeloQuality.wanted(markedUrl);
        String text = fetchText(playlistUrl, referer, ua, cookie, stop);
        if (VeloDash.looksLike(text)) {
            return VeloDash.parse(playlistUrl, text, wanted);
        }
        String videoPlaylist = playlistUrl;
        String audioPlaylist = null;
        int height = 0;
        String[] variant = selectVariantWithAudio(playlistUrl, text, wanted);
        if (variant != null) {
            height = variantHeight(playlistUrl, text, variant[0]);
            videoPlaylist = variant[0];
            audioPlaylist = variant[1];
            text = fetchText(videoPlaylist, referer, ua, cookie, stop);
        }
        ParsedMediaPlaylist media = parseMediaPlaylist(videoPlaylist, text);
        if (media == null || media.segments.isEmpty()) {
            throw new IOException("Unsupported or empty HLS playlist");
        }
        media.height = height;
        ParsedMediaPlaylist audio = null;
        if (audioPlaylist != null && !audioPlaylist.equals(videoPlaylist)) {
            try {
                audio = parseMediaPlaylist(audioPlaylist, fetchText(audioPlaylist, referer, ua, cookie, stop));
            } catch (IOException e) {
                VeloNetRetry.check(stop);
                VeloLog.w(TAG, "HLS audio rendition unavailable", e);
            }
        }
        return new ParsedMediaPlaylist[]{media, audio};
    }

    static String fetchText(String url, String referer, String ua, String cookie, VeloNetRetry.Stop stop)
            throws IOException {
        return new String(fetchBytes(url, referer, ua, cookie, 8 * 1024 * 1024, -1L, -1L, stop), StandardCharsets.UTF_8);
    }

    /** RESOLUTION=1920x1080 of the chosen variant → 1080; 0 when the playlist does not say. */
    static int variantHeight(String base, String master, String variantUrl) {
        int h = 0;
        for (String raw : master.split("\r?\n")) {
            String line = raw.trim();
            if (line.startsWith("#EXT-X-STREAM-INF:")) {
                h = heightOf(line);
            } else if (!line.isEmpty() && line.charAt(0) != '#' && variantUrl.equals(resolveUri(base, line))) {
                return h;
            }
        }
        return 0;
    }

    /** One file of unknown size as ranges, so that it can use several connections and resume. */
    private static List<SegmentSpec> cutWholeFile(SegmentSpec whole, String referer, String ua, String cookie,
                                                  VeloNetRetry.Stop stop) throws IOException {
        long total = VeloMediaProbe.sizeOf(whole.url, referer, ua, cookie == null ? null : cookieFor(whole.url));
        VeloNetRetry.check(stop);
        List<SegmentSpec> out = new ArrayList<SegmentSpec>();
        for (long at = 0L; at < total; at += WHOLE_FILE_STEP) {
            out.add(new SegmentSpec(whole.url, null, null, out.size(), at, Math.min(WHOLE_FILE_STEP, total - at)));
        }
        if (out.isEmpty()) {
            out.add(new SegmentSpec(whole.url, null, null, 0L));
        }
        return out;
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
        final boolean isFmp4 = media.isMp4();
        final List<SegmentSpec> pieces;
        if (media.segments.size() == 1 && media.segments.get(0).rangeStart == VeloDash.WHOLE_FILE) {
            pieces = cutWholeFile(media.segments.get(0), referer, ua, cookie, status);
            status.totalSegments += pieces.size() - 1;
        } else {
            pieces = media.segments;
        }
        OutputStream out = new BufferedOutputStream(new FileOutputStream(outFile, false), 131072);
        try {
            if (media.initMapUrl != null && !media.initMapUrl.isEmpty()) {
                long[] mr = media.initMapRange;
                byte[] initBytes = fetchBytes(media.initMapUrl, referer, ua, cookie, 16 * 1024 * 1024,
                        mr != null ? mr[0] : -1L, mr != null ? mr[1] : -1L, status);
                out.write(initBytes);
                status.downloadedBytes += initBytes.length;
            }
            final Map<String, byte[]> keyCache = new ConcurrentHashMap<String, byte[]>(4);
            final String fRef = referer;
            final String fUa = ua;
            final String fCk = cookie;
            final int totalSegs = pieces.size();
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
                long written = 0L;

                for (int writeIdx = 0; writeIdx < totalSegs; writeIdx++) {
                    VeloNetRetry.check(status);
                    // big pieces (4K, 10 s each): fewer at once, or a phone with little memory gives up
                    long piece = writeIdx > 0 ? written / writeIdx : 0L;
                    while (nextSubmit < totalSegs && window.size() < windowFor(piece, maxWindow)) {
                        final SegmentSpec seg = pieces.get(nextSubmit++);
                        window.addLast(pool.submit(new Callable<byte[]>() {
                            @Override
                            public byte[] call() throws Exception {
                                byte[] segBytes = fetchBytes(seg.url, fRef, fUa, fCk, MAX_SEGMENT_BYTES,
                                        seg.rangeStart, seg.rangeLength, status);
                                if (seg.keyUrl != null) {
                                    byte[] key = keyCache.get(seg.keyUrl);
                                    if (key == null) {
                                        key = fetchBytes(seg.keyUrl, fRef, fUa, fCk, 256, -1L, -1L, status);
                                        keyCache.put(seg.keyUrl, key);
                                    }
                                    segBytes = decryptAes128(segBytes, key, seg.explicitIv, seg.sequenceNumber);
                                }
                                return isFmp4 ? segBytes : stripTsDisguise(segBytes);
                            }
                        }));
                    }
                    if (writeIdx % 40 == 12) { // enough pieces for an estimate, then keep an eye on the space
                        // the rest of the pieces, and the finished file next to them
                        VeloFileDownloader.requireSpace(piece * (2L * totalSegs - writeIdx), outFile.getUsableSpace());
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
                        if (cause instanceof OutOfMemoryError) throw (OutOfMemoryError) cause;
                        if (cause instanceof GeneralSecurityException) throw (GeneralSecurityException) cause;
                        throw new IOException("HLS segment worker error", cause);
                    }
                    out.write(readySeg);
                    written += readySeg.length;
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

    static int windowFor(long pieceBytes, int max) {
        return pieceBytes <= 0L ? 4 : (int) Math.max(2L, Math.min(max, WINDOW_BYTES / pieceBytes));
    }

    /**
     * (1.1.8) Copies the video track of {@code videoSrc} and, when present, the audio track of
     * {@code audioSrc} (may be the same file) into a regular MP4. Timestamps start at 0 and jumps back of
     * more than a second (#EXT-X-DISCONTINUITY, inserted clips) are folded forward. Returns false when the
     * phone cannot read or write these codecs; the caller then keeps the raw stream.
     */
    private static boolean remuxToMp4(File videoSrc, File audioSrc, VeloDownloadTarget target,
                                      VeloNetRetry.Stop stop, long rawBytes) {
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
            muxer = target.muxer();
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
                if (stop.stopped()) {
                    return false;
                }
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
            // a muxer that ran out of room or offsets ends early without an error: the size tells
            return samples > 0 && target.length() > Math.max(1024L, rawBytes / 100L * 60L);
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

    /** Fetches with retries: a dropped piece must not end a download of thousands of pieces. */
    private static byte[] fetchBytes(String urlStr, String referer, String ua, String cookie, int maxBytes,
                                     long rangeStart, long rangeLength, VeloNetRetry.Stop stop) throws IOException {
        String inline = INLINE.get(urlStr);
        if (inline != null) {
            return inline.getBytes(StandardCharsets.UTF_8);
        }
        VeloNetRetry retry = new VeloNetRetry();
        boolean withOrigin = true;
        while (true) {
            try {
                return fetchBytesOnce(urlStr, referer, ua, cookie, maxBytes, rangeStart, rangeLength, withOrigin);
            } catch (VeloNetRetry.HttpError e) {
                if ((e.code == 403 || e.code == 401) && withOrigin && !TextUtils.isEmpty(referer)) {
                    // (1.1.8) some CDNs refuse an Origin header on media GETs: try once without it
                    withOrigin = false;
                    continue;
                }
                retry.waitOrThrow(e, stop);
            } catch (IOException e) {
                retry.waitOrThrow(e, stop);
            }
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
                throw new VeloNetRetry.HttpError(code, "HTTP " + code + " for " + urlStr);
            }
            boolean ranged = rangeStart >= 0L && rangeLength > 0L;
            if (ranged && code != 206 && rangeStart > 0L) {
                throw new VeloNetRetry.HttpError(416, "range ignored by " + urlStr);
            }
            long expect = ranged ? rangeLength : conn.getContentLengthLong();
            // Do NOT call conn.disconnect() on 2xx: closing InputStream cleanly returns the warm TLS socket to Android's keep-alive pool
            try (InputStream in = new BufferedInputStream(conn.getInputStream(), 32768)) {
                ByteArrayOutputStream baos = new ByteArrayOutputStream(
                        expect > 0L && expect <= maxBytes ? (int) expect : 65536);
                byte[] buf = new byte[16384];
                int r;
                while ((r = in.read(buf)) != -1) {
                    if (ranged && baos.size() + r > rangeLength) {
                        r = (int) (rangeLength - baos.size()); // the server sent more than asked for
                    }
                    if (baos.size() + r > maxBytes) {
                        throw new VeloNetRetry.Told("Luồng video này có đoạn quá lớn, không ghép được");
                    }
                    baos.write(buf, 0, r);
                    if (ranged && baos.size() >= rangeLength) {
                        break;
                    }
                }
                if (ranged && baos.size() < rangeLength) {
                    throw new IOException("Range cut short");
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

    static String resolveUri(String baseUrl, String ref) {
        if (ref == null || ref.isEmpty()) {
            return ref == null ? null : baseUrl;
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
        while (idx > 0 && tagLine.charAt(idx - 1) == '-') {
            idx = tagLine.indexOf(needle, idx + 1); // BANDWIDTH is also the end of AVERAGE-BANDWIDTH
        }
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
