package com.velo.browser;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/** 1.3.9: large downloads, DASH, the right Facebook video, update notification. */
public class Velo139Test {

    public static void main(String[] args) throws Exception {
        VeloNetRetry.stepMs = 5L;
        refusedConnectionHandsOver();
        beyondFourGigabytes();
        cancelStops();
        expiredAddress();
        dashTemplates();
        dashOtherForms();
        dashRefusals();
        metaPicksThePlayingVideo();
        hlsDetails();
        choices();
        streamResolutions();
        metaResolutions();
        mp4Head();
        memoryWindow();
        space();
        updateNotice();
        wiring();
        System.out.println("ALL_VELO_139_TESTS_PASSED");
    }

    static byte at(long pos) {
        return (byte) (pos * 31 + (pos >> 13));
    }

    static InputStream data(final long from, final long to) {
        return new InputStream() {
            long p = from;

            @Override
            public int read() {
                return p > to ? -1 : at(p++) & 0xFF;
            }

            @Override
            public int read(byte[] b, int off, int len) {
                if (p > to) return -1;
                int n = (int) Math.min(len, to - p + 1);
                for (int i = 0; i < n; i++) b[off + i] = at(p++);
                return n;
            }
        };
    }

    /** The server allows two connections and answers 503/403 to every other one. */
    static void refusedConnectionHandsOver() throws Exception {
        for (final int code : new int[]{503, 403}) {
            final long total = 9L * 1024 * 1024 + 77;
            final AtomicInteger opened = new AtomicInteger();
            File f = File.createTempFile("velo139", ".bin");
            try (RandomAccessFile raf = new RandomAccessFile(f, "rw")) {
                long n = VeloParallelFetch.run(raf.getChannel(), data(0, total - 1), total, 4,
                        new VeloParallelFetch.RangeOpener() {
                            @Override
                            public InputStream openRange(long s, long e) throws IOException {
                                int k = opened.incrementAndGet();
                                if (k == 2 || k == 3) throw new VeloNetRetry.HttpError(code);
                                return data(s, e);
                            }
                        }, null, null);
                assert n == total && raf.length() == total;
                byte[] all = new byte[(int) total];
                raf.seek(0);
                raf.readFully(all);
                for (int i = 0; i < all.length; i++) assert all[i] == at(i) : code + " differs at " + i;
            } finally {
                f.delete();
            }
        }
    }

    /** Offsets above 2 and 4 GB, in a sparse file: only 200 KB are really written at each edge. */
    static void beyondFourGigabytes() throws Exception {
        final long total = 5L * 1024 * 1024 * 1024 + 5;
        long[][] parts = VeloParallelFetch.split(total, 8);
        long sum = 0;
        for (long[] p : parts) sum += p[1] - p[0] + 1;
        assert sum == total && parts[7][1] == total - 1;
        assert VeloParallelFetch.planParts(total, "bytes", null) == 8;
        assert VeloFileDownloader.isExactRange("bytes 4831838208-5368709124/5368709125", 4831838208L, 5368709124L,
                5368709125L);
        assert VeloYoutubeExtractor.percentOf(3L << 30, 4L << 30) == 75;
    }

    static void cancelStops() throws Exception {
        final VeloHlsDownloader.TaskStatus st = new VeloHlsDownloader.TaskStatus();
        File f = File.createTempFile("velo139", ".bin");
        boolean stopped = false;
        try (RandomAccessFile raf = new RandomAccessFile(f, "rw")) {
            VeloParallelFetch.run(raf.getChannel(), data(0, 50_000_000L), 50_000_001L, 1, null,
                    new VeloParallelFetch.Progress() {
                        @Override
                        public void onProgress(long d, long all, int live) {
                            st.cancelled = true;
                        }
                    }, st);
        } catch (VeloNetRetry.Stopped e) {
            stopped = true;
        } finally {
            f.delete();
        }
        assert stopped;
    }

    static void expiredAddress() throws Exception {
        assert VeloNetRetry.isFinal(new VeloNetRetry.HttpError(403));
        assert !VeloNetRetry.isFinal(new VeloNetRetry.HttpError(503)) && !VeloNetRetry.isFinal(new IOException("cut"));
        VeloNetRetry r = new VeloNetRetry();
        int tries = 0;
        try {
            while (true) {
                tries++;
                r.waitOrThrow(new VeloNetRetry.HttpError(404), null);
            }
        } catch (VeloNetRetry.HttpError e) {
            assert tries == VeloNetRetry.FINAL_TRIES : tries;
        }
    }

    static final String HEAD = "<?xml version=\"1.0\"?>\n<MPD xmlns=\"urn:mpeg:dash:schema:mpd:2011\" type=\"static\" "
            + "mediaPresentationDuration=\"PT1H0M10S\">";

    static void dashTemplates() throws Exception {
        String mpd = HEAD + "<Period><AdaptationSet contentType=\"video\" mimeType=\"video/mp4\">"
                + "<SegmentTemplate timescale=\"1000\" duration=\"4000\" startNumber=\"1\" "
                + "media=\"$RepresentationID$/s-$Number%05d$.m4s?a=1&amp;b=2\" initialization=\"$RepresentationID$/init.mp4\"/>"
                + "<Representation id=\"av1\" codecs=\"av01.0.08M\" height=\"2160\" bandwidth=\"9000000\"/>"
                + "<Representation id=\"hd\" codecs=\"avc1.640028\" height=\"1080\" bandwidth=\"5000000\"/>"
                + "<Representation id=\"sd\" codecs=\"avc1.4d401f\" height=\"480\" bandwidth=\"900000\"/></AdaptationSet>"
                + "<AdaptationSet mimeType=\"audio/mp4\"><SegmentTemplate timescale=\"10\" media=\"a/$Time$.m4s\" "
                + "initialization=\"a/i.mp4\"><SegmentTimeline><S t=\"5\" d=\"40\" r=\"2\"/><S d=\"20\"/></SegmentTimeline>"
                + "</SegmentTemplate><Representation id=\"a1\" bandwidth=\"128000\"/></AdaptationSet></Period></MPD>";
        assert VeloDash.looksLike(mpd) && !VeloDash.looksLike("#EXTM3U\n");
        VeloHlsDownloader.ParsedMediaPlaylist[] p = VeloDash.parse("https://cdn.example/f/manifest.mpd?t=9", mpd);
        assert p[0].height == 1080 && p[0].isMp4() && p[0].seconds == 3610 : p[0].height + " " + p[0].seconds;
        assert p[0].segments.size() == 903 : p[0].segments.size();
        assert p[0].segments.get(0).url.equals("https://cdn.example/f/hd/s-00001.m4s?a=1&b=2") : p[0].segments.get(0).url;
        assert p[0].initMapUrl.equals("https://cdn.example/f/hd/init.mp4");
        assert p[1].segments.size() == 4 && p[1].segments.get(3).url.endsWith("/f/a/125.m4s") : p[1].segments.get(3).url;
        assert VeloDash.fill("$$x$Bandwidth$", "id", "7", 0, 0).equals("$x7");
        assert VeloDash.seconds("P1DT2H3M4.5S") == 93784.5 && VeloDash.seconds("rubbish") == 0;
    }

    static void dashOtherForms() throws Exception {
        String mpd = HEAD + "<BaseURL>https://media.example/x/</BaseURL><Period duration=\"PT5S\"><AdaptationSet mimeType=\"video/mp4\">"
                + "<Representation id=\"ad\" height=\"9\"><BaseURL>ad.mp4</BaseURL></Representation></AdaptationSet></Period>"
                + "<Period duration=\"PT90M\"><AdaptationSet mimeType=\"video/mp4\"><Representation id=\"v\" height=\"720\">"
                + "<BaseURL>film.mp4</BaseURL><SegmentBase indexRange=\"800-999\"/></Representation></AdaptationSet>"
                + "<AdaptationSet mimeType=\"audio/mp4\"><Representation id=\"a\"><BaseURL>sound.m4a</BaseURL><SegmentList>"
                + "<Initialization range=\"0-99\"/><SegmentURL mediaRange=\"100-299\"/><SegmentURL mediaRange=\"300-499\"/>"
                + "</SegmentList></Representation></AdaptationSet></Period></MPD>";
        VeloHlsDownloader.ParsedMediaPlaylist[] p = VeloDash.parse("https://cdn.example/m.mpd", mpd);
        assert p[0].segments.size() == 1 && p[0].segments.get(0).rangeStart == VeloDash.WHOLE_FILE
                && p[0].segments.get(0).url.equals("https://media.example/x/film.mp4") : "the film, not the advert";
        assert p[1].segments.size() == 2 && p[1].segments.get(1).rangeStart == 300 && p[1].segments.get(1).rangeLength == 200;
        assert p[1].initMapUrl.equals("https://media.example/x/sound.m4a") && p[1].initMapRange[1] == 100;
    }

    static void dashRefusals() {
        String body = "<Period><AdaptationSet mimeType=\"video/mp4\"><ContentProtection schemeIdUri=\"x\"/>"
                + "<Representation id=\"v\"><BaseURL>v.mp4</BaseURL></Representation></AdaptationSet></Period></MPD>";
        String[] bad = {HEAD + body, HEAD.replace("static", "dynamic") + body,
                "<!DOCTYPE a [<!ENTITY x SYSTEM \"file:///etc/passwd\">]><MPD>&x;</MPD>", "<MPD><Period>"};
        for (int i = 0; i < bad.length; i++) {
            try {
                VeloDash.parse("https://cdn.example/m.mpd", bad[i]);
                throw new AssertionError("accepted " + i);
            } catch (IOException e) {
                assert i > 1 || e instanceof VeloNetRetry.Told : "the user is told why: " + e;
            }
        }
    }

    static String fb(String file, String tag, String asset, String video, int seconds, long bitrate) {
        String j = "{\"vencode_tag\":\"" + tag + "\",\"xpv_asset_id\":" + asset + ",\"video_id\":" + video
                + ",\"duration_s\":" + seconds + ",\"bitrate\":" + bitrate + "}";
        return "https://video-hkg1-1.xx.fbcdn.net/o1/v/" + file + ".mp4?_nc_cat=1&efg="
                + Base64.getEncoder().encodeToString(j.getBytes(StandardCharsets.UTF_8)).replace("=", "%3D") + "&oh=1";
    }

    static void metaPicksThePlayingVideo() {
        String whole1 = fb("w1", "xpv_progressive.FACEBOOK..C3.360.sve_sd", "111222333444555", "900000000000000001", 30, 5);
        String hd1 = fb("h1", "xpv_progressive.FACEBOOK..C3.720.dash_h264-basic-gen2_720p", "111222333444555", "900000000000000001", 30, 9);
        String v2 = fb("v2", "dash_h264-basic-gen2_720p", "222", "900000000000000002", 45, 800);
        String av1 = fb("x2", "dash_av1-basic-gen2_1080p", "222", "900000000000000002", 45, 900);
        String a2 = fb("a2", "dash_ln_heaac_vbr3_audio", "222", "900000000000000002", 45, 60);
        String next = fb("n3", "xpv_progressive.FACEBOOK..C3.720.x", "333", "900000000000000003", 61, 9);
        List<String> none = Collections.<String>emptyList();
        List<String> seen = Arrays.asList(whole1, a2 + "&bytestart=0&byteend=900", v2 + "&bytestart=901&byteend=9999", av1, next);

        VeloMetaMedia.Item it = VeloMetaMedia.read(v2 + "&bytestart=901&byteend=9999");
        assert !it.url.contains("bytestart") && it.asset.equals("222") && it.height() == 720 : it.url;
        assert VeloMetaMedia.read(hd1).videoId.equals("900000000000000001") : "long ids keep every digit";

        VeloMetaMedia.Pick p = VeloMetaMedia.pick(whole1, 30.2, none, Arrays.asList(hd1), seen);
        assert p.video.url.equals(hd1) && p.audio == null : "the same video in better quality";
        p = VeloMetaMedia.pick("", 45.4, none, none, seen);
        assert p.video.tag.contains("h264") && p.audio != null && p.audio.isAudio() : "picture and sound, by length";
        p = VeloMetaMedia.pick("", 0, Arrays.asList("900000000000000002"), none, seen);
        assert p.video.asset.equals("222") : "by the id in the address";
        p = VeloMetaMedia.pick("", 61.0, Arrays.asList("900000000000000002"), none, seen);
        assert p.video.asset.equals("333") : "the address still names the reel before";
        assert VeloMetaMedia.pick("", 0, none, none, seen) == null : "never a guess";
        String twin = fb("t4", "xpv_progressive.C3.720.x", "444", "900000000000000004", 61, 9);
        assert VeloMetaMedia.pick("", 61.0, none, Arrays.asList(twin), seen) == null : "two of the same length";
        assert VeloMetaMedia.isPage("https://m.facebook.com/reel/1") && !VeloMetaMedia.isPage("https://notfacebook.com/");
        assert !VeloMetaMedia.isMediaUrl("https://evil.example/fbcdn.net/a.mp4") && VeloMetaMedia.read("https://a.fbcdn.net/a.mp4?efg=%%%") == null;
    }

    static void hlsDetails() {
        String media = "#EXTM3U\n#EXTINF:4.5,\na.ts\n#EXTINF:5,x\nb.ts\n#EXT-X-ENDLIST\n";
        VeloHlsDownloader.ParsedMediaPlaylist m = VeloHlsDownloader.parseMediaPlaylist("https://a.example/v/x.m3u8", media);
        assert m.seconds == 9.5 && !m.isMp4();
        String master = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1,RESOLUTION=640x360\nlow.m3u8\n"
                + "#EXT-X-STREAM-INF:BANDWIDTH=2,RESOLUTION=1920x1080\nhigh.m3u8\n";
        assert VeloHlsDownloader.variantHeight("https://a.example/m.m3u8", master, "https://a.example/high.m3u8") == 1080;
        String dolby = "#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"d\",DEFAULT=YES,URI=\"d.m3u8\"\n"
                + "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",DEFAULT=YES,URI=\"a.m3u8\"\n"
                + "#EXT-X-STREAM-INF:BANDWIDTH=9,CODECS=\"avc1.64,ec-3\",AUDIO=\"d\"\nv.m3u8\n"
                + "#EXT-X-STREAM-INF:BANDWIDTH=8,CODECS=\"avc1.64,mp4a.40.2\",AUDIO=\"a\"\nv.m3u8\n";
        assert VeloHlsDownloader.selectBestVariantWithAudio("https://a.example/m.m3u8", dolby)[1].endsWith("/a.m3u8")
                : "Dolby sound cannot be saved in an MP4";
        String kept = VeloHlsDownloader.keepInline("#EXTM3U\n#EXTINF:4,\nhttps://a.example/1.ts\n");
        assert VeloHlsDownloader.isInline(kept) && VeloVideoBridge.isKnownHlsStream(kept)
                && VeloVideoSniffer.isDirectHttpMediaUrl(kept) : kept;
        assert VeloHlsDownloader.keepInline("<html>") == null;
    }

    static void choices() {
        VeloMediaProbe.Info ad = new VeloMediaProbe.Info("https://ads.example/ad.mp4", false);
        ad.bytes = 3_000_000L;
        VeloMediaProbe.Info film = new VeloMediaProbe.Info("https://cdn.example/f/master.m3u8", true);
        film.seconds = 6723;
        film.height = 1080;
        film.parts.add("https://cdn.example/f/720.m3u8");
        VeloMediaProbe.Info part = new VeloMediaProbe.Info("https://cdn.example/f/720.m3u8", true);
        VeloMediaProbe.Info dead = new VeloMediaProbe.Info("https://cdn.example/old.mp4", false);
        dead.dead = true;
        List<VeloMediaProbe.Info> s = VeloMediaProbe.sort(Arrays.asList(ad, part, dead, film), null, 6722.6);
        assert s.size() == 2 && s.get(0) == film && s.get(1) == ad : s.size();
        assert VeloMediaProbe.label(film).startsWith("HLS • 1080p • 1:52:03 • ") : VeloMediaProbe.label(film);
        assert VeloMediaProbe.sort(new ArrayList<VeloMediaProbe.Info>(Arrays.asList(dead)), null, 0).size() == 1;
        assert "phim.ts".equals(VeloVideoSniffer.suggestFileName("https://cdn.example/a/manifest.mpd", "phim", true))
                : "same first name as an HLS stream, .mp4 once merged";
    }

    static void streamResolutions() throws Exception {
        String m = "#EXTM3U\n#EXT-X-STREAM-INF:AVERAGE-BANDWIDTH=700000,BANDWIDTH=900000,RESOLUTION=640x360,CODECS=\"avc1.4d,mp4a.40.2\"\nl.m3u8\n"
                + "#EXT-X-STREAM-INF:BANDWIDTH=2500000,RESOLUTION=1280x720\nm.m3u8\n"
                + "#EXT-X-STREAM-INF:BANDWIDTH=2000000,RESOLUTION=1280x720\nm2.m3u8\n"
                + "#EXT-X-STREAM-INF:BANDWIDTH=9000000,RESOLUTION=3840x2160,CODECS=\"vp09.00\"\nv.m3u8\n"
                + "#EXT-X-STREAM-INF:BANDWIDTH=64000,CODECS=\"mp4a.40.2\"\ns.m3u8\n"
                + "#EXT-X-STREAM-INF:BANDWIDTH=5000000,RESOLUTION=1080x1920\nh.m3u8\n";
        List<VeloQuality> q = VeloHlsDownloader.hlsQualities(m);
        assert q.size() == 3 && q.get(0).height == 1080 && q.get(1).height == 720 && q.get(2).height == 360 : q.size();
        assert q.get(1).bandwidth == 2_500_000L && q.get(2).bandwidth == 900_000L && q.get(2).average == 700_000L;
        assert q.get(2).label(0).equals("360p") && q.get(0).label(60).startsWith("1080p • ~") : q.get(0).label(60);
        String kept = VeloHlsDownloader.keepInline(m.replace("m.m3u8", "https://a.example/m.m3u8"));
        String marked = VeloQuality.mark(kept, 2_500_000L);
        assert VeloQuality.address(marked).equals(kept) && VeloQuality.wanted(marked) == 2_500_000L && VeloQuality.wanted(kept) == 0L;
        assert VeloQuality.mark(marked, 7L).equals(kept + "#velo-bw=7") && VeloVideoBridge.isKnownHlsStream(marked);
        for (VeloQuality one : q) {
            String url = VeloHlsDownloader.selectVariantWithAudio("https://a.example/x.m3u8", m, one.bandwidth)[0];
            assert VeloHlsDownloader.variantHeight("https://a.example/x.m3u8", m, url) == one.height : url;
        }
        String mpd = "<MPD type=\"static\" mediaPresentationDuration=\"PT80S\"><Period><AdaptationSet mimeType=\"video/mp4\">"
                + "<Representation id=\"a\" codecs=\"avc1.6\" width=\"1920\" height=\"1080\" bandwidth=\"4000000\"><BaseURL>a.mp4</BaseURL></Representation>"
                + "<Representation id=\"b\" codecs=\"avc1.6\" width=\"854\" height=\"480\" bandwidth=\"1000000\"><BaseURL>b.mp4</BaseURL></Representation>"
                + "</AdaptationSet><AdaptationSet mimeType=\"audio/mp4\"><Representation id=\"s\" codecs=\"mp4a.40.2\" bandwidth=\"128000\"><BaseURL>s.mp4</BaseURL></Representation></AdaptationSet></Period></MPD>";
        List<VeloQuality> d = VeloDash.qualities(mpd);
        assert d.size() == 2 && d.get(0).height == 1080 && d.get(1).average == 1_128_000L;
        VeloHlsDownloader.ParsedMediaPlaylist[] low = VeloDash.parse("https://a.example/f.mpd", mpd, 1_000_000L);
        assert low[0].height == 480 && low[0].segments.get(0).url.endsWith("/b.mp4") && low[1] != null;
        assert VeloDash.parse("https://a.example/f.mpd", mpd)[0].height == 1080;
        assert VeloQuality.canMerge("av01", 34) && !VeloQuality.canMerge("av01", 33) && !VeloQuality.canMerge("vp09", 36);
    }

    static VeloMediaProbe.Info info(String url, int height, String codec, long bytes) {
        VeloMediaProbe.Info i = new VeloMediaProbe.Info(url, false);
        i.height = height;
        i.codec = codec;
        i.bytes = bytes;
        return i;
    }

    static void metaResolutions() {
        String id = "900000000000000002";
        String phone = fb("w", "xpv_progressive.FACEBOOK..C3.360.x", "222", id, 45, 0);
        String hd = fb("h", "dash_baseline_1_v1", "222", id, 45, 3000);
        String av = fb("x", "dash_r2av1-r1gen2vp9_q90", "222", id, 45, 2000);
        String snd = fb("s", "dash_ln_heaac_vbr3_audio", "222", id, 45, 60);
        String other = fb("o", "dash_baseline_1_v1", "333", "900000000000000003", 45, 9000);
        StringBuilder page = new StringBuilder("<html>{\"x\":\"");
        for (String u : Arrays.asList(hd, av, snd, other)) {
            page.append("\\u003CBaseURL>").append(u.replace("&", "&amp;").replace("/", "\\/")).append("\\u003C\\/BaseURL>");
        }
        List<String> found = VeloMetaMedia.addressesIn(page.toString());
        assert found.equals(Arrays.asList(hd, av, snd, other)) : "nothing of the page sticks to an address: " + found;
        VeloMetaMedia.Pick p = VeloMetaMedia.pick(phone, 45, Collections.<String>emptyList(),
                Collections.<String>emptyList(), Arrays.asList(phone));
        assert p.files.size() == 1;
        String bare = fb("w", "xpv_progressive.FACEBOOK..C3.360.x", "222", "0", 45, 0);
        VeloMetaMedia.Pick b = VeloMetaMedia.pick(bare.replaceFirst("efg=[^&]*", "efg=" + Base64.getEncoder().encodeToString(
                "{\"vencode_tag\":\"xpv_progressive.C3.360.x\",\"xpv_asset_id\":222}".getBytes(StandardCharsets.UTF_8)).replace("=", "%3D")),
                45, Collections.<String>emptyList(), Collections.<String>emptyList(), Collections.<String>emptyList());
        assert VeloMetaMedia.idOf(b, Arrays.asList(other, phone), Arrays.asList("3", "2"), Arrays.asList("9")).equals("2") : "id beside its address";
        assert VeloMetaMedia.idOf(b, Collections.<String>emptyList(), Collections.<String>emptyList(), Arrays.asList("9")).equals("9");
        p = VeloMetaMedia.withFiles(p, found);
        assert p.files.size() == 4 : "never a file of another video";
        List<VeloMediaProbe.Info> i = Arrays.asList(info(phone, 360, "avc1", 5_000_000L), info(hd, 720, "avc1", 20_000_000L),
                info(av, 1080, "av01", 12_000_000L), info(snd, 0, "mp4a", 1_000_000L));
        List<VeloMetaMedia.Choice> c = VeloMetaMedia.arrange(p, i, 33);
        assert c.size() == 2 && c.get(0).height == 720 && c.get(0).audio != null && c.get(0).bytes == 21_000_000L;
        assert c.get(1).height == 360 && c.get(1).audio == null && !c.get(1).label().contains("không có tiếng");
        c = VeloMetaMedia.arrange(p, i, 34);
        assert c.size() == 3 && c.get(0).height == 1080 && c.get(0).label().endsWith("AV1") : c.get(0).label();
        i.get(3).dead = true;
        assert VeloMetaMedia.arrange(p, i, 33).get(0).label().endsWith("không có tiếng");
        for (VeloMediaProbe.Info x : i) {
            x.dead = true;
        }
        assert VeloMetaMedia.arrange(p, i, 34).size() == 1 : "always something to download";
    }

    static void mp4Head() {
        byte[] b = new byte[600];
        java.nio.ByteBuffer w = java.nio.ByteBuffer.wrap(b);
        put(b, 40, "mvhd");
        w.putInt(56, 1000).putInt(60, 90_500);
        put(b, 150, "tkhd"); // sound first: no size
        put(b, 300, "tkhd");
        w.putInt(380, 720 << 16).putInt(384, 1280 << 16);
        put(b, 450, "stsd");
        put(b, 466, "avc1");
        VeloMediaProbe.Info i = new VeloMediaProbe.Info("https://a.example/v.mp4", false);
        VeloMediaProbe.readMp4Head(b, i);
        assert i.height == 720 && i.seconds == 90.5 && i.codec.equals("avc1") : i.height + " " + i.seconds + i.codec;
        VeloMediaProbe.Info none = new VeloMediaProbe.Info("https://a.example/v.mp4", false);
        for (int cut = 0; cut < b.length; cut++) {
            VeloMediaProbe.readMp4Head(Arrays.copyOf(b, cut), none); // cut anywhere: no exception
        }
    }

    static void put(byte[] b, int at, String s) {
        System.arraycopy(s.getBytes(StandardCharsets.US_ASCII), 0, b, at, s.length());
    }

    static void memoryWindow() {
        assert VeloHlsDownloader.windowFor(1_000_000L, 8) == 8;
        assert VeloHlsDownloader.windowFor(10L << 20, 8) == 4 && VeloHlsDownloader.windowFor(60L << 20, 8) == 2;
    }

    static void space() throws Exception {
        VeloFileDownloader.requireSpace(-1L, 10L);
        VeloFileDownloader.requireSpace(1L << 30, 2L << 30);
        try {
            VeloFileDownloader.requireSpace(3L << 30, 2L << 30);
            throw new AssertionError("no room");
        } catch (VeloNetRetry.Told e) {
            assert VeloFileDownloader.failureText(e, true).startsWith("Không đủ bộ nhớ");
        }
        assert VeloFileDownloader.failureText(new IOException("x", new IOException("write failed: ENOSPC")), true)
                .startsWith("Bộ nhớ máy đã đầy");
        VeloFileDownloader.checkVideoHead(new byte[]{0, 0, 0, 24, 'f', 't', 'y', 'p'});
        for (String t : new String[]{"#EXTM3U\n", HEAD, "<!DOCTYPE html><html>"}) {
            try {
                VeloFileDownloader.checkVideoHead(t.getBytes(StandardCharsets.UTF_8));
                throw new AssertionError(t);
            } catch (IOException expected) {
                assert expected.getMessage() != null;
            }
        }
    }

    static void updateNotice() throws Exception {
        assert VeloUpdateManager.shouldNotify("1.4.0", "", "");
        assert !VeloUpdateManager.shouldNotify("v1.4.0", "1.4.0", "") : "skipped by the user";
        assert !VeloUpdateManager.shouldNotify("1.4.0", "", "v1.4.0") : "told once";
        assert VeloUpdateManager.shouldNotify("1.4.1", "1.4.0", "1.4.0") && !VeloUpdateManager.shouldNotify("", "", "");
        String u = Velo113FeaturesTest.src("VeloUpdateManager.java");
        String auto = Velo113FeaturesTest.body(u, u.indexOf("static void autoCheckForUpdates("));
        assert auto.indexOf("EXTRA_SHOW_UPDATE") < auto.indexOf("VeloUpdateJob.schedule(");
    }

    static void wiring() throws Exception {
        String m = new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get("app/AndroidManifest.xml")), "UTF-8");
        for (String s : new String[]{"VeloDownloadService", "VeloIncognitoDownloadService"}) {
            int a = m.indexOf("browser." + s + "\"");
            assert a > 0 && m.substring(a, m.indexOf("/>", a)).contains("dataSync") : s;
        }
        assert m.contains("FOREGROUND_SERVICE_DATA_SYNC") && m.contains("RECEIVE_BOOT_COMPLETED")
                && m.contains("BIND_JOB_SERVICE");
        String js = Velo113FeaturesTest.src("VeloVideoScriptBuilder.java");
        assert js.contains("function absU(u){if(!u)return '';") : "an empty address became the page's own";
        String b = Velo113FeaturesTest.src("VeloVideoBridge.java");
        assert b.indexOf("noteMeta(webView, resourceUrl)") < b.indexOf("canSkipHeaderRead(resourceUrl)");
        assert !b.contains("__veloProbeStream") : "every button asks for the video on screen";
    }
}
