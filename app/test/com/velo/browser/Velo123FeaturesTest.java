package com.velo.browser;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.TimeZone;

/** 1.2.3: Trợ lý Velo (voice assistant, phone commands, Gemini chat) and the Âm thanh Velo studio. */
public class Velo123FeaturesTest {

    public static void main(String[] args) throws Exception {
        commandsOpen();
        commandsSearchAndYoutube();
        commandsAlarmTimerTorch();
        commandsStopAndChat();
        prompt();
        body();
        speakable();
        sources();
        history();
        fx();
        wiring();
        soundStudio();
        System.out.println("Velo123FeaturesTest OK");
    }

    static VeloAssistantCommands.Command p(String s) {
        return VeloAssistantCommands.parse(s);
    }

    static void commandsOpen() {
        VeloAssistantCommands.Command c = p("Mở YouTube");
        assert c != null && c.type == VeloAssistantCommands.OPEN && "https://m.youtube.com/".equals(c.url) : c;
        c = p("Velo ơi, mở Facebook giúp mình");
        assert c != null && c.type == VeloAssistantCommands.OPEN && c.url.contains("facebook") : c;
        assert "Facebook".equals(c.arg) : "target keeps its spelling: " + c.arg;
        c = p("vào vnexpress.net");
        assert c != null && "https://vnexpress.net".equals(c.url) : c;
        c = p("mở trang dantri.com.vn");
        assert c != null && "https://dantri.com.vn".equals(c.url) : c;
        c = p("Mở Zalo");
        assert c != null && c.type == VeloAssistantCommands.OPEN && c.url != null : "known site: " + c;
        c = p("mở ứng dụng Grab");
        assert c != null && c.type == VeloAssistantCommands.OPEN && c.url == null && "Grab".equals(c.arg)
                : "unknown name → installed app lookup: " + c;
        assert p("vào năm 1945 đã xảy ra chuyện gì ở Việt Nam") == null : "a long question is not a command";
        assert VeloAssistantCommands.fold("Đường Mở Ứng Dụng").equals("duong mo ung dung");
        assert VeloAssistantCommands.fold("Ơi").length() == 2 : "one char per char";
    }

    static void commandsSearchAndYoutube() {
        VeloAssistantCommands.Command c = p("Tìm kiếm giá vàng hôm nay");
        assert c != null && c.type == VeloAssistantCommands.SEARCH && "giá vàng hôm nay".equals(c.arg) : c;
        c = p("tìm quán phở ngon trên Google");
        assert c != null && c.type == VeloAssistantCommands.SEARCH && "quán phở ngon".equals(c.arg) : c;
        c = p("Phát bài Nơi này có anh");
        assert c != null && c.type == VeloAssistantCommands.YOUTUBE && "Nơi này có anh".equals(c.arg) : c;
        c = p("mở nhạc Sơn Tùng trên YouTube");
        assert c != null && c.type == VeloAssistantCommands.YOUTUBE && "Sơn Tùng".equals(c.arg) : c;
        c = p("xem Doraemon trên youtube");
        assert c != null && c.type == VeloAssistantCommands.YOUTUBE && "Doraemon".equals(c.arg) : c;
    }

    static void commandsAlarmTimerTorch() {
        VeloAssistantCommands.Command c = p("Đặt báo thức lúc 6 giờ 30 sáng");
        assert c != null && c.type == VeloAssistantCommands.ALARM && c.hour == 6 && c.minute == 30 : c;
        c = p("báo thức 7h");
        assert c != null && c.hour == 7 && c.minute == 0 : c;
        c = p("đặt báo thức 5 giờ chiều");
        assert c != null && c.hour == 17 : c;
        c = p("đặt báo thức 6 giờ rưỡi");
        assert c != null && c.hour == 6 && c.minute == 30 : c;
        c = p("đặt báo thức 6 giờ kém 15");
        assert c != null && c.hour == 5 && c.minute == 45 : c;
        c = p("đặt báo thức 11 giờ đêm");
        assert c != null && c.hour == 23 : c;
        c = p("báo thức sáu giờ");
        assert c != null && c.hour == 6 : "spoken numbers: " + c;
        assert p("đặt báo thức") == null : "no time → ask Gemini";

        c = p("Hẹn giờ 5 phút");
        assert c != null && c.type == VeloAssistantCommands.TIMER && c.seconds() == 300 : c;
        c = p("hẹn giờ 1 tiếng 30 phút");
        assert c != null && c.seconds() == 5400 : c;
        c = p("đếm ngược 45 giây");
        assert c != null && c.seconds() == 45 : c;
        c = p("hẹn giờ nửa tiếng");
        assert c != null && c.seconds() == 1800 : c;
        c = p("hẹn giờ mười lăm phút");
        assert c != null && c.seconds() == 900 : c;
        assert "1 tiếng 30 phút".equals(VeloAssistantCommands.durationLabel(5400));

        c = p("bật đèn pin");
        assert c != null && c.type == VeloAssistantCommands.TORCH && c.hour == 1 : c;
        c = p("Tắt đèn pin đi");
        assert c != null && c.type == VeloAssistantCommands.TORCH && c.hour == 0 : c;
    }

    static void commandsStopAndChat() {
        assert p("thôi").type == VeloAssistantCommands.STOP;
        assert p("Dừng lại.").type == VeloAssistantCommands.STOP;
        assert p("cảm ơn, tạm biệt").type == VeloAssistantCommands.BYE;
        assert p("Hôm nay thời tiết Hà Nội thế nào?") == null;
        assert p("Giải thích thuyết tương đối cho mình") == null;
        assert p("") == null && p(null) == null;
        String conf = VeloAssistantCommands.confirmation(p("đặt báo thức 6 giờ 5"), null);
        assert conf.contains("6:05") : conf;
    }

    static void prompt() {
        TimeZone tz = TimeZone.getTimeZone("Asia/Ho_Chi_Minh");
        long t = 1797292800000L; // 2026-12-15 07:00 +07
        String v = VeloAssistant.systemPrompt(t, tz, true, true);
        assert v.contains("15/12/2026") && v.contains("Thứ ba") : v;
        assert v.contains("ĐỌC THÀNH TIẾNG") && v.contains("Không dùng markdown") : "voice answers are short and plain";
        assert v.contains("Google Search");
        String txt = VeloAssistant.systemPrompt(t, tz, false, false);
        assert !txt.contains("ĐỌC THÀNH TIẾNG") && txt.contains("gạch đầu dòng") && txt.contains("không tra được web");
        assert VeloAssistant.greeting(7).equals("Chào buổi sáng") && VeloAssistant.greeting(21).equals("Chào buổi tối");
    }

    static void body() {
        List<VeloGemini.Turn> turns = new ArrayList<VeloGemini.Turn>();
        turns.add(new VeloGemini.Turn(true, "Xin chào \"Velo\""));
        turns.add(new VeloGemini.Turn(false, "Chào bạn!"));
        turns.add(new VeloGemini.Turn(true, "Hôm nay là thứ mấy?"));
        String b = VeloAssistant.buildBody("SYS", turns, true);
        Object root = MiniJson.parse(b);
        assert root != null : "valid JSON";
        assert "SYS".equals(MiniJson.str(MiniJson.path(root, "systemInstruction", "parts", 0, "text")));
        assert MiniJson.path(root, "tools", 0, "google_search") != null : "Google Search tool";
        assert MiniJson.arr(MiniJson.get(root, "contents")).size() == 3;
        assert "model".equals(MiniJson.str(MiniJson.path(root, "contents", 1, "role")));
        String plain = VeloAssistant.buildBody("SYS", turns, false);
        assert !plain.contains("google_search") : "fallback body has no tools";

        List<VeloGemini.Turn> many = new ArrayList<VeloGemini.Turn>();
        for (int i = 0; i < 60; i++) {
            many.add(new VeloGemini.Turn(i % 2 == 0, "câu " + i));
        }
        List<VeloGemini.Turn> w = VeloAssistant.window(many);
        assert w.size() <= VeloAssistant.MAX_TURNS && w.get(0).user : "window starts with a user turn";
        assert w.get(w.size() - 1).text.equals("câu 59") : "newest kept";
        List<VeloGemini.Turn> big = new ArrayList<VeloGemini.Turn>();
        StringBuilder huge = new StringBuilder();
        for (int i = 0; i < 30_000; i++) {
            huge.append('x');
        }
        big.add(new VeloGemini.Turn(true, huge.toString()));
        big.add(new VeloGemini.Turn(false, "ok"));
        big.add(new VeloGemini.Turn(true, "tiếp"));
        w = VeloAssistant.window(big);
        assert w.size() == 1 && w.get(0).text.equals("tiếp") : "an old huge turn is dropped";

        assert VeloGemini.retryWithoutTools(400) && VeloGemini.retryWithoutTools(429) && !VeloGemini.retryWithoutTools(500);
    }

    static void speakable() {
        String s = VeloAssistant.speakable("## Tóm tắt\n- **Hà Nội** hôm nay 18°C 🌤️\n- Xem [VnExpress](https://vnexpress.net/a) [1]\n"
                + "Chi tiết: https://example.com/x\n1. Mang áo khoác");
        assert !s.contains("**") && !s.contains("#") && !s.contains("http") && !s.contains("[1]") : s;
        assert !s.contains("🌤") : "no emoji in speech: " + s;
        assert s.contains("Hà Nội hôm nay 18°C.") : "bullets become sentences: " + s;
        assert s.contains("Xem VnExpress") && s.contains("Mang áo khoác") : s;
        List<String> paras = VeloAssistant.speechParagraphs("Một.\n\nHai");
        assert paras.size() == 2 && paras.get(1).equals("Hai");
        assert VeloAssistant.speakable(null).isEmpty();
    }

    static void sources() {
        String data = "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"x\"}]},\"groundingMetadata\":{"
                + "\"groundingChunks\":[{\"web\":{\"uri\":\"https://vertexaisearch.cloud.google.com/a\",\"title\":\"nchmf.gov.vn\"}},"
                + "{\"web\":{\"uri\":\"https://b.example/\",\"title\":\"\"}},{\"web\":{\"uri\":\"javascript:alert(1)\",\"title\":\"x\"}}]}}]}";
        List<String[]> src = VeloAssistant.parseSources(data);
        assert src.size() == 2 : "only http(s) sources";
        assert src.get(0)[0].equals("nchmf.gov.vn") && src.get(1)[0].equals("b.example") : "host when no title";
        List<String[]> into = new ArrayList<String[]>();
        VeloAssistant.mergeSources(into, src, 5);
        VeloAssistant.mergeSources(into, src, 5);
        assert into.size() == 2 : "no duplicates";
        assert VeloAssistant.parseSources("{\"candidates\":[]}").isEmpty();
    }

    static void history() {
        List<VeloGemini.Turn> turns = new ArrayList<VeloGemini.Turn>();
        turns.add(new VeloGemini.Turn(true, "Chào \"bạn\"\nnhé"));
        turns.add(new VeloGemini.Turn(false, "Chào!"));
        List<VeloGemini.Turn> back = VeloAssistant.historyFromJson(VeloAssistant.historyToJson(turns));
        assert back.size() == 2 && back.get(0).user && !back.get(1).user;
        assert back.get(0).text.equals("Chào \"bạn\"\nnhé");
        assert VeloAssistant.historyFromJson("garbage").isEmpty();
    }

    static void fx() throws Exception {
        assert VeloAssistantFx.levelFromRms(-10f) == 0f && VeloAssistantFx.levelFromRms(20f) == 1f;
        assert VeloAssistantFx.levelFromRms(3.5f) > 0.4f && VeloAssistantFx.levelFromRms(3.5f) < 0.6f;
        Velo121FeaturesTestAccess.noNewInDraw("VeloAssistantFx.java", "protected void onDraw(Canvas c)");
        Velo121FeaturesTestAccess.noNewInDraw("VeloAssistantFx.java", "public void draw(Canvas c)");
    }

    static void wiring() throws Exception {
        String mf = manifest();
        assert mf.contains("android.intent.action.ASSIST") : "selectable as the digital assistant";
        int a = mf.indexOf("VeloAssistantActivity\"");
        String act = mf.substring(a, mf.indexOf("</activity>", a));
        assert act.contains("taskAffinity=\"com.velo.browser.assistant\"") : "never brings the browser forward";
        assert act.contains("excludeFromRecents=\"true\"") && act.contains("VeloAssistantTheme");
        assert mf.contains("android.service.quicksettings.action.QS_TILE") && mf.contains("BIND_QUICK_SETTINGS_TILE");
        assert mf.contains("com.android.alarm.permission.SET_ALARM");
        assert mf.contains("android.intent.category.LAUNCHER\"/>\n        </intent>") : "launcher apps visible for \"mở <app>\"";

        String styles = res("values/styles.xml");
        assert styles.contains("VeloAssistantTheme") && styles.contains("windowIsTranslucent");
        assert res("values-night/styles.xml").contains("VeloAssistantTheme");
        assert res("values-v29/styles.xml").contains("VeloAssistantTheme");
        assert res("xml/shortcuts.xml").contains("VeloAssistantActivity");

        String as = src("VeloAssistantActivity.java");
        assert as.contains("WindowInsets.Type.ime()") : "the card rides above the keyboard";
        assert as.contains("hideSoftInputFromWindow(input.getWindowToken(), 0)") : "keyboard goes down after sending";
        assert !as.contains("fullScroll(") : "fullScroll moves focus away from the question box";
        assert as.contains("RECORD_AUDIO") && as.contains("onRequestPermissionsResult");
        assert as.contains("VeloAssistantCommands.parse(") && as.contains("VeloGemini.stream(app, body, fallback");
        assert as.contains("isContinuous(") && as.contains("startListening()") : "hands-free conversation";
        assert as.contains("onStop()") && as.contains("ear.cancel()") : "the mic stops when the assistant leaves";

        String sheet = src("VeloGeminiSheet.java");
        assert sheet.contains("VeloAssistantActivity.launchForPage(act, page, host)") : "page questions use the assistant UI";
        assert sheet.contains("clearPrimaryClip") || sheet.contains("ClipData.newPlainText(\"\", \"\")");

        String g = src("VeloGemini.java");
        assert g.contains("default void onSources(") && g.contains("retryWithoutTools(code)");

        String browser = src("VeloBrowserActivity.java");
        assert browser.contains("case OverflowMenu.ACTION_ASSISTANT") && browser.contains("onOpenAssistant()");
        assert src("SiteCardMenu.java").contains("\"Trợ lý Velo\"");
        assert src("NewTabPageView.java").contains("listener.onOpenAssistant()");
        String settings = src("VeloSettingsActivity.java");
        assert settings.contains("openAssistantSettings(") && settings.contains("requestPinShortcut(");
        assert VeloIcons.allPathsForTest().containsKey("ASSISTANT");
    }

    static void soundStudio() throws Exception {
        String s = src("VeloAudioDspSheet.java");
        Velo121FeaturesTestAccess.noNewInDraw("VeloAudioDspSheet.java", "protected void onDraw(Canvas c)");
        assert s.contains("APPLY_THROTTLE_MS") && s.contains("main.postDelayed(applyNow, APPLY_THROTTLE_MS)")
                : "dragging applies the DSP at most every 70 ms";
        assert s.contains("\"Cân bằng\", \"Âm trầm\", \"Không gian\", \"Tinh chỉnh\"");
        assert s.contains("class AuroraEq") && s.contains("class PresetCard") && s.contains("class GlowSwitch");
        assert VeloAudioDspSheet.stepIndex(0f) == 30 && VeloAudioDspSheet.stepIndex(15f) == 60
                && VeloAudioDspSheet.stepIndex(-40f) == 0;
        for (String id : VeloAudioDsp.PRESET_IDS) {
            assert VeloAudioDsp.presetCurve(VeloAudioDsp.PROFILE_K90PM, id).length == 10;
        }
    }

    // ------------------------------------------------------------------ helpers

    static String src(String name) throws Exception {
        File f = new File("app/src/com/velo/browser/" + name);
        if (!f.isFile()) {
            f = new File("src/com/velo/browser/" + name);
        }
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    static String res(String name) throws Exception {
        File f = new File("app/res/" + name);
        if (!f.isFile()) {
            f = new File("res/" + name);
        }
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    static String manifest() throws Exception {
        File f = new File("app/AndroidManifest.xml");
        if (!f.isFile()) {
            f = new File("AndroidManifest.xml");
        }
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    /** Same rule as Velo121FeaturesTest: no "new " inside any method with this signature. */
    static final class Velo121FeaturesTestAccess {
        static void noNewInDraw(String file, String sig) throws Exception {
            String s = src(file);
            int idx = 0;
            int count = 0;
            while ((idx = s.indexOf(sig, idx)) >= 0) {
                int open = s.indexOf('{', idx);
                int depth = 1;
                int p = open + 1;
                while (p < s.length() && depth > 0) {
                    char ch = s.charAt(p++);
                    if (ch == '{') {
                        depth++;
                    } else if (ch == '}') {
                        depth--;
                    }
                }
                String body = s.substring(open, p);
                assert !body.contains("new ") : file + ": allocation in " + sig;
                count++;
                idx = p;
            }
            assert count > 0 : "missing " + sig + " in " + file;
        }
    }
}
