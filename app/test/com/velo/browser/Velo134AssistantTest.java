package com.velo.browser;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/** Velo 1.3.4: Helium first, sourced and checked answers, place only when needed, unsafe field warning. */
public final class Velo134AssistantTest {

    public static void main(String[] args) throws Exception {
        modelOrder();
        thinking();
        goneModelAndRefusedLevel();
        citations();
        figures();
        review();
        planning();
        place();
        prompt();
        insecureField();
        wiring();
        System.out.println("Velo134AssistantTest OK");
    }

    static void modelOrder() {
        List<String> all = Arrays.asList("gemini-3.5-flash-lite", "gemini-4-hydrogen", "gemini-helium-preview",
                "gemini-4-carbon", "gemini-helium");
        List<String> c = VeloGemini.modelChain(all, null);
        assert c.equals(Arrays.asList("gemini-helium", "gemini-4-hydrogen", "gemini-3.5-flash-lite")) : c;
        assert "gemini-helium-preview".equals(VeloGemini.modelChain(Arrays.asList("gemini-4-hydrogen",
                "gemini-helium-preview"), null).get(0)) : "even a preview Helium goes before Hydrogen";
        long now = 1_000_000_000L;
        assert VeloGemini.effectiveLastGood(all, "gemini-4-hydrogen", 0L, now) == null : "not pulled back to Hydrogen";
        assert "gemini-4-hydrogen".equals(VeloGemini.effectiveLastGood(all, "gemini-4-hydrogen", now - 60_000L, now));
        assert "gemini-helium".equals(VeloGemini.effectiveLastGood(all, "gemini-helium", 0L, now));
        assert "a,c".equals(VeloGemini.withoutModel("a,b,c", "b")) && "".equals(VeloGemini.withoutModel("b", "b"));
        assert " • Gemini Helium, 2,4 giây".equals(VeloGemini.modelLine("gemini-helium", 2400L));
        assert VeloGemini.modelLine("gemini-4-hydrogen", 900L).contains("(dự phòng)");
        assert VeloGemini.modelLine(null, 5L).isEmpty();
    }

    static List<VeloGemini.Turn> one(String q) {
        List<VeloGemini.Turn> t = new ArrayList<VeloGemini.Turn>();
        t.add(new VeloGemini.Turn(true, q));
        return t;
    }

    static String level(String body) {
        return MiniJson.str(MiniJson.path(MiniJson.parse(body), "generationConfig", "thinkingConfig", "thinkingLevel"));
    }

    static void thinking() {
        assert VeloGemini.usesThinkingLevel("gemini-helium") && VeloGemini.usesThinkingLevel("gemini-4-hydrogen");
        assert VeloGemini.usesThinkingLevel("gemini-5-neon") : "a later generation needs no new code";
        assert !VeloGemini.usesThinkingLevel("gemini-2.5-flash") && !VeloGemini.usesThinkingLevel("gemini-3.5-flash-lite");

        // a question that quotes the config must not be rewritten
        String quoted = "\"generationConfig\":{\"temperature\":1}";
        for (String l : new String[]{"minimal", "low", "medium", "high"}) {
            String raw = VeloAssistant.buildBody("S", one(quoted), VeloAssistant.TOOL_SEARCH, 0, l);
            String h = VeloGemini.prepareBodyForModel(raw, "gemini-helium");
            assert l.equals(level(h)) : h;
            assert MiniJson.path(MiniJson.parse(h), "generationConfig", "temperature") == null : "no forced temperature";
            assert quoted.equals(MiniJson.path(MiniJson.parse(h), "contents", 0, "parts", 0, "text"));
            assert ("minimal".equals(l) ? "low" : l).equals(level(VeloGemini.prepareBodyForModel(raw, "gemini-4-hydrogen")))
                    : "Hydrogen has no minimal";
            String old = VeloGemini.prepareBodyForModel(raw, "gemini-2.5-flash");
            assert level(old) == null && MiniJson.path(MiniJson.parse(old), "generationConfig", "temperature") != null;
        }
        VeloAssistantWeb.Plan none = VeloAssistantWeb.plan("x", false);
        assert "minimal".equals(VeloAssistant.thinkingFor("Mở Zalo giúp mình", none, 1));
        assert "low".equals(VeloAssistant.thinkingFor("Gọi cho mẹ", none, 5)) : "no minimal with history";
        assert "medium".equals(VeloAssistant.thinkingFor("Mèo ngủ bao nhiêu tiếng", none, 1));
        assert "high".equals(VeloAssistant.thinkingFor("Phân tích giúp mình hai lựa chọn này", none, 1));
        String s = "Lãi suất tiết kiệm 12 tháng";
        assert "high".equals(VeloAssistant.thinkingFor(s, VeloAssistantWeb.plan(s, false), 1));
        String w = "Giá vàng hôm nay";
        assert "medium".equals(VeloAssistant.thinkingFor(w, VeloAssistantWeb.plan(w, false), 1));
        String low = VeloAssistant.buildBody("S", one("a"), "", 0, "low");
        String high = VeloAssistant.buildBody("S", one("a"), "", 0, "high");
        assert VeloGemini.firstTokenTimeoutMs(low) == VeloGemini.FIRST_TOKEN_TIMEOUT_MS;
        assert VeloGemini.firstTokenTimeoutMs(high) >= 30_000 : "thinking is not cut off";
    }

    /** Helium 404 -> reported and skipped; Hydrogen refuses the level with 400 -> same model, plain schema. */
    static void goneModelAndRefusedLevel() throws Exception {
        final ServerSocket ss = new ServerSocket(0, 10, java.net.InetAddress.getByName("127.0.0.1"));
        final List<String> seen = java.util.Collections.synchronizedList(new ArrayList<String>());
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                while (!ss.isClosed()) {
                    try (Socket s = ss.accept()) {
                        InputStream in = s.getInputStream();
                        ByteArrayOutputStream b = new ByteArrayOutputStream();
                        int need = -1;
                        while (need < 0 || b.size() < need) {
                            int c = in.read();
                            if (c < 0) {
                                break;
                            }
                            b.write(c);
                            String h = need < 0 ? b.toString("UTF-8") : "";
                            if (need < 0 && h.endsWith("\r\n\r\n")) {
                                java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?i)content-length: (\\d+)").matcher(h);
                                need = b.size() + (m.find() ? Integer.parseInt(m.group(1)) : 0);
                            }
                        }
                        String req = b.toString("UTF-8");
                        boolean helium = req.contains("gemini-helium");
                        boolean lvl = req.contains("thinkingLevel");
                        seen.add((helium ? "helium" : "hydrogen") + (lvl ? "+level" : ""));
                        String out = helium ? "HTTP/1.1 404 Not Found\r\n" : lvl ? "HTTP/1.1 400 Bad Request\r\n"
                                : "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\n";
                        String body = helium || lvl ? "{\"error\":{\"message\":\"no\"}}"
                                : "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"xong\"}]},\"finishReason\":\"STOP\"}]}\n\n";
                        s.getOutputStream().write((out + "Connection: close\r\nContent-Length: " + body.length()
                                + "\r\n\r\n" + body).getBytes(StandardCharsets.UTF_8));
                        s.getOutputStream().flush();
                    } catch (java.io.IOException e) {
                        if (!ss.isClosed()) {
                            seen.add("server: " + e);
                        }
                    }
                }
            }
        });
        t.setDaemon(true);
        t.start();
        final List<String> gone = new ArrayList<String>();
        final String[] done = {null};
        String win = VeloGemini.streamChain("http://127.0.0.1:" + ss.getLocalPort() + "/", "AQ.k", false,
                Arrays.asList("gemini-helium", "gemini-4-hydrogen"),
                VeloAssistant.buildBody("S", one("a"), "", 0, "medium"), null, 2000, 3000, 3000, new AtomicBoolean(false),
                new VeloGemini.StreamListener() {
                    @Override
                    public void onText(String fullText) {
                    }

                    @Override
                    public void onDone(String fullText, String model) {
                        done[0] = fullText;
                    }

                    @Override
                    public void onError(String message) {
                        done[0] = "ERR " + message;
                    }

                    @Override
                    public void onModelGone(String model) {
                        gone.add(model);
                    }
                });
        ss.close();
        assert "gemini-4-hydrogen".equals(win) && "xong".equals(done[0]) : win + " " + done[0] + " " + seen;
        assert gone.equals(Arrays.asList("gemini-helium")) : gone;
        assert seen.equals(Arrays.asList("helium+level", "hydrogen+level", "hydrogen")) : seen;
    }

    static final String GROUNDING = "{\"candidates\":[{\"groundingMetadata\":{\"groundingChunks\":["
            + "{\"web\":{\"uri\":\"https://a.vn/1\",\"title\":\"a.vn\"}},{\"web\":{\"uri\":\"https://b.vn/2\",\"title\":\"b.vn\"}},"
            + "{\"maps\":{\"uri\":\"https://maps.google.com/?cid=1\",\"title\":\"Phở Thìn\"}}],"
            + "\"groundingSupports\":["
            + "{\"segment\":{\"startIndex\":0,\"endIndex\":32,\"text\":\"Lãi suất là 5,2% một năm.\"},\"groundingChunkIndices\":[1]},"
            + "{\"segment\":{\"text\":\"Áp dụng từ kỳ hạn 12 tháng.\"},\"groundingChunkIndices\":[1,0]}]}}]}";

    static void citations() {
        List<String[]> src = new ArrayList<String[]>();
        String t = "Lãi suất là 5,2% một năm. Áp dụng từ kỳ hạn 12 tháng. Gửi 900 triệu sẽ lợi hơn.";
        String c = VeloAnswerCheck.cite(t, GROUNDING, src, 1);
        assert c.startsWith("Lãi suất là 5,2% một năm. [1] Áp dụng từ kỳ hạn 12 tháng. [1][2] Gửi") : c;
        assert src.size() == 2 && src.get(0)[1].equals("https://b.vn/2") && src.get(1)[0].equals("[2] a.vn");
        // documents Velo read keep their numbers
        List<String[]> had = new ArrayList<String[]>();
        had.add(new String[]{"[1] a.vn", "https://a.vn/1"});
        String c2 = VeloAnswerCheck.cite(t, GROUNDING, had, 4);
        assert c2.contains("một năm. [4]") && c2.contains("tháng. [4][1]") && had.size() == 2 : c2;
        assert VeloAnswerCheck.charIndex("đã x", 3) == 2 : "offsets are UTF-8 bytes";
        assert t.equals(VeloAnswerCheck.cite(t, "not json", src, 1));
        assert VeloAssistant.parseSources(GROUNDING).get(2)[0].equals("Phở Thìn · Google Maps");
        String url = "{\"candidates\":[{\"urlContextMetadata\":{\"urlMetadata\":[{\"retrievedUrl\":\"https://x.vn/a\","
                + "\"urlRetrievalStatus\":\"URL_RETRIEVAL_STATUS_SUCCESS\"},{\"retrievedUrl\":\"https://x.vn/b\","
                + "\"urlRetrievalStatus\":\"URL_RETRIEVAL_STATUS_ERROR\"}]}}]}";
        assert VeloAssistant.parseSources(url).size() == 1 : "a link that failed is not a source";
        assert "Lãi suất là 5,2%.".equals(VeloAssistant.speakable("Lãi suất là 5,2%. [1][2]" + VeloAnswerCheck.UNVERIFIED))
                : VeloAssistant.speakable("Lãi suất là 5,2%. [1][2]" + VeloAnswerCheck.UNVERIFIED);
    }

    static void figures() {
        String data = "Vàng SJC: mua 133.500.000, bán 135.500.000 đ/lượng. USD 25465.5. Nhiệt độ 24,5°C, ẩm 78%.";
        for (String ok : new String[]{"Bán ra 135,5 triệu đồng.", "Mua vào 133.500.000 đ", "chênh 2 triệu, tức 2.000.000 đ",
                "mỗi chỉ 13.550.000 đ", "24.5 độ, độ ẩm 78%", "cao hơn 1,5%", "tỷ giá 25.465,5", "khoảng 25.466 đ",
                "Cập nhật 06:30 ngày 19/12/2026 [12]", "3 ngày tới", "1. Vàng\n2. Đô la"}) {
            List<String> u = VeloAnswerCheck.unknownNumbers(ok, data);
            assert u.isEmpty() : ok + " -> " + u;
        }
        assert VeloAnswerCheck.unknownNumbers("Bán ra 137,2 triệu", data).equals(Arrays.asList("137,2 triệu"));
        assert VeloAnswerCheck.unknownNumbers("độ ẩm 87%", data).size() == 1 : "swapped digits are caught";
        assert VeloAnswerCheck.numberWarning(new ArrayList<String>()) == null;
    }

    static void review() {
        List<String[]> src = new ArrayList<String[]>();
        src.add(new String[]{"[1] x", "https://x.vn"});
        String[] r = VeloAnswerCheck.review("Giá là 135.500.000 đ [1]. Hôm qua là 120.700.000 đ [1]. Bạn muốn xem thêm 50 tin?",
                null, src, 2, "Giá 135.500.000", "hỏi");
        assert r[0].equals("Giá là 135.500.000 đ [1]. Hôm qua là 120.700.000 đ [1]." + VeloAnswerCheck.UNVERIFIED
                + " Bạn muốn xem thêm 50 tin?") : r[0];
        assert r[1].contains("120.700.000") && !r[1].contains("135.500.000") : "a number the model wrote itself proves nothing";
        List<String[]> g = new ArrayList<String[]>();
        r = VeloAnswerCheck.review("Lãi suất là 5,2% một năm. Gửi 900 triệu sẽ lợi hơn.", GROUNDING, g, 1, null, "");
        assert r[0].equals("Lãi suất là 5,2% một năm. [1] Gửi 900 triệu sẽ lợi hơn." + VeloAnswerCheck.UNVERIFIED) : r[0];
        r = VeloAnswerCheck.review("Tháp cao 324 mét.", null, new ArrayList<String[]>(), 1, null, "Tháp cao bao nhiêu");
        assert r[0].equals("Tháp cao 324 mét.") && r[1].contains("chưa đối chiếu");
        r = VeloAnswerCheck.review("Chúc bạn ngủ ngon!", null, new ArrayList<String[]>(), 1, null, "");
        assert r[1] == null;
    }

    static boolean must(String q) {
        return VeloAssistantWeb.mustHaveSource(q, VeloAssistantWeb.plan(q, false, true));
    }

    static void planning() {
        for (String q : new String[]{"Giá vàng hôm nay", "Tỷ giá USD", "Lãi suất tiết kiệm ngân hàng nào cao",
                "Nghị định 168 phạt bao nhiêu khi vượt đèn đỏ", "Theo luật lao động được nghỉ mấy ngày",
                "Thời tiết Đà Nẵng", "Tin tức hôm nay"}) {
            assert must(q) : q;
        }
        for (String q : new String[]{"Luật hấp dẫn là gì", "Giải thích lãi suất kép", "Viết thơ tặng mẹ", "Bạn là ai?"}) {
            assert !must(q) : q;
        }
        VeloAssistantWeb.Plan p = VeloAssistantWeb.plan("Mấy giờ mặt trời lặn ở Huế", false);
        assert p.kind == VeloAssistantWeb.LIVE && p.liveKind == VeloAssistantWeb.LIVE_WEATHER;
        VeloAssistantWeb.Doc d = VeloAssistantWeb.parseWeather("{}", "{\"current\":{\"temperature_2m\":20},\"daily\":{"
                + "\"sunrise\":[\"2026-12-19T06:27\"],\"sunset\":[\"2026-12-19T17:19\"]}}");
        assert d.text.contains("mọc lúc 06:27, lặn lúc 17:19") : d.text;
    }

    static void place() {
        for (String q : new String[]{"Quán phở ngon gần đây", "ATM gần nhất ở đâu", "cây xăng quanh đây", "gần đây có gì chơi",
                "từ đây tới sân bay Nội Bài bao xa"}) {
            VeloAssistantWeb.Plan p = VeloAssistantWeb.plan(q, false);
            assert p.nearby && p.wantsPlace() : q;
        }
        for (String q : new String[]{"Kỳ họp quốc hội gần nhất", "Quán phở ngon ở Hải Phòng", "Phim gần đây của Trấn Thành",
                "Thời tiết Đà Nẵng hôm nay", "Giá vàng hôm nay", "Dịch sang tiếng Anh: chào bạn"}) {
            assert !VeloAssistantWeb.plan(q, false).wantsPlace() : "no place needed: " + q;
        }
        VeloAssistantPlace here = new VeloAssistantPlace(21.036789, 105.782345, "Cầu Giấy, Hà Nội");
        assert here.lat == 21.04 && here.lon == 105.78 : "about 1 km before anything is sent";
        assert !here.promptLine().contains("21.0367") && here.promptLine().contains("(21.04, 105.78)");
        VeloAssistantWeb.Plan w = VeloAssistantWeb.plan("Thời tiết hôm nay thế nào", false);
        assert w.cityGuessed && "Hà Nội".equals(w.topic);
        assert VeloAssistantWeb.plan("thời tiết ở đây", false).cityGuessed;
        w.usePlace(here);
        assert "Cầu Giấy, Hà Nội".equals(w.topic);
        VeloAssistantWeb.Plan q = VeloAssistantWeb.plan("Quán phở ngon gần đây", false);
        q.usePlace(here);
        assert "Quán phở ngon gần Cầu Giấy, Hà Nội".equals(q.topic) : q.topic;
        assert "Dịch Vọng, Cầu Giấy, Hà Nội".equals(VeloAssistantPlace.joinName("Dịch Vọng", "Cầu Giấy", null, "Hà Nội"));
        Object m = MiniJson.parse(VeloAssistant.buildBody("S", one("a"), VeloAssistant.toolMaps(here.lat, here.lon), 0, "high"));
        assert MiniJson.path(m, "tools", 0, "googleMaps") != null;
        assert Double.valueOf(21.04).equals(MiniJson.path(m, "toolConfig", "retrievalConfig", "latLng", "latitude"));
    }

    static void prompt() {
        long noonUtc = 1_797_613_200_000L; // 2026-12-18 17:00 UTC = 19/12 00:00 in Vietnam
        assert VeloAssistant.nowLine(noonUtc).contains("Thứ bảy, 19/12/2026, 00:00") : VeloAssistant.nowLine(noonUtc);
        String s = VeloAssistant.systemPrompt(noonUtc, VeloAssistant.VN_TIME, false, true);
        assert s.contains("SỰ THẬT, SUY LUẬN, Ý KIẾN") && s.contains("tôi không chắc");
        assert VeloGemini.buildBody("t", "u", "x", null, one("q")).contains("Bây giờ là");
        String r = VeloAssistant.recheckPrompt("Giá vàng?", "100 triệu");
        assert r.startsWith("Giá vàng?") && r.contains("100 triệu");
    }

    static void insecureField() {
        assert VeloInsecureField.applies("http://example.com/login") && VeloInsecureField.applies("HTTP://192.168.1.1/");
        assert !VeloInsecureField.applies("https://example.com/") && !VeloInsecureField.applies("http://127.0.0.1:8/")
                && !VeloInsecureField.applies(null);
        assert !VeloInsecureField.JS.contains(".value") && !VeloInsecureField.JS.contains("fetch(") : "reads nothing typed";
    }

    static void wiring() throws Exception {
        String a = Velo123SmartAssistantTest.read("app/src/com/velo/browser/VeloAssistantActivity.java");
        assert a.contains("fallback = strict0 ? null") : "no source, no second try from memory";
        assert !a.contains("TimeZone.getDefault()");
        String p = Velo123SmartAssistantTest.read("app/src/com/velo/browser/VeloAssistantPlace.java");
        assert !p.contains("SharedPreferences") && !p.contains("ACCESS_FINE") : "nothing stored, rough place only";
        assert p.contains("isLocationOn(ctx) && granted(ctx) && !incognitoVisible(ctx)");
        assert !new java.io.File("app/src/com/velo/browser/VeloHomeShortcut.java").exists();
    }
}
