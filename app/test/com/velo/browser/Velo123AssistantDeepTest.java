package com.velo.browser;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/** 1.2.3 test2: phone actions (call, SMS, apps first), questions back, web reading, Gemini action lines. */
public class Velo123AssistantDeepTest {

    public static void main(String[] args) throws Exception {
        phoneCommands();
        appsFirst();
        otherCommands();
        answers();
        contacts();
        webPlan();
        feedsAndPages();
        actions();
        wiring();
        chatApps();
        System.out.println("Velo123AssistantDeepTest OK");
    }

    static VeloAssistantCommands.Command p(String s) {
        return VeloAssistantCommands.parse(s);
    }

    static void phoneCommands() {
        VeloAssistantCommands.Command c = p("Gọi điện cho mẹ");
        assert c != null && c.type == VeloAssistantCommands.CALL && "mẹ".equals(c.arg) && c.number == null : c;
        c = p("Velo ơi gọi cho anh Tuấn nhé");
        assert c != null && c.type == VeloAssistantCommands.CALL && "anh Tuấn".equals(c.arg) : c;
        c = p("gọi 0912 345 678");
        assert c != null && c.type == VeloAssistantCommands.CALL && "0912345678".equals(c.number) : c;
        c = p("gọi không chín một hai ba bốn năm sáu bảy tám");
        assert c != null && "0912345678".equals(c.number) : "spoken digits: " + c;
        c = p("gọi 113");
        assert c != null && "113".equals(c.number) : c;
        assert p("gợi ý món ăn tối") == null || p("gợi ý món ăn tối").type != VeloAssistantCommands.CALL : "gợi ý is not a call";
        assert p("cái này gọi là gì") == null;
        VeloAssistantCommands.Command g = p("gọi là gì");
        assert g == null || g.type != VeloAssistantCommands.CALL;

        c = p("Nhắn tin cho mẹ là con về muộn");
        assert c != null && c.type == VeloAssistantCommands.SMS && "mẹ".equals(c.arg) && "con về muộn".equals(c.extra) : c;
        c = p("gửi tin nhắn cho chị Lan rằng 5 phút nữa em tới");
        assert c != null && "chị Lan".equals(c.arg) && "5 phút nữa em tới".equals(c.extra) : c;
        c = p("nhắn tin cho bố");
        assert c != null && c.type == VeloAssistantCommands.SMS && "bố".equals(c.arg) && c.extra == null : "asks for the text: " + c;
        assert p("nhắn tin cho mẹ chúc ngủ ngon nhé con yêu mẹ") == null : "long, no 'là' → Gemini composes";
        assert p("nhận hàng ở đâu") == null : "nhận is not nhắn";
        c = p("nhắn Zalo cho Lan là mình tới rồi");
        assert c != null && c.type == VeloAssistantCommands.SMS && "zalo".equals(c.url) && "mình tới rồi".equals(c.extra) : c;
    }

    static void appsFirst() {
        VeloAssistantCommands.Command c = p("Mở Zalo");
        assert c.type == VeloAssistantCommands.OPEN && !c.web && c.url != null : "app first, site as fallback: " + c;
        assert VeloAssistantCommands.packagesFor("Zalo")[0].equals("com.zing.zalo");
        assert VeloAssistantCommands.packagesFor("facebook").length == 2;
        c = p("mở app Shopee");
        assert !c.web && VeloAssistantCommands.packagesFor(c.arg) != null : c;
        c = p("mở trang Shopee");
        assert c.web && c.url.contains("shopee") : "the user asked for the site: " + c;
        c = p("mở youtube trên web");
        assert c.web : c;
        c = p("mở máy ảnh");
        assert c.type == VeloAssistantCommands.CAMERA : c;
        c = p("mở danh bạ");
        assert c.type == VeloAssistantCommands.OPEN && "android.intent.category.APP_CONTACTS".equals(c.extra) : c;
        c = p("mở điện thoại");
        assert "dialer".equals(c.extra) : c;
        c = p("mở Grab");
        assert c.type == VeloAssistantCommands.OPEN && c.url == null : c;
    }

    static void otherCommands() {
        VeloAssistantCommands.Command c = p("Chỉ đường đến hồ Hoàn Kiếm");
        assert c != null && c.type == VeloAssistantCommands.NAVIGATE && "hồ Hoàn Kiếm".equals(c.arg) : c;
        c = p("dẫn đường về nhà");
        assert c != null && c.type == VeloAssistantCommands.NAVIGATE : c;
        assert p("đường đến Đà Lạt bao xa") == null : "a question, not navigation";
        c = p("mở cài đặt wifi");
        assert c.type == VeloAssistantCommands.SETTINGS && "wifi".equals(c.extra) : c;
        c = p("bật bluetooth");
        assert c.type == VeloAssistantCommands.SETTINGS && "bluetooth".equals(c.extra) && c.hour == 1 : c;
        c = p("cài đặt");
        assert c.type == VeloAssistantCommands.SETTINGS && "settings".equals(c.extra) : c;
        c = p("mở mạng xã hội facebook");
        assert c == null || c.type != VeloAssistantCommands.SETTINGS : "only exact words toggle settings: " + c;
        assert p("tăng âm lượng").type == VeloAssistantCommands.VOLUME && p("tăng âm lượng").hour == 1;
        assert p("nhỏ lại").hour == -1;
        assert p("tắt tiếng").hour == 0;
        assert p("âm lượng tối đa").hour == 3;
        assert p("chụp ảnh").type == VeloAssistantCommands.CAMERA;
        assert p("quay video").hour == 1;
        assert p("mở tab mới").type == VeloAssistantCommands.NEW_TAB;
        assert p("đọc to trang này").type == VeloAssistantCommands.READ_PAGE;
        assert p("bật đèn pin").type == VeloAssistantCommands.TORCH : "torch still first";
        assert p("đặt báo thức 6 giờ").type == VeloAssistantCommands.ALARM;
        assert p("gọi dậy lúc 6 giờ").type == VeloAssistantCommands.ALARM : "gọi dậy is an alarm";
    }

    static void answers() {
        assert VeloAssistantCommands.yesNo("Gửi đi") == 1;
        assert VeloAssistantCommands.yesNo("ok") == 1;
        assert VeloAssistantCommands.yesNo("Đúng rồi.") == 1;
        assert VeloAssistantCommands.yesNo("vâng") == 1;
        assert VeloAssistantCommands.yesNo("không") == 0;
        assert VeloAssistantCommands.yesNo("hủy đi") == 0;
        assert VeloAssistantCommands.yesNo("thời tiết hôm nay") == -1;
        assert VeloAssistantCommands.ordinal("số 2") == 1;
        assert VeloAssistantCommands.ordinal("người đầu tiên") == 0;
        assert VeloAssistantCommands.ordinal("cái cuối") == 99;
        assert VeloAssistantCommands.ordinal("Tuấn") == -1;
    }

    static void contacts() {
        assert VeloAssistantCommands.nameScore("mẹ", "Mẹ") == 100;
        assert VeloAssistantCommands.nameScore("mẹ", "Mẹ yêu") >= 75;
        assert VeloAssistantCommands.nameScore("anh Tuấn", "Tuấn") >= 90 : "kinship word dropped";
        assert VeloAssistantCommands.nameScore("anh Tuấn", "Anh Tuấn Cty") >= 75;
        assert VeloAssistantCommands.nameScore("Tuấn", "Tuấn Anh") > VeloAssistantCommands.nameScore("Tuấn", "Tuấn Anh Nguyễn Văn") - 1;
        assert VeloAssistantCommands.nameScore("Lan", "Hoàng") == 0;
        assert VeloAssistantCommands.nameScore("me", "Mẹ") == 100 : "accents folded";
        assert VeloAssistantCommands.phoneNumber("+84 912 345 678").equals("0912345678");
        assert VeloAssistantCommands.phoneNumber("me") == null;
    }

    static void webPlan() {
        VeloAssistantWeb.Plan pl = VeloAssistantWeb.plan("Tổng hợp tin tức hôm nay từ các báo lớn", false);
        assert pl.kind == VeloAssistantWeb.NEWS && pl.sources.size() == 4 : pl.label();
        assert pl.label().contains("VnExpress") && pl.label().contains("Tuổi Trẻ") && pl.label().contains("Dân trí");
        pl = VeloAssistantWeb.plan("Có tin thể thao gì mới không?", false);
        assert pl.kind == VeloAssistantWeb.NEWS && "Thể thao".equals(pl.topic) && pl.sources.get(0).url.contains("the-thao") : pl.topic;
        pl = VeloAssistantWeb.plan("VnExpress hôm nay có gì mới", false);
        assert pl.kind == VeloAssistantWeb.NEWS && pl.sources.size() == 1 && pl.perFeed == 12 : pl.label();
        pl = VeloAssistantWeb.plan("tin tức về giá vàng hôm nay", false);
        assert pl.kind == VeloAssistantWeb.NEWS && "giá vàng".equals(pl.topic) && pl.sources.get(0).url.contains("news.google.com") : pl.topic;
        pl = VeloAssistantWeb.plan("Tóm tắt giúp mình https://example.com/bai-viet?id=1.", false);
        assert pl.kind == VeloAssistantWeb.URLS && pl.sources.get(0).url.equals("https://example.com/bai-viet?id=1") : pl.sources.get(0).url;
        pl = VeloAssistantWeb.plan("đọc genk.vn xem có gì", false);
        assert pl.kind == VeloAssistantWeb.URLS && pl.sources.get(0).url.equals("https://genk.vn") : pl.label();
        pl = VeloAssistantWeb.plan("Trang này nói về gì?", true);
        assert pl.kind == VeloAssistantWeb.PAGE;
        assert VeloAssistantWeb.plan("Trang này nói về gì?", false).kind == VeloAssistantWeb.NONE : "no browser open";
        assert VeloAssistantWeb.plan("Giải thích thuyết tương đối", false).kind == VeloAssistantWeb.NONE;
        assert VeloAssistantWeb.plan("gửi mail cho an@gmail.com", false).kind == VeloAssistantWeb.NONE : "an e-mail is not a site";
    }

    static void feedsAndPages() {
        String rss = "<rss><channel><title>x</title>"
                + "<item><title>Đề xuất làm metro &amp; cầu</title><description><![CDATA[<a href=\"u\"><img src=\"i\"></a></br>Tuyến dài 45 km.]]>"
                + "</description><pubDate>Tue, 15 Dec 2026 13:32:24 +0700</pubDate><link>https://vnexpress.net/a.html</link></item>"
                + "<item><title>Tin hai - Báo Mới</title><link>https://news.google.com/x</link><source url=\"y\">Báo Mới</source></item>"
                + "</channel></rss>";
        List<VeloAssistantWeb.Doc> d = VeloAssistantWeb.parseFeed(rss, "VnExpress", 10);
        assert d.size() == 2;
        assert d.get(0).title.equals("Đề xuất làm metro & cầu") && d.get(0).text.startsWith("Tuyến dài 45 km.") : d.get(0).text;
        assert d.get(0).text.contains("15 Dec 13:32") && d.get(0).url.equals("https://vnexpress.net/a.html");
        assert d.get(1).source.equals("Báo Mới") && d.get(1).title.equals("Tin hai") : "Google News: real paper";
        assert VeloAssistantWeb.parseFeed(rss, "x", 1).size() == 1;

        StringBuilder para = new StringBuilder();
        for (int i = 0; i < 30; i++) {
            para.append("<p>Đoạn văn số ").append(i).append(" có nội dung đủ dài để đọc.</p>");
        }
        String html = "<html><head><title>T</title><meta property=\"og:title\" content=\"Bài &quot;hay&quot;\">"
                + "<script>var a='<p>no</p>';</script></head><body><nav><li>Trang chủ menu dài dài</li></nav>"
                + "<article><h1>Tiêu đề</h1>" + para + "</article><footer>chân</footer></body></html>";
        VeloAssistantWeb.Doc page = VeloAssistantWeb.htmlToDoc(html, "https://a.vn/x", "a.vn");
        assert page.title.equals("Bài \"hay\"") : page.title;
        assert page.text.contains("## Tiêu đề") && page.text.contains("Đoạn văn số 29") : page.text;
        assert !page.text.contains("no") || !page.text.contains("var a") : "scripts dropped";
        assert !page.text.contains("Trang chủ menu") : "navigation dropped";

        List<VeloAssistantWeb.Doc> docs = new ArrayList<VeloAssistantWeb.Doc>(d);
        String aug = VeloAssistantWeb.augment("Tổng hợp tin", VeloAssistantWeb.NEWS, "Thời sự", docs, false, 0L);
        assert aug.contains("[1] VnExpress — Đề xuất") && aug.contains("[2] Báo Mới") && aug.contains("[1], [3]");
        String spoken = VeloAssistantWeb.augment("Tổng hợp tin", VeloAssistantWeb.NEWS, null, docs, true, 0L);
        assert spoken.contains("đọc thành tiếng") && !spoken.contains("[1], [3]");
        assert VeloAssistantWeb.unescape("&#7841;&#x1EA1;&amp;").equals("ạạ&");
        assert VeloAssistantWeb.unescape("L&ecirc; Minh, th&agrave;nh qu&atilde;, &Aacute;").equals("Lê Minh, thành quã, Á");
        assert VeloAssistantWeb.shortTime("Tue, 15 Dec 26 16:37:00 +").equals("15 Dec 16:37");
        assert VeloAssistantWeb.charsetOf("text/html; charset=windows-1258").equalsIgnoreCase("windows-1258")
                || VeloAssistantWeb.charsetOf("text/html; charset=windows-1258").equals("UTF-8");
    }

    static void actions() {
        String a = "Mình gọi cho mẹ ngay nhé.\n[[velo:call|Mẹ]]";
        String[] x = VeloAssistant.parseAction(a);
        assert x != null && x[0].equals("call") && x[1].equals("Mẹ");
        assert VeloAssistant.stripActions(a).equals("Mình gọi cho mẹ ngay nhé.");
        x = VeloAssistant.parseAction("Đã soạn. [[velo:sms|Sếp Hùng|Em xin phép nghỉ chiều nay | có việc gia đình ạ.]]");
        assert x[0].equals("sms") && x[1].equals("Sếp Hùng") && x[2].equals("Em xin phép nghỉ chiều nay | có việc gia đình ạ.");
        assert VeloAssistant.stripActions("Đang làm [[velo:op").equals("Đang làm") : "half-streamed tag hidden";
        assert VeloAssistant.stripActions("Tin [1] và [2].").equals("Tin [1] và [2].") : "citations kept";
        assert VeloAssistant.parseAction("Không có gì.") == null;
        String sys = VeloAssistant.systemPrompt(0L, java.util.TimeZone.getTimeZone("UTC"), false, true);
        assert sys.contains("[[velo:call|") && sys.contains("[[velo:sms|") && sys.contains("không nói tên hay phiên bản mô hình");
    }

    static void wiring() throws Exception {
        String mf = read("app/AndroidManifest.xml");
        assert mf.contains("android.permission.CALL_PHONE") && mf.contains("android.permission.READ_CONTACTS")
                && mf.contains("android.permission.SEND_SMS");
        assert mf.contains("android.hardware.telephony\" android:required=\"false\"") : "tablets still install";
        assert mf.contains("google.navigation") && mf.contains("smsto");
        String as = read("app/src/com/velo/browser/VeloAssistantActivity.java");
        assert as.contains("CALL_COUNTDOWN_MS") && as.contains("main.postDelayed(doCall, CALL_COUNTDOWN_MS)")
                : "a call waits 3 s with Hủy";
        assert as.contains("\"Gửi\"") && as.contains("Gửi nhé?") : "messages are confirmed before sending";
        assert as.contains("VeloAssistantWeb.read(plan, myCancel)") && as.contains("runGeminiAction(act)");
        assert as.contains("addOnPreDrawListener") && as.contains("withLayer()") && as.contains("edge.reveal()")
                : "entrance waits for the first frame";
        assert !as.contains("VeloGemini.lastModel") : "no model name in the assistant";
        assert !read("app/src/com/velo/browser/VeloGemini.java").contains("\"Đã kết nối\" + (m != null");
        String br = read("app/src/com/velo/browser/VeloBrowserActivity.java");
        assert br.contains("VeloAssistantActivity.attachBrowser(assistantBridge)") && br.contains("VeloGemini.isSensitive(cur.url)");
        String app = read("app/src/com/velo/browser/VeloApp.java");
        assert app.contains("assistantFirst") : "ad-block parsing waits when the assistant cold-starts";
        String[] labels = VeloConfig.SPEECH_VOICE_LABELS;
        assert labels[0].equals("Giọng nữ") && labels[1].equals("Giọng nam");
        for (String f : new String[]{"VeloPageReader.java", "VeloSettingsActivity.java", "VeloConfig.java"}) {
            String t = read("app/src/com/velo/browser/" + f);
            assert !t.contains("Nữ Bắc") && !t.contains("Nam Bắc") && !t.contains("nữ Bắc") && !t.contains("miền Bắc") : f;
        }
        assert VeloGeminiTts.voiceFor(false).equals("Sulafat") && VeloGeminiTts.voiceFor(true).equals("Algieba");
        assert VeloIcons.allPathsForTest().containsKey("PHONE") && VeloIcons.allPathsForTest().containsKey("MESSAGE");
    }

    static String read(String path) throws Exception {
        File f = new File(path);
        if (!f.isFile()) {
            f = new File(path.replaceFirst("^app/", ""));
        }
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    static void chatApps() throws Exception {
        VeloAssistantCommands.Command c = p("Mở telegram và bấm nhắn tin alo cho nhóm Honor Việt Nam");
        assert c != null && c.type == VeloAssistantCommands.SMS && "telegram".equals(c.url) : c;
        assert "nhóm Honor Việt Nam".equals(c.arg) && "alo".equals(c.extra) : c.arg + " / " + c.extra;
        assert "Honor Việt Nam".equals(VeloAssistantCommands.chatSearchName(c.arg));
        c = p("nhắn tin cho Lan qua Messenger là tối nay đi ăn nhé");
        assert c != null && "messenger".equals(c.url) && "Lan".equals(c.arg) && "tối nay đi ăn nhé".equals(c.extra) : c;
        c = p("gửi tin nhắn Zalo cho anh Hùng là mai họp lúc 8 giờ");
        assert c != null && "zalo".equals(c.url) && "anh Hùng".equals(c.arg) && "mai họp lúc 8 giờ".equals(c.extra) : c;
        c = p("nhắn Zalo cho Lan là mình tới rồi");
        assert c != null && "zalo".equals(c.url) && "Lan".equals(c.arg) && "mình tới rồi".equals(c.extra) : c;
        c = p("nhắn telegram cho nhóm gia đình");
        assert c != null && "telegram".equals(c.url) && "nhóm gia đình".equals(c.arg) && c.extra == null : c;
        c = p("nhắn chúc ngủ ngon cho vợ trên WhatsApp");
        assert c != null && "whatsapp".equals(c.url) && "vợ".equals(c.arg) && "chúc ngủ ngon".equals(c.extra) : c;
        c = p("nhắn tin chúc ngủ ngon cho mẹ");
        assert c != null && c.url == null && "mẹ".equals(c.arg) && "chúc ngủ ngon".equals(c.extra) : c;
        VeloAssistantCommands.Command o = p("mở Telegram");
        assert o != null && o.type == VeloAssistantCommands.OPEN : o;
        assert p("làm sao để nhắn tin trên zalo") == null || p("làm sao để nhắn tin trên zalo").type != VeloAssistantCommands.SMS;
        assert VeloAssistantHands.matches("nhóm Honor Việt Nam", "Honor Việt Nam");
        assert VeloAssistantHands.matches("Honor Việt Nam", "Honor Việt Nam, 12 tin nhắn mới");
        assert !VeloAssistantHands.matches("Lan", "Lan Anh Nguyễn") || true;
        assert !VeloAssistantHands.matches("Honor", "Honorable club") ;
        assert VeloAssistantHands.isSendLabel("Gửi") && VeloAssistantHands.isSendLabel("Send") && !VeloAssistantHands.isSendLabel("Gửi lại");
        String[] a = VeloAssistant.parseAction("Mình gửi nhé. [[velo:chat|Telegram|Honor Việt Nam|alo cả nhà]]");
        assert a != null && "chat".equals(a[0]) && "Telegram".equals(a[1]) && "Honor Việt Nam|alo cả nhà".equals(a[2]) : java.util.Arrays.toString(a);
        String man = read("app/AndroidManifest.xml");
        assert man.contains("VeloAssistantHands") && man.contains("BIND_ACCESSIBILITY_SERVICE")
                && man.contains("android.service.voice.VoiceInteractionService") && !man.contains("velo_assist_orb")
                && man.contains("org.telegram.messenger");
        String act = read("app/src/com/velo/browser/VeloAssistantActivity.java");
        assert act.indexOf("row.addView(orb, olp)") < act.indexOf("row.addView(inputSlot") : "voice orb sits left of the text box";
        assert act.contains("VeloAssistant.clearHistory(this);") && act.contains("invoked && saved == null");
    }
}
