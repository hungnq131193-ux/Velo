package com.velo.browser;

import android.content.ComponentName;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.TimeZone;

/**
 * 1.2.3 test4 TDD suite:
 * 1. 4 distinct answer styles (Balanced, Concise, Detailed, Witty) + spoken style switching.
 * 2. Anti-hallucination rules, real device status grounding, calibrated temperature & agentic search tag.
 * 3. Multi-source web search (DuckDuckGo VN + deep page read) & live Vietnamese data parsers
 *    (Open-Meteo weather, GiaVang.now SJC/all, Petrolimex fuel, ER-API exchange rate, VNDirect stocks,
 *    Binance crypto, Vietnamese Wikipedia).
 * 4. Native VoiceInteractionService (zero SystemUI white circle / zero velo_assist_orb) & external
 *    SpeechRecognizer selection avoiding VeloStubRecognitionService.
 */
public class Velo123SmartAssistantTest {

    public static void main(String[] args) throws Exception {
        stylesAndAntiHallucination();
        styleVoiceSwitch();
        webSearchAndLiveDataPlanning();
        duckDuckGoAndWikipediaParsers();
        liveFinanceAndWeatherParsers();
        externalRecognizerSelection();
        gemini4HydrogenDiscoveryAndPromotion();
        smartSearchCommandRouting();
        noWhiteAssistOrbAndVoiceInteractionWiring();
        videoSingleTapPauseInNodeAndLifecycle();
        displayAndEffectPolishChecks();
        antiSpinAndReliabilityFixes();
        System.out.println("Velo123SmartAssistantTest OK");
    }

    static void stylesAndAntiHallucination() {
        assert VeloAssistant.STYLE_LABELS.length == 4;
        assert "Chuẩn mực".equals(VeloAssistant.STYLE_LABELS[VeloAssistant.STYLE_STANDARD]);
        assert "Dễ thương".equals(VeloAssistant.STYLE_LABELS[VeloAssistant.STYLE_CUTE]);
        assert "Giang hồ".equals(VeloAssistant.STYLE_LABELS[VeloAssistant.STYLE_GANGSTER]);
        assert "Cà khịa".equals(VeloAssistant.STYLE_LABELS[VeloAssistant.STYLE_SAVAGE]);
        assert VeloAssistant.STYLE_DESCRIPTIONS.length == 4;
        assert VeloAssistant.sanitizeStyle(-1) == VeloAssistant.STYLE_STANDARD;
        assert VeloAssistant.sanitizeStyle(99) == VeloAssistant.STYLE_STANDARD;
        assert VeloAssistant.sanitizeStyle(VeloAssistant.STYLE_SAVAGE) == VeloAssistant.STYLE_SAVAGE;

        TimeZone tz = TimeZone.getTimeZone("Asia/Ho_Chi_Minh");
        long now = 1797292800000L;
        String dev = "Pin: 84%, đang sạc\nRAM: trống 5,2 GB / tổng 11,6 GB\nMạng: đang dùng Wi-Fi";

        String pStandard = VeloAssistant.systemPrompt(now, tz, false, true, VeloAssistant.STYLE_STANDARD, dev);
        String pCute = VeloAssistant.systemPrompt(now, tz, false, true, VeloAssistant.STYLE_CUTE, dev);
        String pGangster = VeloAssistant.systemPrompt(now, tz, false, true, VeloAssistant.STYLE_GANGSTER, dev);
        String pSavage = VeloAssistant.systemPrompt(now, tz, false, true, VeloAssistant.STYLE_SAVAGE, dev);

        // Distinct persona prompts with non-contradictory pronouns, combativeness & TTS safety
        assert !pStandard.equals(pCute) && !pCute.equals(pGangster) && !pGangster.equals(pSavage);
        assert pStandard.contains("CHUẨN MỰC") && pStandard.contains("Xưng \"mình\", gọi người dùng là \"bạn\"");
        // Cute = sweet adorable younger sister ("em gái dễ thương", xưng em - gọi anh)
        assert pCute.contains("EM GÁI DỄ THƯƠNG") && pCute.contains("xưng \"em\"") && pCute.contains("gọi chủ nhân là \"anh\"")
                && pCute.contains("nũng nịu") && !pCute.contains("Xưng \"mình\", gọi người dùng là \"bạn\"");
        // Gangster = streetwise, xưng tao - gọi mày, ready to verbally brawl ("chửi lộn tay đôi") with the owner
        assert pGangster.contains("GIANG HỒ") && pGangster.contains("xưng \"tao\"") && pGangster.contains("gọi chủ nhân là \"mày\"")
                && pGangster.contains("chửi lộn") && !pGangster.contains("Bẩm đại ca") && !pGangster.contains("không chửi thề");
        // Savage = witty comedic Stephen Chow style roast ("bổn thiếu gia" / "tui" - "đằng ấy")
        assert pSavage.contains("CÀ KHỊA") && pSavage.contains("mặn mòi") && pSavage.contains("châm chọc");

        // Automatic Male / Female voice & pitch matching per assistant persona
        assert !VeloAssistant.isMaleVoiceForStyle(VeloAssistant.STYLE_STANDARD) : "Chuẩn mực uses female voice";
        assert !VeloAssistant.isMaleVoiceForStyle(VeloAssistant.STYLE_CUTE) : "Dễ thương (em gái) uses female voice";
        assert VeloAssistant.isMaleVoiceForStyle(VeloAssistant.STYLE_GANGSTER) : "Giang hồ uses male voice";
        assert VeloAssistant.isMaleVoiceForStyle(VeloAssistant.STYLE_SAVAGE) : "Cà khịa uses male voice";
        assert VeloAssistant.speechPitchForStyle(VeloAssistant.STYLE_CUTE) > 1.05f : "younger-sister sweeter pitch";
        assert VeloAssistant.speechPitchForStyle(VeloAssistant.STYLE_GANGSTER) < 0.95f : "gritty deeper male pitch";

        // VeloSpeech gender scoring must pick Male over Female when wantMale=true even if Female quality is 500 vs 400
        int netMaleForMale = VeloSpeech.networkVoiceScore("VN", "VN", 400, 200, "vi-vn-x-vid-network", true, false, true);
        int netFemForMale = VeloSpeech.networkVoiceScore("VN", "VN", 500, 200, "vi-vn-x-vic-network", true, false, true);
        assert netMaleForMale > netFemForMale : "wantMale=true must beat higher-quality female voice";
        int offFemForFem = VeloSpeech.voiceScore("VN", "VN", 400, 200, "vi-vn-x-vic-local", false);
        int offMaleForFem = VeloSpeech.voiceScore("VN", "VN", 500, 200, "vi-vn-x-vid-local", false);
        assert offFemForFem > offMaleForFem : "wantMale=false must beat higher-quality male offline voice";

        // In-character local greeting & empty-screen greeting when user switches mode
        assert VeloAssistant.styleSwitchGreeting(VeloAssistant.STYLE_CUTE).contains("anh")
                && VeloAssistant.styleSwitchGreeting(VeloAssistant.STYLE_CUTE).contains("em");
        assert VeloAssistant.styleSwitchGreeting(VeloAssistant.STYLE_GANGSTER).contains("tao")
                && VeloAssistant.styleSwitchGreeting(VeloAssistant.STYLE_GANGSTER).contains("mày");
        assert VeloAssistant.styleSwitchGreeting(VeloAssistant.STYLE_SAVAGE).contains("thiếu gia");
        assert VeloAssistant.emptyGreeting(20, VeloAssistant.STYLE_CUTE).contains("anh");
        assert VeloAssistant.emptyGreeting(20, VeloAssistant.STYLE_GANGSTER).contains("tao");

        // Strict anti-hallucination & device status rules across all 4 personas
        for (String p : new String[]{pStandard, pCute, pGangster, pSavage}) {
            assert p.contains("Pin: 84%, đang sạc") && p.contains("TRẠNG THÁI MÁY") : "device status injected";
            assert p.contains("chưa tìm thấy thông tin chính xác") : "honest fallback when data missing";
            assert p.contains("không tự viết ra số điện thoại") || p.contains("KHÔNG tự viết ra số điện thoại")
                    : "contact/hotline hallucination guard";
            assert p.contains("[[velo:search|") : "agentic web lookup tag";
        }

        // Web/live grounding prompt preserves persona voice & pronouns instead of forcing "Mình"
        List<VeloAssistantWeb.Doc> sampleDocs = new ArrayList<VeloAssistantWeb.Doc>();
        sampleDocs.add(new VeloAssistantWeb.Doc("GiaVang", "Vàng SJC", "https://giavang.now", "SJC bán ra 135.500.000 đ"));
        String augLive = VeloAssistantWeb.augment("Giá vàng?", VeloAssistantWeb.LIVE, "vàng", sampleDocs, false, now);
        assert !augLive.contains("\"Mình chưa tìm thấy") && augLive.contains("CHẾ ĐỘ NHÂN CÁCH");

        // Calibrated temperature + safetySettings (BLOCK_NONE so Giang hồ banter is never blocked by HARASSMENT filter)
        List<VeloGemini.Turn> turns = new ArrayList<VeloGemini.Turn>();
        turns.add(new VeloGemini.Turn(true, "Mày tên gì?"));
        String bodyStandard = VeloAssistant.buildBody(pStandard, turns, true, VeloAssistant.STYLE_STANDARD);
        Object tempStd = MiniJson.path(MiniJson.parse(bodyStandard), "generationConfig", "temperature");
        assert tempStd instanceof Number && ((Number) tempStd).doubleValue() <= 0.30 : "low standard temp: " + tempStd;

        String bodyGangster = VeloAssistant.buildBody(pGangster, turns, true, VeloAssistant.STYLE_GANGSTER);
        assert bodyGangster.contains("HARM_CATEGORY_HARASSMENT") && bodyGangster.contains("BLOCK_NONE")
                : "Gangster mode disables Gemini harassment false-blocks";
        Object tempGang = MiniJson.path(MiniJson.parse(bodyGangster), "generationConfig", "temperature");
        assert tempGang instanceof Number && ((Number) tempGang).doubleValue() >= 0.65 : "fiery gangster temp: " + tempGang;

        List<VeloGemini.Turn> groundedTurns = new ArrayList<VeloGemini.Turn>();
        groundedTurns.add(new VeloGemini.Turn(true, "[DỮ LIỆU TRA CỨU THỰC TẾ]\nGiá vàng SJC: 135.500.000 đ"));
        String bodyGroundedSavage = VeloAssistant.buildBody(pSavage, groundedTurns, true, VeloAssistant.STYLE_SAVAGE);
        Object tempGrounded = MiniJson.path(MiniJson.parse(bodyGroundedSavage), "generationConfig", "temperature");
        assert tempGrounded instanceof Number && ((Number) tempGrounded).doubleValue() <= 0.40
                : "grounded live data caps temp even in expressive persona: " + tempGrounded;

        // Agentic search tag parsing & stripping
        String[] act = VeloAssistant.parseAction("[[velo:search|giá iPhone 17 Pro Max chính hãng]]");
        assert act != null && "search".equals(act[0]) && "giá iPhone 17 Pro Max chính hãng".equals(act[1]);
        assert VeloAssistant.stripActions("Đang kiểm tra [[velo:search|abc]]").equals("Đang kiểm tra");
    }

    static void styleVoiceSwitch() {
        assert VeloAssistant.parseStyleCommand("đổi sang chế độ dễ thương") == VeloAssistant.STYLE_CUTE;
        assert VeloAssistant.parseStyleCommand("chế độ em gái dễ thương") == VeloAssistant.STYLE_CUTE;
        assert VeloAssistant.parseStyleCommand("Velo ơi chuyển phong cách cute nha") == VeloAssistant.STYLE_CUTE;
        assert VeloAssistant.parseStyleCommand("bật chế độ giang hồ") == VeloAssistant.STYLE_GANGSTER;
        assert VeloAssistant.parseStyleCommand("chuyển sang kiểu chửi lộn giang hồ đi") == VeloAssistant.STYLE_GANGSTER;
        assert VeloAssistant.parseStyleCommand("đổi sang phong cách cà khịa") == VeloAssistant.STYLE_SAVAGE;
        assert VeloAssistant.parseStyleCommand("chế độ lầy lội") == VeloAssistant.STYLE_SAVAGE;
        assert VeloAssistant.parseStyleCommand("phong cách chuẩn mực") == VeloAssistant.STYLE_STANDARD;
        assert VeloAssistant.parseStyleCommand("về chế độ bình thường") == VeloAssistant.STYLE_STANDARD;
        assert VeloAssistant.parseStyleCommand("bật chế độ máy bay") == -1 : "device command, not assistant persona";
        assert VeloAssistant.parseStyleCommand("chế độ tối") == -1 : "theme mode, not assistant persona";
        assert VeloAssistant.parseStyleCommand("kể một câu chuyện dễ thương") == -1 : "not a style switch";
    }

    static void webSearchAndLiveDataPlanning() {
        // Weather
        VeloAssistantWeb.Plan w1 = VeloAssistantWeb.plan("Thời tiết Đà Nẵng hôm nay và mai thế nào?", false, true);
        assert w1.kind == VeloAssistantWeb.LIVE && w1.liveKind == VeloAssistantWeb.LIVE_WEATHER : w1.kind;
        assert "Đà Nẵng".equalsIgnoreCase(w1.topic) : "extracted city: " + w1.topic;

        VeloAssistantWeb.Plan w2 = VeloAssistantWeb.plan("Hôm nay trời có mưa không?", false, true);
        assert w2.kind == VeloAssistantWeb.LIVE && w2.liveKind == VeloAssistantWeb.LIVE_WEATHER
                && "Hà Nội".equals(w2.topic) : "default city: " + w2.topic;

        // Gold, Fuel, Exchange rate, Stock, Crypto
        VeloAssistantWeb.Plan g = VeloAssistantWeb.plan("Giá vàng SJC và vàng nhẫn hôm nay bao nhiêu?", false, true);
        assert g.kind == VeloAssistantWeb.LIVE && (g.liveKind == VeloAssistantWeb.LIVE_GOLD_ALL
                || g.liveKind == VeloAssistantWeb.LIVE_GOLD);

        VeloAssistantWeb.Plan fuel = VeloAssistantWeb.plan("Giá xăng RON 95 hôm nay bao nhiêu một lít?", false, true);
        assert fuel.kind == VeloAssistantWeb.LIVE && fuel.liveKind == VeloAssistantWeb.LIVE_FUEL;

        VeloAssistantWeb.Plan fx = VeloAssistantWeb.plan("Tỷ giá đô la Mỹ hôm nay bao nhiêu tiền Việt?", false, true);
        assert fx.kind == VeloAssistantWeb.LIVE && fx.liveKind == VeloAssistantWeb.LIVE_FX && "USD".equals(fx.topic) : fx.topic;

        VeloAssistantWeb.Plan fxJpy = VeloAssistantWeb.plan("1000 yên Nhật đổi ra bao nhiêu tiền Việt?", false, true);
        assert fxJpy.kind == VeloAssistantWeb.LIVE && fxJpy.liveKind == VeloAssistantWeb.LIVE_FX && "JPY".equals(fxJpy.topic) : fxJpy.topic;

        VeloAssistantWeb.Plan idx = VeloAssistantWeb.plan("VNINDEX hôm nay tăng hay giảm?", false, true);
        assert idx.kind == VeloAssistantWeb.LIVE && idx.liveKind == VeloAssistantWeb.LIVE_INDEX && "VNINDEX".equals(idx.topic);

        VeloAssistantWeb.Plan stk = VeloAssistantWeb.plan("Giá cổ phiếu FPT hôm nay thế nào?", false, true);
        assert stk.kind == VeloAssistantWeb.LIVE && stk.liveKind == VeloAssistantWeb.LIVE_STOCK && "FPT".equals(stk.topic);

        VeloAssistantWeb.Plan btc = VeloAssistantWeb.plan("Giá Bitcoin hiện tại bao nhiêu USD?", false, true);
        assert btc.kind == VeloAssistantWeb.LIVE && btc.liveKind == VeloAssistantWeb.LIVE_CRYPTO && "BTC".equals(btc.topic);

        // General web search & knowledge queries (previously returned NONE!)
        VeloAssistantWeb.Plan s1 = VeloAssistantWeb.plan("So sánh điện thoại Honor Magic 7 Pro và Vivo X200 Pro", false, true);
        assert s1.kind == VeloAssistantWeb.SEARCH : "product comparison searches the web: " + s1.kind;

        VeloAssistantWeb.Plan s2 = VeloAssistantWeb.plan("Lịch thi đấu đội tuyển Việt Nam mới nhất", false, true);
        assert s2.kind == VeloAssistantWeb.SEARCH || s2.kind == VeloAssistantWeb.NEWS;

        VeloAssistantWeb.Plan s3 = VeloAssistantWeb.plan("Quang Trung Nguyễn Huệ sinh năm bao nhiêu?", false, true);
        assert s3.kind == VeloAssistantWeb.SEARCH : "factual biography searches web/wiki: " + s3.kind;

        // Pure chat / writing / local math should NOT force slow web scraping
        assert VeloAssistantWeb.plan("Viết giúp mình lời chúc sinh nhật mẹ thật cảm động", false, true).kind == VeloAssistantWeb.NONE;
        assert VeloAssistantWeb.plan("Dịch sang tiếng Anh: Chúc bạn một ngày tốt lành", false, true).kind == VeloAssistantWeb.NONE;
        assert VeloAssistantWeb.plan("Giá vàng hôm nay", false, false).kind == VeloAssistantWeb.NONE : "respects web=false toggle";
    }

    static void duckDuckGoAndWikipediaParsers() {
        String ddgHtml = "<div class=\"result results_links\"><h2 class=\"result__title\">"
                + "<a rel=\"nofollow\" class=\"result__a\" href=\"//duckduckgo.com/l/?uddg=https%3A%2F%2Fvnexpress.net%2Fhonor-ra-mat-magic-7-4821.html&amp;rut=abc\">"
                + "Honor ra mắt <b>Magic 7</b> chính hãng tại Việt Nam</a></h2>"
                + "<a class=\"result__snippet\" href=\"x\">Máy trang bị pin 5.850 mAh, sạc 100W, giá từ 24,99 triệu đồng.</a></div>"
                + "<div class=\"result\"><a class=\"result__a\" href=\"https://duckduckgo.com/y.js?ad_domain=x\">Quảng cáo</a>"
                + "<a class=\"result__snippet\">Ad</a></div>"
                + "<div class=\"result\"><a class=\"result__a\" href=\"//duckduckgo.com/l/?uddg=https%3A%2F%2Fgenk.vn%2Fdanh-gia-magic-7.chn\">"
                + "Đánh giá chi tiết camera &amp; hiệu năng</a>"
                + "<a class=\"result__snippet\">Camera tele 200MP chụp thiếu sáng rất ấn tượng.</a></div>";
        List<VeloAssistantWeb.Doc> res = VeloAssistantWeb.parseDuckDuckGo(ddgHtml, 6);
        assert res.size() == 2 : "ads skipped, 2 organic results: " + res.size();
        assert "https://vnexpress.net/honor-ra-mat-magic-7-4821.html".equals(res.get(0).url) : res.get(0).url;
        assert "vnexpress.net".equals(res.get(0).source);
        assert res.get(0).title.contains("Honor ra mắt Magic 7");
        assert res.get(0).text.contains("5.850 mAh") && res.get(0).text.contains("24,99 triệu");
        assert "https://genk.vn/danh-gia-magic-7.chn".equals(res.get(1).url);

        String wikiSearch = "{\"query\":{\"search\":[{\"title\":\"Quang Trung\"}]}}";
        String wikiSum = "{\"title\":\"Quang Trung\",\"extract\":\"Quang Trung (1753–1792), tên thật Nguyễn Huệ, là hoàng đế thứ hai của nhà Tây Sơn.\","
                + "\"content_urls\":{\"desktop\":{\"page\":\"https://vi.wikipedia.org/wiki/Quang_Trung\"}}}";
        VeloAssistantWeb.Doc wiki = VeloAssistantWeb.parseWikipedia(wikiSearch, wikiSum);
        assert wiki != null && "Wikipedia".equals(wiki.source) && "Quang Trung".equals(wiki.title);
        assert wiki.text.contains("1753") && wiki.url.contains("vi.wikipedia.org/wiki/Quang_Trung");
    }

    static void liveFinanceAndWeatherParsers() {
        String geo = "{\"results\":[{\"name\":\"Đà Nẵng\",\"latitude\":16.0678,\"longitude\":108.2208}]}";
        String fc = "{\"current\":{\"temperature_2m\":24.5,\"apparent_temperature\":26.1,\"relative_humidity_2m\":78,"
                + "\"weather_code\":2,\"wind_speed_10m\":14.2},"
                + "\"daily\":{\"time\":[\"2026-12-15\",\"2026-12-16\",\"2026-12-17\"],"
                + "\"temperature_2m_max\":[26.0,25.2,23.8],\"temperature_2m_min\":[20.5,19.8,18.9],"
                + "\"precipitation_probability_max\":[20,65,80],\"weather_code\":[2,61,63]}}";
        VeloAssistantWeb.Doc wd = VeloAssistantWeb.parseWeather(geo, fc);
        assert wd != null && wd.text.contains("Đà Nẵng") && wd.text.contains("24.5") && wd.text.contains("78%");
        assert wd.text.contains("2026-12-16") && wd.text.contains("65%") : wd.text;

        String goldJson = "{\"success\":true,\"time\":\"18:30\",\"date\":\"2026-12-15\",\"prices\":{"
                + "\"SJL1L10\":{\"name\":\"SJC 9999\",\"buy\":131500000,\"sell\":135500000,\"change_sell\":500000,\"currency\":\"VND\"},"
                + "\"DOJINHTV\":{\"name\":\"Nhẫn DOJI\",\"buy\":131000000,\"sell\":135000000,\"change_sell\":500000,\"currency\":\"VND\"},"
                + "\"XAUUSD\":{\"name\":\"Vàng thế giới\",\"buy\":3693.64,\"sell\":3694.28,\"change_sell\":-6.78,\"currency\":\"USD\"}}}";
        VeloAssistantWeb.Doc gd = VeloAssistantWeb.parseGold(goldJson);
        assert gd != null && gd.text.contains("131.500.000") && gd.text.contains("135.500.000") : gd.text;
        assert gd.text.contains("USD") && gd.text.contains("3.694") || gd.text.contains("3,694") || gd.text.contains("3694") : gd.text;

        String fuelJson = "{\"Objects\":[{\"Title\":\"Xăng RON 95-III\",\"Zone1Price\":20540,\"Zone2Price\":20950,\"LastModified\":\"2026-12-12T15:00:00\"}]}";
        VeloAssistantWeb.Doc fd = VeloAssistantWeb.parseFuel(fuelJson);
        assert fd != null && fd.text.contains("RON 95-III") && fd.text.contains("20.540") && fd.text.contains("2026-12-12") : fd.text;

        String erJson = "{\"result\":\"success\",\"rates\":{\"VND\":25465.5}}";
        VeloAssistantWeb.Doc exd = VeloAssistantWeb.parseExchangeRate(erJson, "USD");
        assert exd != null && exd.text.contains("1 USD") && exd.text.contains("25.466") || exd.text.contains("25.465") : exd.text;

        String vndJson = "{\"c\":[1260.5,1272.8]}";
        VeloAssistantWeb.Doc idxd = VeloAssistantWeb.parseStock(vndJson, "VNINDEX", true);
        assert idxd != null && idxd.text.contains("VNINDEX") && idxd.text.contains("1.272,80") || idxd.text.contains("1,272.80") || idxd.text.contains("1272.80") : idxd.text;

        String fptJson = "{\"c\":[148.0,151.5]}";
        VeloAssistantWeb.Doc stkd = VeloAssistantWeb.parseStock(fptJson, "FPT", false);
        assert stkd != null && stkd.text.contains("FPT") && stkd.text.contains("151.500") : stkd.text;

        String btcJson = "{\"symbol\":\"BTCUSDT\",\"lastPrice\":\"104250.50\",\"priceChangePercent\":\"2.45\",\"highPrice\":\"105100.00\",\"lowPrice\":\"101800.00\"}";
        VeloAssistantWeb.Doc cd = VeloAssistantWeb.parseCrypto(btcJson, "BTC");
        assert cd != null && cd.text.contains("BTC") && cd.text.contains("2.45%") || cd.text.contains("+2,45%") || cd.text.contains("2,45%") : cd.text;
    }

    static void externalRecognizerSelection() {
        String stub = "com.velo.browser/com.velo.browser.VeloStubRecognitionService";
        String googleTts = "com.google.android.tts/com.google.android.apps.speech.tts.googletts.service.GoogleTTSRecognitionService";
        String vendor = "com.hihonor.awareness/com.hihonor.SpeechService";
        List<String> all = Arrays.asList(stub, vendor, googleTts);

        // When Settings.Secure points to our own stub (because Velo is default VoiceInteractionService), skip stub and pick Google!
        String picked = VeloAssistantEar.chooseExternalRecognizer(all, "com.velo.browser", stub);
        assert googleTts.equals(picked) : "never picks VeloStubRecognitionService: " + picked;

        // When Settings.Secure points to a valid external recognizer, respect it
        String pickedVendor = VeloAssistantEar.chooseExternalRecognizer(all, "com.velo.browser", vendor);
        assert vendor.equals(pickedVendor) : pickedVendor;

        // Only our stub exists -> null (graceful fallback to RecognizerIntent activity)
        assert VeloAssistantEar.chooseExternalRecognizer(Arrays.asList(stub), "com.velo.browser", null) == null;
    }

    static void gemini4HydrogenDiscoveryAndPromotion() {
        // 1. Multi-page models.list parsing (nextPageToken + collectModels) so gemini-4-hydrogen on page 2+ is never missed
        String page1 = "{\"models\":["
                + "{\"name\":\"models/gemini-2.5-flash\",\"supportedGenerationMethods\":[\"generateContent\"]},"
                + "{\"name\":\"models/gemini-3.5-flash-lite\",\"supportedGenerationMethods\":[\"generateContent\"]}"
                + "],\"nextPageToken\":\"tok_p2\"}";
        String page2 = "{\"models\":["
                + "{\"name\":\"models/gemini-3.8-flash\",\"supportedGenerationMethods\":[\"generateContent\"]},"
                + "{\"name\":\"models/gemini-4-hydrogen\",\"supportedGenerationMethods\":[\"generateContent\"]},"
                + "{\"name\":\"models/gemini-4-hydrogen-tts\",\"supportedGenerationMethods\":[\"generateContent\"]}"
                + "]}";
        assert "tok_p2".equals(VeloGemini.nextPageToken(page1));
        assert VeloGemini.nextPageToken(page2) == null;

        List<String> merged = new ArrayList<String>();
        VeloGemini.collectModels(page1, merged);
        VeloGemini.collectModels(page2, merged);
        assert merged.contains("gemini-4-hydrogen") && !merged.contains("gemini-4-hydrogen-tts") : merged;

        // 2. Accurate ranking: gemini-4-hydrogen & point/preview variants always beat 3.x / 2.5
        assert VeloGemini.tier("gemini-4-hydrogen") == VeloGemini.TIER_HYDROGEN;
        assert VeloGemini.tier("gemini-4.0-hydrogen-001") == VeloGemini.TIER_HYDROGEN;
        assert VeloGemini.tier("gemini-4-hydrogen-preview") == VeloGemini.TIER_HYDROGEN;
        assert VeloGemini.tier("gemini-4-hydrogen-tts") != VeloGemini.TIER_HYDROGEN;
        assert VeloGemini.tier("gemini-3.5-flash-lite") != VeloGemini.TIER_HYDROGEN;

        assert VeloGemini.heuristicRank("gemini-4-hydrogen") < VeloGemini.heuristicRank("gemini-3.5-flash-lite");
        assert VeloGemini.heuristicRank("gemini-4.0-hydrogen-001") < VeloGemini.heuristicRank("gemini-3.5-flash-lite");
        assert VeloGemini.heuristicRank("gemini-4-hydrogen-preview") < VeloGemini.heuristicRank("gemini-3.5-flash-lite");
        assert "gemini-4-hydrogen".equals(VeloGemini.modelChain(merged, null).get(0));
        assert "gemini-4-hydrogen-001".equals(
                VeloGemini.modelChain(Arrays.asList("gemini-2.5-flash", "gemini-3.5-flash-lite", "gemini-4-hydrogen-001"), null).get(0));

        // 3. Stale pre-Hydrogen lastGood auto-promotes to gemini-4-hydrogen once fallback cooldown expires
        long now = 1_000_000_000L;
        assert VeloGemini.effectiveLastGood(merged, "gemini-3.5-flash-lite", 0L, now) == null
                : "old non-fallback lastGood promotes immediately to gemini-4-hydrogen";
        assert "gemini-3.5-flash-lite".equals(
                VeloGemini.effectiveLastGood(merged, "gemini-3.5-flash-lite", now - 60_000L, now))
                : "recent 429 fallback stays sticky for 15 min";
        assert VeloGemini.effectiveLastGood(merged, "gemini-3.5-flash-lite",
                now - VeloGemini.FALLBACK_STICKY_MS - 1000L, now) == null
                : "after cooldown, promotes back to gemini-4-hydrogen";
        assert "gemini-4-hydrogen".equals(VeloGemini.effectiveLastGood(merged, "gemini-4-hydrogen", 0L, now));
    }

    static void smartSearchCommandRouting() {
        VeloAssistantCommands.Command aiSearch = VeloAssistantCommands.parse("Tìm kiếm giá vàng hôm nay");
        assert aiSearch != null && aiSearch.type == VeloAssistantCommands.SEARCH && !aiSearch.web : aiSearch;
        VeloAssistantCommands.Command browserSearch = VeloAssistantCommands.parse("tìm quán phở ngon trên Google");
        assert browserSearch != null && browserSearch.type == VeloAssistantCommands.SEARCH && browserSearch.web : browserSearch;
        VeloAssistantCommands.Command googleVerb = VeloAssistantCommands.parse("tra Google lịch nghỉ Tết 2027");
        assert googleVerb != null && googleVerb.type == VeloAssistantCommands.SEARCH && googleVerb.web : googleVerb;
    }

    static void noWhiteAssistOrbAndVoiceInteractionWiring() throws Exception {
        // 1. velo_assist_orb.xml must be deleted and removed from AndroidManifest
        assert !new File("app/res/drawable/velo_assist_orb.xml").exists()
                && !new File("res/drawable/velo_assist_orb.xml").exists()
                : "velo_assist_orb.xml removed";
        String mf = read("app/AndroidManifest.xml");
        assert !mf.contains("velo_assist_orb") && !mf.contains("action_assist_icon")
                : "no SystemUI AssistOrbView icon metadata";

        // 2. Full VoiceInteractionService + SessionService + StubRecognitionService registered (eliminates SystemUI white disc)
        assert mf.contains("VeloVoiceInteractionService")
                && mf.contains("android.service.voice.VoiceInteractionService")
                && mf.contains("android.permission.BIND_VOICE_INTERACTION")
                && mf.contains("VeloVoiceSessionService")
                && mf.contains("VeloStubRecognitionService");
        String viXml = read("app/res/xml/velo_voice_interaction.xml");
        assert viXml.contains("sessionService=\"com.velo.browser.VeloVoiceSessionService\"")
                && viXml.contains("recognitionService=\"com.velo.browser.VeloStubRecognitionService\"")
                && viXml.contains("supportsAssist=\"true\"");

        String sess = read("app/src/com/velo/browser/VeloVoiceSessionService.java");
        assert sess.contains("setUiEnabled(false)") && sess.contains("startAssistantActivity(");

        // 3. 4-style picker wired in both Assistant UI and Settings UI
        String act = read("app/src/com/velo/browser/VeloAssistantActivity.java");
        assert act.contains("showStylePicker(") && act.contains("VeloAssistant.STYLE_LABELS");
        String set = read("app/src/com/velo/browser/VeloSettingsActivity.java");
        assert set.contains("Phong cách trả lời") && set.contains("VeloAssistant.STYLE_LABELS");
    }

    static void videoSingleTapPauseInNodeAndLifecycle() throws Exception {
        // 1. Node behavioral harness for VeloVideoScriptBuilder + FullscreenVideoLayer multi-video DOM
        String contentJs = VeloVideoScriptBuilder.buildContentScript("tok_test", true, true, null);
        String fsQueryJs = FullscreenVideoLayer.PICK_VIDEO_JS + ";" + FullscreenVideoLayer.FS_TOP_JS;
        String harness = "var docListeners={},winListeners={},timers=[];\n"
                + "function addL(map,k,fn){(map[k]=map[k]||[]).push(fn);}\n"
                + "function fire(map,k,ev){var a=map[k]||[];for(var i=0;i<a.length;i++)a[i](ev);}\n"
                + "global.setTimeout=function(fn,ms){var id=timers.length+1;timers.push({id:id,fn:fn,ms:ms,off:false});return id;};\n"
                + "global.clearTimeout=function(id){for(var i=0;i<timers.length;i++)if(timers[i].id===id)timers[i].off=true;};\n"
                + "global.setInterval=function(){return 1;};\n"
                + "function mkEl(tag,w,h,role,cls){return {tagName:tag,nodeType:1,style:{},className:cls||'',"
                + "getAttribute:function(n){return n==='role'?role:null;},hasAttribute:function(){return false;},"
                + "setAttribute:function(){},removeAttribute:function(){},appendChild:function(){},addEventListener:function(){},"
                + "getBoundingClientRect:function(){return {left:0,top:0,right:w,bottom:h,width:w,height:h};},parentElement:null};}\n"
                + "var adVid=mkEl('VIDEO',0,0,null,'');adVid.paused=true;adVid.ended=false;adVid.readyState=0;adVid.currentTime=0;"
                + "adVid.play=function(){this.paused=false;return {catch:function(){}};};adVid.pause=function(){this.paused=true;};\n"
                + "var mainVid=mkEl('VIDEO',360,202,null,'');mainVid.paused=false;mainVid.ended=false;mainVid.readyState=4;"
                + "mainVid.currentTime=42;mainVid.duration=300;mainVid.videoWidth=1920;mainVid.videoHeight=1080;mainVid.playbackRate=1;\n"
                + "var playCalls=0;\n"
                + "mainVid.play=function(){playCalls++;this.paused=false;return {catch:function(){}};};\n"
                + "mainVid.pause=function(){this.paused=true;fire(docListeners,'pause',{type:'pause',target:this});};\n"
                + "var pauseBtn=mkEl('BUTTON',56,56,'button','ytp-play-button');\n"
                + "var fsBox=mkEl('DIV',360,202,null,'html5-video-player');\n"
                + "pauseBtn.parentElement=fsBox;mainVid.parentElement=fsBox;adVid.parentElement=fsBox;\n"
                + "fsBox.querySelector=function(s){return s==='video'?adVid:null;};\n"
                + "fsBox.querySelectorAll=function(s){return s==='video'?[adVid,mainVid]:[];};\n"
                + "global.HTMLMediaElement=function(){};global.HTMLMediaElement.prototype={play:function(){}};\n"
                + "global.Navigator=function(){};global.Navigator.prototype={};\n"
                + "global.navigator={};\n"
                + "global.Document=function(){};global.Document.prototype={hidden:false,visibilityState:'visible'};\n"
                + "global.location={href:'https://m.youtube.com/watch?v=abc',pathname:'/watch'};\n"
                + "global.document={readyState:'complete',title:'Test',fullscreenElement:null,body:mkEl('BODY',360,800,null,''),"
                + "documentElement:mkEl('HTML',360,800,null,''),head:mkEl('HEAD',0,0,null,''),"
                + "addEventListener:function(k,fn){addL(docListeners,k,fn);},"
                + "createElement:function(t){return mkEl(t.toUpperCase(),34,34,null,'');},"
                + "createElementNS:function(ns,t){return mkEl(t.toUpperCase(),18,18,null,'');},"
                + "getElementById:function(){return null;},"
                + "getElementsByTagName:function(t){return t==='video'?[adVid,mainVid]:[];},"
                + "querySelectorAll:function(s){return s==='video'||s==='audio,video'?[adVid,mainVid]:[];}};\n"
                + "global.window=global;window.top=window;window.self=window;window.innerWidth=360;window.innerHeight=800;window.devicePixelRatio=2;\n"
                + "window.addEventListener=function(k,fn){addL(winListeners,k,fn);};\n"
                + "window.removeEventListener=function(){};\n"
                + "window.getComputedStyle=function(){return {objectFit:'contain'};};\n"
                + contentJs + "\n"
                // Simulate aborted leave-hint -> foreground disarm -> single tap on Pause button
                + "window.__veloPreparePipTransition();window.__veloPipHold(true);\n"
                + "window.__veloPipHold(false);window.__veloClearPipGuard();\n"
                + "var touchEv={type:'touchstart',isTrusted:true,target:pauseBtn,touches:[{clientX:180,clientY:101}]};\n"
                + "fire(docListeners,'touchstart',touchEv);fire(winListeners,'touchstart',touchEv);\n"
                // Even if user holds finger > 400ms on Pause button, 2x-hold must NOT hijack the button!
                + "for(var i=0;i<timers.length;i++){if(!timers[i].off&&timers[i].ms===400)timers[i].fn();}\n"
                + "if(mainVid.playbackRate!==1)throw new Error('Pause button triggered 2x hold: '+mainVid.playbackRate);\n"
                + "playCalls=0;mainVid.pause();\n"
                + "for(var j=0;j<timers.length;j++){if(!timers[j].off&&timers[j].ms===70)timers[j].fn();}\n"
                + "if(!mainVid.paused||playCalls!==0)throw new Error('Video auto-resumed after single pause! playCalls='+playCalls);\n"
                // Also verify FullscreenVideoLayer multi-video container picks mainVid (not 0x0 adVid) and pauses in 1 call
                + "mainVid.paused=false;document.fullscreenElement=fsBox;\n"
                + fsQueryJs + "\n"
                + "var st=window.__veloFsQ().split(',');\n"
                + "if(st[5]!=='0')throw new Error('__veloFsQ picked paused adVid instead of playing mainVid: '+st.join(','));\n"
                + "window.__veloFsDo('pause',0);\n"
                + "if(!mainVid.paused)throw new Error('__veloFsDo pause did not pause mainVid');\n"
                + "console.log('NODE_PAUSE_OK');\n";
        Process p = new ProcessBuilder("node", "-e", harness).redirectErrorStream(true).start();
        byte[] outBytes = new byte[4096];
        int n = p.getInputStream().read(outBytes);
        String out = n > 0 ? new String(outBytes, 0, n, StandardCharsets.UTF_8) : "";
        int code = p.waitFor();
        assert code == 0 && out.contains("NODE_PAUSE_OK") : "Node video pause test failed (" + code + "): " + out;

        // 2. Lifecycle & touch cleanup checks in VeloBrowserActivity & FullscreenVideoLayer
        String ba = Velo113FeaturesTest.browserSrc();
        assert ba.contains("disarmPipGuardsInWebViews()") : "onResume unconditionally disarms stuck pipHold/pipGuard";
        assert ba.contains("FullscreenVideoLayer.cancelKeepPlayingAfterExit(") : "cancels post-exit play retries on touch/resume";
        String fsl = read("app/src/com/velo/browser/FullscreenVideoLayer.java");
        assert fsl.contains("command(willPlay ? \"play\" : \"pause\", 0)") : "togglePlay sends explicit play/pause";
    }

    static void displayAndEffectPolishChecks() throws Exception {
        String vm = read("app/src/com/velo/browser/VeloMotion.java");
        assert vm.contains(".withEndAction(null)") : "VeloMotion clears stale singleton ViewPropertyAnimator end actions";
        String gs = read("app/src/com/velo/browser/VeloGeminiSheet.java");
        assert gs.contains("navigationBars()") && gs.contains("ScrollView") && gs.contains("squareBottom()")
                : "VeloGeminiSheet handles edge-to-edge nav bar insets and scroll overflow";
        String fx = read("app/src/com/velo/browser/VeloAssistantFx.java");
        assert fx.contains("addTextChangedListener") : "gradientText updates shader when text changes dynamically";
        assert fx.contains("drawableAlpha") : "Aurora propagates setAlpha across glow and stroke paints";
        String aa = read("app/src/com/velo/browser/VeloAssistantActivity.java");
        assert aa.contains("if (onlyIfNear && !nearBottom())") : "scrollToEnd respects onlyIfNear and avoids smoothScroll stutter";
        assert aa.contains("FLAG_ACTIVITY_NO_USER_ACTION") : "Assistant overlay launch does not trigger browser onUserLeaveHint PiP";
    }

    static void antiSpinAndReliabilityFixes() throws Exception {
        // 1. modelChain never wastes all 3 slots on duplicate gemini-4-hydrogen aliases
        List<String> emptyChain = VeloGemini.modelChain(new ArrayList<String>(), null);
        assert emptyChain.size() == 3 : emptyChain;
        assert "gemini-helium".equals(emptyChain.get(0)) : emptyChain;
        assert VeloGemini.tier(emptyChain.get(1)) == VeloGemini.TIER_HYDROGEN
                && VeloGemini.tier(emptyChain.get(2)) == VeloGemini.TIER_OTHER
                : "Helium, then Hydrogen, then a distinct quick model: " + emptyChain;

        List<String> dupH4 = Arrays.asList("gemini-4-hydrogen", "gemini-4.0-hydrogen", "gemini-4-hydrogen-preview",
                "gemini-3.8-flash", "gemini-3.5-flash-lite");
        List<String> dedupChain = VeloGemini.modelChain(dupH4, null);
        int h4Count = 0;
        for (String m : dedupChain) {
            if (VeloGemini.tier(m) == VeloGemini.TIER_HYDROGEN) {
                h4Count++;
            }
        }
        assert h4Count == 1 && dedupChain.size() == 3 : "at most 1 Hydrogen4 in chain: " + dedupChain;

        // 2. prepareBodyForModel: Gemini 4 gets thinkingLevel="low" and omits low temperature to avoid thinking loops/stalls
        List<VeloGemini.Turn> oneTurn = new ArrayList<VeloGemini.Turn>();
        oneTurn.add(new VeloGemini.Turn(true, "Xin chào"));
        String rawBody = VeloAssistant.buildBody("SYS", oneTurn, true, VeloAssistant.STYLE_STANDARD);
        String h4Body = VeloGemini.prepareBodyForModel(rawBody, "gemini-4-hydrogen");
        Object h4Parsed = MiniJson.parse(h4Body);
        assert h4Parsed != null : "valid JSON after prepareBodyForModel: " + h4Body;
        assert "low".equals(MiniJson.str(MiniJson.path(h4Parsed, "generationConfig", "thinkingConfig", "thinkingLevel")))
                : "Gemini 4 uses low thinkingLevel for instant assistant latency: " + h4Body;
        assert MiniJson.path(h4Parsed, "generationConfig", "temperature") == null
                : "Gemini 4 omits forced low temperature: " + h4Body;

        String flashBody = VeloGemini.prepareBodyForModel(rawBody, "gemini-3.5-flash-lite");
        Object flashParsed = MiniJson.parse(flashBody);
        assert MiniJson.path(flashParsed, "generationConfig", "temperature") != null
                && MiniJson.path(flashParsed, "generationConfig", "thinkingConfig") == null : flashBody;

        // 3. Real loopback ServerSocket tests for streamChain:
        //    (a) Thought-only stalling model 0 cuts off at firstTokenDeadlineMs and falls back to model 1
        //    (b) HTTP 200 with inline error / 0 visible text on model 0 falls back to model 1
        //    (c) Non-SSE buffered JSON response on HTTP 200 is still decoded
        //    (d) cancelNow(cancel) immediately disconnects a hung socket without waiting 60s
        runLoopbackStreamReliabilityTests(rawBody);

        // 4. VeloAssistant.window strictly alternates user <-> model roles even after mid-spin mode switches
        List<VeloGemini.Turn> messy = new ArrayList<VeloGemini.Turn>();
        messy.add(new VeloGemini.Turn(true, "Câu 1"));
        messy.add(new VeloGemini.Turn(true, "[Đổi chế độ nhân cách sang Giang hồ]"));
        messy.add(new VeloGemini.Turn(false, "Nhìn cái gì!"));
        messy.add(new VeloGemini.Turn(false, "Nói lẹ!"));
        messy.add(new VeloGemini.Turn(true, "Câu 2"));
        List<VeloGemini.Turn> cleanW = VeloAssistant.window(messy);
        assert !cleanW.isEmpty() && cleanW.get(0).user && cleanW.get(cleanW.size() - 1).user : cleanW;
        for (int i = 1; i < cleanW.size(); i++) {
            assert cleanW.get(i).user != cleanW.get(i - 1).user
                    : "consecutive same-role turns cause Gemini HTTP 400: index " + i;
        }

        // 5. Conversational / identity prompts do NOT trigger slow external web scraping
        assert VeloAssistantWeb.plan("Bạn là ai?", false, true).kind == VeloAssistantWeb.NONE;
        assert VeloAssistantWeb.plan("Em là ai vậy?", false, true).kind == VeloAssistantWeb.NONE;
        assert VeloAssistantWeb.plan("Mày là ai hả?", false, true).kind == VeloAssistantWeb.NONE;
        assert VeloAssistantWeb.plan("Hôm nay ăn gì ngon nhỉ?", false, true).kind == VeloAssistantWeb.NONE;

        // 6. VeloAssistantActivity anti-spin wiring: dedicated worker thread, socket abort on cancel, Throwable guard, no duplicate search tool
        String aa = read("app/src/com/velo/browser/VeloAssistantActivity.java");
        assert aa.contains("VeloExecutors.startLong(\"VeloAssistantAsk\"") : "dedicated thread avoids 4-thread VeloNet starvation";
        assert aa.contains("VeloGemini.cancelNow(") : "cancelling aborts in-flight HTTP socket immediately";
        assert aa.contains("catch (Throwable ") : "uncaught background Throwable never leaves UI spinning";
        assert aa.contains("docs.isEmpty() && web") : "does not attach redundant google_search tool when docs already fetched";
    }

    private static void runLoopbackStreamReliabilityTests(final String reqBody) throws Exception {
        // Case A & B & C server
        final java.net.ServerSocket ss = new java.net.ServerSocket(0, 16, java.net.InetAddress.getByName("127.0.0.1"));
        final java.util.concurrent.atomic.AtomicInteger mode = new java.util.concurrent.atomic.AtomicInteger(0);
        Thread server = new Thread(new Runnable() {
            @Override
            public void run() {
                while (!ss.isClosed()) {
                    try {
                        final java.net.Socket sock = ss.accept();
                        new Thread(new Runnable() {
                            @Override
                            public void run() {
                                try {
                                    java.io.InputStream in = sock.getInputStream();
                                    StringBuilder head = new StringBuilder();
                                    int cur;
                                    while ((cur = in.read()) != -1) {
                                        head.append((char) cur);
                                        if (cur == '\n' && head.toString().endsWith("\r\n\r\n")) {
                                            break;
                                        }
                                    }
                                    String headers = head.toString();
                                    String reqLine = headers.split("\r\n")[0];
                                    int contentLen = 0;
                                    for (String hl : headers.split("\r\n")) {
                                        if (hl.toLowerCase(java.util.Locale.ROOT).startsWith("content-length:")) {
                                            contentLen = Integer.parseInt(hl.substring(15).trim());
                                        }
                                    }
                                    int rem = contentLen;
                                    byte[] drain = new byte[2048];
                                    while (rem > 0) {
                                        int nr = in.read(drain, 0, Math.min(drain.length, rem));
                                        if (nr <= 0) {
                                            break;
                                        }
                                        rem -= nr;
                                    }
                                    java.io.OutputStream out = sock.getOutputStream();
                                    int m = mode.get();
                                    if (m == 1 && reqLine.contains("gemini-4-hydrogen")) {
                                        // Case A: sends HTTP 200 SSE but only thought=true chunks forever
                                        out.write(("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nConnection: close\r\n\r\n")
                                                .getBytes(StandardCharsets.UTF_8));
                                        out.flush();
                                        for (int i = 0; i < 20; i++) {
                                            Thread.sleep(60L);
                                            out.write(("data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"hmm\",\"thought\":true}]}}]}\n\n")
                                                    .getBytes(StandardCharsets.UTF_8));
                                            out.flush();
                                        }
                                    } else if (m == 2 && reqLine.contains("gemini-4-hydrogen")) {
                                        // Case B: HTTP 200 SSE followed by mid-stream overload error and 0 visible text
                                        out.write(("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nConnection: close\r\n\r\n"
                                                + "data: {\"error\":{\"code\":503,\"message\":\"Overloaded\"}}\n\n")
                                                .getBytes(StandardCharsets.UTF_8));
                                        out.flush();
                                    } else if (m == 3) {
                                        // Case C: Non-SSE plain JSON array response on HTTP 200
                                        String json = "[{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"Trả lời JSON gộp chuẩn\"}]}}]}]";
                                        byte[] jb = json.getBytes(StandardCharsets.UTF_8);
                                        out.write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nConnection: close\r\nContent-Length: "
                                                + jb.length + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
                                        out.write(jb);
                                        out.flush();
                                    } else if (m == 4) {
                                        // Case D: SSE stream stalls mid-wait; cancelNow(cancel) aborts it
                                        out.write(("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nConnection: close\r\n\r\n")
                                                .getBytes(StandardCharsets.UTF_8));
                                        out.flush();
                                        Thread.sleep(15_000L);
                                    } else {
                                        // Fast working fallback model
                                        String sse = "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"Phản hồi mượt mà!\"}]},\"finishReason\":\"STOP\"}]}\n\n";
                                        out.write(("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nConnection: close\r\n\r\n" + sse)
                                                .getBytes(StandardCharsets.UTF_8));
                                        out.flush();
                                    }
                                } catch (Exception ignoredInTestServer) {
                                } finally {
                                    try {
                                        sock.close();
                                    } catch (Exception e) {
                                    }
                                }
                            }
                        }).start();
                    } catch (Exception e) {
                        break;
                    }
                }
            }
        });
        server.setDaemon(true);
        server.start();
        String base = "http://127.0.0.1:" + ss.getLocalPort() + "/v1beta/";
        List<String> chain = Arrays.asList("gemini-4-hydrogen", "gemini-3.5-flash-lite");
        try {
            // Case A: Thought-only stall on model 0 -> cuts off at 220ms deadline -> succeeds on model 1!
            mode.set(1);
            final String[] got = {null, null, null};
            long t0 = System.currentTimeMillis();
            String winA = VeloGemini.streamChain(base, "AQ.testKey12345678901234567890123456789012345", false,
                    chain, reqBody, null, 2000, 220, 2000, new java.util.concurrent.atomic.AtomicBoolean(false),
                    new VeloGemini.StreamListener() {
                        @Override
                        public void onText(String fullText) {
                            got[0] = fullText;
                        }

                        @Override
                        public void onDone(String fullText, String model) {
                            got[1] = fullText;
                            got[2] = model;
                        }

                        @Override
                        public void onError(String message) {
                            got[2] = "ERR:" + message;
                        }
                    });
            long dtA = System.currentTimeMillis() - t0;
            assert "gemini-3.5-flash-lite".equals(winA) && "Phản hồi mượt mà!".equals(got[1])
                    : "Case A thought-stall must fall back to flash-lite: win=" + winA + " got=" + Arrays.toString(got);
            assert dtA < 1500L : "Case A fallback must be fast (<1.5s), took " + dtA + "ms";

            // Case B: HTTP 200 empty/inline-503 on model 0 -> falls back to model 1!
            mode.set(2);
            final String[] gotB = {null, null};
            String winB = VeloGemini.streamChain(base, "AQ.testKey12345678901234567890123456789012345", false,
                    chain, reqBody, null, 2000, 1000, 2000, new java.util.concurrent.atomic.AtomicBoolean(false),
                    new VeloGemini.StreamListener() {
                        @Override
                        public void onText(String fullText) {
                        }

                        @Override
                        public void onDone(String fullText, String model) {
                            gotB[0] = fullText;
                        }

                        @Override
                        public void onError(String message) {
                            gotB[1] = message;
                        }
                    });
            assert "gemini-3.5-flash-lite".equals(winB) && "Phản hồi mượt mà!".equals(gotB[0]) && gotB[1] == null
                    : "Case B empty SSE must fall back to flash-lite: win=" + winB + " got=" + Arrays.toString(gotB);

            // Case C: Non-SSE buffered JSON array on HTTP 200 -> parsed cleanly!
            mode.set(3);
            final String[] gotC = {null, null};
            String winC = VeloGemini.streamChain(base, "AQ.testKey12345678901234567890123456789012345", false,
                    Arrays.asList("gemini-3.5-flash-lite"), reqBody, null, 2000, 1000, 2000,
                    new java.util.concurrent.atomic.AtomicBoolean(false),
                    new VeloGemini.StreamListener() {
                        @Override
                        public void onText(String fullText) {
                        }

                        @Override
                        public void onDone(String fullText, String model) {
                            gotC[0] = fullText;
                        }

                        @Override
                        public void onError(String message) {
                            gotC[1] = message;
                        }
                    });
            assert "gemini-3.5-flash-lite".equals(winC) && "Trả lời JSON gộp chuẩn".equals(gotC[0])
                    : "Case C non-SSE JSON must parse: win=" + winC + " got=" + Arrays.toString(gotC);

            // Case D: cancelNow(cancel) disconnects hung socket immediately (< 800ms instead of 15s)
            mode.set(4);
            final java.util.concurrent.atomic.AtomicBoolean cancelD = new java.util.concurrent.atomic.AtomicBoolean(false);
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        Thread.sleep(90L);
                    } catch (InterruptedException e) {
                    }
                    VeloGemini.cancelNow(cancelD);
                }
            }).start();
            long tD = System.currentTimeMillis();
            VeloGemini.streamChain(base, "AQ.testKey12345678901234567890123456789012345", false,
                    chain, reqBody, null, 8000, 8000, 8000, cancelD,
                    new VeloGemini.StreamListener() {
                        @Override
                        public void onText(String fullText) {
                        }

                        @Override
                        public void onDone(String fullText, String model) {
                        }

                        @Override
                        public void onError(String message) {
                        }
                    });
            long dtD = System.currentTimeMillis() - tD;
            assert cancelD.get() && dtD < 1200L : "cancelNow must unblock hung HTTP socket immediately, took " + dtD + "ms";
        } finally {
            ss.close();
        }
    }

    static String read(String path) throws Exception {
        File f = new File(path);
        if (!f.isFile()) {
            f = new File(path.replaceFirst("^app/", ""));
        }
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }
}
