package com.netease.cloudmusic;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentValues;
import android.content.Context;
import android.content.DialogInterface;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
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
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Pure-Java YouTube video/audio stream extractor, 2 MB ranged HTTP accelerator,
 * and zero-reencode native {@link MediaMuxer} HD MP4 muxer (1080p/720p/480p/360p + M4A audio).
 */
public final class VeloYoutubeExtractor {

    private static final String TAG = "VeloYoutubeDl";
    private static final String PLAYER_ENDPOINT = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false";
    private static final String ANDROID_CLIENT_UA =
            "com.google.android.youtube/20.10.38 (Linux; U; Android 14) gzip";
    private static final String IOS_CLIENT_UA =
            "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_1 like Mac OS X;)";
    private static final long INITIAL_PROBE_BYTES = 512L * 1024L;
    private static final long RANGE_CHUNK_BYTES = 4L * 1024L * 1024L;
    private static final long MIN_PARALLEL_PART_BYTES = 1536L * 1024L;
    private static final int MAX_PARALLEL_CONNECTIONS = 4;
    private static final int MAX_CHUNK_RETRIES = 4;

    /** 5xx, 408 and 429 are transient; 403/404/410 mean the signed URL is no longer valid. */
    public static boolean isRetryableHttp(int code) {
        return code == 408 || code == 429 || code >= 500 || code <= 0;
    }

    public static final class DownloadOption {
        public final String label;
        public final String videoUrl;
        public final String audioUrl;
        public final String clientUserAgent;
        public final int height;
        public final long totalBytes;
        public final boolean audioOnly;

        public DownloadOption(String label, String videoUrl, String audioUrl,
                              String clientUserAgent, int height, long totalBytes, boolean audioOnly) {
            this.label = label;
            this.videoUrl = videoUrl;
            this.audioUrl = audioUrl;
            this.clientUserAgent = clientUserAgent;
            this.height = height;
            this.totalBytes = totalBytes;
            this.audioOnly = audioOnly;
        }

        public boolean needsMux() {
            return !audioOnly && videoUrl != null && !videoUrl.isEmpty()
                    && audioUrl != null && !audioUrl.isEmpty();
        }
    }

    public static final class ExtractionResult {
        public final String videoId;
        public final String title;
        public final List<DownloadOption> options;

        public ExtractionResult(String videoId, String title, List<DownloadOption> options) {
            this.videoId = videoId != null ? videoId : "";
            this.title = title != null ? title : "";
            this.options = options != null ? options : Collections.<DownloadOption>emptyList();
        }
    }

    private static final class RawFormat {
        int itag;
        String url = "";
        String mimeType = "";
        String qualityLabel = "";
        int height;
        long bitrate;
        long contentLength;
    }

    private VeloYoutubeExtractor() {
    }

    public static boolean isYoutubeUrl(String url) {
        return extractVideoId(url) != null;
    }

    public static String extractVideoId(String url) {
        if (url == null || url.length() < 12) {
            return null;
        }
        String host = UrlClassifier.extractHost(url);
        boolean isYtHost = "youtu.be".equals(host) || "youtube.com".equals(host)
                || host.endsWith(".youtube.com") || "youtube-nocookie.com".equals(host)
                || host.endsWith(".youtube-nocookie.com");
        if (!isYtHost) {
            return null;
        }
        String s = url.trim();
        int hash = s.indexOf('#');
        if (hash >= 0) {
            s = s.substring(0, hash);
        }
        int qIdx = s.indexOf('?');
        String pathPart = qIdx >= 0 ? s.substring(0, qIdx) : s;
        String queryPart = qIdx >= 0 ? s.substring(qIdx + 1) : "";

        if ("youtu.be".equals(host)) {
            int scheme = pathPart.indexOf("://");
            int slash = pathPart.indexOf('/', scheme >= 0 ? scheme + 3 : 0);
            if (slash >= 0 && slash + 1 < pathPart.length()) {
                String seg = firstPathSegment(pathPart.substring(slash + 1));
                if (isValidVideoId(seg)) return seg;
            }
        }
        if (!queryPart.isEmpty()) {
            for (String pair : queryPart.split("&")) {
                if (pair.startsWith("v=") && pair.length() > 2) {
                    String cand = pair.substring(2);
                    if (isValidVideoId(cand)) return cand;
                }
            }
        }
        for (String marker : new String[]{"/shorts/", "/embed/", "/live/", "/v/"}) {
            int m = pathPart.indexOf(marker);
            if (m >= 0) {
                String seg = firstPathSegment(pathPart.substring(m + marker.length()));
                if (isValidVideoId(seg)) return seg;
            }
        }
        return null;
    }

    private static String firstPathSegment(String rest) {
        int slash = rest.indexOf('/');
        return slash >= 0 ? rest.substring(0, slash) : rest;
    }

    private static boolean isValidVideoId(String id) {
        if (id == null || id.length() != 11) {
            return false;
        }
        for (int i = 0; i < 11; i++) {
            char c = id.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '-' || c == '_';
            if (!ok) return false;
        }
        return true;
    }

    public static ExtractionResult parsePlayerResponseJson(String json) {
        return parsePlayerResponseJson(json, ANDROID_CLIENT_UA);
    }

    public static ExtractionResult parsePlayerResponseJson(String json, String clientUa) {
        if (json == null || json.isEmpty()) {
            return null;
        }
        String status = findObjectScalar(json, "playabilityStatus", "status");
        if (!"OK".equalsIgnoreCase(status)) {
            return null;
        }
        String videoId = findObjectScalar(json, "videoDetails", "videoId");
        String title = findObjectScalar(json, "videoDetails", "title");

        List<RawFormat> progressive = parseFormatArray(json, "formats");
        List<RawFormat> adaptive = parseFormatArray(json, "adaptiveFormats");

        // Best AAC M4A audio stream (prefer itag 140 = 128kbps mp4a.40.2)
        RawFormat bestAudio = null;
        for (RawFormat af : adaptive) {
            if (af.url.isEmpty() || !af.mimeType.startsWith("audio/mp4")) {
                continue;
            }
            if (bestAudio == null || af.itag == 140
                    || (bestAudio.itag != 140 && af.bitrate > bestAudio.bitrate)) {
                bestAudio = af;
            }
        }

        // Best H.264 (avc1) adaptive MP4 per height (universally muxable by Android MediaMuxer on API 24+)
        Map<Integer, RawFormat> bestAvcByHeight = new LinkedHashMap<Integer, RawFormat>();
        List<RawFormat> avcCandidates = new ArrayList<RawFormat>();
        for (RawFormat vf : adaptive) {
            if (vf.url.isEmpty() || vf.height < 240 || vf.height > 1080) {
                continue;
            }
            if (vf.mimeType.startsWith("video/mp4") && vf.mimeType.contains("avc1")) {
                avcCandidates.add(vf);
            }
        }
        Collections.sort(avcCandidates, new Comparator<RawFormat>() {
            @Override
            public int compare(RawFormat a, RawFormat b) {
                if (a.height != b.height) return b.height - a.height;
                return Long.compare(b.contentLength, a.contentLength);
            }
        });
        for (RawFormat vf : avcCandidates) {
            Integer hk = Integer.valueOf(vf.height);
            if (!bestAvcByHeight.containsKey(hk)) {
                bestAvcByHeight.put(hk, vf);
            }
        }

        List<DownloadOption> opts = new ArrayList<DownloadOption>();
        if (bestAudio != null) {
            for (RawFormat vf : bestAvcByHeight.values()) {
                // Skip adaptive 360p if progressive 360p is also present so we don't show duplicate 360p
                boolean hasProgSameHeight = false;
                for (RawFormat pf : progressive) {
                    if (!pf.url.isEmpty() && pf.height == vf.height && pf.mimeType.startsWith("video/mp4")) {
                        hasProgSameHeight = true;
                        break;
                    }
                }
                if (hasProgSameHeight) {
                    continue;
                }
                long total = (vf.contentLength > 0L && bestAudio.contentLength > 0L)
                        ? (vf.contentLength + bestAudio.contentLength) : -1L;
                String qName = vf.height >= 720 ? ("HD " + vf.height + "p (.mp4)") : (vf.height + "p (.mp4)");
                opts.add(new DownloadOption(formatOptionLabel(qName, total),
                        vf.url, bestAudio.url, clientUa, vf.height, total, false));
            }
        }

        for (RawFormat pf : progressive) {
            if (!pf.url.isEmpty() && pf.mimeType.startsWith("video/mp4")) {
                int h = pf.height > 0 ? pf.height : 360;
                String qName = "Nhanh " + h + "p (.mp4)";
                opts.add(new DownloadOption(formatOptionLabel(qName, pf.contentLength),
                        pf.url, null, clientUa, h, pf.contentLength, false));
            }
        }

        // Sort video options descending by height
        Collections.sort(opts, new Comparator<DownloadOption>() {
            @Override
            public int compare(DownloadOption a, DownloadOption b) {
                return b.height - a.height;
            }
        });

        if (bestAudio != null) {
            opts.add(new DownloadOption(
                    formatOptionLabel("Chỉ âm thanh (.m4a)", bestAudio.contentLength),
                    null, bestAudio.url, clientUa, 0, bestAudio.contentLength, true));
        }

        if (opts.isEmpty()) {
            return null;
        }
        return new ExtractionResult(videoId, title, opts);
    }

    private static String formatOptionLabel(String base, long bytes) {
        if (bytes > 0L) {
            return base + " • " + VeloDownloadsActivity.formatFileSize(bytes);
        }
        return base;
    }

    public static void promptAndDownload(final Context ctx, final String pageUrl,
                                         final String fallbackTitle, final boolean incognito) {
        final String videoId = extractVideoId(pageUrl);
        if (ctx == null || videoId == null) {
            return;
        }
        VeloDownloadNotifier.ensureNotificationPermissionIfNeeded(ctx);
        Toast.makeText(ctx, "Đang phân tích luồng video YouTube...", Toast.LENGTH_SHORT).show();
        final Handler ui = new Handler(Looper.getMainLooper());
        final Context appCtx = ctx.getApplicationContext();

        Thread extractor = VeloExecutors.newThread("VeloYtExtract", new Runnable() {
            @Override
            public void run() {
                final ExtractionResult res = fetchYoutubeStreamsSync(videoId);
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (res == null || res.options.isEmpty()) {
                            Toast.makeText(appCtx, "Không lấy được luồng tải cho video YouTube này",
                                    Toast.LENGTH_LONG).show();
                            return;
                        }
                        final String cleanTitle = !res.title.isEmpty() ? res.title
                                : (fallbackTitle != null ? fallbackTitle : ("youtube_" + videoId));
                        if (ctx instanceof Activity && !((Activity) ctx).isFinishing() && res.options.size() > 1) {
                            String[] labels = new String[res.options.size()];
                            for (int i = 0; i < res.options.size(); i++) {
                                labels[i] = res.options.get(i).label;
                            }
                            new AlertDialog.Builder(ctx)
                                    .setTitle("Chọn chất lượng tải về")
                                    .setItems(labels, new DialogInterface.OnClickListener() {
                                        @Override
                                        public void onClick(DialogInterface dialog, int which) {
                                            startYoutubeDownloadTask(appCtx, pageUrl, cleanTitle,
                                                    res.options.get(which), incognito);
                                        }
                                    })
                                    .setNegativeButton("Hủy", null)
                                    .show();
                        } else {
                            startYoutubeDownloadTask(appCtx, pageUrl, cleanTitle, res.options.get(0), incognito);
                        }
                    }
                });
            }
        });
        extractor.setDaemon(true);
        extractor.start();
    }

    private static final String ANDROID_VR_CLIENT_UA =
            "com.google.android.apps.youtube.vr.oculus/1.62.27 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip";

    /**
     * Asks several InnerTube clients in turn and keeps the first answer whose stream URLs actually
     * serve bytes. YouTube regularly returns "OK" player responses whose URLs then answer 403
     * (missing PO token / client blocked), so an unverified answer is worse than trying the next client.
     */
    private static ExtractionResult fetchYoutubeStreamsSync(String videoId) {
        String vrBody = "{\"videoId\":\"" + videoId + "\",\"context\":{\"client\":{"
                + "\"clientName\":\"ANDROID_VR\",\"clientVersion\":\"1.62.27\","
                + "\"deviceMake\":\"Oculus\",\"deviceModel\":\"Quest 3\","
                + "\"androidSdkVersion\":32,\"osName\":\"Android\",\"osVersion\":\"12L\","
                + "\"hl\":\"vi\",\"gl\":\"VN\"}},\"contentCheckOk\":true,\"racyCheckOk\":true}";
        ExtractionResult unverified = null;
        String[][] attempts = new String[][]{
                {buildAndroidBody(videoId), ANDROID_CLIENT_UA},
                {vrBody, ANDROID_VR_CLIENT_UA},
                {buildIosBody(videoId), IOS_CLIENT_UA},
        };
        for (String[] a : attempts) {
            ExtractionResult r = postInnerTubePlayer(a[0], a[1]);
            if (r == null || r.options.isEmpty()) {
                continue;
            }
            if (unverified == null) {
                unverified = r;
            }
            ExtractionResult usable = keepServableOptions(r);
            if (usable != null) {
                return usable;
            }
        }
        return unverified;
    }

    private static String buildAndroidBody(String videoId) {
        return "{\"videoId\":\"" + videoId + "\",\"context\":{\"client\":{"
                + "\"clientName\":\"ANDROID\",\"clientVersion\":\"20.10.38\","
                + "\"androidSdkVersion\":34,\"osName\":\"Android\",\"osVersion\":\"14\","
                + "\"hl\":\"vi\",\"gl\":\"VN\"}},\"contentCheckOk\":true,\"racyCheckOk\":true}";
    }

    private static String buildIosBody(String videoId) {
        return "{\"videoId\":\"" + videoId + "\",\"context\":{\"client\":{"
                + "\"clientName\":\"IOS\",\"clientVersion\":\"20.10.4\","
                + "\"deviceMake\":\"Apple\",\"deviceModel\":\"iPhone16,2\","
                + "\"osName\":\"iPhone\",\"osVersion\":\"18.3.1.22D72\","
                + "\"hl\":\"vi\",\"gl\":\"VN\"}},\"contentCheckOk\":true,\"racyCheckOk\":true}";
    }

    /** Drops options whose video or audio URL is refused; returns null when nothing is servable. */
    private static ExtractionResult keepServableOptions(ExtractionResult r) {
        Map<String, Boolean> probed = new java.util.HashMap<String, Boolean>();
        List<DownloadOption> ok = new ArrayList<DownloadOption>();
        for (DownloadOption o : r.options) {
            boolean vOk = TextUtils.isEmpty(o.videoUrl) || probeServable(o.videoUrl, o.clientUserAgent, probed);
            boolean aOk = TextUtils.isEmpty(o.audioUrl) || probeServable(o.audioUrl, o.clientUserAgent, probed);
            if (vOk && aOk) {
                ok.add(o);
            }
        }
        return ok.isEmpty() ? null : new ExtractionResult(r.videoId, r.title, ok);
    }

    private static boolean probeServable(String url, String ua, Map<String, Boolean> cache) {
        Boolean known = cache.get(url);
        if (known != null) {
            return known.booleanValue();
        }
        boolean ok = false;
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            applyCommonHeaders(c, null, ua, null);
            c.setConnectTimeout(7000);
            c.setReadTimeout(7000);
            c.setRequestProperty("Range", "bytes=0-1023");
            int code = c.getResponseCode();
            ok = code == 206 || code == 200;
        } catch (IOException | RuntimeException e) {
            VeloLog.w(TAG, "Stream probe failed", e);
        } finally {
            if (c != null) {
                c.disconnect();
            }
        }
        cache.put(url, Boolean.valueOf(ok));
        return ok;
    }

    private static ExtractionResult postInnerTubePlayer(String jsonBody, String ua) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(PLAYER_ENDPOINT).openConnection();
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(9000);
            conn.setReadTimeout(12000);
            conn.setRequestProperty("Content-Type", "application/json");
            conn.setRequestProperty("User-Agent", ua);
            byte[] payload = jsonBody.getBytes(StandardCharsets.UTF_8);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(payload);
            }
            if (conn.getResponseCode() != 200) {
                return null;
            }
            try (InputStream in = new BufferedInputStream(conn.getInputStream(), 16384)) {
                ByteArrayOutputStream baos = new ByteArrayOutputStream(32768);
                byte[] buf = new byte[8192];
                int r;
                while ((r = in.read(buf)) != -1 && baos.size() < 4 * 1024 * 1024) {
                    baos.write(buf, 0, r);
                }
                return parsePlayerResponseJson(new String(baos.toByteArray(), StandardCharsets.UTF_8), ua);
            }
        } catch (IOException | RuntimeException e) {
            VeloLog.w(TAG, "InnerTube player request failed", e);
            return null;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static void startYoutubeDownloadTask(final Context appCtx, final String sourcePageUrl,
                                                 String rawTitle, final DownloadOption opt,
                                                 final boolean incognito) {
        final String ext = opt.audioOnly ? ".m4a" : ".mp4";
        String safeBase = rawTitle.trim().replaceAll("[\\\\/:*?\"<>|\\s]+", "_");
        if (safeBase.length() > 54) {
            safeBase = safeBase.substring(0, 54);
        }
        if (safeBase.isEmpty()) {
            safeBase = "youtube_video";
        }
        final String qSuffix = opt.audioOnly ? "_audio" : ("_" + opt.height + "p");
        final String fileName = safeBase + qSuffix + ext;
        final long ts = System.currentTimeMillis();
        final long taskId = VeloHlsDownloader.allocateCustomTaskId();
        final VeloHlsDownloader.TaskStatus status = VeloHlsDownloader.registerCustomTask(taskId);
        status.totalSegments = 100;
        final int notifId = VeloDownloadNotifier.notifIdForTask(taskId);

        final BrowserStorage storage = new BrowserStorage(appCtx.getFilesDir());
        storage.recordDownload(new BrowserStorage.DownloadItem(
                fileName, sourcePageUrl, ts, taskId, opt.totalBytes, ""), incognito);
        VeloDownloadNotifier.notifyProgress(appCtx, notifId, fileName, 0, 0L, opt.totalBytes,
                "Đang tải YouTube", incognito);
        Toast.makeText(appCtx, "Đang tải xuống: " + fileName, Toast.LENGTH_SHORT).show();

        final Handler ui = new Handler(Looper.getMainLooper());
        Thread worker = VeloExecutors.newThread("VeloYtDownloader", new Runnable() {
            @Override
            public void run() {
                try {
                    Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
                } catch (RuntimeException e) {
                    VeloLog.w(TAG, "Thread priority skipped", e);
                }
                executeYoutubeDownload(appCtx, ui, storage, status, notifId, fileName,
                        opt, ts, incognito);
            }
        });
        worker.setDaemon(true);
        worker.start();
    }

    /**
     * Splits {@code totalBytes} into up to {@code maxParts} contiguous, non-overlapping
     * {@code [startByte, endByte]} inclusive HTTP Range slices for parallel multi-socket acceleration.
     */
    public static long[][] planParallelRanges(long totalBytes, int maxParts, long minPartBytes) {
        if (totalBytes <= 0L) {
            return new long[0][0];
        }
        long safeMin = Math.max(1L, minPartBytes);
        int cap = Math.max(1, maxParts);
        int parts = (int) Math.max(1L, Math.min((long) cap, totalBytes / safeMin));
        long[][] out = new long[parts][2];
        long baseSlice = totalBytes / parts;
        long cursor = 0L;
        for (int i = 0; i < parts; i++) {
            long start = cursor;
            long end = (i == parts - 1) ? (totalBytes - 1L) : (start + baseSlice - 1L);
            out[i][0] = start;
            out[i][1] = end;
            cursor = end + 1L;
        }
        return out;
    }

    /**
     * Fast 4-thread parallel Range HTTP accelerator for direct MP4/WebM/MKV/CDN video downloads.
     */
    public static void startDirectVideoDownload(final Context ctx, final String videoUrl,
                                                final String referer, final String ua,
                                                final String cookie, final String title,
                                                final boolean incognito) {
        if (ctx == null || TextUtils.isEmpty(videoUrl)) {
            return;
        }
        VeloDownloadNotifier.ensureNotificationPermissionIfNeeded(ctx);
        final Context appCtx = ctx.getApplicationContext();
        final String fileName = VeloVideoSniffer.suggestFileName(videoUrl, title);
        final long ts = System.currentTimeMillis();
        final long taskId = VeloHlsDownloader.allocateCustomTaskId();
        final VeloHlsDownloader.TaskStatus status = VeloHlsDownloader.registerCustomTask(taskId);
        status.totalSegments = 100;
        final int notifId = VeloDownloadNotifier.notifIdForTask(taskId);

        final BrowserStorage storage = new BrowserStorage(appCtx.getFilesDir());
        storage.recordDownload(new BrowserStorage.DownloadItem(
                fileName, videoUrl, ts, taskId, -1L, ""), incognito);
        VeloDownloadNotifier.notifyProgress(appCtx, notifId, fileName, 0, 0L, -1L,
                "Đang tăng tốc tải video", incognito);
        Toast.makeText(ctx, "Đang tải nhanh: " + fileName, Toast.LENGTH_SHORT).show();

        final Handler ui = new Handler(Looper.getMainLooper());
        Thread worker = VeloExecutors.newThread("VeloFastVideoDl", new Runnable() {
            @Override
            public void run() {
                try {
                    Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
                } catch (RuntimeException e) {
                    VeloLog.w(TAG, "Direct video priority skipped", e);
                }
                File tmp = new File(appCtx.getCacheDir(), "velo_fast_" + ts + ".tmp");
                try {
                    final AtomicLong progressBytes = new AtomicLong(0L);
                    downloadStreamAccelerated(videoUrl, referer, ua, cookie, tmp,
                            progressBytes, -1L, appCtx, notifId, fileName, status,
                            "Đang tải video", incognito, MAX_PARALLEL_CONNECTIONS);
                    long finalBytes = tmp.length();
                    String lower = fileName.toLowerCase(Locale.ROOT);
                    String mime = lower.endsWith(".webm") ? "video/webm"
                            : (lower.endsWith(".mkv") ? "video/x-matroska" : "video/mp4");
                    String savedUri = saveFileToDownloads(appCtx, tmp, fileName, mime);
                    status.downloadedBytes = finalBytes;
                    status.completedSegments = 100;
                    status.localUri = savedUri;
                    status.running = false;
                    storage.updateDownloadCompletion(ts, fileName, finalBytes, savedUri, incognito);
                    VeloDownloadNotifier.notifyCompleted(appCtx, notifId, fileName, finalBytes, incognito);
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            Toast.makeText(appCtx, "Đã tải xong: " + fileName, Toast.LENGTH_SHORT).show();
                        }
                    });
                } catch (IOException | RuntimeException e) {
                    VeloLog.w(TAG, "Direct accelerated download failed", e);
                    status.failed = true;
                    status.running = false;
                    VeloDownloadNotifier.notifyFailed(appCtx, notifId, fileName,
                            "Tải video thất bại", incognito);
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            Toast.makeText(appCtx, "Không thể tải luồng video này", Toast.LENGTH_SHORT).show();
                        }
                    });
                } finally {
                    if (tmp.exists() && !tmp.delete()) {
                        VeloLog.i(TAG, "Temp direct video cleanup pending");
                    }
                }
            }
        });
        worker.setDaemon(true);
        worker.start();
    }

    private static void executeYoutubeDownload(final Context appCtx, Handler ui, BrowserStorage storage,
                                               final VeloHlsDownloader.TaskStatus status, final int notifId,
                                               final String fileName, final DownloadOption opt,
                                               long ts, final boolean incognito) {
        File cacheDir = appCtx.getCacheDir();
        final File tmpVideo = new File(cacheDir, "yt_v_" + ts + ".mp4");
        final File tmpAudio = new File(cacheDir, "yt_a_" + ts + ".m4a");
        File tmpMuxed = new File(cacheDir, "yt_mux_" + ts + ".mp4");
        try {
            final AtomicLong sharedProgress = new AtomicLong(0L);
            File readyFile;
            if (opt.audioOnly) {
                downloadStreamAccelerated(opt.audioUrl, null, opt.clientUserAgent, null, tmpAudio,
                        sharedProgress, opt.totalBytes, appCtx, notifId, fileName, status,
                        "Đang tải âm thanh", incognito, 2);
                readyFile = tmpAudio;
            } else if (!opt.needsMux()) {
                downloadStreamAccelerated(opt.videoUrl, null, opt.clientUserAgent, null, tmpVideo,
                        sharedProgress, opt.totalBytes, appCtx, notifId, fileName, status,
                        "Đang tải YouTube", incognito, MAX_PARALLEL_CONNECTIONS);
                readyFile = tmpVideo;
            } else {
                // Download HD video (4 parallel sockets) AND M4A audio CONCURRENTLY!
                final AtomicReference<Throwable> audioErr = new AtomicReference<Throwable>(null);
                Thread audioThread = VeloExecutors.newThread("VeloYtAudioDl", new Runnable() {
                    @Override
                    public void run() {
                        try {
                            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
                            downloadStreamAccelerated(opt.audioUrl, null, opt.clientUserAgent, null, tmpAudio,
                                    sharedProgress, opt.totalBytes, appCtx, notifId, fileName, status,
                                    "Đang tải YouTube HD", incognito, 2);
                        } catch (Throwable t) {
                            audioErr.set(t);
                        }
                    }
                });
                audioThread.setDaemon(true);
                audioThread.start();

                downloadStreamAccelerated(opt.videoUrl, null, opt.clientUserAgent, null, tmpVideo,
                        sharedProgress, opt.totalBytes, appCtx, notifId, fileName, status,
                        "Đang tải YouTube HD", incognito, MAX_PARALLEL_CONNECTIONS);
                try {
                    audioThread.join();
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw new IOException("Interrupted waiting for audio stream", ie);
                }
                if (audioErr.get() != null) {
                    throw new IOException("Audio stream failed", audioErr.get());
                }
                status.completedSegments = 97;
                VeloDownloadNotifier.notifyProgress(appCtx, notifId, fileName, 97,
                        status.downloadedBytes, opt.totalBytes, "Đang ghép hình & âm thanh HD", incognito);
                muxMp4VideoAndAudio(tmpVideo, tmpAudio, tmpMuxed);
                readyFile = tmpMuxed;
            }

            long finalBytes = readyFile.length();
            String mime = opt.audioOnly ? "audio/mp4" : "video/mp4";
            String savedUri = saveFileToDownloads(appCtx, readyFile, fileName, mime);
            status.downloadedBytes = finalBytes;
            status.completedSegments = 100;
            status.localUri = savedUri;
            status.running = false;
            storage.updateDownloadCompletion(ts, fileName, finalBytes, savedUri, incognito);
            VeloDownloadNotifier.notifyCompleted(appCtx, notifId, fileName, finalBytes, incognito);
            ui.post(new Runnable() {
                @Override
                public void run() {
                    Toast.makeText(appCtx, "Đã tải xong: " + fileName, Toast.LENGTH_SHORT).show();
                }
            });
        } catch (IOException | RuntimeException e) {
            VeloLog.w(TAG, "YouTube download/mux failed", e);
            status.failed = true;
            status.running = false;
            VeloDownloadNotifier.notifyFailed(appCtx, notifId, fileName,
                    "Tải video YouTube thất bại", incognito);
            ui.post(new Runnable() {
                @Override
                public void run() {
                    Toast.makeText(appCtx, "Tải video YouTube thất bại, vui lòng thử lại",
                            Toast.LENGTH_SHORT).show();
                }
            });
        } finally {
            for (File f : new File[]{tmpVideo, tmpAudio, tmpMuxed}) {
                if (f.exists() && !f.delete()) {
                    VeloLog.i(TAG, "Temp YT file cleanup pending: " + f.getName());
                }
            }
        }
    }

    private static final class ProgressGate {
        long lastEmitMs = 0L;
        long speedWindowStartMs = System.currentTimeMillis();
        long speedWindowStartBytes = 0L;
        String cachedSpeed = "";
        int lastPct = -2;

        synchronized void onBytesAdded(long overallCur, long overallTot, Context appCtx,
                                       int notifId, String fileName,
                                       VeloHlsDownloader.TaskStatus status,
                                       String baseLabel, boolean incognito) {
            status.downloadedBytes = overallCur;
            int pct = (overallTot > 0L) ? (int) Math.min(96L, (overallCur * 96L) / overallTot) : -1;
            if (pct >= 0) {
                status.completedSegments = pct;
            }
            long now = System.currentTimeMillis();
            if (!VeloDownloadNotifier.shouldEmitProgressUpdate(lastEmitMs, now, lastPct, pct)) {
                return;
            }
            long dtSpeed = now - speedWindowStartMs;
            if (dtSpeed >= 450L) {
                cachedSpeed = VeloDownloadNotifier.formatSpeedBytesPerSec(
                        overallCur - speedWindowStartBytes, dtSpeed);
                speedWindowStartMs = now;
                speedWindowStartBytes = overallCur;
            }
            lastEmitMs = now;
            lastPct = pct;
            String label = !cachedSpeed.isEmpty() ? (baseLabel + " • " + cachedSpeed) : baseLabel;
            VeloDownloadNotifier.notifyProgress(appCtx, notifId, fileName, pct,
                    overallCur, overallTot, label, incognito);
        }
    }

    private static void applyCommonHeaders(HttpURLConnection conn, String referer, String ua, String cookie) {
        conn.setInstanceFollowRedirects(true);
        conn.setConnectTimeout(10_000);
        conn.setReadTimeout(20_000);
        if (!TextUtils.isEmpty(ua)) {
            conn.setRequestProperty("User-Agent", ua);
        }
        if (!TextUtils.isEmpty(referer)) {
            conn.setRequestProperty("Referer", referer);
            int scheme = referer.indexOf("://");
            if (scheme > 0) {
                int slash = referer.indexOf('/', scheme + 3);
                conn.setRequestProperty("Origin", slash > 0 ? referer.substring(0, slash) : referer);
            }
        }
        if (!TextUtils.isEmpty(cookie)) {
            conn.setRequestProperty("Cookie", cookie);
        }
    }

    private static long parseTotalFromContentRange(String cr) {
        if (cr == null) return -1L;
        int slash = cr.lastIndexOf('/');
        if (slash > 0 && slash + 1 < cr.length()) {
            String totStr = cr.substring(slash + 1).trim();
            if (!"*".equals(totStr)) {
                try {
                    return Long.parseLong(totStr);
                } catch (NumberFormatException e) {
                    return -1L;
                }
            }
        }
        return -1L;
    }

    private static long downloadStreamAccelerated(final String streamUrl, final String referer,
                                                  final String ua, final String cookie,
                                                  final File outFile, final AtomicLong sharedProgress,
                                                  final long grandTotalExpected,
                                                  final Context appCtx, final int notifId,
                                                  final String fileName,
                                                  final VeloHlsDownloader.TaskStatus status,
                                                  final String phaseLabel,
                                                  final boolean incognito,
                                                  final int maxThreads) throws IOException {
        final ProgressGate gate = new ProgressGate();
        long initialWritten = 0L;
        long streamTotal = -1L;

        // Phase 1: Initial 512 KB range probe (keeps HTTP connection alive without disconnect())
        HttpURLConnection probe = (HttpURLConnection) new URL(streamUrl).openConnection();
        applyCommonHeaders(probe, referer, ua, cookie);
        probe.setRequestProperty("Range", "bytes=0-" + (INITIAL_PROBE_BYTES - 1L));
        int code = probe.getResponseCode();
        if (code != 206 && code != 200) {
            probe.disconnect();
            throw new IOException("HTTP " + code + " during video stream start");
        }

        if (code == 200) {
            // Server ignores Range -> stream entire response in one smooth 64 KB buffered pass
            long cl = probe.getContentLengthLong();
            long overallTot = grandTotalExpected > 0L ? grandTotalExpected : cl;
            try (InputStream in = new BufferedInputStream(probe.getInputStream(), 65536);
                 OutputStream fos = new BufferedOutputStream(new FileOutputStream(outFile, false), 131072)) {
                byte[] buf = new byte[65536];
                int r;
                while ((r = in.read(buf)) != -1) {
                    fos.write(buf, 0, r);
                    initialWritten += r;
                    long cur = sharedProgress.addAndGet(r);
                    gate.onBytesAdded(cur, overallTot, appCtx, notifId, fileName, status, phaseLabel, incognito);
                }
                fos.flush();
            }
            return initialWritten;
        }

        // HTTP 206 Partial Content supported!
        streamTotal = parseTotalFromContentRange(probe.getHeaderField("Content-Range"));
        final long resolvedGrandTotal = grandTotalExpected > 0L ? grandTotalExpected : streamTotal;
        try (InputStream in = new BufferedInputStream(probe.getInputStream(), 65536);
             FileOutputStream fos = new FileOutputStream(outFile, false)) {
            byte[] buf = new byte[65536];
            int r;
            while ((r = in.read(buf)) != -1) {
                fos.write(buf, 0, r);
                initialWritten += r;
                long cur = sharedProgress.addAndGet(r);
                gate.onBytesAdded(cur, resolvedGrandTotal, appCtx, notifId, fileName, status, phaseLabel, incognito);
            }
        }

        if (streamTotal > 0L && initialWritten >= streamTotal) {
            return initialWritten;
        }

        // Fallback sequential range loop if Content-Range had '*' unknown total
        if (streamTotal <= 0L) {
            try (FileOutputStream fos = new FileOutputStream(outFile, true)) {
                byte[] buf = new byte[65536];
                while (true) {
                    long endByte = initialWritten + RANGE_CHUNK_BYTES - 1L;
                    HttpURLConnection c = (HttpURLConnection) new URL(streamUrl).openConnection();
                    applyCommonHeaders(c, referer, ua, cookie);
                    c.setRequestProperty("Range", "bytes=" + initialWritten + "-" + endByte);
                    int rc = c.getResponseCode();
                    if (rc == 416) {
                        c.disconnect();
                        break; // Range starts past the end: the stream is complete.
                    }
                    if (rc != 206 && rc != 200) {
                        c.disconnect();
                        throw new IOException("HTTP " + rc + " while continuing video stream");
                    }
                    long got = 0L;
                    try (InputStream in = new BufferedInputStream(c.getInputStream(), 65536)) {
                        int r;
                        while ((r = in.read(buf)) != -1) {
                            fos.write(buf, 0, r);
                            initialWritten += r;
                            got += r;
                            long cur = sharedProgress.addAndGet(r);
                            gate.onBytesAdded(cur, resolvedGrandTotal, appCtx, notifId, fileName, status, phaseLabel, incognito);
                        }
                    }
                    if (rc == 200 || got < RANGE_CHUNK_BYTES) {
                        break;
                    }
                }
            }
            return initialWritten;
        }

        // Phase 2: Pre-allocate target size and download remaining bytes across up to 4 parallel workers!
        final long remaining = streamTotal - initialWritten;
        try (RandomAccessFile prep = new RandomAccessFile(outFile, "rw")) {
            prep.setLength(streamTotal);
        }
        final long baseOffset = initialWritten;
        final long[][] slices = planParallelRanges(remaining, maxThreads, MIN_PARALLEL_PART_BYTES);
        final AtomicBoolean cancelled = new AtomicBoolean(false);
        final AtomicReference<IOException> firstErr = new AtomicReference<IOException>(null);

        List<Thread> workers = new ArrayList<Thread>(slices.length);
        for (int idx = 0; idx < slices.length; idx++) {
            final long partStart = baseOffset + slices[idx][0];
            final long partEnd = baseOffset + slices[idx][1];
            Runnable job = new Runnable() {
                @Override
                public void run() {
                    try {
                        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
                    } catch (RuntimeException e) {
                        VeloLog.w(TAG, "Range worker priority skipped", e);
                    }
                    try (RandomAccessFile raf = new RandomAccessFile(outFile, "rw")) {
                        byte[] buf = new byte[65536];
                        long pos = partStart;
                        int failures = 0;
                        while (pos <= partEnd && !cancelled.get()) {
                            long chunkEnd = Math.min(partEnd, pos + RANGE_CHUNK_BYTES - 1L);
                            HttpURLConnection c = null;
                            try {
                                c = (HttpURLConnection) new URL(streamUrl).openConnection();
                                applyCommonHeaders(c, referer, ua, cookie);
                                c.setRequestProperty("Range", "bytes=" + pos + "-" + chunkEnd);
                                int rc = c.getResponseCode();
                                if (rc != 206) {
                                    IOException httpErr = new IOException("HTTP " + rc + " in parallel range worker");
                                    if (!isRetryableHttp(rc)) {
                                        failures = MAX_CHUNK_RETRIES; // 403/404/410: the URL is dead, retrying is pointless
                                    }
                                    throw httpErr;
                                }
                                long readInChunk = 0L;
                                raf.seek(pos);
                                try (InputStream in = new BufferedInputStream(c.getInputStream(), 65536)) {
                                    int r;
                                    while ((r = in.read(buf)) != -1 && !cancelled.get()) {
                                        long maxCanWrite = (chunkEnd - pos) + 1L;
                                        int toWrite = (int) Math.min((long) r, maxCanWrite);
                                        if (toWrite <= 0) break;
                                        raf.write(buf, 0, toWrite);
                                        pos += toWrite;
                                        readInChunk += toWrite;
                                        long cur = sharedProgress.addAndGet(toWrite);
                                        gate.onBytesAdded(cur, resolvedGrandTotal, appCtx, notifId,
                                                fileName, status, phaseLabel, incognito);
                                        if (pos > chunkEnd) break;
                                    }
                                }
                                if (readInChunk <= 0L && !cancelled.get()) {
                                    throw new IOException("Zero bytes received in range chunk");
                                }
                                failures = 0; // progress made: reset the retry budget
                            } catch (IOException chunkErr) {
                                // Mobile networks drop sockets all the time; resume this slice from `pos`
                                // instead of failing the whole multi-hundred-MB download.
                                if (++failures > MAX_CHUNK_RETRIES || cancelled.get()) {
                                    throw chunkErr;
                                }
                                VeloLog.w(TAG, "Range chunk retry " + failures + " at " + pos, chunkErr);
                                try {
                                    Thread.sleep(700L * failures);
                                } catch (InterruptedException ie) {
                                    Thread.currentThread().interrupt();
                                    throw new IOException("Interrupted during retry", ie);
                                }
                            } finally {
                                if (c != null) {
                                    c.disconnect();
                                }
                            }
                        }
                    } catch (IOException ioe) {
                        cancelled.set(true);
                        firstErr.compareAndSet(null, ioe);
                    }
                }
            };
            if (slices.length == 1) {
                job.run();
            } else {
                Thread wt = VeloExecutors.newThread("VeloRangeW" + idx, job);
                wt.setDaemon(true);
                wt.start();
                workers.add(wt);
            }
        }
        for (Thread wt : workers) {
            try {
                wt.join();
            } catch (InterruptedException ie) {
                cancelled.set(true);
                Thread.currentThread().interrupt();
                throw new IOException("Parallel download interrupted", ie);
            }
        }
        if (firstErr.get() != null) {
            throw firstErr.get();
        }
        return streamTotal;
    }

    private static void muxMp4VideoAndAudio(File videoFile, File audioFile, File outFile) throws IOException {
        MediaExtractor vExt = new MediaExtractor();
        MediaExtractor aExt = new MediaExtractor();
        MediaMuxer muxer = null;
        try {
            vExt.setDataSource(videoFile.getAbsolutePath());
            aExt.setDataSource(audioFile.getAbsolutePath());

            int vSrcTrack = selectTrackByPrefix(vExt, "video/");
            int aSrcTrack = selectTrackByPrefix(aExt, "audio/");
            if (vSrcTrack < 0 || aSrcTrack < 0) {
                throw new IOException("Missing video or audio track for MP4 mux");
            }
            vExt.selectTrack(vSrcTrack);
            aExt.selectTrack(aSrcTrack);

            MediaFormat vFmt = vExt.getTrackFormat(vSrcTrack);
            MediaFormat aFmt = aExt.getTrackFormat(aSrcTrack);

            muxer = new MediaMuxer(outFile.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            int vDstTrack = muxer.addTrack(vFmt);
            int aDstTrack = muxer.addTrack(aFmt);
            muxer.start();

            int maxIn = 1024 * 1024;
            if (vFmt.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                maxIn = Math.max(maxIn, vFmt.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE));
            }
            ByteBuffer buffer = ByteBuffer.allocate(Math.min(maxIn, 16 * 1024 * 1024));
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();

            copyInterleaved(vExt, vDstTrack, aExt, aDstTrack, muxer, buffer, info);
            muxer.stop();
        } finally {
            vExt.release();
            aExt.release();
            if (muxer != null) {
                try {
                    muxer.release();
                } catch (RuntimeException e) {
                    VeloLog.w(TAG, "MediaMuxer release warning", e);
                }
            }
        }
    }

    private static int selectTrackByPrefix(MediaExtractor ext, String mimePrefix) {
        int count = ext.getTrackCount();
        for (int i = 0; i < count; i++) {
            MediaFormat fmt = ext.getTrackFormat(i);
            String mime = fmt.getString(MediaFormat.KEY_MIME);
            if (mime != null && mime.startsWith(mimePrefix)) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Writes video and audio samples in presentation-time order. Writing one whole track after the
     * other produces a non-interleaved MP4 that stutters / seeks slowly on many players and forces the
     * muxer to buffer an entire track's chunk table.
     */
    private static void copyInterleaved(MediaExtractor vExt, int vDst, MediaExtractor aExt, int aDst,
                                        MediaMuxer muxer, ByteBuffer buf, MediaCodec.BufferInfo info) {
        boolean vDone = false;
        boolean aDone = false;
        while (!vDone || !aDone) {
            long vt = vDone ? Long.MAX_VALUE : vExt.getSampleTime();
            long at = aDone ? Long.MAX_VALUE : aExt.getSampleTime();
            if (!vDone && vt < 0) {
                vDone = true;
                continue;
            }
            if (!aDone && at < 0) {
                aDone = true;
                continue;
            }
            boolean takeVideo = !vDone && (aDone || vt <= at);
            MediaExtractor ext = takeVideo ? vExt : aExt;
            if (!writeOneSample(ext, muxer, takeVideo ? vDst : aDst, buf, info)) {
                if (takeVideo) vDone = true;
                else aDone = true;
            }
        }
    }

    private static boolean writeOneSample(MediaExtractor ext, MediaMuxer muxer, int dstTrack,
                                          ByteBuffer buf, MediaCodec.BufferInfo info) {
        buf.clear();
        int sampleSize = ext.readSampleData(buf, 0);
        if (sampleSize < 0) {
            return false;
        }
        info.offset = 0;
        info.size = sampleSize;
        info.presentationTimeUs = Math.max(0L, ext.getSampleTime());
        info.flags = (ext.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_SYNC) != 0
                ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
        muxer.writeSampleData(dstTrack, buf, info);
        ext.advance();
        return true;
    }

    private static String saveFileToDownloads(Context appCtx, File srcFile, String finalName, String mime)
            throws IOException {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.Downloads.DISPLAY_NAME, finalName);
            cv.put(MediaStore.Downloads.MIME_TYPE, mime);
            cv.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
            cv.put(MediaStore.Downloads.IS_PENDING, Integer.valueOf(1));
            Uri mediaUri = appCtx.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
            if (mediaUri != null) {
                try (InputStream in = new FileInputStream(srcFile);
                     OutputStream out = appCtx.getContentResolver().openOutputStream(mediaUri)) {
                    if (out != null) {
                        byte[] buf = new byte[16384];
                        int r;
                        while ((r = in.read(buf)) != -1) {
                            out.write(buf, 0, r);
                        }
                        out.flush();
                    }
                }
                ContentValues done = new ContentValues();
                done.put(MediaStore.Downloads.IS_PENDING, Integer.valueOf(0));
                appCtx.getContentResolver().update(mediaUri, done, null, null);
                return mediaUri.toString();
            }
        }
        File dir = appCtx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
        if (dir == null) {
            dir = appCtx.getFilesDir();
        }
        if (!dir.exists() && !dir.mkdirs()) {
            VeloLog.i(TAG, "YouTube output dir check: " + dir);
        }
        File dest = new File(dir, finalName);
        try (InputStream in = new FileInputStream(srcFile);
             FileOutputStream out = new FileOutputStream(dest, false)) {
            byte[] buf = new byte[16384];
            int r;
            while ((r = in.read(buf)) != -1) {
                out.write(buf, 0, r);
            }
            out.getFD().sync();
        }
        return dest.getAbsolutePath();
    }

    // Pure-Java JSON helpers (JVM & Android compatible, zero org.json stub calls)
    private static String findObjectScalar(String json, String parentKey, String childKey) {
        String pNeedle = "\"" + parentKey + "\"";
        int pIdx = json.indexOf(pNeedle);
        if (pIdx < 0) return "";
        int brace = json.indexOf('{', pIdx + pNeedle.length());
        if (brace < 0) return "";
        int endBrace = findMatchingClose(json, brace, '{', '}');
        if (endBrace <= brace) return "";
        String sub = json.substring(brace, endBrace + 1);
        return extractTopScalar(sub, childKey);
    }

    private static List<RawFormat> parseFormatArray(String json, String arrayKey) {
        List<RawFormat> out = new ArrayList<RawFormat>();
        String needle = "\"" + arrayKey + "\"";
        int idx = json.indexOf(needle);
        if (idx < 0) return out;
        int openArr = json.indexOf('[', idx + needle.length());
        if (openArr < 0) return out;
        int closeArr = findMatchingClose(json, openArr, '[', ']');
        if (closeArr <= openArr) return out;

        int i = openArr + 1;
        while (i < closeArr) {
            char c = json.charAt(i);
            if (c == '"') {
                int[] p = new int[]{i};
                readJsonStr(json, p);
                i = p[0];
            } else if (c == '{') {
                int endObj = findMatchingClose(json, i, '{', '}');
                if (endObj <= i) break;
                String objStr = json.substring(i, endObj + 1);
                RawFormat rf = new RawFormat();
                rf.itag = parseIntSafe(extractTopScalar(objStr, "itag"));
                rf.url = extractTopScalar(objStr, "url");
                rf.mimeType = extractTopScalar(objStr, "mimeType").toLowerCase(Locale.ROOT);
                rf.qualityLabel = extractTopScalar(objStr, "qualityLabel");
                rf.height = parseIntSafe(extractTopScalar(objStr, "height"));
                rf.bitrate = parseLongSafe(extractTopScalar(objStr, "bitrate"));
                rf.contentLength = parseLongSafe(extractTopScalar(objStr, "contentLength"));
                if (rf.itag > 0) {
                    out.add(rf);
                }
                i = endObj + 1;
            } else {
                i++;
            }
        }
        return out;
    }

    private static String extractTopScalar(String objJson, String targetKey) {
        int i = 1;
        int len = objJson.length() - 1;
        int depth = 0;
        while (i < len) {
            char c = objJson.charAt(i);
            if (c == '"') {
                int[] kp = new int[]{i};
                String token = readJsonStr(objJson, kp);
                i = kp[0];
                if (depth == 0) {
                    while (i < len && objJson.charAt(i) <= ' ') i++;
                    if (i < len && objJson.charAt(i) == ':') {
                        i++;
                        while (i < len && objJson.charAt(i) <= ' ') i++;
                        if (targetKey.equals(token)) {
                            if (i < len && objJson.charAt(i) == '"') {
                                int[] vp = new int[]{i};
                                return readJsonStr(objJson, vp);
                            }
                            int start = i;
                            while (i < len && objJson.charAt(i) != ',' && objJson.charAt(i) != '}'
                                    && objJson.charAt(i) > ' ') {
                                i++;
                            }
                            return objJson.substring(start, i);
                        }
                    }
                }
                continue;
            }
            if (c == '{' || c == '[') depth++;
            else if (c == '}' || c == ']') depth--;
            i++;
        }
        return "";
    }

    private static int findMatchingClose(String s, int openPos, char openCh, char closeCh) {
        int depth = 0;
        int i = openPos;
        int len = s.length();
        while (i < len) {
            char c = s.charAt(i);
            if (c == '"') {
                int[] p = new int[]{i};
                readJsonStr(s, p);
                i = p[0];
                continue;
            }
            if (c == openCh) depth++;
            else if (c == closeCh) {
                depth--;
                if (depth == 0) return i;
            }
            i++;
        }
        return -1;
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
                char esc = s.charAt(i++);
                switch (esc) {
                    case '"': sb.append('"'); break;
                    case '\\': sb.append('\\'); break;
                    case '/': sb.append('/'); break;
                    case 'n': sb.append('\n'); break;
                    case 'r': sb.append('\r'); break;
                    case 't': sb.append('\t'); break;
                    case 'u':
                        if (i + 4 <= s.length()) {
                            try {
                                sb.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                            } catch (NumberFormatException e) {
                                VeloLog.w(TAG, "Unicode escape skip", e);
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

    private static int parseIntSafe(String s) {
        if (s == null || s.isEmpty()) return 0;
        try {
            return Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static long parseLongSafe(String s) {
        if (s == null || s.isEmpty()) return -1L;
        try {
            return Long.parseLong(s.trim());
        } catch (NumberFormatException e) {
            return -1L;
        }
    }
}
