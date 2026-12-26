package com.velo.browser;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * (1.3.9) Videos of Facebook, Instagram and Threads. Their addresses carry a label ({@code efg}, base64 JSON) that
 * tells what a file is: "progressive" has picture and sound, "dash" is only one of them, and the files of one
 * video share an asset id. A feed also loads the videos that come next, so the newest address seen is usually
 * the wrong one: the asset of the playing video is looked up first, then its best file (or picture + sound).
 */
final class VeloMetaMedia {

    static final class Item {
        final String url;
        String tag = "";
        String asset = "";
        String videoId = "";
        long seconds = -1L;
        long bitrate;

        Item(String url) {
            this.url = url;
        }

        boolean isAudio() {
            return tag.contains("audio");
        }

        boolean isWhole() {
            return tag.contains("progressive");
        }

        /** "…C3.720.dash_h264-basic-gen2_720p" → 720. */
        int height() {
            Matcher m = Pattern.compile("\\.(\\d{3,4})\\.|_(\\d{3,4})p").matcher(tag);
            return m.find() ? Integer.parseInt(m.group(1) != null ? m.group(1) : m.group(2)) : 0;
        }

        /** H.264 plays and is saved everywhere, AV1 on few phones. */
        private int codec() {
            return tag.contains("av1") ? 0 : tag.contains("vp9") ? 1 : 2;
        }
    }

    /** What to download: {@link #audio} is null when {@link #video} has its own sound. */
    static final class Pick {
        final Item video;
        final Item audio;
        /** Every file of this video, each once. */
        final List<Item> files;

        Pick(Item video, Item audio, List<Item> files) {
            this.video = video;
            this.audio = audio;
            this.files = files;
        }
    }

    /** One resolution on offer. */
    static final class Choice {
        final Item video;
        final Item audio;
        final int height;
        final long bytes;
        private final String codec;
        /** Picture without sound, although nothing says that the video is silent. */
        private final boolean mute;

        Choice(Item video, Item audio, int height, long bytes, String codec, boolean mute) {
            this.video = video;
            this.audio = audio;
            this.height = height;
            this.bytes = bytes;
            this.codec = codec;
            this.mute = mute;
        }

        /** "720p • 12.4 MB". */
        String label() {
            StringBuilder b = new StringBuilder(height > 0 ? height + "p" : "Gốc");
            if (bytes > 0L) {
                b.append(" • ").append(VeloDownloadsActivity.formatFileSize(bytes));
            }
            return b.append(codec.isEmpty() ? "" : " • " + codec).append(mute ? " • không có tiếng" : "").toString();
        }
    }

    private VeloMetaMedia() {
    }

    static boolean isMediaUrl(String url) {
        if (url == null || url.indexOf(".mp4") < 0) {
            return false;
        }
        String host = UrlClassifier.extractHost(url).toLowerCase(Locale.ROOT);
        return host.endsWith(".fbcdn.net") || host.endsWith(".cdninstagram.com");
    }

    static boolean isPage(String url) {
        String host = UrlClassifier.extractHost(url == null ? "" : url).toLowerCase(Locale.ROOT);
        for (String s : new String[]{"facebook.com", "instagram.com", "threads.net", "threads.com", "fb.watch"}) {
            if (host.equals(s) || host.endsWith("." + s)) {
                return true;
            }
        }
        return false;
    }

    /** null when the address has no readable label. */
    static Item read(String raw) {
        if (!isMediaUrl(raw)) {
            return null;
        }
        String url = VeloVideoSniffer.stripProgressiveByteRangeParams(raw);
        int at = url.indexOf("efg=");
        if (at < 0) {
            return null;
        }
        int end = url.indexOf('&', at);
        String v = url.substring(at + 4, end < 0 ? url.length() : end).replace("%3D", "").replace("%3d", "")
                .replace("%2B", "+").replace("%2F", "/").replace('-', '+').replace('_', '/').replace("=", "");
        Item it = new Item(url);
        try {
            String json = new String(decode64(v), StandardCharsets.UTF_8);
            it.tag = field(json, "vencode_tag").toLowerCase(Locale.ROOT);
            it.asset = field(json, "xpv_asset_id");
            it.videoId = field(json, "video_id");
            it.seconds = number(field(json, "duration_s"), -1L);
            it.bitrate = number(field(json, "bitrate"), 0L);
        } catch (RuntimeException e) {
            return null;
        }
        if (it.asset.isEmpty()) {
            it.asset = it.videoId;
        }
        return it.tag.isEmpty() ? null : it;
    }

    /** java.util.Base64 needs Android 8, android.util.Base64 a phone: neither fits Android 7 and the JVM tests. */
    static byte[] decode64(String s) {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        int bits = 0;
        int n = 0;
        for (int i = 0; i < s.length(); i++) {
            int v = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".indexOf(s.charAt(i));
            if (v < 0) {
                throw new IllegalArgumentException("not base64");
            }
            bits = (bits << 6) | v;
            n += 6;
            if (n >= 8) {
                n -= 8;
                out.write((bits >> n) & 0xFF);
            }
        }
        return out.toByteArray();
    }

    /** Read as text: a JSON number is a double, which rounds the last digits of an 18-digit id. */
    private static String field(String json, String name) {
        Matcher m = Pattern.compile("\"" + name + "\"\\s*:\\s*(?:\"([^\"]*)\"|(\\d+))").matcher(json);
        return !m.find() ? "" : m.group(1) != null ? m.group(1) : m.group(2);
    }

    private static long number(String v, long fallback) {
        try {
            return Long.parseLong(v);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    /**
     * @param src      address the playing video element shows, or "" (Media Source)
     * @param seconds  its length, 0 when unknown
     * @param ids      video ids found in the page address and around the player
     * @param pageUrls addresses found in the page's data
     * @param seen     addresses requested from the network, newest last
     * @return null when it is not certain which video is playing: a wrong one must never be saved
     */
    static Pick pick(String src, double seconds, List<String> ids, List<String> pageUrls, List<String> seen) {
        List<Item> all = new ArrayList<Item>();
        for (List<String> l : Arrays.asList(seen, pageUrls)) {
            for (String u : l) {
                Item it = read(u);
                if (it != null) {
                    all.add(it);
                }
            }
        }
        Item own = read(src);
        String asset = own != null ? own.asset : "";
        if (own != null) {
            all.add(own);
        }
        if (asset.isEmpty()) {
            for (Item it : all) {
                if (!it.videoId.isEmpty() && ids.contains(it.videoId)) {
                    asset = it.asset;
                    if (seconds <= 0 || fits(it, seconds)) {
                        break;
                    }
                    asset = ""; // the page address still names the previous reel
                }
            }
        }
        if (asset.isEmpty() && seconds > 0) {
            for (Item it : all) {
                if (!it.asset.isEmpty() && fits(it, seconds)) {
                    if (!asset.isEmpty() && !asset.equals(it.asset)) {
                        return null; // two videos of the same length
                    }
                    asset = it.asset;
                }
            }
        }
        return asset.isEmpty() ? null : of(asset, all);
    }

    private static Pick of(String asset, List<Item> all) {
        Item whole = null;
        Item picture = null;
        Item sound = null;
        List<Item> files = new ArrayList<Item>();
        List<String> paths = new ArrayList<String>();
        for (Item it : all) {
            if (!asset.equals(it.asset)) {
                continue;
            }
            String path = it.url.substring(0, it.url.indexOf(".mp4"));
            if (!paths.contains(path)) {
                paths.add(path);
                files.add(it);
            }
            if (it.isAudio()) {
                sound = sound == null || it.bitrate > sound.bitrate ? it : sound;
            } else if (it.isWhole()) {
                whole = whole == null || it.height() > whole.height() ? it : whole;
            } else {
                picture = picture == null || it.codec() > picture.codec()
                        || (it.codec() == picture.codec() && it.bitrate > picture.bitrate) ? it : picture;
            }
        }
        return whole != null ? new Pick(whole, null, files) : picture != null ? new Pick(picture, sound, files) : null;
    }

    /** Addresses of video files written in a page of the site (JSON inside HTML). */
    static List<String> addressesIn(String page) {
        List<String> out = new ArrayList<String>();
        Matcher m = Pattern.compile("https:(?:\\\\*/){2}[^\"'<>\\s]*?\\.mp4[^\"'<>\\s]*").matcher(page);
        while (m.find()) {
            String u = m.group().split("(?i)\\\\+u003c")[0].replaceAll("\\\\+u0026", "&").replaceAll("\\\\+u0025", "%")
                    .replace("&amp;", "&").replace("\\", "");
            if (isMediaUrl(u)) {
                out.add(u);
            }
        }
        return out;
    }

    /** The phone page names one file per reel, the computer page all of them. Files of other videos are left out. */
    static Pick withFiles(Pick p, List<String> more) {
        List<Item> all = new ArrayList<Item>(p.files);
        for (String u : more) {
            Item it = read(u);
            if (it != null) {
                all.add(it);
            }
        }
        Pick out = of(p.video.asset, all);
        return out == null ? p : out;
    }

    /** The id of the video: from its files, then as written next to them in the page, then the page address. */
    static String idOf(Pick p, List<String> pageUrls, List<String> pageIds, List<String> ids) {
        for (Item it : p.files) {
            if (!it.videoId.isEmpty()) {
                return it.videoId;
            }
        }
        for (int i = 0; i < pageUrls.size() && i < pageIds.size(); i++) {
            Item it = pageIds.get(i).isEmpty() ? null : read(pageUrls.get(i));
            if (it != null && it.asset.equals(p.video.asset)) {
                return pageIds.get(i);
            }
        }
        return ids.isEmpty() ? "" : ids.get(0); // of another video: its files are left out
    }

    private static int pictures(Pick p) {
        int n = 0;
        for (Item it : p.files) {
            n += it.isAudio() ? 0 : 1;
        }
        return n;
    }

    /**
     * The resolutions of the playing video, best first; blocking, some seconds at most. Facebook only: its
     * computer page is asked without the user's session first, and with it for videos not shown to everyone.
     */
    static List<Choice> choices(Pick p, String id, String pageUrl, String mobileUa, boolean incognito) {
        String host = UrlClassifier.extractHost(pageUrl).toLowerCase(Locale.ROOT);
        if (!id.isEmpty() && (host.equals("facebook.com") || host.endsWith(".facebook.com"))) {
            String page = "https://www.facebook.com/reel/" + id;
            for (int turn = 0; turn < (incognito ? 1 : 2) && pictures(p) < 3; turn++) {
                try {
                    p = withFiles(p, addressesIn(computerPage(page, VeloDesktopMode.desktopUaFor(mobileUa),
                            turn == 0 ? null : VeloMediaProbe.cookieFor(page))));
                } catch (IOException | RuntimeException | OutOfMemoryError e) {
                    VeloLog.i("VeloMeta", "computer page: " + e.getMessage());
                }
            }
        }
        List<String> urls = new ArrayList<String>();
        for (Item it : p.files) {
            urls.add(it.url);
        }
        final String referer = pageUrl;
        return arrange(p, VeloMediaProbe.look(urls, new VeloMediaProbe.Referer() {
            @Override
            public String of(String url) {
                return referer;
            }
        }, mobileUa, incognito), android.os.Build.VERSION.SDK_INT);
    }

    /** One choice per resolution: a file every phone plays, then one with its own sound, then the larger one. */
    static List<Choice> arrange(Pick p, List<VeloMediaProbe.Info> infos, int sdk) {
        Map<String, VeloMediaProbe.Info> known = new HashMap<String, VeloMediaProbe.Info>();
        for (VeloMediaProbe.Info i : infos) {
            known.put(i.url, i);
        }
        Item sound = null;
        for (Item it : p.files) {
            VeloMediaProbe.Info i = known.get(it.url);
            if (it.isAudio() && (i == null || !i.dead) && (sound == null || it.bitrate > sound.bitrate)) {
                sound = it;
            }
        }
        long soundBytes = sound == null || known.get(sound.url) == null ? 0L : Math.max(0L, known.get(sound.url).bytes);
        List<Choice> all = new ArrayList<Choice>();
        int common = 0;
        for (Item it : p.files) {
            VeloMediaProbe.Info i = known.get(it.url);
            if (it.isAudio() || (i != null && i.dead)) {
                continue;
            }
            String codec = i != null && !i.codec.isEmpty() ? i.codec
                    : it.codec() == 0 ? "av01" : it.codec() == 1 ? "vp09" : "";
            boolean rare = codec.equals("av01") || codec.equals("vp09");
            Item own = it.isWhole() ? null : sound;
            if (own != null && !VeloQuality.canMerge(codec, sdk)) {
                continue;
            }
            int h = i != null && i.height > 0 ? i.height : it.height();
            long bytes = i == null || i.bytes <= 0L ? -1L : i.bytes + (own == null ? 0L : soundBytes);
            all.add(new Choice(it, own, h, bytes, rare ? codec.equals("av01") ? "AV1" : "VP9" : "",
                    own == null && !it.isWhole()));
            common = rare ? common : Math.max(common, h);
        }
        Collections.sort(all, new Comparator<Choice>() {
            @Override
            public int compare(Choice a, Choice b) {
                return a.height != b.height ? b.height - a.height
                        : a.codec.isEmpty() != b.codec.isEmpty() ? (a.codec.isEmpty() ? -1 : 1)
                        : a.video.isWhole() != b.video.isWhole() ? (a.video.isWhole() ? -1 : 1)
                        : Long.compare(b.bytes, a.bytes);
            }
        });
        List<Choice> out = new ArrayList<Choice>();
        for (Choice c : all) {
            boolean better = c.codec.isEmpty() || c.height > common; // AV1 only where nothing else is as sharp
            if (better && (out.isEmpty() || out.get(out.size() - 1).height != c.height)) {
                out.add(c);
            }
        }
        if (out.isEmpty()) {
            out.add(new Choice(p.video, p.audio, p.video.height(), -1L, "", false));
        }
        return out;
    }

    private static String computerPage(String url, String ua, String cookie) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(6_000);
            c.setReadTimeout(6_000);
            c.setRequestProperty("User-Agent", ua);
            c.setRequestProperty("Accept", "text/html");
            c.setRequestProperty("Sec-Fetch-Mode", "navigate"); // without it the answer is an error page
            c.setRequestProperty("Sec-Fetch-Dest", "document");
            c.setRequestProperty("Sec-Fetch-Site", "none");
            if (cookie != null && !cookie.isEmpty()) {
                c.setRequestProperty("Cookie", cookie);
            }
            if (c.getResponseCode() != 200) {
                throw new VeloNetRetry.HttpError(c.getResponseCode());
            }
            long until = System.nanoTime() + 8_000_000_000L;
            ByteArrayOutputStream out = new ByteArrayOutputStream(1 << 20);
            try (InputStream in = c.getInputStream()) {
                byte[] buf = new byte[32768];
                int r;
                while (out.size() < 8 << 20 && System.nanoTime() < until && (r = in.read(buf)) > 0) {
                    out.write(buf, 0, r);
                }
            }
            return out.toString("UTF-8");
        } finally {
            c.disconnect();
        }
    }

    private static boolean fits(Item it, double seconds) {
        return it.seconds >= 0L && Math.abs(it.seconds - Math.floor(seconds)) <= 1.0;
    }
}
