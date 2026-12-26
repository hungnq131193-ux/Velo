package com.velo.browser;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * (1.3.9) What the streams seen on a page really are. A film page shows an advert clip, a master playlist and one
 * playlist per quality; the names say nothing, the size and the length do. Asked once, when "Tải" is pressed.
 */
final class VeloMediaProbe {

    static final class Info {
        final String url;
        final boolean playlist;
        long bytes = -1L;
        double seconds;
        int height;
        /** "avc1", "av01"… of an MP4, "" when unknown. */
        String codec = "";
        /** The server said no: the link has expired. */
        boolean dead;
        /** Qualities listed by this master playlist: they need no line of their own. */
        final Set<String> parts = new HashSet<String>();

        Info(String url, boolean playlist) {
            this.url = url;
            this.playlist = playlist;
        }
    }

    interface Referer {
        String of(String url);
    }

    private static final long BUDGET_MS = 5_000L;

    private VeloMediaProbe() {
    }

    /** Blocking, at most {@link #BUDGET_MS}; never call it on the main thread. */
    static List<Info> look(List<String> urls, final Referer referer, final String ua, final boolean incognito) {
        final List<Info> out = new ArrayList<Info>();
        final CountDownLatch left = new CountDownLatch(urls.size());
        final long until = System.nanoTime() + BUDGET_MS * 1_000_000L;
        final VeloNetRetry.Stop stop = new VeloNetRetry.Stop() {
            @Override
            public boolean stopped() {
                return System.nanoTime() > until;
            }
        };
        for (final String u : urls) {
            final Info info = new Info(u, VeloVideoBridge.isKnownHlsStream(u) || VeloVideoSniffer.isDashManifest(u));
            out.add(info);
            VeloExecutors.startLong("VeloProbe", new Runnable() {
                @Override
                public void run() {
                    try {
                        fill(info, referer.of(u), ua, incognito, stop);
                    } catch (VeloNetRetry.HttpError e) {
                        info.dead = VeloNetRetry.isFinal(e);
                    } catch (IOException | RuntimeException | OutOfMemoryError e) {
                        VeloLog.i("VeloProbe", "no details: " + e.getMessage());
                    } finally {
                        left.countDown();
                    }
                }
            });
        }
        try {
            left.await(BUDGET_MS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return out;
    }

    private static void fill(Info info, String referer, String ua, boolean incognito, VeloNetRetry.Stop stop)
            throws IOException {
        if (!info.playlist) {
            byte[] head = new byte[HEAD_BYTES];
            info.bytes = sizeAndHead(info.url, referer, ua, incognito ? null : cookieFor(info.url), head);
            readMp4Head(head, info);
            return;
        }
        String cookie = incognito ? null : "";
        String text = VeloHlsDownloader.fetchText(info.url, referer, ua, cookie, stop);
        synchronized (info.parts) {
            if (text.contains("#EXT-X-STREAM-INF")) {
                for (String line : text.split("\r?\n")) {
                    String l = line.trim();
                    if (!l.isEmpty() && l.charAt(0) != '#') {
                        info.parts.add(VeloHlsDownloader.resolveUri(info.url, l));
                    }
                }
            }
        }
        VeloHlsDownloader.ParsedMediaPlaylist v =
                VeloHlsDownloader.loadPlaylists(info.url, referer, ua, cookie, stop)[0];
        info.height = v.height;
        info.seconds = v.seconds;
    }

    private static final int HEAD_BYTES = 4096;

    /** Size of a file by asking for its first byte, -1 when the server does not tell. */
    static long sizeOf(String url, String referer, String ua, String cookie) throws IOException {
        return sizeAndHead(url, referer, ua, cookie, new byte[1]);
    }

    /** The start of an MP4 names its real picture size, length and codec; nothing changes for other files. */
    static void readMp4Head(byte[] b, Info out) {
        int movie = find(b, "mvhd", 0);
        if (movie >= 0 && movie + 36 <= b.length) {
            boolean wide = b[movie + 4] == 1;
            long scale = int32(b, movie + (wide ? 24 : 16));
            long length = wide ? (int32(b, movie + 28) << 32) | int32(b, movie + 32) : int32(b, movie + 20);
            if (scale > 0L && length > 0L && length / scale < 360_000L) {
                out.seconds = length / (double) scale;
            }
        }
        for (int t = find(b, "tkhd", 0); t >= 0; t = find(b, "tkhd", t + 4)) {
            int at = t + (t + 4 < b.length && b[t + 4] == 1 ? 92 : 80);
            long side = at + 8 <= b.length ? Math.min(int32(b, at), int32(b, at + 4)) >> 16 : 0L;
            if (side > 0L) { // 0: a sound track
                out.height = (int) side;
                break;
            }
        }
        int table = find(b, "stsd", 0);
        if (table >= 0 && table + 20 <= b.length) {
            out.codec = new String(b, table + 16, 4, java.nio.charset.StandardCharsets.ISO_8859_1);
        }
    }

    private static int find(byte[] b, String name, int from) {
        for (int i = from; i + 4 <= b.length; i++) {
            if (b[i] == name.charAt(0) && b[i + 1] == name.charAt(1) && b[i + 2] == name.charAt(2)
                    && b[i + 3] == name.charAt(3)) {
                return i;
            }
        }
        return -1;
    }

    private static long int32(byte[] b, int at) {
        return (b[at] & 0xFFL) << 24 | (b[at + 1] & 0xFFL) << 16 | (b[at + 2] & 0xFFL) << 8 | (b[at + 3] & 0xFFL);
    }

    private static long sizeAndHead(String url, String referer, String ua, String cookie, byte[] head)
            throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(8_000);
            c.setReadTimeout(8_000);
            c.setRequestProperty("Range", "bytes=0-" + (head.length - 1));
            c.setRequestProperty("Accept-Encoding", "identity");
            if (ua != null && !ua.isEmpty()) c.setRequestProperty("User-Agent", ua);
            if (referer != null && referer.startsWith("http")) c.setRequestProperty("Referer", referer);
            if (cookie != null && !cookie.isEmpty()) c.setRequestProperty("Cookie", cookie);
            int code = c.getResponseCode();
            if (code != 206 && code != 200) {
                throw new VeloNetRetry.HttpError(code);
            }
            String range = c.getHeaderField("Content-Range");
            int slash = range == null ? -1 : range.lastIndexOf('/');
            try (InputStream in = c.getInputStream()) {
                int n = 0;
                int r;
                while (n < head.length && (r = in.read(head, n, head.length - n)) > 0) {
                    n += r;
                }
                if (n == 0) {
                    return 0L;
                }
            }
            if (code == 200) { // the whole file is on its way: disconnect() below ends it
                return c.getContentLengthLong();
            }
            return slash < 0 ? -1L : Long.parseLong(range.substring(slash + 1).trim());
        } catch (NumberFormatException e) {
            return -1L; // "bytes 0-0/*"
        } finally {
            c.disconnect();
        }
    }

    static String cookieFor(String url) {
        try {
            return android.webkit.CookieManager.getInstance().getCookie(url);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * The choices worth showing, best first: no dead links, no single qualities next to their master. The stream as
     * long as the playing video leads, then {@code preferred}, then longer before shorter, larger before smaller.
     */
    static List<Info> sort(List<Info> in, final String preferred, final double playingSeconds) {
        Set<String> covered = new HashSet<String>();
        for (Info i : in) {
            synchronized (i.parts) {
                covered.addAll(i.parts);
            }
        }
        List<Info> out = new ArrayList<Info>();
        for (Info i : in) {
            if (!i.dead && !covered.contains(i.url)) {
                out.add(i);
            }
        }
        if (out.isEmpty()) {
            out.addAll(in);
        }
        Collections.sort(out, new Comparator<Info>() {
            private double rank(Info i) {
                if (playingSeconds > 0 && i.seconds > 0 && Math.abs(i.seconds - playingSeconds) < 5) {
                    return 3e18 + size(i); // the same film in several sizes: the best one first
                }
                if (i.url.equals(preferred)) {
                    return 2e18;
                }
                return size(i);
            }

            private double size(Info i) {
                // a playlist has no size: take a modest 1 Mbit/s
                return i.bytes > 0L ? i.bytes : i.seconds * 125_000.0;
            }

            @Override
            public int compare(Info a, Info b) {
                return Double.compare(rank(b), rank(a));
            }
        });
        return out;
    }

    /** "MP4 • 1.85 GB • phim.mp4 • host" / "HLS • 1080p • 1:52:03 • host". */
    static String label(Info i) {
        String[] p = VeloVideoSniffer.candidateLabel(i.url, i.playlist).split(" • ", 2);
        StringBuilder b = new StringBuilder(p[0]);
        if (i.height > 0) {
            b.append(" • ").append(i.height).append('p');
        }
        if (i.seconds > 0) {
            long s = Math.round(i.seconds);
            b.append(" • ").append(s >= 3600
                    ? String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
                    : String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60));
        }
        if (i.bytes > 0L) {
            b.append(" • ").append(VeloDownloadsActivity.formatFileSize(i.bytes));
        }
        return b.append(" • ").append(p.length > 1 ? p[1] : "video").toString();
    }
}
