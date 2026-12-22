package com.velo.browser;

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
            "com.google.android.youtube/21.26.364 (Linux; U; Android 11) gzip";
    private static final String IOS_CLIENT_UA =
            "com.google.ios.youtube/21.26.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)";
    /**
     * 1.1.8: the visionOS client is the only InnerTube client whose stream URLs still download without a
     * PO token or the JS player (yt-dlp 2026.12.12 default "jsless" client). ANDROID, ANDROID_VR and IOS
     * now need a GVS PO token: their URLs answer the 1 KB probe but return 403 later, which is why YouTube
     * downloads failed in 1.1.7.
     */
    static final String VISIONOS_CLIENT_UA =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15";
    static final String VISIONOS_CLIENT_VERSION = "1.02";
    static final int VISIONOS_CLIENT_ID = 101;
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
        int width;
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

        // Best H.264 (avc1) adaptive MP4 per resolution tier (handles 9:16 vertical Shorts up to 1080x1920)
        Map<Integer, RawFormat> bestAvcByHeight = new LinkedHashMap<Integer, RawFormat>();
        List<RawFormat> avcCandidates = new ArrayList<RawFormat>();
        for (RawFormat vf : adaptive) {
            int res = (vf.width > 0 && vf.height > 0) ? Math.min(vf.width, vf.height) : vf.height;
            if (vf.url.isEmpty() || res < 144 || res > 1080) {
                continue;
            }
            if (vf.mimeType.startsWith("video/mp4") && vf.mimeType.contains("avc1")) {
                vf.height = res;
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
        promptAndDownload(ctx, pageUrl, fallbackTitle, incognito, null);
    }

    /**
     * (1.1.8) With the tab's WebView the request carries the tab's YouTube visitor identity, and when
     * YouTube answers "confirm you're not a bot" it is repeated from inside the YouTube page itself.
     */
    public static void promptAndDownload(final Context ctx, final String pageUrl,
                                         final String fallbackTitle, final boolean incognito,
                                         android.webkit.WebView tabWebView) {
        final String videoId = extractVideoId(pageUrl);
        if (ctx == null || videoId == null) {
            return;
        }
        final java.lang.ref.WeakReference<android.webkit.WebView> wvRef =
                new java.lang.ref.WeakReference<android.webkit.WebView>(tabWebView);
        VeloDownloadNotifier.ensureNotificationPermissionIfNeeded(ctx);
        Toast.makeText(ctx, "Đang phân tích luồng video YouTube...", Toast.LENGTH_SHORT).show();
        final Handler ui = new Handler(Looper.getMainLooper());
        final Context appCtx = ctx.getApplicationContext();

        Thread extractor = VeloExecutors.newThread("VeloYtExtract", new Runnable() {
            @Override
            public void run() {
                final ExtractionResult res = fetchYoutubeStreamsSync(videoId, Session.capture(wvRef, appCtx, pageUrl));
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (res == null || res.options.isEmpty()) {
                            String why = lastFailureReason;
                            if (SIGN_IN_HINT.equals(why) && ctx instanceof Activity && !((Activity) ctx).isFinishing()) {
                                final android.webkit.WebView liveWv = wvRef.get();
                                new AlertDialog.Builder(ctx)
                                        .setTitle("Cần đăng nhập YouTube")
                                        .setMessage(SIGN_IN_HINT)
                                        .setPositiveButton("Đăng nhập ngay", new DialogInterface.OnClickListener() {
                                            @Override
                                            public void onClick(DialogInterface d, int w) {
                                                if (liveWv != null) {
                                                    liveWv.loadUrl("https://accounts.google.com/ServiceLogin?service=youtube"
                                                            + "&continue=" + urlEncode(pageUrl));
                                                }
                                            }
                                        })
                                        .setNegativeButton("Đóng", null)
                                        .show();
                                return;
                            }
                            Toast.makeText(appCtx, why != null ? why
                                            : "Không lấy được luồng tải cho video YouTube này. Kiểm tra mạng rồi thử lại.",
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
            "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip";
    static final String IOS_PRODUCER_CLIENT_UA =
            "com.google.ios.youtubeproducer/0.147.945 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)";

    /** Why the last extraction found nothing (YouTube's own reason), shown to the user. */
    static volatile String lastFailureReason = null;

    /**
     * Asks several InnerTube clients in turn and keeps the first answer whose stream URLs actually
     * serve bytes. visionOS and iOS Producer first (no PO token or JS player needed), then the signed-in
     * TVHTML5 tcl client (both in-page Chromium fetch and native HTTPS), then legacy app fallbacks.
     */
    private static ExtractionResult fetchYoutubeStreamsSync(String videoId, Session session) {
        lastFailureReason = null;
        String vd = session != null ? session.visitorData : "";
        String vrBody = "{\"videoId\":\"" + videoId + "\",\"context\":{\"client\":{"
                + "\"clientName\":\"ANDROID_VR\",\"clientVersion\":\"1.65.10\","
                + "\"deviceMake\":\"Oculus\",\"deviceModel\":\"Quest 3\","
                + "\"androidSdkVersion\":32,\"osName\":\"Android\",\"osVersion\":\"12L\","
                + "\"hl\":\"vi\",\"gl\":\"VN\"}},\"contentCheckOk\":true,\"racyCheckOk\":true}";
        String visionBody = withVisitor(buildVisionOsBody(videoId), vd);
        String producerBody = withVisitor(buildIosProducerBody(videoId), vd);
        ExtractionResult unverified = null;
        boolean botCheck = false;
        String[][] attempts = new String[][]{
                {visionBody, VISIONOS_CLIENT_UA, String.valueOf(VISIONOS_CLIENT_ID), VISIONOS_CLIENT_VERSION, ""},
                {producerBody, IOS_PRODUCER_CLIENT_UA, "92", "0.147.945", ""},
                {visionBody, VISIONOS_CLIENT_UA, String.valueOf(VISIONOS_CLIENT_ID), VISIONOS_CLIENT_VERSION, "page"},
                {"", TV_CLIENT_UA, "7", TV_CLIENT_VERSION, "tv"},
                {withVisitor(vrBody, vd), ANDROID_VR_CLIENT_UA, "28", "1.65.10", ""},
                {withVisitor(buildAndroidBody(videoId), vd), ANDROID_CLIENT_UA, "3", "21.26.364", ""},
                {withVisitor(buildIosBody(videoId), vd), IOS_CLIENT_UA, "5", "21.26.4", ""},
        };
        for (String[] a : attempts) {
            ExtractionResult r;
            if ("tv".equals(a[4])) {
                if (session == null || session.app == null) {
                    continue;
                }
                r = tvPlayer(videoId, session);
            } else if ("page".equals(a[4])) {
                if (session == null || !botCheck) {
                    continue;
                }
                String json = session.playerFromPage(a[0], a[2], a[3]);
                r = json != null ? parsePlayerResponseJson(json, a[1]) : null;
                if (r == null && json != null) {
                    noteFailure(json);
                }
            } else {
                r = postInnerTubePlayer(a[0], a[1], a[2], a[3], session);
            }
            if (r == null || r.options.isEmpty()) {
                botCheck = botCheck || isBotCheck(lastFailureReason);
                continue;
            }
            if (unverified == null) {
                unverified = r;
            }
            ExtractionResult usable = keepServableOptions(r);
            if (usable != null) {
                lastFailureReason = null;
                return usable;
            }
        }
        if (unverified != null && !botCheck) {
            lastFailureReason = "YouTube chặn tải luồng của video này (cần xác minh). Thử lại sau ít phút.";
        }
        if (botCheck && session != null && sapisidAuthorization(session.allCookies, 0L, "x") == null) {
            lastFailureReason = SIGN_IN_HINT;
        }
        return null;
    }

    /** Session data of the tab: YouTube visitor id, account auth context and the live WebView page. */
    static final class Session {
        final String visitorData;
        final String cookies;
        final java.lang.ref.WeakReference<android.webkit.WebView> page;
        String allCookies = "";
        String sessionIndex = null;
        String delegatedSessionId = null;
        String userSessionId = null;
        Context app;

        Session(String visitorData, String cookies, java.lang.ref.WeakReference<android.webkit.WebView> page) {
            this.visitorData = visitorData == null ? "" : visitorData;
            this.cookies = cookies == null ? "" : cookies;
            this.page = page;
        }

        /** Runs on the extraction thread; reads ytcfg auth/visitor context (≤ 1.5 s) and www + m.youtube cookies. */
        static Session capture(java.lang.ref.WeakReference<android.webkit.WebView> ref, Context app, String pageUrl) {
            android.webkit.WebView wv = ref != null ? ref.get() : null;
            String vd = "";
            String all = "";
            String sessIdx = null;
            String delegId = null;
            String usrId = null;
            try {
                android.webkit.CookieManager cm = android.webkit.CookieManager.getInstance();
                all = mergeCookies(cm.getCookie("https://www.youtube.com"), cm.getCookie("https://m.youtube.com"));
                if (pageUrl != null && pageUrl.startsWith("https://")) {
                    all = mergeCookies(all, cm.getCookie(pageUrl));
                }
            } catch (RuntimeException e) {
                VeloLog.w(TAG, "YouTube cookies unavailable", e);
            }
            if (wv != null) {
                String meta = evalSync(ref, "(function(){try{var g=window.ytcfg&&ytcfg.get?function(k){var v=ytcfg.get(k);"
                        + "return v==null?'':String(v)}:null;if(!g)return '';"
                        + "return [g('VISITOR_DATA'),g('SESSION_INDEX'),g('DATASYNC_ID'),"
                        + "g('DELEGATED_SESSION_ID'),g('USER_SESSION_ID')].join('\\n');}catch(e){return ''}})()", 1500L);
                if (meta != null && !meta.isEmpty()) {
                    String[] parts = meta.split("\n", -1);
                    if (parts.length > 0 && looksLikeVisitorData(parts[0])) {
                        vd = parts[0];
                    }
                    if (parts.length > 1 && !parts[1].trim().isEmpty()) {
                        sessIdx = parts[1].trim();
                    }
                    String[] ds = parseDataSyncId(parts.length > 2 ? parts[2].trim() : "");
                    delegId = (parts.length > 3 && !parts[3].trim().isEmpty()) ? parts[3].trim() : ds[0];
                    usrId = (parts.length > 4 && !parts[4].trim().isEmpty()) ? parts[4].trim() : ds[1];
                }
            }
            String ck = visitorCookies(all);
            Session out = new Session(vd, ck, ref);
            out.allCookies = all == null ? "" : all;
            out.sessionIndex = sessIdx;
            out.delegatedSessionId = delegId;
            out.userSessionId = usrId;
            out.app = app;
            return out;
        }

        /** The player request made with fetch() by the YouTube page in the tab; null when not possible. */
        String playerFromPage(String body, String clientId, String clientVersion) {
            return runPageScript(pageFetchScript(nextPageKey(), body, clientId, clientVersion));
        }

        /** Signed-in TVHTML5 request made through the YouTube tab's Chromium HTTP/3 stack + real cookies. */
        String tvFromPage(String body, Map<String, String> headers) {
            final String key = nextPageKey();
            return runPageScript(tvPageFetchScript(key, body, headers), key);
        }

        private String nextPageKey() {
            return "__veloYt" + Long.toString(System.nanoTime() & 0xFFFFFFFL, 36);
        }

        private String runPageScript(String startScript) {
            int k = startScript.indexOf("window['__veloYt");
            if (k < 0) {
                return null;
            }
            int s = k + "window['".length();
            int e = startScript.indexOf("']", s);
            return e > s ? runPageScript(startScript, startScript.substring(s, e)) : null;
        }

        private String runPageScript(String start, String key) {
            android.webkit.WebView wv = page != null ? page.get() : null;
            if (wv == null) {
                return null;
            }
            String ok = evalSync(page, start, 1500L);
            if (!"1".equals(ok)) {
                return null;
            }
            long deadline = System.currentTimeMillis() + 15000L;
            while (System.currentTimeMillis() < deadline) {
                try {
                    Thread.sleep(250L);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return null;
                }
                String r = evalSync(page, "(function(){var r=window['" + key + "'];if(r!=null){delete window['"
                        + key + "'];}return r==null?null:r;})()", 1500L);
                if (r != null) {
                    return r.startsWith("ERR:") ? null : r;
                }
            }
            return null;
        }
    }

    /** Unauthenticated client POST inside the YouTube tab: omits account cookies so SAPISIDHASH mismatch never occurs. */
    static String pageFetchScript(String key, String body, String clientId, String clientVersion) {
        return "(function(){try{if(!/(^|\\.)youtube\\.com$/.test(location.hostname))return 0;"
                + "var b=" + body + ";var vd='';try{vd=(window.ytcfg&&ytcfg.get&&ytcfg.get('VISITOR_DATA'))||''}catch(e){}"
                + "if(vd)b.context.client.visitorData=vd;"
                + "var h={'Content-Type':'application/json','X-YouTube-Client-Name':'" + clientId + "',"
                + "'X-YouTube-Client-Version':'" + clientVersion + "'};if(vd)h['X-Goog-Visitor-Id']=vd;"
                + "fetch('/youtubei/v1/player?prettyPrint=false',{method:'POST',credentials:'omit',headers:h,"
                + "body:JSON.stringify(b)}).then(function(r){return r.json()}).then(function(j){"
                + "window['" + key + "']=JSON.stringify({playabilityStatus:j.playabilityStatus||{},"
                + "videoDetails:{videoId:(j.videoDetails||{}).videoId||'',title:(j.videoDetails||{}).title||''},"
                + "streamingData:j.streamingData||{}})}).catch(function(e){window['" + key + "']='ERR:'+e});"
                + "return 1}catch(e){return 0}})()";
    }

    /** Authenticated TVHTML5 POST inside the YouTube tab with credentials:'include' and SAPISIDHASH headers. */
    static String tvPageFetchScript(String key, String body, Map<String, String> headers) {
        StringBuilder hJson = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<String, String> e : headers.entrySet()) {
            String k = e.getKey();
            if ("Cookie".equalsIgnoreCase(k) || "Origin".equalsIgnoreCase(k) || "User-Agent".equalsIgnoreCase(k)) {
                continue; // forbidden fetch header names; browser attaches real cookies & Origin automatically
            }
            if (!first) {
                hJson.append(',');
            }
            first = false;
            hJson.append(MiniJson.quote(k)).append(':').append(MiniJson.quote(e.getValue()));
        }
        hJson.append('}');
        return "(function(){try{if(!/(^|\\.)youtube\\.com$/.test(location.hostname))return 0;"
                + "var b=" + body + ";var h=" + hJson + ";"
                + "fetch('/youtubei/v1/player?prettyPrint=false',{method:'POST',credentials:'include',headers:h,"
                + "body:JSON.stringify(b)}).then(function(r){return r.json()}).then(function(j){"
                + "window['" + key + "']=JSON.stringify({playabilityStatus:j.playabilityStatus||{},"
                + "videoDetails:{videoId:(j.videoDetails||{}).videoId||'',title:(j.videoDetails||{}).title||''},"
                + "streamingData:j.streamingData||{}})}).catch(function(e){window['" + key + "']='ERR:'+e});"
                + "return 1}catch(e){return 0}})()";
    }

    /** Runs {@code js} in the page from a worker thread and waits for its (decoded string) result. */
    static String evalSync(final java.lang.ref.WeakReference<android.webkit.WebView> ref, final String js,
                           long timeoutMs) {
        final java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
        final String[] out = new String[1];
        new Handler(Looper.getMainLooper()).post(new Runnable() {
            @Override
            public void run() {
                android.webkit.WebView wv = ref.get();
                if (wv == null) {
                    done.countDown();
                    return;
                }
                try {
                    wv.evaluateJavascript(js, new android.webkit.ValueCallback<String>() {
                        @Override
                        public void onReceiveValue(String v) {
                            out[0] = v;
                            done.countDown();
                        }
                    });
                } catch (RuntimeException e) {
                    VeloLog.w(TAG, "page script failed", e);
                    done.countDown();
                }
            }
        });
        try {
            if (!done.await(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                return null;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
        return decodeJsValue(out[0]);
    }

    /** evaluateJavascript result → plain value: JSON string decoded, "null"/"undefined" → null, numbers as-is. */
    static String decodeJsValue(String raw) {
        if (raw == null || "null".equals(raw) || "undefined".equals(raw)) {
            return null;
        }
        if (raw.startsWith("\"")) {
            Object o = MiniJson.parse(raw);
            return o instanceof String ? (String) o : null;
        }
        return raw;
    }

    /** Only the anonymous visitor cookies; account cookies never go to app clients. */
    static String visitorCookies(String all) {
        if (all == null || all.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (String part : all.split(";")) {
            String p = part.trim();
            int eq = p.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String name = p.substring(0, eq);
            if ("VISITOR_INFO1_LIVE".equals(name) || "VISITOR_PRIVACY_METADATA".equals(name) || "YSC".equals(name)
                    || "__Secure-YNID".equals(name) || "__Secure-ROLLOUT_TOKEN".equals(name)
                    || "PREF".equals(name) || "SOCS".equals(name) || "GPS".equals(name)) {
                if (sb.length() > 0) {
                    sb.append("; ");
                }
                sb.append(p);
            }
        }
        return sb.toString();
    }

    static boolean looksLikeVisitorData(String v) {
        if (v == null || v.length() < 16 || v.length() > 400) {
            return false;
        }
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                    || c == '-' || c == '_' || c == '%' || c == '=')) {
                return false;
            }
        }
        return true;
    }

    /** Adds the visitor id to an InnerTube body (every body here carries "hl":"vi"). */
    static String withVisitor(String body, String visitorData) {
        if (body == null || visitorData == null || visitorData.isEmpty() || !looksLikeVisitorData(visitorData)) {
            return body;
        }
        return body.replace("\"hl\":\"vi\"", "\"visitorData\":\"" + visitorData + "\",\"hl\":\"vi\"");
    }

    static boolean isBotCheck(String reason) {
        return reason != null && reason.contains("chống robot");
    }

    private static void noteFailure(String json) {
        if (lastFailureReason == null) {
            lastFailureReason = explainPlayability(findObjectScalar(json, "playabilityStatus", "status"),
                    findObjectScalar(json, "playabilityStatus", "reason"));
        }
    }

    /** Bot check and the tab is not signed in to YouTube: the TV client works only with a sign-in. */
    static final String SIGN_IN_HINT = "YouTube đang chặn mạng này (chống robot). Đăng nhập YouTube trong Velo "
            + "(m.youtube.com) rồi bấm tải lại: Velo sẽ tải bằng phiên đăng nhập của bạn.";

    static final String TV_CLIENT_UA = "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/Version";
    static final String TV_CLIENT_VERSION = "5.20260707";

    /**
     * The TVHTML5 client (yt-dlp's default for signed-in users). Uses the 8-digit tcl STS player variant
     * required by FORCE_STS_SUFFIX '001', sends the request from the tab's Chromium session first (falling
     * back to native HTTPS), and unscrambles BOTH signatureCipher AND direct-URL n-challenges.
     */
    private static ExtractionResult tvPlayer(String videoId, Session session) {
        try {
            String iframe = httpGetText("https://www.youtube.com/iframe_api", 256 * 1024);
            String pid = VeloYtSolver.playerIdFrom(iframe);
            if (pid == null) {
                VeloLog.i(TAG, "tv: no player id");
                return null;
            }
            java.io.File player = VeloYtSolver.player(session.app, pid);
            int sts = VeloYtSolver.stsFrom(VeloYtSolver.readText(player, 8 * 1024 * 1024));
            String body = withVisitor(buildTvBody(videoId, sts), session.visitorData);
            String pageOrigin = "https://www.youtube.com";
            android.webkit.WebView liveWv = session.page != null ? session.page.get() : null;
            if (liveWv != null) {
                String host = evalSync(session.page, "(function(){try{return location.origin||''}catch(e){return ''}})()", 800L);
                if (host != null && host.endsWith("youtube.com") && host.startsWith("https://")) {
                    pageOrigin = host;
                }
            }
            long nowSec = System.currentTimeMillis() / 1000L;
            Map<String, String> pageHdrs = tvHeaders(session.allCookies, session.visitorData, nowSec,
                    session.sessionIndex, session.delegatedSessionId, session.userSessionId, pageOrigin);
            String json = session.tvFromPage(body, pageHdrs);
            if (json == null || !"OK".equalsIgnoreCase(findObjectScalar(json, "playabilityStatus", "status"))) {
                HttpURLConnection conn = (HttpURLConnection) new URL(PLAYER_ENDPOINT).openConnection();
                try {
                    conn.setRequestMethod("POST");
                    conn.setDoOutput(true);
                    conn.setConnectTimeout(9000);
                    conn.setReadTimeout(15000);
                    Map<String, String> h = tvHeaders(session.allCookies, session.visitorData,
                            System.currentTimeMillis() / 1000L, session.sessionIndex,
                            session.delegatedSessionId, session.userSessionId);
                    for (Map.Entry<String, String> e : h.entrySet()) {
                        conn.setRequestProperty(e.getKey(), e.getValue());
                    }
                    try (OutputStream os = conn.getOutputStream()) {
                        os.write(body.getBytes(StandardCharsets.UTF_8));
                    }
                    if (conn.getResponseCode() == 200) {
                        json = VeloGemini.readAll(conn.getInputStream(), 4 * 1024 * 1024);
                    } else {
                        VeloLog.i(TAG, "tv HTTP " + conn.getResponseCode());
                    }
                } finally {
                    conn.disconnect();
                }
            }
            if (json == null || !"OK".equalsIgnoreCase(findObjectScalar(json, "playabilityStatus", "status"))) {
                if (json != null) {
                    noteFailure(json);
                }
                return null;
            }
            List<String>[] ch = cipherChallenges(json);
            if (!ch[0].isEmpty() || !ch[1].isEmpty()) {
                Map<String, String>[] solved = VeloYtSolver.solve(session.app, player, ch[0], ch[1], 45_000L);
                if (solved == null) {
                    lastFailureReason = "Không giải được mã luồng của YouTube lần này. Thử lại sau ít phút.";
                    return null;
                }
                json = resolveCiphers(json, solved[0], solved[1]);
            }
            return parsePlayerResponseJson(json, TV_CLIENT_UA);
        } catch (IOException | RuntimeException e) {
            VeloLog.w(TAG, "tv client", e);
            return null;
        }
    }

    static String buildTvBody(String videoId, int sts) {
        return "{\"videoId\":\"" + videoId + "\",\"context\":{\"client\":{"
                + "\"clientName\":\"TVHTML5\",\"clientVersion\":\"" + TV_CLIENT_VERSION + "\","
                + "\"userAgent\":\"" + TV_CLIENT_UA + "\","
                + "\"hl\":\"vi\",\"gl\":\"VN\"}},"
                + (sts > 0 ? "\"playbackContext\":{\"contentPlaybackContext\":{\"html5Preference\":\"HTML5_PREF_WANTS\","
                + "\"signatureTimestamp\":" + sts + "}}," : "")
                + "\"contentCheckOk\":true,\"racyCheckOk\":true}";
    }

    /** Parses ytcfg DATASYNC_ID ("delegated||user" or "user||") into {delegatedOrNull, userOrNull}. */
    static String[] parseDataSyncId(String dataSyncId) {
        if (dataSyncId == null || dataSyncId.isEmpty()) {
            return new String[]{null, null};
        }
        int sep = dataSyncId.indexOf("||");
        if (sep < 0) {
            return new String[]{null, dataSyncId};
        }
        String first = dataSyncId.substring(0, sep).trim();
        String second = dataSyncId.substring(sep + 2).trim();
        if (!second.isEmpty()) {
            return new String[]{first.isEmpty() ? null : first, second};
        }
        return new String[]{null, first.isEmpty() ? null : first};
    }

    /** Merges cookie headers from www.youtube.com and m.youtube.com, keeping the first value of each cookie name. */
    static String mergeCookies(String primary, String secondary) {
        Map<String, String> seen = new LinkedHashMap<String, String>();
        for (String src : new String[]{primary, secondary}) {
            if (src == null || src.isEmpty()) {
                continue;
            }
            for (String part : src.split(";")) {
                String p = part.trim();
                int eq = p.indexOf('=');
                if (eq <= 0) {
                    continue;
                }
                String name = p.substring(0, eq).trim();
                if (!seen.containsKey(name)) {
                    seen.put(name, name + "=" + p.substring(eq + 1));
                }
            }
        }
        StringBuilder sb = new StringBuilder();
        for (String kv : seen.values()) {
            if (sb.length() > 0) {
                sb.append("; ");
            }
            sb.append(kv);
        }
        return sb.toString();
    }

    /** Headers of the TV request: sign-in hash when the tab is signed in to YouTube (as youtube.com sends). */
    static Map<String, String> tvHeaders(String allCookies, String visitorData, long nowSeconds) {
        return tvHeaders(allCookies, visitorData, nowSeconds, null, null, null);
    }

    static Map<String, String> tvHeaders(String allCookies, String visitorData, long nowSeconds,
                                         String sessionIndex, String delegatedSessionId, String userSessionId) {
        return tvHeaders(allCookies, visitorData, nowSeconds, sessionIndex, delegatedSessionId, userSessionId,
                "https://www.youtube.com");
    }

    static Map<String, String> tvHeaders(String allCookies, String visitorData, long nowSeconds,
                                         String sessionIndex, String delegatedSessionId, String userSessionId,
                                         String origin) {
        String orig = (origin != null && !origin.isEmpty()) ? origin : "https://www.youtube.com";
        Map<String, String> h = new LinkedHashMap<String, String>();
        h.put("Content-Type", "application/json");
        h.put("User-Agent", TV_CLIENT_UA);
        h.put("X-YouTube-Client-Name", "7");
        h.put("X-YouTube-Client-Version", TV_CLIENT_VERSION);
        h.put("Origin", orig);
        if (visitorData != null && !visitorData.isEmpty()) {
            h.put("X-Goog-Visitor-Id", visitorData);
        }
        if (allCookies != null && !allCookies.isEmpty()) {
            h.put("Cookie", allCookies);
            String auth = sapisidAuthorization(allCookies, nowSeconds, orig, userSessionId);
            if (auth != null) {
                h.put("Authorization", auth);
                h.put("X-Origin", orig);
                h.put("X-Goog-AuthUser", (sessionIndex != null && !sessionIndex.isEmpty()) ? sessionIndex : "0");
                if (delegatedSessionId != null && !delegatedSessionId.isEmpty()) {
                    h.put("X-Goog-PageId", delegatedSessionId);
                }
                if (cookieValue(allCookies, "LOGIN_INFO") != null) {
                    h.put("X-Youtube-Bootstrap-Logged-In", "true");
                }
            }
        }
        return h;
    }

    /** "SAPISIDHASH ts_sha1([u ]ts SAPISID origin)[_u] …" or null when signed out. */
    static String sapisidAuthorization(String cookies, long ts, String origin) {
        return sapisidAuthorization(cookies, ts, origin, null);
    }

    static String sapisidAuthorization(String cookies, long ts, String origin, String userSessionId) {
        String sapisid = cookieValue(cookies, "SAPISID");
        String p1 = cookieValue(cookies, "__Secure-1PAPISID");
        String p3 = cookieValue(cookies, "__Secure-3PAPISID");
        if (sapisid == null) {
            sapisid = p3;
        }
        boolean hasUser = userSessionId != null && !userSessionId.isEmpty();
        StringBuilder b = new StringBuilder();
        String[][] schemes = {{"SAPISIDHASH", sapisid}, {"SAPISID1PHASH", p1}, {"SAPISID3PHASH", p3}};
        for (String[] sc : schemes) {
            if (sc[1] == null || sc[1].isEmpty()) {
                continue;
            }
            String input = (hasUser ? (userSessionId + " ") : "") + ts + " " + sc[1] + " " + origin;
            String hash = sha1Hex(input);
            if (b.length() > 0) {
                b.append(' ');
            }
            b.append(sc[0]).append(' ').append(ts).append('_').append(hash);
            if (hasUser) {
                b.append("_u");
            }
        }
        return b.length() == 0 ? null : b.toString();
    }

    static String cookieValue(String cookies, String name) {
        if (cookies == null) {
            return null;
        }
        for (String part : cookies.split(";")) {
            String p = part.trim();
            if (p.startsWith(name + "=")) {
                return p.substring(name.length() + 1);
            }
        }
        return null;
    }

    static String sha1Hex(String s) {
        try {
            byte[] d = java.security.MessageDigest.getInstance("SHA-1").digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder b = new StringBuilder(40);
            for (byte x : d) {
                b.append(Character.forDigit((x >> 4) & 0xF, 16)).append(Character.forDigit(x & 0xF, 16));
            }
            return b.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** {url, s, sp} of a signatureCipher value ("s=…&sp=sig&url=https%3A…"). */
    static String[] parseCipher(String cipher) {
        String url = null;
        String sig = null;
        String sp = "signature";
        for (String kv : cipher.split("&")) {
            int eq = kv.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String k = kv.substring(0, eq);
            String v = urlDecode(kv.substring(eq + 1));
            if ("url".equals(k)) {
                url = v;
            } else if ("s".equals(k)) {
                sig = v;
            } else if ("sp".equals(k)) {
                sp = v;
            }
        }
        return new String[]{url, sig, sp};
    }

    private static String urlDecode(String v) {
        try {
            return java.net.URLDecoder.decode(v, "UTF-8");
        } catch (java.io.UnsupportedEncodingException | IllegalArgumentException e) {
            return v;
        }
    }

    private static String urlEncode(String v) {
        try {
            return java.net.URLEncoder.encode(v, "UTF-8");
        } catch (java.io.UnsupportedEncodingException e) {
            return v;
        }
    }

    /** Value of query parameter {@code key} in {@code url}, or null. */
    static String queryParam(String url, String key) {
        int q = url == null ? -1 : url.indexOf('?');
        if (q < 0) {
            return null;
        }
        for (String pair : url.substring(q + 1).split("&")) {
            if (pair.startsWith(key + "=")) {
                return urlDecode(pair.substring(key.length() + 1));
            }
        }
        return null;
    }

    static String replaceParam(String url, String key, String value) {
        int q = url.indexOf('?');
        if (q < 0) {
            return url;
        }
        StringBuilder b = new StringBuilder(url.substring(0, q + 1));
        boolean first = true;
        for (String pair : url.substring(q + 1).split("&")) {
            if (!first) {
                b.append('&');
            }
            first = false;
            b.append(pair.startsWith(key + "=") ? key + "=" + urlEncode(value) : pair);
        }
        return b.toString();
    }

    /** Every string value of {@code key} (e.g. "signatureCipher" or "url") in {@code json}, in order. */
    static List<String> stringFieldValues(String json, String key) {
        List<String> out = new ArrayList<String>();
        if (json == null) {
            return out;
        }
        String needle = "\"" + key + "\"";
        int i = 0;
        while ((i = json.indexOf(needle, i)) >= 0) {
            int colon = json.indexOf(':', i + needle.length());
            if (colon < 0) {
                break;
            }
            int k = colon + 1;
            while (k < json.length() && json.charAt(k) <= ' ') {
                k++;
            }
            if (k >= json.length() || json.charAt(k) != '"') {
                i = k;
                continue;
            }
            int[] p = new int[]{k};
            out.add(readJsonStr(json, p));
            i = p[0];
        }
        return out;
    }

    static List<String> cipherValues(String json) {
        return stringFieldValues(json, "signatureCipher");
    }

    /** {sig challenges, n challenges} across BOTH signatureCipher AND direct "url" formats (no duplicates). */
    @SuppressWarnings("unchecked")
    static List<String>[] cipherChallenges(String json) {
        List<String> sigs = new ArrayList<String>();
        List<String> ns = new ArrayList<String>();
        for (String c : cipherValues(json)) {
            String[] p = parseCipher(c);
            if (p[1] != null && !sigs.contains(p[1])) {
                sigs.add(p[1]);
            }
            String n = p[0] != null ? queryParam(p[0], "n") : null;
            if (n != null && !ns.contains(n)) {
                ns.add(n);
            }
        }
        for (String u : stringFieldValues(json, "url")) {
            if (u.contains("/videoplayback")) {
                String n = queryParam(u, "n");
                if (n != null && !ns.contains(n)) {
                    ns.add(n);
                }
            }
        }
        return new List[]{sigs, ns};
    }

    /**
     * Resolves BOTH "signatureCipher":"…" AND direct "url":"…&n=…" using the solved maps; drops any
     * format whose sig or n challenge could not be solved so guaranteed-403 URLs are never probed.
     */
    static String resolveCiphers(String json, Map<String, String> sigs, Map<String, String> ns) {
        String step1 = rewriteDirectUrlN(json, ns);
        StringBuilder out = new StringBuilder(step1.length());
        String needle = "\"signatureCipher\"";
        int from = 0;
        int i;
        while ((i = step1.indexOf(needle, from)) >= 0) {
            int colon = step1.indexOf(':', i + needle.length());
            int q = colon < 0 ? -1 : step1.indexOf('"', colon);
            if (q < 0) {
                break;
            }
            int[] p = new int[]{q};
            String cipher = readJsonStr(step1, p);
            String[] c = parseCipher(cipher);
            out.append(step1, from, i);
            String sig = c[1] != null && sigs != null ? sigs.get(c[1]) : null;
            if (c[0] != null && sig != null) {
                String url = c[0];
                String n = queryParam(url, "n");
                String solvedN = n != null && ns != null ? ns.get(n) : null;
                if (n != null && solvedN == null) {
                    out.append("\"unsolvedCipher\":\"\"");
                } else {
                    if (solvedN != null) {
                        url = replaceParam(url, "n", solvedN);
                    }
                    url = url + "&" + c[2] + "=" + urlEncode(sig);
                    out.append("\"url\":").append(MiniJson.quote(url));
                }
            } else {
                out.append("\"unsolvedCipher\":\"\"");
            }
            from = p[0];
        }
        out.append(step1, from, step1.length());
        return out.toString();
    }

    private static String rewriteDirectUrlN(String json, Map<String, String> ns) {
        StringBuilder out = new StringBuilder(json.length());
        String needle = "\"url\"";
        int from = 0;
        int i;
        while ((i = json.indexOf(needle, from)) >= 0) {
            int colon = json.indexOf(':', i + needle.length());
            if (colon < 0) {
                break;
            }
            int k = colon + 1;
            while (k < json.length() && json.charAt(k) <= ' ') {
                k++;
            }
            if (k >= json.length() || json.charAt(k) != '"') {
                out.append(json, from, k);
                from = k;
                continue;
            }
            int[] p = new int[]{k};
            String url = readJsonStr(json, p);
            out.append(json, from, i);
            String n = url.contains("/videoplayback") ? queryParam(url, "n") : null;
            if (n != null) {
                String solvedN = ns != null ? ns.get(n) : null;
                if (solvedN != null) {
                    out.append("\"url\":").append(MiniJson.quote(replaceParam(url, "n", solvedN)));
                } else {
                    out.append("\"unsolvedUrl\":\"\"");
                }
            } else {
                out.append(json, i, p[0]);
            }
            from = p[0];
        }
        out.append(json, from, json.length());
        return out.toString();
    }

    private static String httpGetText(String url, int max) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(9000);
            c.setReadTimeout(12000);
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0 Mobile Safari/537.36");
            if (c.getResponseCode() != 200) {
                throw new IOException("HTTP " + c.getResponseCode());
            }
            return VeloGemini.readAll(c.getInputStream(), max);
        } finally {
            c.disconnect();
        }
    }

    static String buildVisionOsBody(String videoId) {
        return "{\"videoId\":\"" + videoId + "\",\"context\":{\"client\":{"
                + "\"clientName\":\"VISIONOS\",\"clientVersion\":\"" + VISIONOS_CLIENT_VERSION + "\","
                + "\"deviceMake\":\"Apple\",\"deviceModel\":\"RealityDevice17,1\","
                + "\"osName\":\"visionOS\",\"osVersion\":\"26.5.23O471\","
                + "\"hl\":\"vi\",\"gl\":\"VN\"}},\"contentCheckOk\":true,\"racyCheckOk\":true}";
    }

    static String buildIosProducerBody(String videoId) {
        return "{\"videoId\":\"" + videoId + "\",\"context\":{\"client\":{"
                + "\"clientName\":\"IOS_PRODUCER\",\"clientVersion\":\"0.147.945\","
                + "\"deviceMake\":\"Apple\",\"deviceModel\":\"iPhone16,2\","
                + "\"osName\":\"iPhone\",\"osVersion\":\"18.3.2.22D82\","
                + "\"hl\":\"vi\",\"gl\":\"VN\"}},\"contentCheckOk\":true,\"racyCheckOk\":true}";
    }

    /** User-facing text for a playabilityStatus that is not OK. */
    static String explainPlayability(String status, String reason) {
        String st = status == null ? "" : status.toUpperCase(java.util.Locale.ROOT);
        String r = reason == null ? "" : reason.trim();
        if ("LOGIN_REQUIRED".equals(st)) {
            String low = r.toLowerCase(java.util.Locale.ROOT);
            if (low.contains("robot") || low.contains("bot")) {
                return "YouTube đang yêu cầu xác minh mạng này (chống robot). Phát video vài giây rồi bấm tải lại, "
                        + "hoặc đổi Wi-Fi/4G.";
            }
            return "Video yêu cầu đăng nhập (giới hạn độ tuổi hoặc riêng tư): không tải được.";
        }
        if ("UNPLAYABLE".equals(st) || "ERROR".equals(st)) {
            return r.isEmpty() ? "Video không phát được ở khu vực này hoặc đã bị gỡ." : ("YouTube: " + r);
        }
        if ("LIVE_STREAM_OFFLINE".equals(st)) {
            return "Buổi phát trực tiếp chưa bắt đầu hoặc đã kết thúc.";
        }
        return r.isEmpty() ? null : ("YouTube: " + r);
    }

    private static String buildAndroidBody(String videoId) {
        return "{\"videoId\":\"" + videoId + "\",\"context\":{\"client\":{"
                + "\"clientName\":\"ANDROID\",\"clientVersion\":\"21.26.364\","
                + "\"androidSdkVersion\":30,\"osName\":\"Android\",\"osVersion\":\"11\","
                + "\"hl\":\"vi\",\"gl\":\"VN\"}},\"contentCheckOk\":true,\"racyCheckOk\":true}";
    }

    private static String buildIosBody(String videoId) {
        return "{\"videoId\":\"" + videoId + "\",\"context\":{\"client\":{"
                + "\"clientName\":\"IOS\",\"clientVersion\":\"21.26.4\","
                + "\"deviceMake\":\"Apple\",\"deviceModel\":\"iPhone16,2\","
                + "\"osName\":\"iPhone\",\"osVersion\":\"18.3.2.22D82\","
                + "\"hl\":\"vi\",\"gl\":\"VN\"}},\"contentCheckOk\":true,\"racyCheckOk\":true}";
    }

    /**
     * Where to probe a stream: the middle of the file (from the URL's clen=). URLs that lack a PO token serve
     * the first megabyte and then answer 403, so probing byte 0 accepted streams that later failed.
     */
    static long probeOffset(String url) {
        long clen = queryLong(url, "clen");
        return clen > 4096L ? (clen / 2L) & ~1023L : 0L;
    }

    static long queryLong(String url, String key) {
        if (url == null) {
            return -1L;
        }
        int q = url.indexOf('?');
        if (q < 0) {
            return -1L;
        }
        for (String pair : url.substring(q + 1).split("&")) {
            if (pair.startsWith(key + "=")) {
                try {
                    return Long.parseLong(pair.substring(key.length() + 1));
                } catch (NumberFormatException e) {
                    return -1L;
                }
            }
        }
        return -1L;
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
            long at = probeOffset(url);
            c.setRequestProperty("Range", "bytes=" + at + "-" + (at + 1023L));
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

    private static ExtractionResult postInnerTubePlayer(String jsonBody, String ua, String clientId,
                                                        String clientVersion, Session session) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(PLAYER_ENDPOINT).openConnection();
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(9000);
            conn.setReadTimeout(12000);
            conn.setRequestProperty("Content-Type", "application/json");
            conn.setRequestProperty("User-Agent", ua);
            conn.setRequestProperty("X-YouTube-Client-Name", clientId);
            conn.setRequestProperty("X-YouTube-Client-Version", clientVersion);
            conn.setRequestProperty("Origin", "https://www.youtube.com");
            if (session != null && !session.visitorData.isEmpty()) {
                conn.setRequestProperty("X-Goog-Visitor-Id", session.visitorData);
            }
            if (session != null && !session.cookies.isEmpty()) {
                conn.setRequestProperty("Cookie", session.cookies);
            }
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
                String json = new String(baos.toByteArray(), StandardCharsets.UTF_8);
                ExtractionResult res = parsePlayerResponseJson(json, ua);
                if (res == null) {
                    noteFailure(json);
                }
                return res;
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
                            "Đang tải video", incognito, MAX_PARALLEL_CONNECTIONS, new ProgressGate());
                    long finalBytes = tmp.length();
                    VeloDownloadNotifier.notifyStage(appCtx, notifId, fileName, status, "Đang lưu vào máy", incognito);
                    // 1.2.6: the bytes decide the extension (an image / audio / webm link is not saved as .mp4)
                    final String savedName = VeloFileType.fixNameForFile(fileName, tmp);
                    String mime = VeloFileType.mimeOr(savedName, "video/mp4");
                    String savedUri = saveFileToDownloads(appCtx, tmp, savedName, mime);
                    status.downloadedBytes = finalBytes;
                    status.completedSegments = 100;
                    status.localUri = savedUri;
                    status.running = false;
                    storage.updateDownloadCompletion(ts, fileName, savedName, finalBytes, savedUri, incognito);
                    VeloDownloadNotifier.notifyCompleted(appCtx, notifId, savedName, finalBytes, incognito);
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            Toast.makeText(appCtx, "Đã tải xong: " + savedName, Toast.LENGTH_SHORT).show();
                        }
                    });
                } catch (DisguisedHlsException hls) {
                    // the HLS download makes its own row and notification; it shows a toast, so main thread only
                    status.running = false;
                    storage.deleteDownloadItem(ts, fileName, incognito);
                    VeloDownloadNotifier.cancelProgress(appCtx, notifId);
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            VeloHlsDownloader.startDownload(appCtx, videoUrl, referer, ua,
                                    incognito ? null : (cookie != null ? cookie : ""), title, incognito);
                        }
                    });
                } catch (IOException | RuntimeException e) {
                    VeloLog.w(TAG, "Direct accelerated download failed", e);
                    status.failed = true;
                    status.running = false;
                    final String why = directFailureText(e.getMessage());
                    VeloDownloadNotifier.notifyFailed(appCtx, notifId, fileName, why, incognito);
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            Toast.makeText(appCtx, why, Toast.LENGTH_LONG).show();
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

    private static final class DisguisedHlsException extends IOException {
        DisguisedHlsException() {
            super("disguised HLS playlist");
        }
    }

    /** True when downloaded bytes are actually an #EXTM3U HLS playlist disguised behind a non-.m3u8 URL. */
    static boolean looksLikeHlsPlaylist(byte[] b) {
        return looksLikeHlsPlaylist(b, b != null ? b.length : 0);
    }

    private static boolean looksLikeHlsPlaylist(byte[] b, int len) {
        if (b == null || len < 7) {
            return false;
        }
        int i = 0;
        if (len >= 10 && (b[0] & 0xFF) == 0xEF && (b[1] & 0xFF) == 0xBB && (b[2] & 0xFF) == 0xBF) {
            i = 3;
        }
        while (i < len && (b[i] == ' ' || b[i] == '\t' || b[i] == '\r' || b[i] == '\n')) {
            i++;
        }
        return i + 7 <= len && b[i] == '#' && b[i + 1] == 'E' && b[i + 2] == 'X' && b[i + 3] == 'T'
                && b[i + 4] == 'M' && b[i + 5] == '3' && b[i + 6] == 'U';
    }

    /** (1.1.8) Reason the user sees when a direct video download fails. */
    static String directFailureText(String msg) {
        if (msg != null && (msg.startsWith("HTTP 403") || msg.startsWith("HTTP 401"))) {
            return "Trang chặn tải video này (403). Phát video rồi tải lại ngay, link có thể đã hết hạn.";
        }
        if (msg != null && (msg.startsWith("HTTP 404") || msg.startsWith("HTTP 410"))) {
            return "Link video đã hết hạn hoặc bị xóa (404). Tải lại trang rồi thử lại.";
        }
        return "Tải video thất bại: mạng bị ngắt hoặc máy chủ từ chối";
    }

    private static void executeYoutubeDownload(final Context appCtx, Handler ui, BrowserStorage storage,
                                               final VeloHlsDownloader.TaskStatus status, final int notifId,
                                               final String fileName, final DownloadOption opt,
                                               long ts, final boolean incognito) {
        File cacheDir = appCtx.getCacheDir();
        final File tmpVideo = new File(cacheDir, "yt_v_" + ts + ".mp4");
        final File tmpAudio = new File(cacheDir, "yt_a_" + ts + ".m4a");
        File tmpMuxed = new File(cacheDir, "yt_mux_" + ts + ".mp4");
        final ProgressGate gate = new ProgressGate(); // one for picture and sound: half the notification updates
        try {
            final AtomicLong sharedProgress = new AtomicLong(0L);
            File readyFile;
            if (opt.audioOnly) {
                downloadStreamAccelerated(opt.audioUrl, null, opt.clientUserAgent, null, tmpAudio,
                        sharedProgress, opt.totalBytes, appCtx, notifId, fileName, status,
                        "Đang tải âm thanh", incognito, 2, gate);
                readyFile = tmpAudio;
            } else if (!opt.needsMux()) {
                downloadStreamAccelerated(opt.videoUrl, null, opt.clientUserAgent, null, tmpVideo,
                        sharedProgress, opt.totalBytes, appCtx, notifId, fileName, status,
                        "Đang tải YouTube", incognito, MAX_PARALLEL_CONNECTIONS, gate);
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
                                    "Đang tải YouTube HD", incognito, 2, gate);
                        } catch (Throwable t) {
                            audioErr.set(t);
                            gate.stop(); // without sound the picture is not worth the rest of the data
                        }
                    }
                });
                audioThread.setDaemon(true);
                audioThread.start();

                downloadStreamAccelerated(opt.videoUrl, null, opt.clientUserAgent, null, tmpVideo,
                        sharedProgress, opt.totalBytes, appCtx, notifId, fileName, status,
                        "Đang tải YouTube HD", incognito, MAX_PARALLEL_CONNECTIONS, gate);
                try {
                    audioThread.join();
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw new IOException("Interrupted waiting for audio stream", ie);
                }
                if (audioErr.get() != null) {
                    throw new IOException("Audio stream failed", audioErr.get());
                }
                VeloDownloadNotifier.notifyStage(appCtx, notifId, fileName, status, "Đang ghép hình và tiếng", incognito);
                muxMp4VideoAndAudio(tmpVideo, tmpAudio, tmpMuxed);
                readyFile = tmpMuxed;
            }

            long finalBytes = readyFile.length();
            VeloDownloadNotifier.notifyStage(appCtx, notifId, fileName, status, "Đang lưu vào máy", incognito);
            // 1.2.6: an audio-only WebM/Opus stream is saved as .webm/.opus, not as .m4a
            final String savedName = VeloFileType.fixNameForFile(fileName, readyFile);
            String mime = VeloFileType.mimeOr(savedName, opt.audioOnly ? "audio/mp4" : "video/mp4");
            if (opt.audioOnly && "video/webm".equals(mime)) {
                mime = "audio/webm";
            }
            String savedUri = saveFileToDownloads(appCtx, readyFile, savedName, mime);
            status.downloadedBytes = finalBytes;
            status.completedSegments = 100;
            status.localUri = savedUri;
            status.running = false;
            storage.updateDownloadCompletion(ts, fileName, savedName, finalBytes, savedUri, incognito);
            VeloDownloadNotifier.notifyCompleted(appCtx, notifId, savedName, finalBytes, incognito);
            ui.post(new Runnable() {
                @Override
                public void run() {
                    Toast.makeText(appCtx, "Đã tải xong: " + savedName, Toast.LENGTH_SHORT).show();
                }
            });
        } catch (IOException | RuntimeException e) {
            VeloLog.w(TAG, "YouTube download/mux failed", e);
            gate.stop(); // the other stream may still be running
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

    /** Bytes received → 0..99 (100 is only said once the file is saved), -1 when the size is unknown. */
    static int percentOf(long done, long total) {
        return total > 0L ? (int) Math.min(99L, done * 100L / total) : -1;
    }

    static final class ProgressGate {
        private boolean stopped;

        /** Ends every stream that reports here; no progress is posted after this returns. */
        synchronized void stop() {
            stopped = true;
        }

        synchronized boolean isStopped() {
            return stopped;
        }

        long lastEmitMs = 0L;
        long speedWindowStartMs = System.currentTimeMillis();
        long speedWindowStartBytes = 0L;
        String cachedSpeed = "";
        int lastPct = -2;

        synchronized void onBytesAdded(long overallCur, long overallTot, Context appCtx,
                                       int notifId, String fileName,
                                       VeloHlsDownloader.TaskStatus status,
                                       String baseLabel, boolean incognito) throws IOException {
            if (stopped) {
                throw new IOException("Đã dừng tải");
            }
            status.downloadedBytes = overallCur;
            int pct = percentOf(overallCur, overallTot);
            status.stage = pct < 0 ? "Đang tải" : "";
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
        applyCommonHeaders(conn, referer, ua, cookie, false);
    }

    /**
     * (1.1.8) A page's video element sends Referer but no Origin; some CDNs answer 403 to an unexpected Origin,
     * others (players that fetch through XHR) require it. Downloads start without and retry with it on 401/403.
     */
    private static void applyCommonHeaders(HttpURLConnection conn, String referer, String ua, String cookie,
                                           boolean withOrigin) {
        conn.setInstanceFollowRedirects(true);
        conn.setConnectTimeout(10_000);
        conn.setReadTimeout(20_000);
        if (!TextUtils.isEmpty(ua)) {
            conn.setRequestProperty("User-Agent", ua);
        }
        if (!TextUtils.isEmpty(referer)) {
            conn.setRequestProperty("Referer", referer);
            int scheme = referer.indexOf("://");
            if (withOrigin && scheme > 0) {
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
                                                  final int maxThreads,
                                                  final ProgressGate gate) throws IOException {
        long initialWritten = 0L;
        long streamTotal = -1L;

        // Phase 1: Initial 512 KB range probe (keeps HTTP connection alive without disconnect())
        HttpURLConnection probe = (HttpURLConnection) new URL(streamUrl).openConnection();
        applyCommonHeaders(probe, referer, ua, cookie, false);
        probe.setRequestProperty("Range", "bytes=0-" + (INITIAL_PROBE_BYTES - 1L));
        int code = probe.getResponseCode();
        boolean originMode = false;
        if ((code == 403 || code == 401) && !TextUtils.isEmpty(referer)) {
            probe.disconnect();
            probe = (HttpURLConnection) new URL(streamUrl).openConnection();
            applyCommonHeaders(probe, referer, ua, cookie, true);
            probe.setRequestProperty("Range", "bytes=0-" + (INITIAL_PROBE_BYTES - 1L));
            code = probe.getResponseCode();
            originMode = true;
        }
        // Range-hostile CDNs (signed one-shot tokens, PHP stream endpoints): retry once as a plain GET without Range
        if (code == 400 || code == 403 || code == 416) {
            probe.disconnect();
            probe = (HttpURLConnection) new URL(streamUrl).openConnection();
            applyCommonHeaders(probe, referer, ua, cookie, false);
            code = probe.getResponseCode();
            originMode = false;
        }
        final boolean useOrigin = originMode;
        if (code != 206 && code != 200) {
            probe.disconnect();
            throw new IOException("HTTP " + code + " during video stream start");
        }

        if (code == 200) {
            // Server ignores Range -> stream entire response in one smooth 64 KB buffered pass
            long cl = probe.getContentLengthLong();
            long overallTot = grandTotalExpected > 0L ? grandTotalExpected : cl;
            boolean checkedMagic = false;
            try (InputStream in = new BufferedInputStream(probe.getInputStream(), 65536);
                 OutputStream fos = new BufferedOutputStream(new FileOutputStream(outFile, false), 131072)) {
                byte[] buf = new byte[65536];
                int r;
                while ((r = in.read(buf)) != -1) {
                    if (!checkedMagic) {
                        checkedMagic = true;
                        if (looksLikeHlsPlaylist(buf, r)) {
                            throw new DisguisedHlsException();
                        }
                    }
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
        boolean checkedMagic206 = false;
        try (InputStream in = new BufferedInputStream(probe.getInputStream(), 65536);
             FileOutputStream fos = new FileOutputStream(outFile, false)) {
            byte[] buf = new byte[65536];
            int r;
            while ((r = in.read(buf)) != -1) {
                if (!checkedMagic206) {
                    checkedMagic206 = true;
                    if (looksLikeHlsPlaylist(buf, r)) {
                        throw new DisguisedHlsException();
                    }
                }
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
                    applyCommonHeaders(c, referer, ua, cookie, useOrigin);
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
                                applyCommonHeaders(c, referer, ua, cookie, useOrigin);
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
                                if (++failures > MAX_CHUNK_RETRIES || cancelled.get() || gate.isStopped()) {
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

    static String saveFileToDownloads(Context appCtx, File srcFile, String finalName, String mime)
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
                    if (out == null) {
                        throw new IOException("Không mở được thư mục Download");
                    }
                    byte[] buf = new byte[65536];
                    int r;
                    while ((r = in.read(buf)) != -1) {
                        out.write(buf, 0, r);
                    }
                    out.flush();
                } catch (IOException | RuntimeException e) {
                    appCtx.getContentResolver().delete(mediaUri, null, null); // no half file left behind
                    throw e;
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
                rf.width = parseIntSafe(extractTopScalar(objStr, "width"));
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
