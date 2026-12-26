package com.velo.browser;

import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.InputSource;

/**
 * (1.3.9) DASH manifest (.mpd) of a finished video → the same piece lists the HLS downloader works with: one for
 * the picture, one for the sound. Pure Java, unit tested.
 * ponytail: the longest Period only (adverts are the short ones); join Periods if a real film needs it.
 */
final class VeloDash {

    /** A segment with this rangeStart is one whole file: the downloader cuts it into ranges by its size. */
    static final long WHOLE_FILE = -2L;
    private static final int MAX_SEGMENTS = 20_000;

    private VeloDash() {
    }

    static boolean looksLike(String text) {
        if (text == null) {
            return false;
        }
        int at = text.indexOf("<MPD");
        return at >= 0 && at < 1024;
    }

    /** {video, audio}: audio is null when the video has its own or the manifest has none. */
    static VeloHlsDownloader.ParsedMediaPlaylist[] parse(String mpdUrl, String text) throws IOException {
        return parse(mpdUrl, text, 0L);
    }

    private static Element read(String text) throws IOException {
        if (text.contains("<!DOCTYPE") || text.contains("<!ENTITY")) {
            throw new IOException("Unsafe DASH manifest");
        }
        try {
            return DocumentBuilderFactory.newInstance().newDocumentBuilder()
                    .parse(new InputSource(new StringReader(text.trim()))).getDocumentElement();
        } catch (Exception e) {
            throw new IOException("Broken DASH manifest", e);
        }
    }

    /** {period, its seconds}: the longest one. */
    private static Object[] longest(Element mpd) throws IOException {
        Element period = null;
        double seconds = 0;
        List<Element> periods = kids(mpd, "Period");
        for (Element p : periods) {
            double d = seconds(p.getAttribute("duration"));
            if (d <= 0 && periods.size() == 1) {
                d = seconds(mpd.getAttribute("mediaPresentationDuration"));
            }
            if (period == null || d > seconds) {
                period = p;
                seconds = d;
            }
        }
        if (period == null) {
            throw new IOException("DASH manifest without a Period");
        }
        return new Object[]{period, seconds};
    }

    /** The resolutions of a manifest; every size includes the sound. */
    static List<VeloQuality> qualities(String text) throws IOException {
        Element period = (Element) longest(read(text))[0];
        Element[] a = best(period, "audio", 0L);
        long sound = a == null ? 0L : number(a[1].getAttribute("bandwidth"), 0L);
        List<VeloQuality> all = new ArrayList<VeloQuality>();
        for (Element set : kids(period, "AdaptationSet")) {
            for (Element rep : kids(set, "Representation")) {
                if (isKind(set, rep, "video")) {
                    long rate = number(rep.getAttribute("bandwidth"), 0L);
                    all.add(new VeloQuality(shortSide(set, rep), rate, rate + sound, attr(rep, set, "codecs")));
                }
            }
        }
        return VeloQuality.tidy(all);
    }

    private static boolean isKind(Element set, Element rep, String kind) {
        return (attr(rep, set, "mimeType") + " " + set.getAttribute("contentType")).contains(kind);
    }

    private static int shortSide(Element set, Element rep) {
        long h = number(attr(rep, set, "height"), 0L);
        return (int) Math.min(h, number(attr(rep, set, "width"), h));
    }

    /** {@code wanted}: bandwidth of the picture the user chose, 0 for the best. */
    static VeloHlsDownloader.ParsedMediaPlaylist[] parse(String mpdUrl, String text, long wanted) throws IOException {
        Element mpd = read(text);
        if ("dynamic".equals(mpd.getAttribute("type"))) {
            throw new VeloNetRetry.Told("Đây là buổi phát trực tiếp, chưa có tệp để tải");
        }
        String base = VeloHlsDownloader.resolveUri(mpdUrl, baseOf(mpd));
        Object[] main = longest(mpd);
        Element period = (Element) main[0];
        double seconds = (Double) main[1];
        base = VeloHlsDownloader.resolveUri(base, baseOf(period));
        Element[] v = best(period, "video", wanted);
        Element[] a = best(period, "audio", 0L);
        if (v == null) {
            throw new IOException("DASH manifest without video");
        }
        for (Element[] pick : new Element[][]{v, a}) {
            if (pick != null && (!kids(pick[0], "ContentProtection").isEmpty()
                    || !kids(pick[1], "ContentProtection").isEmpty())) {
                throw new VeloNetRetry.Told("Video được khóa bản quyền (DRM), không tải được");
            }
        }
        return new VeloHlsDownloader.ParsedMediaPlaylist[]{pieces(base, period, v, seconds),
                a == null ? null : pieces(base, period, a, seconds)};
    }

    /** {AdaptationSet, Representation}: H.264/H.265 before the codecs few phones can save, then the best quality. */
    private static Element[] best(Element period, String kind, long wanted) {
        Element[] out = null;
        long bestScore = -1L;
        for (Element set : kids(period, "AdaptationSet")) {
            for (Element rep : kids(set, "Representation")) {
                if (!isKind(set, rep, kind)) {
                    continue;
                }
                String codec = attr(rep, set, "codecs").toLowerCase(Locale.ROOT);
                boolean common = codec.isEmpty() || codec.startsWith("avc") || codec.startsWith("hvc")
                        || codec.startsWith("hev") || codec.startsWith("mp4a");
                long rate = number(rep.getAttribute("bandwidth"), 0L);
                long score = (wanted > 0L && rate == wanted ? 1L << 52 : 0L) + (common ? 1L << 50 : 0L)
                        + number(attr(rep, set, "height"), 0L) * (1L << 32) + rate;
                if (score > bestScore) {
                    bestScore = score;
                    out = new Element[]{set, rep};
                }
            }
        }
        return out;
    }

    private static VeloHlsDownloader.ParsedMediaPlaylist pieces(String periodBase, Element period, Element[] pick,
                                                                double seconds) throws IOException {
        Element set = pick[0];
        Element rep = pick[1];
        String base = VeloHlsDownloader.resolveUri(VeloHlsDownloader.resolveUri(periodBase, baseOf(set)), baseOf(rep));
        List<VeloHlsDownloader.SegmentSpec> segs = new ArrayList<VeloHlsDownloader.SegmentSpec>();
        String init = null;
        long[] initRange = null;
        Element[] levels = {rep, set, period};
        if (first(levels, "SegmentTemplate") != null) {
            String media = inherited(levels, "SegmentTemplate", "media");
            String initTpl = inherited(levels, "SegmentTemplate", "initialization");
            long scale = Math.max(1L, number(inherited(levels, "SegmentTemplate", "timescale"), 1L));
            long num = number(inherited(levels, "SegmentTemplate", "startNumber"), 1L);
            init = initTpl.isEmpty() ? null : VeloHlsDownloader.resolveUri(base, fill(initTpl, rep, 0L, 0L));
            Element line = null;
            for (Element l : levels) {
                Element t = kid(l, "SegmentTemplate");
                line = line == null && t != null ? kid(t, "SegmentTimeline") : line;
            }
            if (line != null) {
                long time = 0L;
                List<Element> runs = kids(line, "S");
                for (int i = 0; i < runs.size(); i++) {
                    Element s = runs.get(i);
                    time = number(s.getAttribute("t"), time);
                    long d = Math.max(1L, number(s.getAttribute("d"), 1L));
                    long repeat = number(s.getAttribute("r"), 0L);
                    if (repeat < 0L) { // until the next run, or the end
                        long until = i + 1 < runs.size() ? number(runs.get(i + 1).getAttribute("t"), time)
                                : (long) (seconds * scale);
                        repeat = Math.max(0L, (until - time + d - 1L) / d - 1L);
                    }
                    for (long k = 0; k <= repeat && segs.size() < MAX_SEGMENTS; k++) {
                        add(segs, base, fill(media, rep, num++, time), -1L, -1L);
                        time += d;
                    }
                }
            } else {
                long d = number(inherited(levels, "SegmentTemplate", "duration"), 0L);
                if (d <= 0L || seconds <= 0) {
                    throw new IOException("DASH template without a duration");
                }
                long n = Math.min(MAX_SEGMENTS, (long) Math.ceil(seconds * scale / d - 0.001));
                for (long k = 0; k < n; k++) {
                    add(segs, base, fill(media, rep, num + k, k * d), -1L, -1L);
                }
            }
        } else if (first(levels, "SegmentList") != null) {
            Element list = first(levels, "SegmentList");
            Element in = kid(list, "Initialization");
            if (in != null) {
                init = in.getAttribute("sourceURL").isEmpty() ? base
                        : VeloHlsDownloader.resolveUri(base, in.getAttribute("sourceURL"));
                initRange = range(in.getAttribute("range"));
            }
            for (Element u : kids(list, "SegmentURL")) {
                long[] r = range(u.getAttribute("mediaRange"));
                add(segs, base, u.getAttribute("media"), r == null ? -1L : r[0], r == null ? -1L : r[1]);
            }
        } else {
            add(segs, base, "", WHOLE_FILE, -1L);
        }
        if (segs.isEmpty()) {
            throw new IOException("DASH manifest without pieces");
        }
        VeloHlsDownloader.ParsedMediaPlaylist out = new VeloHlsDownloader.ParsedMediaPlaylist(init, 0L, segs);
        out.initMapRange = initRange;
        out.fragmentedMp4 = true;
        out.seconds = seconds;
        out.height = shortSide(set, rep);
        return out;
    }

    private static void add(List<VeloHlsDownloader.SegmentSpec> segs, String base, String ref, long start, long len) {
        String u = ref == null || ref.isEmpty() ? base : VeloHlsDownloader.resolveUri(base, ref);
        if (u != null && segs.size() < MAX_SEGMENTS) {
            segs.add(new VeloHlsDownloader.SegmentSpec(u, null, null, segs.size(), start, len));
        }
    }

    /** $RepresentationID$, $Bandwidth$, $Number$, $Time$, with an optional %05d width; $$ is a dollar sign. */
    static String fill(String tpl, String id, String bandwidth, long number, long time) {
        StringBuilder out = new StringBuilder();
        int i = 0;
        while (i < tpl.length()) {
            int a = tpl.indexOf('$', i);
            int b = a < 0 ? -1 : tpl.indexOf('$', a + 1);
            if (b < 0) {
                return out.append(tpl.substring(i)).toString();
            }
            out.append(tpl, i, a);
            String name = tpl.substring(a + 1, b);
            int width = 0;
            int pc = name.indexOf('%');
            if (pc >= 0) {
                width = (int) number(name.substring(pc + 1).replaceAll("[^0-9]", ""), 0L);
                name = name.substring(0, pc);
            }
            String v = "RepresentationID".equals(name) ? id : "Bandwidth".equals(name) ? bandwidth
                    : "Number".equals(name) ? String.valueOf(number) : "Time".equals(name) ? String.valueOf(time)
                    : name.isEmpty() ? "$" : "";
            for (int k = v.length(); k < width; k++) {
                out.append('0');
            }
            out.append(v);
            i = b + 1;
        }
        return out.toString();
    }

    private static String fill(String tpl, Element rep, long number, long time) {
        return fill(tpl, rep.getAttribute("id"), rep.getAttribute("bandwidth"), number, time);
    }

    /** "PT1H52M3.5S" → seconds; 0 when absent or unreadable. */
    static double seconds(String iso) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile(
                "P(?:([0-9.]+)D)?(?:T(?:([0-9.]+)H)?(?:([0-9.]+)M)?(?:([0-9.]+)S)?)?").matcher(iso == null ? "" : iso.trim());
        if (!m.matches()) {
            return 0;
        }
        double out = 0;
        int[] unit = {86400, 3600, 60, 1};
        for (int i = 0; i < 4; i++) {
            if (m.group(i + 1) != null) {
                try {
                    out += Double.parseDouble(m.group(i + 1)) * unit[i];
                } catch (NumberFormatException e) {
                    return 0;
                }
            }
        }
        return out;
    }

    /** "0-815" → {0, 816}. */
    private static long[] range(String v) {
        int dash = v.indexOf('-');
        long a = dash > 0 ? number(v.substring(0, dash), -1L) : -1L;
        long b = dash > 0 ? number(v.substring(dash + 1), -1L) : -1L;
        return a >= 0L && b >= a ? new long[]{a, b - a + 1L} : null;
    }

    private static long number(String v, long fallback) {
        try {
            return Long.parseLong(v.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static String baseOf(Element e) {
        Element b = kid(e, "BaseURL");
        return b == null ? "" : b.getTextContent().trim();
    }

    private static String attr(Element rep, Element set, String name) {
        return rep.getAttribute(name).isEmpty() ? set.getAttribute(name) : rep.getAttribute(name);
    }

    private static Element first(Element[] levels, String name) {
        for (Element l : levels) {
            Element k = kid(l, name);
            if (k != null) {
                return k;
            }
        }
        return null;
    }

    private static String inherited(Element[] levels, String name, String attribute) {
        for (Element l : levels) {
            Element k = kid(l, name);
            if (k != null && !k.getAttribute(attribute).isEmpty()) {
                return k.getAttribute(attribute);
            }
        }
        return "";
    }

    private static Element kid(Element e, String name) {
        List<Element> l = kids(e, name);
        return l.isEmpty() ? null : l.get(0);
    }

    private static List<Element> kids(Element e, String name) {
        List<Element> out = new ArrayList<Element>();
        for (Node n = e.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element) {
                String tag = n.getNodeName();
                if (tag.substring(tag.indexOf(':') + 1).equals(name)) {
                    out.add((Element) n);
                }
            }
        }
        return out;
    }
}
