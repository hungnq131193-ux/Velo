package com.velo.browser;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/** 1.1.8: Gemini assistant (own AI Studio key), natural read-aloud voices, video download fixes. */
public class Velo118FeaturesTest {

    public static void main(String[] args) throws Exception {
        miniJson();
        geminiKey();
        geminiModels();
        geminiStreamAndErrors();
        geminiPrivacyAndPrompt();
        geminiRender();
        summaryHint();
        speechPlan();
        youtubeFix();
        hlsFixes();
        candidatePicker();
        languages();
        pageReader();
        geminiVoice();
        googleFreeTts();
        googleProsodyAndPauses();
        offlineVoice();
        youtubeTv();
        icons();
        wiring();
        System.out.println("Velo118FeaturesTest OK");
    }

    static void miniJson() {
        Object o = MiniJson.parse("{\"a\":[1,2.5,\"x\\n\\u00e9\"],\"b\":{\"c\":true,\"d\":null},\"e\":-3e2}");
        assert o instanceof Map;
        assert "x\né".equals(MiniJson.str(MiniJson.path(o, "a", 2)));
        assert Boolean.TRUE.equals(MiniJson.path(o, "b", "c"));
        assert MiniJson.path(o, "b", "d") == null;
        assert ((Double) MiniJson.path(o, "e")) == -300.0;
        assert MiniJson.parse("{\"a\":") == null : "broken JSON is null, never an exception";
        assert MiniJson.parse("[1,]") == null;
        assert MiniJson.parse("") == null && MiniJson.parse(null) == null;
        String q = MiniJson.quote("say \"hi\"\n\\ \u0001");
        assert "say \"hi\"\n\\ \u0001".equals(MiniJson.parse(q)) : "quote round-trips: " + q;
    }

    static void geminiKey() {
        String key = "AIzaSy" + "A1b2C3d4E5f6G7h8I9j0K1l2M3n4O5p6Q";
        assert key.length() == 39;
        assert VeloGemini.looksLikeKey(key);
        assert !VeloGemini.looksLikeKey(key.substring(1));
        assert !VeloGemini.looksLikeKey("AIza short");
        assert !VeloGemini.looksLikeKey(null);
        assert key.equals(VeloGemini.findKey("Your API key\n  " + key + "  copied"));
        assert key.equals(VeloGemini.findKey(key));
        assert VeloGemini.findKey("no key here AIzaXYZ") == null;
        assert VeloGemini.findKey(null) == null;
    }

    static void geminiModels() {
        String json = "{\"models\":["
                + "{\"name\":\"models/gemini-3.8-flash\",\"supportedGenerationMethods\":[\"generateContent\",\"countTokens\"]},"
                + "{\"name\":\"models/gemini-4-hydrogen\",\"supportedGenerationMethods\":[\"generateContent\"]},"
                + "{\"name\":\"models/text-embedding-004\",\"supportedGenerationMethods\":[\"embedContent\"]},"
                + "{\"name\":\"models/gemini-3.6-flash-image\",\"supportedGenerationMethods\":[\"generateContent\"]},"
                + "{\"name\":\"models/gemini-4-hydrogen-tts\",\"supportedGenerationMethods\":[\"generateContent\"]},"
                + "{\"name\":\"models/gemini-3.5-flash-lite\",\"supportedGenerationMethods\":[\"generateContent\"]}"
                + "]}";
        List<String> m = VeloGemini.parseModels(json);
        assert m.contains("gemini-4-hydrogen") && m.contains("gemini-3.8-flash") && m.contains("gemini-3.5-flash-lite");
        assert !m.contains("text-embedding-004") : "embedding models cannot answer";
        assert !m.contains("gemini-3.6-flash-image") && !m.contains("gemini-4-hydrogen-tts") : "image/tts models skipped";
        assert VeloGemini.parseModels("not json").isEmpty();

        List<String> chain = VeloGemini.modelChain(m, null);
        assert chain.size() <= 3 && !chain.isEmpty();
        assert "gemini-4-hydrogen".equals(chain.get(0)) : "free everyday model first: " + chain;
        List<String> sticky = VeloGemini.modelChain(m, "gemini-3.8-flash");
        assert "gemini-3.8-flash".equals(sticky.get(0)) : "the model that last worked goes first";
        List<String> stale = VeloGemini.modelChain(m, "gemini-4-argon");
        assert !stale.contains("gemini-4-argon") : "a model no longer listed is never tried";
        List<String> unknown = VeloGemini.modelChain(new ArrayList<String>(), null);
        assert !unknown.isEmpty() : "no model list yet: fall back to the preferred names";
    }

    static void geminiStreamAndErrors() {
        String d = "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"Xin \"},{\"text\":\"chào\"}],\"role\":\"model\"}}]}";
        assert "Xin chào".equals(VeloGemini.deltaText(d));
        String thought = "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"plan…\",\"thought\":true},{\"text\":\"OK\"}]}}]}";
        assert "OK".equals(VeloGemini.deltaText(thought)) : "thinking parts are not shown";
        assert "".equals(VeloGemini.deltaText("{\"usageMetadata\":{}}")) || VeloGemini.deltaText("{\"usageMetadata\":{}}") == null;

        String bad = "{\"error\":{\"code\":400,\"message\":\"API key not valid.\",\"status\":\"INVALID_ARGUMENT\","
                + "\"details\":[{\"reason\":\"API_KEY_INVALID\"}]}}";
        String msg = VeloGemini.friendlyError(400, bad);
        assert msg != null && msg.toLowerCase().contains("key") : msg;
        assert VeloGemini.friendlyError(429, "{}").length() > 0;
        assert VeloGemini.tryNextModel(429) && VeloGemini.tryNextModel(503) && VeloGemini.tryNextModel(404);
        assert !VeloGemini.tryNextModel(400) && !VeloGemini.tryNextModel(403) : "a bad key is not retried on other models";
    }

    static void geminiPrivacyAndPrompt() {
        assert VeloGemini.isSensitive("https://ebanking.vietinbank.vn/login");
        assert VeloGemini.isSensitive("https://accounts.google.com/signin");
        assert VeloGemini.isSensitive("http://127.0.0.1:8080/");
        assert VeloGemini.isSensitive("velo://settings");
        assert !VeloGemini.isSensitive("https://vnexpress.net/bai-viet-123.html");
        assert !VeloGemini.isSensitive("https://www.youtube.com/watch?v=abc");

        StringBuilder big = new StringBuilder();
        for (int i = 0; i < 20000; i++) {
            big.append("Câu số ").append(i).append(". ");
        }
        String t = VeloGemini.trimForPrompt(big.toString(), VeloGemini.MAX_PAGE_CHARS);
        assert t.length() <= VeloGemini.MAX_PAGE_CHARS + 200 : "page text is capped: " + t.length();
        assert t.startsWith("Câu số 0.") : "the start of the article is kept";

        List<VeloGemini.Turn> turns = new ArrayList<VeloGemini.Turn>();
        turns.add(new VeloGemini.Turn(true, VeloGemini.PROMPT_SUMMARY));
        String body = VeloGemini.buildBody("Tiêu đề \"A\"", "https://x.vn/a", "Nội dung\ntrang", null, turns);
        Object root = MiniJson.parse(body);
        assert root != null : "request body is valid JSON: " + body;
        assert MiniJson.path(root, "systemInstruction", "parts", 0, "text") != null;
        String first = MiniJson.str(MiniJson.path(root, "contents", 0, "parts", 0, "text"));
        assert first.contains("Nội dung\ntrang") && first.contains("Tiêu đề \"A\"");
        assert "user".equals(MiniJson.path(root, "contents", 0, "role"));

        turns.add(new VeloGemini.Turn(false, "Tóm tắt…"));
        turns.add(new VeloGemini.Turn(true, "Chi tiết hơn?"));
        String yt = VeloGemini.buildBody("Video", "https://www.youtube.com/watch?v=abc", "",
                "https://www.youtube.com/watch?v=abc", turns);
        Object yr = MiniJson.parse(yt);
        assert yr != null;
        assert "https://www.youtube.com/watch?v=abc".equals(MiniJson.path(yr, "contents", 0, "parts", 0, "fileData", "fileUri"))
                : "a YouTube video is sent as file data";
        assert "model".equals(MiniJson.path(yr, "contents", 1, "role"));
        assert "Chi tiết hơn?".equals(MiniJson.str(MiniJson.path(yr, "contents", 2, "parts", 0, "text")));

        assert VeloGemini.parseTimestamp("[01:30]") == 90;
        assert VeloGemini.parseTimestamp("[1:02:03]") == 3723;
        assert VeloGemini.parseTimestamp("[99]") < 0;
        assert VeloGemini.parseTimestamp("[ab:cd]") < 0;
    }

    static void geminiRender() {
        VeloGeminiSheet.Rendered r = VeloGeminiSheet.render("## Ý chính\n* **Một** điểm\n  * con\n- [02:15] đoạn hay");
        assert r.text.startsWith("Ý chính\n") : "heading hashes removed: " + r.text;
        assert r.text.contains("• Một điểm") && !r.text.contains("**") : r.text;
        assert r.text.contains("    ◦ con") : "nested bullet: " + r.text;
        boolean boldMot = false;
        for (int[] b : r.bold) {
            if ("Một".equals(r.text.substring(b[0], b[1]))) {
                boldMot = true;
            }
        }
        assert boldMot : "**Một** becomes a bold span";
        assert r.marks.size() == 1 && r.marks.get(0)[2] == 135 : "clickable timestamp";
        assert "[02:15]".equals(r.text.substring(r.marks.get(0)[0], r.marks.get(0)[1]));
        assert VeloGeminiSheet.render(null).text.isEmpty();
        assert VeloGeminiSheet.render("**chưa đóng").text.contains("**chưa đóng") : "unbalanced marks stay text";
    }

    static void summaryHint() {
        SiteCardMenu.Hint off = SiteCardMenu.chooseHint("\"vi|900|0\"", true, false, "vi", null);
        assert off.kind == SiteCardMenu.HINT_READER : "without Gemini the reader is offered";
        SiteCardMenu.Hint on = SiteCardMenu.chooseHint("\"vi|900|0\"", true, false, "vi", null, true);
        assert on.kind == SiteCardMenu.HINT_SUMMARY && "Tóm tắt".equals(on.action);
        SiteCardMenu.Hint media = SiteCardMenu.chooseHint("\"vi|900|1\"", true, false, "vi", null, true);
        assert media.kind == SiteCardMenu.HINT_MEDIA : "playing media still wins";
        SiteCardMenu.Hint shortPage = SiteCardMenu.chooseHint("\"vi|50|0\"", true, false, "vi", null, true);
        assert shortPage.kind == SiteCardMenu.HINT_NONE;
    }

    static void speechPlan() {
        StringBuilder longPara = new StringBuilder();
        for (int i = 0; i < 60; i++) {
            longPara.append("Đây là câu thứ ").append(i).append(" của đoạn văn. ");
        }
        List<String> items = Arrays.asList("Tiêu đề", "", longPara.toString(), "Kết.");
        List<VeloSpeech.Chunk> plan = VeloSpeech.plan(items, 0, 280, 1400);
        assert "Tiêu đề".equals(plan.get(0).text) && plan.get(0).item == 0;
        for (VeloSpeech.Chunk c : plan) {
            assert c.item != 1 : "empty paragraphs skipped";
            assert c.text.length() <= 1400 + 50;
        }
        assert plan.get(plan.size() - 1).item == 3;
        List<VeloSpeech.Chunk> fast = VeloSpeech.plan(items, 2, VeloSpeech.GEMINI_SIZES);
        assert fast.get(0).text.length() <= VeloSpeech.GEMINI_SIZES[0] + 50 : "first chunk one short sentence";
        assert fast.get(1).text.length() <= VeloSpeech.GEMINI_SIZES[1] + 50 : "second chunk medium";
        assert fast.size() >= 3 && fast.get(2).text.length() > VeloSpeech.GEMINI_SIZES[1] : "then large chunks";
        assert VeloSpeech.GEMINI_SIZES[0] <= 180 && VeloSpeech.PREFETCH == 1 : "fast start, little prefetch (quota)";
        StringBuilder joined = new StringBuilder();
        for (VeloSpeech.Chunk c : fast) {
            joined.append(c.text).append(' ');
        }
        assert joined.toString().replaceAll("\\s+", "").equals(longPara.toString().replaceAll("\\s+", "")
                + "Kết.") : "no text lost or repeated when splitting";
        List<VeloSpeech.Chunk> fromLong = VeloSpeech.plan(items, 2, 280, 1400);
        assert fromLong.get(0).item == 2 && fromLong.get(0).text.length() <= 280 + 50
                : "first chunk short for a fast start";
        assert fromLong.size() >= 2 && fromLong.get(1).text.length() > 280 : "later chunks large (fewer requests)";
        assert VeloSpeech.mayPrefetch(3, 1, 2) && !VeloSpeech.mayPrefetch(4, 1, 2);

        assert Arrays.equals(new int[]{4, 2}, VeloSpeech.parseId("7:4:2", 7L));
        assert Arrays.equals(new int[]{4, 2}, VeloSpeech.parseId("7:4:2:end", 7L));
        assert VeloSpeech.parseId("6:4:2", 7L) == null : "an old session's callback is ignored";
        assert VeloSpeech.parseId("77:4:2", 7L) == null;
        assert VeloSpeech.parseId("7:x:2", 7L) == null && VeloSpeech.parseId(null, 7L) == null;
    }

    static void youtubeFix() throws Exception {
        String body = VeloYoutubeExtractor.buildVisionOsBody("dQw4w9WgXcQ");
        Object root = MiniJson.parse(body);
        assert root != null;
        assert "VISIONOS".equals(MiniJson.path(root, "context", "client", "clientName"));
        assert "dQw4w9WgXcQ".equals(MiniJson.path(root, "videoId"));
        assert VeloYoutubeExtractor.probeOffset("https://r1.googlevideo.com/videoplayback?itag=136&clen=13227940&x=1")
                == ((13227940L / 2L) & ~1023L) : "probe the middle: PO-token-less URLs fail after 1 MB";
        assert VeloYoutubeExtractor.probeOffset("https://r1.googlevideo.com/videoplayback?itag=18") == 0L;
        assert VeloYoutubeExtractor.queryLong("https://a/b?clen=5&dur=1", "dur") == 1L;
        assert VeloYoutubeExtractor.queryLong("https://a/b?xclen=5", "clen") == -1L;
        assert VeloYoutubeExtractor.explainPlayability("LOGIN_REQUIRED", "Hãy đăng nhập để xác nhận bạn không phải là robot")
                .contains("chống robot");
        assert VeloYoutubeExtractor.explainPlayability("LOGIN_REQUIRED", "Sign in to confirm your age").contains("đăng nhập");
        assert VeloYoutubeExtractor.explainPlayability("OK", "") == null;
        String yx = Velo113FeaturesTest.src("VeloYoutubeExtractor.java");
        String fetch = Velo113FeaturesTest.body(yx,
                yx.indexOf("static ExtractionResult fetchYoutubeStreamsSync(String videoId, Session session)"));
        int vis = fetch.indexOf("{visionBody,");
        assert vis >= 0 && vis < fetch.indexOf("withVisitor(vrBody") && vis < fetch.indexOf("buildAndroidBody(")
                : "VISIONOS (no PO token) is tried first";
        assert fetch.contains("\"page\"") && fetch.contains("botCheck")
                : "test2: on a bot check the request is repeated from inside the YouTube page";

        // test2: tab session (visitor id + anonymous cookies, never account cookies)
        String ck = VeloYoutubeExtractor.visitorCookies(
                "SID=secret; HSID=x; VISITOR_INFO1_LIVE=abc; YSC=y1; SAPISID=s; __Secure-YNID=n; PREF=hl=vi; LOGIN_INFO=z");
        assert ck.equals("VISITOR_INFO1_LIVE=abc; YSC=y1; __Secure-YNID=n; PREF=hl=vi") : ck;
        assert !ck.contains("SID=") : "account cookies never sent to app clients";
        assert VeloYoutubeExtractor.visitorCookies(null).isEmpty();
        String vd = "CgtSM203d09BdEJhcyjokv3YBjIKCgJWThIEGgAgXQ%3D%3D";
        assert VeloYoutubeExtractor.looksLikeVisitorData(vd);
        assert !VeloYoutubeExtractor.looksLikeVisitorData("abc\"}");
        Object withVd = MiniJson.parse(VeloYoutubeExtractor.withVisitor(VeloYoutubeExtractor.buildVisionOsBody("dQw4w9WgXcQ"), vd));
        assert vd.equals(MiniJson.path(withVd, "context", "client", "visitorData"));
        assert VeloYoutubeExtractor.withVisitor("{\"hl\":\"vi\"}", "bad\"").equals("{\"hl\":\"vi\"}") : "unsafe value ignored";
        assert "abc".equals(VeloYoutubeExtractor.decodeJsValue("\"abc\""));
        assert VeloYoutubeExtractor.decodeJsValue("null") == null && "1".equals(VeloYoutubeExtractor.decodeJsValue("1"));
        String js = VeloYoutubeExtractor.pageFetchScript("__k", VeloYoutubeExtractor.buildVisionOsBody("dQw4w9WgXcQ"), "101", "1.02");
        assert js.contains("youtube\\.com$") && js.contains("/youtubei/v1/player") && js.contains("credentials:'omit'")
                && js.contains("X-Goog-Visitor-Id") : "unauthed client page fetch never leaks account cookies without SAPISIDHASH";
        Object iosP = MiniJson.parse(VeloYoutubeExtractor.buildIosProducerBody("dQw4w9WgXcQ"));
        assert "IOS_PRODUCER".equals(MiniJson.path(iosP, "context", "client", "clientName"));
        String shortsJson = "{\"playabilityStatus\":{\"status\":\"OK\"},\"videoDetails\":{\"videoId\":\"s1234567890\",\"title\":\"Short\"},"
                + "\"streamingData\":{\"adaptiveFormats\":["
                + "{\"itag\":137,\"url\":\"https://v/1080\",\"mimeType\":\"video/mp4; codecs=\\\"avc1.640028\\\"\",\"width\":1080,\"height\":1920,\"contentLength\":\"5000\"},"
                + "{\"itag\":140,\"url\":\"https://a/140\",\"mimeType\":\"audio/mp4; codecs=\\\"mp4a.40.2\\\"\",\"bitrate\":128000,\"contentLength\":\"1000\"}"
                + "]}}";
        VeloYoutubeExtractor.ExtractionResult sr = VeloYoutubeExtractor.parsePlayerResponseJson(shortsJson, "ua");
        assert sr != null && sr.options.size() == 2 && sr.options.get(0).height == 1080
                : "vertical 1080x1920 Shorts kept as 1080p";
        assert VeloYoutubeExtractor.looksLikeHlsPlaylist("#EXTM3U\n#EXT-X-VERSION:3\n".getBytes(StandardCharsets.UTF_8));
        assert !VeloYoutubeExtractor.looksLikeHlsPlaylist(new byte[]{0, 0, 0, 24, 'f', 't', 'y', 'p'});
        assert VeloYoutubeExtractor.isBotCheck(VeloYoutubeExtractor.explainPlayability("LOGIN_REQUIRED", "not a bot"));
        assert VeloYoutubeExtractor.directFailureText("HTTP 403 during video stream start").contains("403");
        assert VeloYoutubeExtractor.directFailureText("HTTP 404").contains("hết hạn");
        assert VeloYoutubeExtractor.directFailureText(null).length() > 0;
    }

    static void hlsFixes() {
        String master = "#EXTM3U\n"
                + "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aud\",NAME=\"en\",DEFAULT=NO,URI=\"a/en.m3u8\"\n"
                + "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aud\",NAME=\"vi\",DEFAULT=YES,URI=\"a/vi.m3u8\"\n"
                + "#EXT-X-STREAM-INF:BANDWIDTH=800000,AUDIO=\"aud\"\n"
                + "v/360.m3u8\n"
                + "#EXT-X-STREAM-INF:BANDWIDTH=2800000,AUDIO=\"aud\"\n"
                + "v/1080.m3u8\n";
        String[] pick = VeloHlsDownloader.selectBestVariantWithAudio("https://cdn.x/m/master.m3u8", master);
        assert pick != null && "https://cdn.x/m/v/1080.m3u8".equals(pick[0]);
        assert "https://cdn.x/m/a/vi.m3u8".equals(pick[1]) : "separate audio rendition (default) is downloaded too";
        String muxed = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1\nlow.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=2\nhi.m3u8\n";
        String[] plain = VeloHlsDownloader.selectBestVariantWithAudio("https://cdn.x/m/master.m3u8", muxed);
        assert plain != null && plain[1] == null && plain[0].endsWith("/hi.m3u8");
        assert VeloHlsDownloader.selectBestVariantWithAudio("https://cdn.x/i.m3u8",
                "#EXTM3U\n#EXTINF:4,\ns1.ts\n") == null : "a media playlist has no variants";

        String br = "#EXTM3U\n#EXT-X-MAP:URI=\"main.mp4\",BYTERANGE=\"700@0\"\n"
                + "#EXTINF:4,\n#EXT-X-BYTERANGE:1000@700\nmain.mp4\n"
                + "#EXTINF:4,\n#EXT-X-BYTERANGE:500\nmain.mp4\n"
                + "#EXTINF:4,\nother.ts\n#EXT-X-ENDLIST\n";
        VeloHlsDownloader.ParsedMediaPlaylist p = VeloHlsDownloader.parseMediaPlaylist("https://c.x/v/i.m3u8", br);
        assert p != null && p.segments.size() == 3;
        assert p.initMapRange != null && p.initMapRange[0] == 0L && p.initMapRange[1] == 700L;
        assert p.segments.get(0).rangeStart == 700L && p.segments.get(0).rangeLength == 1000L;
        assert p.segments.get(1).rangeStart == 1700L && p.segments.get(1).rangeLength == 500L
                : "a BYTERANGE without @ continues after the previous one";
        assert p.segments.get(2).rangeStart == -1L : "whole file";
        assert VeloHlsDownloader.parseMediaPlaylist("https://c.x/i.m3u8",
                "#EXTM3U\n#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"k\"\n#EXTINF:4,\ns.ts\n") == null : "DRM refused";

        byte[] ts = new byte[188 * 4];
        for (int i = 0; i < 4; i++) {
            ts[i * 188] = 0x47;
        }
        assert VeloHlsDownloader.tsSyncOffset(ts) == 0;
        byte[] png = {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10, 0, 0, 0, 13, 'I', 'H', 'D', 'R'};
        byte[] disguised = new byte[png.length + 100 + ts.length];
        System.arraycopy(png, 0, disguised, 0, png.length);
        System.arraycopy(ts, 0, disguised, png.length + 100, ts.length);
        assert VeloHlsDownloader.tsSyncOffset(disguised) == png.length + 100 : "fake image header found";
        byte[] clean = VeloHlsDownloader.stripTsDisguise(disguised);
        assert clean.length == ts.length && clean[0] == 0x47 && clean[188] == 0x47;
        byte[] noise = new byte[2000];
        assert VeloHlsDownloader.stripTsDisguise(noise) == noise : "non-TS data is left alone";
        assert "phim".equals(VeloHlsDownloader.stripExtension("phim.ts"));
        assert "a.b.c".equals(VeloHlsDownloader.stripExtension("a.b.c.mp4"));

        VeloHlsDownloader.TimeFolder tf = new VeloHlsDownloader.TimeFolder(10_000_000L);
        assert tf.take(10_000_000L) == 0L;
        assert tf.take(14_000_000L) == 4_000_000L;
        long after = tf.take(1_000_000L);
        assert after > 4_000_000L : "a discontinuity jumping back continues forward: " + after;
        assert tf.take(1_040_000L) > after : "and the next samples follow";
    }

    static void candidatePicker() {
        assert VeloVideoSniffer.isDashManifest("https://x.vn/v/manifest.mpd?t=1");
        assert VeloVideoSniffer.isDashManifest("https://x.vn/v/a.MPD");
        assert !VeloVideoSniffer.isDashManifest("https://x.vn/v/a.mp4");
        List<String> urls = Arrays.asList("https://ads.x/ad.mp4", "https://cdn.x/film/index.m3u8",
                "https://cdn.x/manifest.mpd", "https://ads.x/ad.mp4", "blob:https://x/1");
        List<Integer> prios = Arrays.asList(4, 3, 3, 4, 3);
        List<String> ordered = VeloVideoSniffer.orderCandidates(urls, prios, "https://cdn.x/film/index.m3u8");
        assert ordered.size() == 2 : "duplicates, DASH and blob: removed: " + ordered;
        assert ordered.get(0).endsWith("index.m3u8") : "the stream the player is using comes first";
        List<String> none = VeloVideoSniffer.orderCandidates(new ArrayList<String>(), null, "https://cdn.x/m.mpd");
        assert none.isEmpty();
        String label = VeloVideoSniffer.candidateLabel("https://cdn.x/film/index.m3u8?tok=1", true);
        assert label.startsWith("HLS") && label.contains("index.m3u8") && label.contains("cdn.x") : label;
        assert VeloVideoSniffer.candidateLabel("https://a.b/c/clip.mp4", false).startsWith("MP4");
    }

    static void languages() throws Exception {
        assert "vi".equals(VeloLang.detectLang("Hôm nay trời đẹp quá, chúng ta đi chơi nhé.", "en"));
        assert "en".equals(VeloLang.detectLang("The quick brown fox jumps over the lazy dog.", "vi"))
                : "English quote on a Vietnamese page";
        assert "ja".equals(VeloLang.detectLang("東京は日本の首都です。とても大きい都市です。", ""));
        assert "zh".equals(VeloLang.detectLang("北京是中国的首都，也是一座历史悠久的城市。", ""));
        assert "zh-TW".equalsIgnoreCase(VeloLang.detectLang("台北是台灣最大的城市。", "zh-TW"));
        assert "ko".equals(VeloLang.detectLang("서울은 대한민국의 수도입니다.", ""));
        assert "th".equals(VeloLang.detectLang("กรุงเทพมหานครเป็นเมืองหลวงของประเทศไทย", ""));
        assert "ru".equals(VeloLang.detectLang("Москва — столица России.", ""));
        assert "uk".equals(VeloLang.detectLang("Київ — столиця України.", "uk"));
        assert "ar".equals(VeloLang.detectLang("القاهرة هي عاصمة مصر", ""));
        assert "fr".equals(VeloLang.detectLang("Paris est la capitale de la France.", "fr-FR"));
        assert "fr".equals(VeloLang.detectLang("Bonjour, Paris est une très belle ville en France avec les musées.", "vi"))
                : "French detected even on a Vietnamese page / Gemini answer";
        assert "de".equals(VeloLang.detectLang("Berlin ist die Hauptstadt von Deutschland und eine schöne große Stadt.", "vi"))
                : "German detected without pageLang hint";
        assert "es".equals(VeloLang.detectLang("Madrid es la capital de España, una ciudad muy bonita para todos.", "vi"))
                : "Spanish detected without pageLang hint";
        assert "pt".equals(VeloLang.detectLang("Lisboa não é apenas uma cidade, são muitas histórias de Portugal.", ""))
                : "Portuguese detected without pageLang hint";
        assert "it".equals(VeloLang.detectLang("Roma è la capitale d'Italia, una città bellissima nella storia.", ""))
                : "Italian detected without pageLang hint";
        assert "id".equals(VeloLang.detectLang("Jakarta adalah ibu kota yang besar dan indah untuk semua orang ini.", ""))
                : "Indonesian detected without pageLang hint";
        assert "es".equals(VeloLang.detectLang("Madrid es la capital de España.", "es"));
        assert "vi-VN".equals(VeloLang.bcp47For("vi")) && "ja-JP".equals(VeloLang.bcp47For("ja"))
                && "cmn-CN".equals(VeloLang.bcp47For("zh")) && "cmn-TW".equals(VeloLang.bcp47For("zh-TW"))
                && "fr-FR".equals(VeloLang.bcp47For("fr"));
        assert "zh-CN".equals(VeloLang.googleTtsLang("zh")) && "zh-TW".equals(VeloLang.googleTtsLang("zh-TW"))
                && "vi".equals(VeloLang.googleTtsLang("vi-VN")) && "iw".equals(VeloLang.googleTtsLang("he"));
        assert "vi".equals(VeloLang.detectLang("2024", "")) : "no letters: page language";
        assert "vi".equals(VeloLang.detectLang("Đà Nẵng", "en")) : "a short Vietnamese name is Vietnamese";

        assert java.util.Locale.JAPANESE.getLanguage().equals(VeloLang.localeFor("ja").getLanguage());
        assert java.util.Locale.US.equals(VeloLang.localeFor("en"));
        assert "TW".equals(VeloLang.localeFor("zh-TW").getCountry());

        List<VeloSpeech.Chunk> mixed = VeloSpeech.plan(Arrays.asList("Xin chào các bạn, hôm nay là thứ hai.",
                "東京は日本の首都です。", "Hello and welcome to the show."), 0, 160, 600, 1400);
        VeloSpeech.assignLanguages(mixed, "vi");
        assert "vi".equals(mixed.get(0).lang) && "ja".equals(mixed.get(1).lang) && "en".equals(mixed.get(2).lang)
                : "each paragraph read by the voice of its language";

        List<VeloSpeech.Chunk> viPage = VeloSpeech.plan(Arrays.asList("Hà Nội hôm nay mưa nhẹ, nhiệt độ giảm sâu.",
                "Người dân nên mặc ấm khi ra đường vào buổi sáng sớm.", "Source: Reuters"), 0, 160, 600, 1400);
        VeloSpeech.assignLanguages(viPage, "vi");

        List<VeloSpeech.Chunk> enPage = VeloSpeech.plan(Arrays.asList("The quick brown fox jumps over the lazy dog.",
                "Another English paragraph for the test page."), 0, 160, 600, 1400);
        VeloSpeech.assignLanguages(enPage, "en");
        assert "en".equals(enPage.get(0).lang) && "vi".equals(viPage.get(0).lang);
        String sp = Velo113FeaturesTest.src("VeloSpeech.java");
        assert sp.contains("prepareNext(") && sp.contains("setSystemLanguage(segs.get(k)[0])")
                : "gapless next chunk, per-chunk system language";
    }

    static void pageReader() throws Exception {
        VeloReader.Article a = new VeloReader.Article();
        a.title = "Tiêu  đề";
        a.lead = "Mở đầu.";
        List<String> p = VeloPageReader.paragraphs(a);
        assert p.size() == 2 && "Tiêu đề".equals(p.get(0)) : p;
        assert VeloPageReader.paragraphs((VeloReader.Article) null).isEmpty();
        List<String> lines = VeloPageReader.paragraphs("Trang chủ\nTin tức\nThể thao\n\n"
                + "Đây là một đoạn văn bản dài hơn bốn mươi ký tự để được đọc riêng.\nKết", 60000);
        assert lines.size() == 2 && lines.get(1).endsWith("riêng. Kết") : lines;
        assert lines.get(0).equals("Trang chủ. Tin tức. Thể thao") : "menu words joined: " + lines.get(0);
        StringBuilder big = new StringBuilder();
        for (int i = 0; i < 5000; i++) {
            big.append("Dòng số ").append(i).append(" là một dòng khá dài để không bị ghép lại.\n");
        }
        int total = 0;
        for (String s : VeloPageReader.paragraphs(big.toString(), 2000)) {
            total += s.length();
        }
        assert total <= 2100 : "capped: " + total;
        assert "https://a.vn/x".equals(VeloPageReader.pageKey("https://a.vn/x#muc-2"));
        assert "1×".equals(VeloPageReader.rateLabel(1f)) && "1,25×".equals(VeloPageReader.rateLabel(1.25f))
                && "0,8×".equals(VeloPageReader.rateLabel(0.8f));
        String grid = Velo113FeaturesTest.src("SiteCardMenu.java");
        assert grid.contains("\"Đọc to trang\"") && grid.contains("OverflowMenu.ACTION_READ_ALOUD");
        String browser = Velo113FeaturesTest.src("VeloBrowserActivity.java");
        assert browser.contains("case OverflowMenu.ACTION_READ_ALOUD") && browser.contains("pageReader.release()");
        String body = Velo113FeaturesTest.body(browser, browser.indexOf("private void readPageAloud()"));
        assert body.contains("isSensitive(url)") && body.contains("isIncognitoMode()")
                : "incognito and banking pages: phone voice only";
        String pr = Velo113FeaturesTest.src("VeloPageReader.java");
        assert pr.contains("neuralAllowed = !incognito && !sensitive");
    }

    static void geminiVoice() throws Exception {
        String list = "{\"models\":[{\"name\":\"models/gemini-3.8-flash\"},"
                + "{\"name\":\"models/gemini-2.5-pro-preview-tts\"},{\"name\":\"models/gemini-3.8-flash-tts\"},"
                + "{\"name\":\"models/gemini-3.8-flash-lite-tts\"},{\"name\":\"models/gemini-9-flash-tts\"}]}";
        List<String> m = VeloGeminiTts.parseTtsModels(list);
        assert m.equals(Arrays.asList("gemini-3.8-flash-lite-tts", "gemini-3.8-flash-tts", "gemini-9-flash-tts",
                "gemini-2.5-pro-preview-tts")) : "fast TTS first, text models out, pro last: " + m;
        assert VeloGeminiTts.chain(m, "gemini-3.8-flash-tts").get(0).equals("gemini-3.8-flash-tts");
        assert VeloGeminiTts.chain(m, null).size() == 4;
        assert VeloGeminiTts.chain(new ArrayList<String>(), null).get(0).equals(VeloGeminiTts.PREFERRED[0]);

        Object g = MiniJson.parse(VeloGeminiTts.generateBody("Xin chào \"bạn\"", "Kore"));
        assert "AUDIO".equals(MiniJson.path(g, "generationConfig", "responseModalities", 0));
        assert "Kore".equals(MiniJson.path(g, "generationConfig", "speechConfig", "voiceConfig", "prebuiltVoiceConfig", "voiceName"));
        assert "Xin chào \"bạn\"".equals(MiniJson.path(g, "contents", 0, "parts", 0, "text"));

        // Northern Vietnamese (Hanoi) accent & multi-language native pronunciation steering
        String viStyle = VeloGeminiTts.styleFor("vi");
        assert viStyle.contains("Northern Vietnamese") && viStyle.contains("Hanoi") : viStyle;
        String jaStyle = VeloGeminiTts.styleFor("ja");
        assert jaStyle.contains("Japanese") && !jaStyle.contains("Hanoi") : jaStyle;
        assert "vi-VN".equals(VeloGeminiTts.speechLangCode("Hà Nội mùa thu rất đẹp.", "vi"));
        assert VeloGeminiTts.speechLangCode("Nhấn nút Sign in with Google để đăng nhập.", "vi") == null
                : "mixed vi+en omits fixed languageCode so Gemini code-switches seamlessly";
        assert "ja-JP".equals(VeloGeminiTts.speechLangCode("東京は日本の首都です。", "ja"));

        Object g38 = MiniJson.parse(VeloGeminiTts.generateBody("Xin chào Hà Nội", "Kore", viStyle, "vi-VN", false));
        assert "Xin chào Hà Nội".equals(MiniJson.path(g38, "contents", 0, "parts", 0, "text"))
                : "Gemini 3.8 keeps text strictly verbatim (never reads instructions aloud)";
        assert viStyle.equals(MiniJson.path(g38, "contents", 0, "parts", 0, "speechMetadata", "style"));
        assert "vi-VN".equals(MiniJson.path(g38, "generationConfig", "speechConfig", "languageCode"));

        Object g25 = MiniJson.parse(VeloGeminiTts.generateBody("Xin chào Hà Nội", "Kore", viStyle, "vi-VN", true));
        String g25Text = MiniJson.str(MiniJson.path(g25, "contents", 0, "parts", 0, "text"));
        assert g25Text.contains("#### TRANSCRIPT\nXin chào Hà Nội") && g25Text.contains("Hanoi")
                && MiniJson.path(g25, "contents", 0, "parts", 0, "speechMetadata") == null;

        Object it = MiniJson.parse(VeloGeminiTts.interactionsBody("gemini-3.8-flash-tts", "Hi", "Charon",
                VeloGeminiTts.styleFor("en")));
        assert "Charon".equals(MiniJson.path(it, "generation_config", "speech_config", 0, "voice"));
        assert "Hi".equals(MiniJson.path(it, "input", 0, "content", 0, "text"));
        assert "speech_metadata".equals(MiniJson.path(it, "input", 0, "content", 0, "annotations", 0, "type"));
        assert "audio".equals(MiniJson.path(it, "response_format", "type"));

        String b64 = "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8gISIjJCUmJygpKissLS4vMDEyMzQ1Njc4OTo7PD0+Pw==";
        String gen = "{\"candidates\":[{\"content\":{\"parts\":[{\"inlineData\":{\"mimeType\":"
                + "\"audio/L16;codec=pcm;rate=24000\",\"data\":\"" + b64 + "\"}}]}}]}";
        List<String[]> a1 = VeloGeminiTts.findAudio(MiniJson.parse(gen));
        assert a1.size() == 1 && a1.get(0)[0].startsWith("audio/L16") && a1.get(0)[1].equals(b64);
        String inter = "{\"steps\":[{\"content\":[{\"type\":\"audio\",\"mime_type\":\"audio/wav\",\"data\":\""
                + b64 + "\"}]}]}";
        List<String[]> a2 = VeloGeminiTts.findAudio(MiniJson.parse(inter));
        assert a2.size() == 1 && "audio/wav".equals(a2.get(0)[0]) : "interactions answer shape";
        assert VeloGeminiTts.findAudio(MiniJson.parse("{\"data\":\"short\"}")).isEmpty();
        assert VeloGeminiTts.sampleRate("audio/L16;codec=pcm;rate=16000") == 16000;
        assert VeloGeminiTts.sampleRate("audio/wav") == 24000 && VeloGeminiTts.sampleRate(null) == 24000;

        byte[] pcm = new byte[480];
        for (int i = 0; i < pcm.length; i++) {
            pcm[i] = (byte) i;
        }
        byte[] w = VeloGeminiTts.wav(pcm, 24000);
        assert VeloGeminiTts.isWav(w) && w.length == 44 + 480;
        assert (w[24] & 0xFF) == (24000 & 0xFF) && (w[25] & 0xFF) == ((24000 >> 8) & 0xFF) : "sample rate field";
        assert (w[34] & 0xFF) == 16 && (w[22] & 0xFF) == 1 : "16-bit mono";
        assert Arrays.equals(pcm, VeloGeminiTts.pcmOfWav(w)) : "round trip";
        assert VeloGeminiTts.retryDelaySeconds("{\"error\":{\"code\":429,\"details\":[{\"retryDelay\": \"23s\"}]}}") == 23;
        assert VeloGeminiTts.retryDelaySeconds("{}") == -1;

        StringBuilder para = new StringBuilder();
        for (int i = 0; i < 200; i++) {
            para.append("Câu văn số ").append(i).append(" trong bài. ");
        }
        List<VeloSpeech.Chunk> gp = VeloSpeech.plan(Arrays.asList(para.toString()), 0, VeloSpeech.GEMINI_SIZES);
        assert gp.get(0).text.length() <= 160 + 40 && gp.get(1).text.length() <= 600 + 40
                && gp.get(2).text.length() <= 1500 + 40 : "Gemini: short start, then large pieces";
        assert gp.get(3).text.length() > 1500 : "few requests for long pages (free tier per-minute limit)";
        StringBuilder all = new StringBuilder();
        for (VeloSpeech.Chunk c : gp) {
            all.append(c.text);
        }
        assert all.toString().replaceAll("\\s+", "").equals(para.toString().replaceAll("\\s+", "")) : "nothing lost";

        String sp = Velo113FeaturesTest.src("VeloSpeech.java");
        assert sp.contains("VeloGeminiTts.available(app)") && sp.contains("setPlaybackParams")
                : "Gemini used whenever a key is connected; speed applied by the player";
        assert sp.contains("Hết lượt đọc Gemini") : "quota is explained, then the phone's voice continues";
    }

    static void googleFreeTts() throws Exception {
        // Long sentence + mixed vi/en splits into <= 180-char language-tagged pieces for unlimited free Google TTS
        StringBuilder longVi = new StringBuilder();
        for (int i = 0; i < 18; i++) {
            longVi.append("Hà Nội hôm nay trời thu mát mẻ dễ chịu lắm. ");
        }
        List<String[]> pcs = VeloGoogleTts.pieces(longVi.toString(), "vi");
        assert pcs.size() >= 3 : pcs.size();
        for (String[] p : pcs) {
            assert "vi".equals(p[0]) && p[1].length() <= VeloGoogleTts.MAX_CHARS : p[1].length();
        }
        List<String[]> mixed = VeloGoogleTts.pieces("Nhấn nút Sign in with Google để tiếp tục.", "vi");
        assert mixed.size() == 3 && "vi".equals(mixed.get(0)[0]) && "en".equals(mixed.get(1)[0])
                && "vi".equals(mixed.get(2)[0]);

        byte[] id3 = {'I', 'D', '3', 3, 0, 0, 0, 0, 0, 4, 1, 2, 3, 4, (byte) 0xFF, (byte) 0xF3, 0x11, 0x22};
        byte[] stripped = VeloGoogleTts.stripId3(id3);
        assert stripped.length == 4 && (stripped[0] & 0xFF) == 0xFF && (stripped[1] & 0xFF) == 0xF3;

        // End-to-end localhost HTTP synthesis test (verifies multi-piece MP3 join & failover)
        final java.net.ServerSocket ss = new java.net.ServerSocket(0);
        final List<String> seenPaths = java.util.Collections.synchronizedList(new ArrayList<String>());
        Thread srv = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    for (int k = 0; k < 3; k++) {
                        java.net.Socket s = ss.accept();
                        java.io.BufferedReader br = new java.io.BufferedReader(
                                new java.io.InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
                        String reqLine = br.readLine();
                        seenPaths.add(reqLine == null ? "" : reqLine);
                        while (true) {
                            String h = br.readLine();
                            if (h == null || h.isEmpty()) break;
                        }
                        byte[] mp3 = new byte[]{(byte) 0xFF, (byte) 0xF3, (byte) 0x84, (byte) (0xC0 + k)};
                        String hdr = "HTTP/1.1 200 OK\r\nContent-Type: audio/mpeg\r\nContent-Length: "
                                + mp3.length + "\r\nConnection: close\r\n\r\n";
                        s.getOutputStream().write(hdr.getBytes(StandardCharsets.UTF_8));
                        s.getOutputStream().write(mp3);
                        s.getOutputStream().flush();
                        s.close();
                    }
                } catch (java.io.IOException ignoredInTest) {
                }
            }
        });
        srv.setDaemon(true);
        srv.start();
        try {
            String base = "http://127.0.0.1:" + ss.getLocalPort() + "/translate_tts?ie=UTF-8&client=gtx&tl=";
            byte[] joined = VeloGoogleTts.synthesizeFromEndpoints(
                    "Nhấn nút Sign in with Google để đăng nhập.", "vi", new String[]{base}, null);
            assert joined.length == 12 : "3 pieces * 4 MP3 bytes = 12: " + joined.length;
            assert seenPaths.size() == 3 && seenPaths.get(0).contains("tl=vi")
                    && seenPaths.get(1).contains("tl=en") && seenPaths.get(2).contains("tl=vi") : seenPaths;
        } finally {
            ss.close();
        }
    }

    static void googleProsodyAndPauses() throws Exception {
        // 1. VeloReader.speechChunks never cuts at abbreviations/decimals, and prefers clause commas over mid-phrase
        String abbrevClause = "Theo PGS.TS. Nguyễn Văn Minh tại TP.HCM, mức đầu tư 1.500.000 đồng cho mỗi hộ dân "
                + "sẽ được triển khai đồng bộ tại nhiều quận trung tâm, đồng thời mở rộng sang các huyện ngoại thành.";
        List<String> sc = VeloReader.speechChunks(abbrevClause, 145);
        assert sc.size() == 2 : sc;
        assert sc.get(0).endsWith("trung tâm,") : "cuts at comma clause instead of PGS.TS. or mid-word: " + sc.get(0);

        // 2. Prosody text normalization for natural spoken Vietnamese & headings
        String normHeading = VeloGoogleTts.normalizeForSpeech("•  Chính sách mới tại TP.HCM", "vi", true);
        assert "Chính sách mới tại Thành phố Hồ Chí Minh.".equals(normHeading) : normHeading;
        String normSent = VeloGoogleTts.normalizeForSpeech(
                "PGS.TS. Trần Bình - giảng viên ĐH Quốc gia - cho biết UBND vừa phê duyệt giai đoạn 2026 - 2030",
                "vi", true);
        assert normSent.contains("Phó giáo sư, Tiến sĩ Trần Bình, giảng viên Đại học Quốc gia,") : normSent;
        assert normSent.contains("Ủy ban nhân dân") && normSent.contains("2026 đến 2030.") : normSent;

        // 3. Neural phrasing keeps 1-3 word brands in one smooth Vietnamese breath, splits >=4-word English phrases
        List<VeloGoogleTts.Piece> brands = VeloGoogleTts.planPieces(
                "Người dùng iPhone 16 Pro và Google Maps tại Hà Nội rất hài lòng.", "vi", true);
        assert brands.size() == 1 && "vi".equals(brands.get(0).tl) : "short brands keep single neural speaker";
        List<VeloGoogleTts.Piece> codeSw = VeloGoogleTts.planPieces(
                "Nhấn nút Sign in with Google để tiếp tục.", "vi", false);
        assert codeSw.size() == 3 && "en".equals(codeSw.get(1).tl);
        assert codeSw.get(0).pauseAfterMs < VeloGoogleTts.PAUSE_CLAUSE_MS
                && VeloGoogleTts.PAUSE_CLAUSE_MS < VeloGoogleTts.PAUSE_SENTENCE_MS
                && VeloGoogleTts.PAUSE_SENTENCE_MS < VeloGoogleTts.PAUSE_PARAGRAPH_MS : "natural pause hierarchy";

        // 4. Bit-reservoir-safe 24 kHz 64 kbps mono MP3 silence trimming & pause sculpting
        // Build 5 silent dither frames (gg=124) + 20 speech frames (gg=162) + 35 silent tail frames (gg=124)
        int totalIn = 60;
        byte[] rawMp3 = new byte[totalIn * 192];
        for (int f = 0; f < totalIn; f++) {
            int off = f * 192;
            rawMp3[off] = (byte) 0xFF;
            rawMp3[off + 1] = (byte) 0xF3;
            rawMp3[off + 2] = (byte) 0x84;
            rawMp3[off + 3] = (byte) 0xC4;
            int gg = (f >= 5 && f < 25) ? 162 : 124;
            rawMp3[off + 7] = (byte) ((gg >>> 6) & 0x03);
            rawMp3[off + 8] = (byte) ((gg & 0x3F) << 2);
        }
        byte[] sculpted = VeloGoogleTts.trimAndPadMp3(rawMp3, 96); // 96 ms = 4 frames of 24 ms
        // Kept: 2 lead guard + 20 speech + 2 tail decay + 4 silence = 28 frames
        assert sculpted.length == 28 * 192 : "expected 28 frames (5376 B), got " + (sculpted.length / 192);

        // 5. 16-bit mono WAV silence trimming & pause padding (for Speech Services by Google synthesizeToFile)
        int sr = 24000;
        byte[] pcm = new byte[sr * 2]; // 1.0 s total: speech only in 0.10..0.30 s, 0.70 s dead tail
        for (int s = 2400; s < 7200; s++) {
            short val = 4000;
            pcm[s * 2] = (byte) (val & 0xFF);
            pcm[s * 2 + 1] = (byte) ((val >>> 8) & 0xFF);
        }
        byte[] inWav = VeloGeminiTts.wav(pcm, sr);
        byte[] outWav = VeloGoogleTts.trimAndPadWav(inWav, 200);
        assert VeloGeminiTts.isWav(outWav) && outWav.length < inWav.length - 12000
                && outWav.length > 44 + (4800 + 4800) * 2 : "dead 700ms WAV tail trimmed to 200ms: " + outWav.length;

        // 6. Speech Services by Google (-network WaveNet/Neural2) ranking & Android 11+ <queries> visibility
        assert VeloSpeech.networkVoiceScore("VN", "VN", 400, 200, "vi-vn-x-vic-network", true, false, false)
                > VeloSpeech.networkVoiceScore("VN", "VN", 400, 200, "vi-vn-x-gft-network", true, false, false)
                : "modern Neural2/WaveNet vic beats legacy Translate gft";
        assert VeloSpeech.networkVoiceScore("VN", "VN", 400, 200, "vi-vn-x-vid-network", true, false, true)
                > VeloSpeech.networkVoiceScore("VN", "VN", 400, 200, "vi-vn-x-vic-network", true, false, true)
                : "male preference picks vid-network";
        assert VeloSpeech.networkVoiceScore("VN", "VN", 500, 100, "vi-vn-x-vic-local", false, false, false) < 0
                : "local embedded voices rejected by network picker";
        String manifest = new String(java.nio.file.Files.readAllBytes(
                java.nio.file.Paths.get("app/AndroidManifest.xml")), StandardCharsets.UTF_8);
        assert manifest.contains("com.google.android.tts") && manifest.contains("android.intent.action.TTS_SERVICE")
                : "Android 11+ package visibility required to bind Speech Services by Google";
    }

    static void offlineVoice() throws Exception {
        List<String[]> seg = VeloLang.segments("Hôm nay tôi xem phim The Lord of the Rings rất hay.", "vi");
        assert seg.size() == 3 : segText(seg);
        assert "vi".equals(seg.get(0)[0]) && seg.get(0)[1].endsWith("xem phim") : segText(seg);
        assert "en".equals(seg.get(1)[0]) && "The Lord of the Rings".equals(seg.get(1)[1]) : segText(seg);
        assert "vi".equals(seg.get(2)[0]) && seg.get(2)[1].startsWith("rất hay") : segText(seg);
        List<String[]> ml = VeloLang.segments("Khóa học Machine learning cơ bản cho người mới.", "vi");
        assert ml.size() == 3 && "Machine learning".equals(ml.get(1)[1]) && "en".equals(ml.get(1)[0]) : segText(ml);
        assert VeloLang.segments("Cập nhật iOS 18 cho iPhone ngay hôm nay.", "vi").size() == 1
                : "one brand word alone stays in the Vietnamese voice (no choppy switch)";
        assert VeloLang.segments("Anh ta la con trai cua ba", "vi").size() == 1 : "unaccented Vietnamese stays Vietnamese";
        assert VeloLang.segments("Nói rằng: you are the best, rồi đi.", "vi").size() == 3;
        assert "[vi:Nhấn nút][en:Sign in with Google][vi:để đăng nhập.]".equals(
                segText(VeloLang.segments("Nhấn nút Sign in with Google để đăng nhập.", "vi")));
        assert "[vi:Anh ấy nói:][en:I love you so much.]".equals(
                segText(VeloLang.segments("Anh ấy nói: I love you so much.", "vi")));
        assert "[vi:Apple vừa ra mắt][en:iPhone 17 Pro Max][vi:với chip A19 Bionic.]".equals(
                segText(VeloLang.segments("Apple vừa ra mắt iPhone 17 Pro Max với chip A19 Bionic.", "vi")));
        List<String[]> en = VeloLang.segments("This whole sentence is English.", "en");
        assert en.size() == 1 && "en".equals(en.get(0)[0]);
        assert VeloLang.segments("  ", "vi").isEmpty();
        StringBuilder all = new StringBuilder();
        for (String[] x : seg) {
            all.append(x[1]).append(' ');
        }
        assert all.toString().trim().equals("Hôm nay tôi xem phim The Lord of the Rings rất hay.") : "nothing lost";

        for (String w : new String[]{"the", "rings", "learning", "world", "free", "big", "news", "fox", "street", "book"}) {
            assert VeloLang.isEnglishWord(w) : w;
        }
        for (String w : new String[]{"anh", "con", "tin", "cho", "trong", "nghe", "khi", "theo", "nhanh", "quan", "la", "ba"}) {
            assert !VeloLang.isEnglishWord(w) : w;
        }
        assert "vi".equals(VeloLang.localeFor("vi").getLanguage()) && "VN".equals(VeloLang.localeFor("vi").getCountry());
        assert java.util.Locale.US.equals(VeloLang.localeFor("en"));

        assert VeloSpeech.voiceScore("VN", "VN", 400, 200, "vi-vn-x-gft-local")
                > VeloSpeech.voiceScore("", "VN", 500, 100, "vi-vn-x-gft-local") : "country first";
        assert VeloSpeech.voiceScore("US", "US", 400, 200, "a") > VeloSpeech.voiceScore("US", "US", 300, 200, "b");
        assert VeloSpeech.voiceScore("US", "US", 400, 200, "en-US-language") < VeloSpeech.voiceScore("US", "US", 400, 200, "x");

        StringBuilder para = new StringBuilder();
        for (int i = 0; i < 80; i++) {
            para.append("Câu văn số ").append(i).append(". ");
        }
        List<VeloSpeech.Chunk> g = VeloSpeech.plan(Arrays.asList(para.toString(), "Kết thúc."), 0, VeloSpeech.GEMINI_SIZES);
        List<VeloSpeech.Chunk> r = VeloSpeech.resplit(g, 1, VeloSpeech.SYSTEM_CHUNK_CHARS, "vi");
        StringBuilder a1 = new StringBuilder();
        for (int i = 1; i < g.size(); i++) {
            a1.append(g.get(i).text);
        }
        StringBuilder a2 = new StringBuilder();
        for (VeloSpeech.Chunk c : r) {
            assert c.text.length() <= VeloSpeech.SYSTEM_CHUNK_CHARS + 50;
            a2.append(c.text);
        }
        assert a1.toString().replaceAll("\\s+", "").equals(a2.toString().replaceAll("\\s+", "")) : "fallback keeps the rest";
        assert r.get(r.size() - 1).item == 1 && "vi".equals(r.get(0).lang);
        assert VeloSpeech.cooldownMs(-1) == 600_000L && VeloSpeech.cooldownMs(10) == 120_000L
                && VeloSpeech.cooldownMs(3600) == 3_600_000L;

        String sp = Velo113FeaturesTest.src("VeloSpeech.java");
        assert sp.contains("new TextToSpeech(app, init, GOOGLE_TTS)") && sp.contains("\"com.google.android.tts\"")
                : "Google's engine when installed";
        assert sp.contains("isNetworkConnectionRequired()") && sp.contains("KEY_FEATURE_NOT_INSTALLED")
                : "installed offline voices only";
        assert sp.contains("VeloLang.segments(c.text, c.lang)") && sp.contains("geminiCooldownUntil");
        assert sp.contains("VeloGeminiTts.available(app)") && !sp.contains("VieNeu") && !sp.contains("VeloNeuralTts");
        java.io.File dir = new java.io.File("app/src/com/velo/browser");
        assert !new java.io.File(dir, "VeloNeuralTts.java").exists() && !new java.io.File(dir, "VeloVieNeu.java").exists();
    }

    static String segText(List<String[]> seg) {
        StringBuilder b = new StringBuilder();
        for (String[] x : seg) {
            b.append('[').append(x[0]).append(':').append(x[1]).append(']');
        }
        return b.toString();
    }

    static void youtubeTv() throws Exception {
        assert "b6fad11a".equals(VeloYtSolver.playerIdFrom("var scriptUrl = 'https:\\/\\/www.youtube.com\\/s\\/player\\/b6fad11a\\/www-widgetapi.vflset\\/www-widgetapi.js';"));
        assert VeloYtSolver.playerIdFrom("nothing") == null;
        assert VeloYtSolver.playerUrl("b6fad11a").contains("tv-player-ias-tcl.vflset/tv-player-ias-tcl.js")
                : "TVHTML5 requires 8-digit tcl STS player";
        assert VeloYtSolver.stsFrom("x={signatureTimestamp:20795,y:1}") == 20795;
        assert VeloYtSolver.stsFrom("x={signatureTimestamp:20795001,y:1}") == 20795001 : "8-digit tcl STS parsed in full";
        assert VeloYtSolver.stsFrom("sts: 20796") == 20796 && VeloYtSolver.stsFrom("") == -1;
        String req = VeloYtSolver.requestJson(Arrays.asList("a\"b"), Arrays.asList("n1", "n2"));
        assert MiniJson.parse(req) != null && "n2".equals(MiniJson.path(MiniJson.parse(req), 1, "challenges", 1));
        java.util.Map<String, String>[] maps = VeloYtSolver.parseOutput("{\"type\":\"result\",\"responses\":["
                + "{\"type\":\"result\",\"data\":{\"S1\":\"R1\"}},{\"type\":\"result\",\"data\":{\"N1\":\"M1\"}}]}");
        assert "R1".equals(maps[0].get("S1")) && "M1".equals(maps[1].get("N1"));
        assert "PRE_JS".equals(VeloYtSolver.extractPreprocessed("{\"type\":\"result\",\"preprocessed_player\":\"PRE_JS\",\"responses\":[]}"));
        assert VeloYtSolver.parseOutput("{\"type\":\"error\",\"error\":\"x\"}") == null;

        String cipher = "s=SIGX&sp=sig&url=https%3A%2F%2Frr1.googlevideo.com%2Fvideoplayback%3Fitag%3D140%26n%3DNNN%26clen%3D100";
        String directWithN = "https://rr2.googlevideo.com/videoplayback?itag=137&n=NDIRECT&clen=500";
        String json = "{\"playabilityStatus\":{\"status\":\"OK\"},\"streamingData\":{\"adaptiveFormats\":["
                + "{\"itag\":140,\"mimeType\":\"audio/mp4\",\"bitrate\":1,\"signatureCipher\":\""
                + cipher.replace("&", "\\u0026") + "\"},"
                + "{\"itag\":137,\"mimeType\":\"video/mp4; codecs=\\\"avc1\\\"\",\"width\":1920,\"height\":1080,\"url\":\""
                + directWithN.replace("&", "\\u0026") + "\"}"
                + "]}}";
        List<String>[] ch = VeloYoutubeExtractor.cipherChallenges(json);
        assert ch[0].equals(Arrays.asList("SIGX")) && ch[1].equals(Arrays.asList("NNN", "NDIRECT"))
                : "both signatureCipher AND direct-url n challenges collected: " + ch[1];
        java.util.Map<String, String> sig = new java.util.HashMap<String, String>();
        sig.put("SIGX", "A=B/C");
        java.util.Map<String, String> n = new java.util.HashMap<String, String>();
        n.put("NNN", "nnn2");
        n.put("NDIRECT", "ndir2");
        String res = VeloYoutubeExtractor.resolveCiphers(json, sig, n);
        Object r = MiniJson.parse(res);
        String url = MiniJson.str(MiniJson.path(r, "streamingData", "adaptiveFormats", 0, "url"));
        String url2 = MiniJson.str(MiniJson.path(r, "streamingData", "adaptiveFormats", 1, "url"));
        assert "https://rr1.googlevideo.com/videoplayback?itag=140&n=nnn2&clen=100&sig=A%3DB%2FC".equals(url) : url;
        assert "https://rr2.googlevideo.com/videoplayback?itag=137&n=ndir2&clen=500".equals(url2) : url2;
        assert !res.contains("signatureCipher");
        String unsolved = VeloYoutubeExtractor.resolveCiphers(json, new java.util.HashMap<String, String>(),
                new java.util.HashMap<String, String>());
        assert !unsolved.contains("\"url\"") : "unsolved sig/n formats are dropped, never downloaded broken";

        // SAPISIDHASH known vectors (sha1 of "[u ]ts SAPISID origin") + DATASYNC_ID
        String ck = "PREF=x; SAPISID=abcDEF/ghi; __Secure-3PAPISID=p3val; LOGIN_INFO=y";
        String auth = VeloYoutubeExtractor.sapisidAuthorization(ck, 1765700000L, "https://www.youtube.com");
        assert ("SAPISIDHASH 1765700000_9741fadb2163fcf24c6cc17f39df86cf2197f891 "
                + "SAPISID3PHASH 1765700000_e6b073766d3700233993941b57b1dfe5409c592e").equals(auth) : auth;
        String authU = VeloYoutubeExtractor.sapisidAuthorization(ck, 1765700000L, "https://www.youtube.com", "usr1");
        assert authU != null && authU.contains("_u") && !authU.equals(auth) : authU;
        assert Arrays.equals(new String[]{"del9", "usr1"}, VeloYoutubeExtractor.parseDataSyncId("del9||usr1"));
        assert Arrays.equals(new String[]{null, "usr1"}, VeloYoutubeExtractor.parseDataSyncId("usr1||"));
        assert "A=1; B=2; C=3".equals(VeloYoutubeExtractor.mergeCookies("A=1; B=2", "B=9; C=3"));
        assert VeloYoutubeExtractor.sapisidAuthorization("PREF=x; YSC=1", 1L, "o") == null : "signed out: no auth";
        java.util.Map<String, String> h = VeloYoutubeExtractor.tvHeaders(ck, "CgtV", 1765700000L, "2", "del9", "usr1");
        assert h.get("Authorization") != null && h.get("Authorization").contains("_u")
                && "2".equals(h.get("X-Goog-AuthUser")) && "del9".equals(h.get("X-Goog-PageId"))
                && "true".equals(h.get("X-Youtube-Bootstrap-Logged-In")) && "CgtV".equals(h.get("X-Goog-Visitor-Id"));
        assert VeloYoutubeExtractor.tvHeaders("YSC=1", "", 1L).get("Authorization") == null;
        Object tv = MiniJson.parse(VeloYoutubeExtractor.buildTvBody("dQw4w9WgXcQ", 20795));
        assert "TVHTML5".equals(MiniJson.path(tv, "context", "client", "clientName"));
        assert ((Double) MiniJson.path(tv, "playbackContext", "contentPlaybackContext", "signatureTimestamp")) == 20795.0;
        assert MiniJson.parse(VeloYoutubeExtractor.buildTvBody("dQw4w9WgXcQ", -1)) != null;
        assert "a b".equals(VeloYoutubeExtractor.queryParam("https://x/y?n=a%20b&z=1", "n"));
        assert VeloYoutubeExtractor.SIGN_IN_HINT.contains("Đăng nhập YouTube");

        String yx = Velo113FeaturesTest.src("VeloYoutubeExtractor.java");
        assert yx.contains("\"tv\"") && yx.contains("tvPlayer(videoId, session)");
        String lib = new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(
                "app/assets/ytsolver/lib.min.js")), "UTF-8");
        String core = new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(
                "app/assets/ytsolver/core.min.js")), "UTF-8");
        assert lib.startsWith("/*!") && lib.contains("License: MIT") && core.contains("var jsc=") : "solver bundled with licenses";
        String solver = Velo113FeaturesTest.src("VeloYtSolver.java");
        assert solver.contains("403, \"Forbidden\"") : "the solver page cannot reach the network";
        assert !VeloYtSolver.PAGE.contains("?.") && !VeloYtSolver.PAGE.contains("??")
                && !VeloYtSolver.PAGE.contains("XMLHttpRequest") : "shim runs on old WebViews without sync XHR";
    }

    static void icons() {
        assert !SvgPathParser.parse(VeloIcons.READ_ALOUD).isEmpty();
        assert !SvgPathParser.parse(VeloIcons.SPARK).isEmpty();
        assert !SvgPathParser.parse(VeloIcons.SEND).isEmpty();
    }

    static void wiring() throws Exception {
        String browser = Velo113FeaturesTest.src("VeloBrowserActivity.java");
        assert browser.contains("case OverflowMenu.ACTION_GEMINI") || browser.contains("ACTION_GEMINI:");
        assert browser.contains("onProvideAssistContent");
        String open = Velo113FeaturesTest.body(browser, browser.indexOf("void openGemini("));
        assert open.contains("isSensitive") && open.toLowerCase().contains("incognito")
                : "Gemini is off in incognito and on banking/login pages";

        String g = Velo113FeaturesTest.src("VeloGemini.java");
        assert g.contains("AndroidKeyStore") && g.contains("AES/GCM") : "the key is stored encrypted";
        assert g.contains("x-goog-api-key") && g.contains("query ? withKeyParam(url, key) : url")
                : "the key travels in a header; the URL only in the verified ?key= fallback (1.2.2)";
        assert g.contains("alt=sse");

        String sheet = Velo113FeaturesTest.src("VeloGeminiSheet.java");
        assert sheet.contains("ClipData.newPlainText(\"\", \"\")") || sheet.contains("clearPrimaryClip")
                : "the clipboard is cleared once the key is saved";

        String reader = Velo113FeaturesTest.src("VeloReaderActivity.java");
        assert reader.contains("new VeloSpeech(") && !reader.contains("new TextToSpeech(")
                : "the reader speaks through VeloSpeech";
        String speech = Velo113FeaturesTest.src("VeloSpeech.java");
        assert speech.contains("MediaDataSource") : "audio played from memory, no temp files";
        assert speech.contains("chuyển sang giọng Google ngoại tuyến") : "the user is told when the system voice takes over";

        String bridge = Velo113FeaturesTest.src("VeloVideoBridge.java");
        assert bridge.contains("downloadChoosing(") && bridge.contains("st.candidates.clear()");
        String recBody = Velo113FeaturesTest.body(bridge, bridge.indexOf("private static void recordSniffedResource("));
        assert recBody.indexOf("noteCandidate(") < recBody.indexOf("prio >= st.tabSniffedPrio")
                : "HLS stream after an MP4 ad is still offered as a download candidate";
        String histBody = Velo113FeaturesTest.body(browser, browser.indexOf("public void doUpdateVisitedHistory("));
        assert histBody.contains("VeloVideoBridge.onMainFrameNavigation(")
                : "SPA navigation updates video state and YouTube URL";
        String cinema = Velo113FeaturesTest.src("VeloCinemaPlayerActivity.java");
        assert cinema.contains("isDashManifest(url)") : "a DASH manifest is never saved as a video file";
        String hls = Velo113FeaturesTest.src("VeloHlsDownloader.java");
        assert hls.contains("remuxToMp4(") && hls.contains("selectBestVariantWithAudio(");
        assert hls.contains("withOrigin = false") : "403 retried without Origin";
        String grid = Velo113FeaturesTest.src("SiteCardMenu.java");
        assert grid.contains("\"Hỏi về trang\"") && grid.contains("ACTION_VIDEO_TOOLS"); // 1.2.3 renamed from "Hỏi Gemini"
    }
}
