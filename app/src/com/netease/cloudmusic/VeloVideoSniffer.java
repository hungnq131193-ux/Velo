package com.netease.cloudmusic;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Per-tab & global video stream sniffer capturing direct progressive (.mp4/.webm/.mkv + extensionless
 * {@code Sec-Fetch-Dest: video} streams) and adaptive master/media playlists (.m3u8/.mpd + disguised
 * {@code #EXTM3U} endpoints) while filtering out unplayable MSE byte-range fragments and .ts/.m4s chunks.
 */
public final class VeloVideoSniffer {

    private static final int MAX_PAGES = 64;
    private static final int MAX_HLS_URLS = 128;

    private static final class StreamRecord {
        final String url;
        final int priority;

        StreamRecord(String url, int priority) {
            this.url = url;
            this.priority = priority;
        }
    }

    private final Map<String, StreamRecord> perPage = new LinkedHashMap<String, StreamRecord>(32, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, StreamRecord> eldest) {
            return size() > MAX_PAGES;
        }
    };

    private final Set<String> confirmedHlsUrls = Collections.newSetFromMap(
            new LinkedHashMap<String, Boolean>(32, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
                    return size() > MAX_HLS_URLS;
                }
            });

    private volatile StreamRecord latestGlobal;

    public static int classifyMediaUrl(String url) {
        return classifyMediaUrl(url, null, null);
    }

    public static int classifyMediaUrl(String url, String secFetchDest, String acceptHeader) {
        if (url == null || url.length() < 10) {
            return 0;
        }
        String lower = url.toLowerCase(Locale.ROOT);
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
            return 0;
        }
        String path = stripQueryAndFragment(lower);
        if (path.endsWith(".js") || path.endsWith(".css") || path.endsWith(".png")
                || path.endsWith(".jpg") || path.endsWith(".jpeg") || path.endsWith(".webp")
                || path.endsWith(".gif") || path.endsWith(".svg") || path.endsWith(".ico")
                || path.endsWith(".woff") || path.endsWith(".woff2") || path.endsWith(".ttf")
                || path.endsWith(".json") || path.endsWith(".html") || path.endsWith(".htm")
                || path.endsWith(".vtt") || path.endsWith(".srt") || path.endsWith(".ts")
                || path.endsWith(".m4s") || path.endsWith(".m4f") || path.endsWith(".cmfv")
                || path.endsWith(".cmfa") || path.endsWith(".mp3") || path.endsWith(".m4a")
                || path.endsWith(".aac") || path.endsWith(".ogg")) {
            return 0;
        }
        // Filter out segmented DASH/MSE byte-range chunks (unplayable 200KB fragments)
        if (isMseByteRangeFragment(lower)) {
            return 0;
        }
        if (path.endsWith(".mp4") || path.endsWith(".webm") || path.endsWith(".mkv")
                || path.endsWith(".m4v") || path.endsWith(".mov") || path.endsWith(".3gp")
                || lower.contains(".mp4?") || lower.contains("mime_type=video_mp4")) {
            return 4;
        }
        if (path.endsWith(".m3u8") || path.endsWith(".mpd")
                || lower.contains(".m3u8?") || lower.contains("format=m3u8")
                || (lower.contains("/hls/") && (lower.contains("playlist")
                || lower.contains("master") || lower.contains("index") || path.endsWith(".txt")))) {
            return 3;
        }
        if ("video".equalsIgnoreCase(secFetchDest)) {
            return 3;
        }
        if (acceptHeader != null) {
            String acc = acceptHeader.trim().toLowerCase(Locale.ROOT);
            if (acc.startsWith("video/")) {
                return 3;
            }
        }
        if (lower.contains("mime=video%2f") || lower.contains("mime=video/")
                || lower.contains("content_type=video") || lower.contains("mime_type=video_")) {
            return 2;
        }
        return 0;
    }

    private static boolean isMseByteRangeFragment(String lower) {
        if (lower.contains("&range=") || lower.contains("?range=")
                || lower.contains("/range/") || lower.contains("&bytestart=")) {
            return true;
        }
        return lower.contains("googlevideo.com/videoplayback")
                && (lower.contains("aitags=") || lower.contains("ump=1") || lower.contains("sabr=1"));
    }

    public static String stripProgressiveByteRangeParams(String url) {
        if (url == null || url.indexOf('?') < 0) {
            return url;
        }
        String lower = url.toLowerCase(Locale.ROOT);
        if (lower.contains("googlevideo.com/videoplayback")) {
            return url;
        }
        if (!lower.contains("bytestart=") && !lower.contains("byteend=")) {
            return url;
        }
        int qIdx = url.indexOf('?');
        int hIdx = url.indexOf('#', qIdx);
        String base = url.substring(0, qIdx);
        String query = hIdx >= 0 ? url.substring(qIdx + 1, hIdx) : url.substring(qIdx + 1);
        String frag = hIdx >= 0 ? url.substring(hIdx) : "";
        StringBuilder kept = new StringBuilder(query.length());
        for (String pair : query.split("&")) {
            String pl = pair.toLowerCase(Locale.ROOT);
            if (pl.startsWith("bytestart=") || pl.startsWith("byteend=")) {
                continue;
            }
            if (kept.length() > 0) kept.append('&');
            kept.append(pair);
        }
        return kept.length() > 0 ? (base + "?" + kept + frag) : (base + frag);
    }

    public synchronized void onResourceRequest(String resourceUrl, String pageUrl) {
        onResourceRequest(resourceUrl, pageUrl, null, null);
    }

    public synchronized int onResourceRequest(String resourceUrl, String pageUrl,
                                              String secFetchDest, String acceptHeader) {
        String cleanedUrl = stripProgressiveByteRangeParams(resourceUrl);
        int prio = classifyMediaUrl(cleanedUrl, secFetchDest, acceptHeader);
        if (prio <= 0) {
            return 0;
        }
        storeRecord(cleanedUrl, pageUrl, prio);
        return prio;
    }

    public synchronized void recordConfirmedHlsPlaylist(String playlistUrl, String pageUrl) {
        if (playlistUrl == null || (!playlistUrl.startsWith("http://") && !playlistUrl.startsWith("https://"))) {
            return;
        }
        String lower = stripQueryAndFragment(playlistUrl.toLowerCase(Locale.ROOT));
        if (lower.endsWith(".ts") || lower.endsWith(".m4s")) {
            return;
        }
        confirmedHlsUrls.add(playlistUrl);
        storeRecord(playlistUrl, pageUrl, 3);
    }

    public synchronized boolean isKnownHlsUrl(String url) {
        if (url == null || url.isEmpty()) {
            return false;
        }
        if (confirmedHlsUrls.contains(url)) {
            return true;
        }
        String lower = url.toLowerCase(Locale.ROOT);
        String path = stripQueryAndFragment(lower);
        return path.endsWith(".m3u8") || lower.contains(".m3u8?") || lower.contains("format=m3u8");
    }

    private void storeRecord(String resourceUrl, String pageUrl, int prio) {
        StreamRecord rec = new StreamRecord(resourceUrl, prio);
        if (pageUrl != null && !pageUrl.isEmpty()) {
            String rawKey = stripHash(pageUrl);
            String cleanKey = normalizePageKey(pageUrl);
            putIfHigherOrEqual(rawKey, rec);
            if (!cleanKey.equals(rawKey)) {
                putIfHigherOrEqual(cleanKey, rec);
            }
        }
        StreamRecord glob = latestGlobal;
        if (glob == null || prio >= glob.priority) {
            latestGlobal = rec;
        }
    }

    private void putIfHigherOrEqual(String key, StreamRecord rec) {
        if (key == null || key.isEmpty()) {
            return;
        }
        StreamRecord existing = perPage.get(key);
        if (existing == null || rec.priority >= existing.priority) {
            perPage.put(key, rec);
        }
    }

    public static boolean isDirectHttpMediaUrl(String domVideoSrc) {
        if (domVideoSrc == null) {
            return false;
        }
        String trimmed = domVideoSrc.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
            return false;
        }
        String path = stripQueryAndFragment(lower);
        return !path.endsWith(".ts") && !path.endsWith(".m4s")
                && !path.endsWith(".html") && !path.endsWith(".htm")
                && !isMseByteRangeFragment(lower);
    }

    public synchronized String resolveBestUrl(String pageUrl, String domVideoSrc) {
        if (isDirectHttpMediaUrl(domVideoSrc)) {
            return domVideoSrc.trim();
        }
        if (pageUrl != null && !pageUrl.isEmpty()) {
            StreamRecord rec = perPage.get(normalizePageKey(pageUrl));
            if (rec == null) {
                rec = perPage.get(stripHash(pageUrl));
            }
            return rec != null ? rec.url : null;
        }
        return latestGlobal != null ? latestGlobal.url : null;
    }

    public static String suggestFileName(String mediaUrl, String pageTitle) {
        return suggestFileName(mediaUrl, pageTitle, false);
    }

    public static String suggestFileName(String mediaUrl, String pageTitle, boolean forceMergedVideoExt) {
        String ext = ".mp4";
        if (mediaUrl != null) {
            String lower = mediaUrl.toLowerCase(Locale.ROOT);
            String path = stripQueryAndFragment(lower);
            for (String candidate : new String[]{".m3u8", ".mp4", ".webm", ".mkv", ".m4v", ".mov", ".mpd"}) {
                if (path.endsWith(candidate)) {
                    ext = candidate;
                    break;
                }
            }
            if (".mp4".equals(ext) && (lower.contains(".m3u8?") || lower.contains("format=m3u8"))) {
                ext = ".m3u8";
            }
        }
        if (forceMergedVideoExt && ".m3u8".equals(ext)) {
            ext = ".ts";
        }
        String base = null;
        if (pageTitle != null && !pageTitle.trim().isEmpty()) {
            base = pageTitle.trim().replaceAll("[\\\\/:*?\"<>|\\s]+", "_");
            if (base.length() > 48) {
                base = base.substring(0, 48);
            }
        }
        if (base == null || base.isEmpty()) {
            if (mediaUrl != null) {
                String path = stripQueryAndFragment(mediaUrl);
                int slash = path.lastIndexOf('/');
                String seg = slash >= 0 ? path.substring(slash + 1) : path;
                int dot = seg.lastIndexOf('.');
                if (dot > 0) {
                    seg = seg.substring(0, dot);
                }
                base = seg.replaceAll("[^a-zA-Z0-9._-]+", "_");
            }
            if (base == null || base.isEmpty()) {
                base = "velo_video_" + (System.currentTimeMillis() % 100000);
            }
        }
        for (String oldExt : new String[]{".m3u8", ".txt"}) {
            if (forceMergedVideoExt && base.toLowerCase(Locale.ROOT).endsWith(oldExt)) {
                base = base.substring(0, base.length() - oldExt.length());
            }
        }
        if (base.toLowerCase(Locale.ROOT).endsWith(ext)) {
            return base;
        }
        return base + ext;
    }

    private static String stripHash(String pageUrl) {
        int hash = pageUrl.indexOf('#');
        return hash >= 0 ? pageUrl.substring(0, hash) : pageUrl;
    }

    static String normalizePageKey(String pageUrl) {
        String clean = ShieldsMatcher.cleanTrackingUrl(stripHash(pageUrl));
        while (clean.length() > 8 && clean.endsWith("/")) {
            clean = clean.substring(0, clean.length() - 1);
        }
        return clean;
    }

    private static String stripQueryAndFragment(String url) {
        int q = url.indexOf('?');
        if (q >= 0) {
            url = url.substring(0, q);
        }
        int h = url.indexOf('#');
        if (h >= 0) {
            url = url.substring(0, h);
        }
        return url;
    }
}
