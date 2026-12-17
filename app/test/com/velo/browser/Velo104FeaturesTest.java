package com.velo.browser;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;

/** 1.0.4: listening tools, toolbar tab swipe + undo close, reader view, element zapper, save page. */
public class Velo104FeaturesTest {

    private static final String SRC = "app/src/com/velo/browser/";

    public static void main(String[] args) throws Exception {
        testMediaFxHelpers();
        testMediaFxScriptSafety();
        testHoldForDoubleSpeedAndSpeedButton();
        testToolbarSwipeTarget();
        testUndoCloseWiring();
        testReaderChunksAndScript();
        testZapperRules();
        testOfflinePages();
        testMenuAndManifest();
        testBuildScriptRGlob();
        System.out.println("ALL_VELO_104_FEATURES_TESTS_PASSED");
    }

    private static String src(String name) throws Exception {
        return new String(Files.readAllBytes(new File(SRC + name).toPath()), StandardCharsets.UTF_8);
    }

    private static String file(String path) throws Exception {
        return new String(Files.readAllBytes(new File(path).toPath()), StandardCharsets.UTF_8);
    }

    private static void testMediaFxHelpers() {
        assert VeloMediaFx.sanitizeBoost(150) == 150 && VeloMediaFx.sanitizeBoost(125) == 125;
        assert VeloMediaFx.sanitizeBoost(300) == 100 && VeloMediaFx.sanitizeBoost(0) == 100 : "only offered values";
        assert VeloMediaFx.rateIndex(1f) == 1 && VeloMediaFx.rateIndex(2f) == 4 && VeloMediaFx.rateIndex(1.3f) == 2;
        assert VeloMediaFx.remainingLabel(0L).isEmpty();
        assert VeloMediaFx.remainingLabel(1_000L).equals("còn 1 phút") : "rounds up, never 0";
        assert VeloMediaFx.remainingLabel(23 * 60_000L).equals("còn 23 phút");
        assert VeloMediaFx.remainingLabel(90 * 60_000L).equals("còn 1 giờ 30 phút");
        assert VeloMediaFx.isTrackFinished(false, 199.0, 200.0);
        assert !VeloMediaFx.isTrackFinished(true, 200.0, 200.0) : "still playing";
        assert !VeloMediaFx.isTrackFinished(false, 50.0, 200.0) : "user pause mid-track";
        assert !VeloMediaFx.isTrackFinished(false, 10.0, 0.0) : "live stream has no end";
        assert VeloMediaFx.SLEEP_MINUTES.length == VeloMediaFx.SLEEP_LABELS.length;
        assert VeloMediaFx.RATES.length == VeloMediaFx.RATE_LABELS.length;
        assert VeloMediaFx.BOOSTS.length == VeloMediaFx.BOOST_LABELS.length;
    }

    private static void testMediaFxScriptSafety() throws Exception {
        String core = VeloMediaFx.installCore();
        assert !core.contains(".innerHTML");
        assert core.contains("if(!window.__veloFx)") : "installed once per document";
        // boost must never route media the page cannot read (cross-origin without CORS plays silence)
        assert core.contains("function canRoute(el)") && core.contains("origin===d.location.origin")
                && core.contains("el.crossOrigin!=null") && core.contains("/^(blob|data):/i");
        assert core.contains("ctx.state!=='running'") : "never connect a suspended AudioContext";
        assert core.contains("createDynamicsCompressor") : "limiter against clipping";
        assert core.indexOf("canRoute(el)") < core.indexOf("createMediaElementSource");
        assert VeloMediaFx.PAUSE_ALL_JS.contains("__veloMediaCmd('pause'") : "pause marks an explicit pause";
        String ms = src("VeloMediaService.java");
        assert ms.contains("VeloMediaFx.onMediaInfo(info)") && ms.contains("VeloMediaFx.notificationLabel()");
        String fx = src("VeloMediaFx.java");
        assert !fx.contains("new Handler(Looper.getMainLooper());\n    private static final") : "lazy handler";
        assert fx.contains("Math.min(left, 30_000L)") : "sleep timer re-checks elapsed time";
        String act = src("VeloBrowserActivity.java");
        assert act.contains("VeloMediaFx.pageScript(this)") : "boost/audio-only re-applied on new pages";
    }

    private static void testHoldForDoubleSpeedAndSpeedButton() {
        String js = VeloVideoScriptBuilder.buildContentScript("tok", true, true, "");
        assert !js.contains(".innerHTML");
        assert js.contains("lpOn=true") && js.contains("lpVid.playbackRate=lpPrev>2?lpPrev:2") : "hold = 2x";
        assert js.contains("function endHold(){clearTimeout(lpT);lpT=null;lpWatch(null);if(!lpOn)return;lpOn=false;try{if(lpVid)lpVid.playbackRate=lpPrev;")
                : "release restores the previous rate";
        assert js.contains("clearTimeout(lpT);skOn=true;") : "a swipe-to-seek cancels the hold";
        assert js.contains("if(lpOn){endHold();if(ev&&ev.cancelable)ev.preventDefault();skBlockClickUntil=")
                : "releasing a hold must not toggle play/pause";
        assert js.contains("'contextmenu'") : "no link menu while holding";
        assert js.contains("bar.appendChild(spd);bar.__spd=spd;") && js.contains("var RS=[1,1.25,1.5,2,0.75]");
        assert js.indexOf("if(!BAR_ON)return;") < js.indexOf("bar.appendChild(spd)")
                : "speed button lives on the video bar only (off with the bar)";
    }

    private static void testToolbarSwipeTarget() throws Exception {
        assert ToolbarSwipeController.swipeTargetIndex(0, 3, -50f) == 1 : "swipe left = next";
        assert ToolbarSwipeController.swipeTargetIndex(1, 3, 50f) == 0 : "swipe right = previous";
        assert ToolbarSwipeController.swipeTargetIndex(2, 3, -50f) == -1 : "no wrap at the end";
        assert ToolbarSwipeController.swipeTargetIndex(0, 3, 50f) == -1 : "no wrap at the start";
        String a = src("VeloBrowserActivity.java");
        assert a.contains("public boolean dispatchTouchEvent(MotionEvent ev)");
        assert a.contains("cancel.setAction(MotionEvent.ACTION_CANCEL);") : "toolbar buttons get a cancel";
        assert a.contains("tabSwitcherOverlay.getVisibility() != View.VISIBLE")
                && a.contains("activeCustomVideoView == null && !isInPipCompat()");
    }

    private static void testUndoCloseWiring() throws Exception {
        String a = src("VeloBrowserActivity.java");
        int close = a.indexOf("private void closeTabAt(int index)");
        int end = a.indexOf("private static final class ClosedTab");
        assert close > 0 && end > close;
        String body = a.substring(close, end);
        assert body.contains("new ClosedTab(removed, index)") && body.contains("showUndoBar(\"Đã đóng tab\"");
        assert body.indexOf("new ClosedTab") < body.indexOf("retireClosedWebView(removed)") : "scroll read before destroy";
        assert a.contains("showUndoBar(message, actionLabel, undo, UndoBar.DEFAULT_MS);")
                && src("UndoBar.java").contains("DEFAULT_MS = 5000L") && src("UndoBar.java").contains("parent.postDelayed(timeout, showMs)")
                : "5 s undo window";
        assert a.contains("t.pendingScrollY = c.scrollY;");
    }

    private static void testReaderChunksAndScript() {
        List<String> one = VeloReader.speechChunks("Xin chào.", 100);
        assert one.size() == 1 && one.get(0).equals("Xin chào.");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 40; i++) {
            sb.append("Câu số ").append(i).append(" nói về thời tiết hôm nay. ");
        }
        List<String> parts = VeloReader.speechChunks(sb.toString(), 200);
        assert parts.size() > 1;
        int total = 0;
        for (String p : parts) {
            assert p.length() <= 200 : p.length();
            assert p.endsWith(".") : "cut at sentence end: " + p;
            total += p.length();
        }
        assert total > sb.length() - parts.size() * 2 - 2 : "nothing lost";
        List<String> noStop = VeloReader.speechChunks(new String(new char[450]).replace('\0', 'a'), 200);
        assert noStop.size() == 3 && noStop.get(0).length() == 200 : "hard cut without spaces";
        assert VeloReader.speechChunks(null, 100).isEmpty();
        String js = VeloReader.EXTRACT_JS;
        assert !js.contains(".innerHTML") && !js.contains("appendChild") && !js.contains("removeChild")
                : "reader extraction must not touch the page";
        assert js.contains("MAXC=200000") : "bounded result size";
        VeloReader.Article a = new VeloReader.Article();
        a.lead = "abc";
        a.blocks.add(new VeloReader.Block('p', "12345"));
        a.blocks.add(new VeloReader.Block('i', "https://x.vn/a.jpg"));
        assert a.textChars() == 8 : "images do not count as text";
    }

    private static void testZapperRules() throws Exception {
        assert VeloZapper.ruleHost("https://www.vnexpress.net/a.html").equals("vnexpress.net");
        assert VeloZapper.ruleHost("https://m.tuoitre.vn/").equals("m.tuoitre.vn");
        assert VeloZapper.ruleHost("velo://newtab").isEmpty();
        assert "vnexpress.net##div#main > div.ad-box".equals(VeloZapper.buildRule("vnexpress.net", "div#main > div.ad-box"));
        assert VeloZapper.buildRule("vnexpress.net", "ul.list > li.item:nth-of-type(2)") != null;
        assert VeloZapper.buildRule("vnexpress.net", "div{color:red}") == null : "no CSS injection";
        assert VeloZapper.buildRule("vnexpress.net", "div:has-text(x)") == null : "extended syntax rejected";
        assert VeloZapper.buildRule("vnexpress.net", "a\nb") == null;
        assert VeloZapper.buildRule("", "div") == null;
        String r = "vnexpress.net##div.ad";
        String once = VeloZapper.appendRule("! mine\n||ads.vn^", r);
        assert once.equals("! mine\n||ads.vn^\n" + r + "\n") : once;
        assert VeloZapper.appendRule(once, r).equals(once) : "no duplicates";
        assert VeloZapper.removeRule(once, r).equals("! mine\n||ads.vn^\n") : VeloZapper.removeRule(once, r);
        assert VeloZapper.unquote("\"div#a \\u003E p\"").equals("div#a > p");
        assert VeloZapper.unquote("null").isEmpty();
        // a saved rule really hides the element on that site only
        ShieldsMatcher m = new ShieldsMatcher();
        m.loadRulesFromString("vnexpress.net##ul.list > li.item:nth-of-type(2)\n", true);
        assert m.buildCosmeticCss("https://vnexpress.net/x", false).contains("ul.list > li.item:nth-of-type(2)");
        assert !m.buildCosmeticCss("https://tuoitre.vn/x", false).contains("li.item:nth-of-type(2)");
        String js = VeloZapper.PICKER_JS;
        assert !js.contains(".innerHTML");
        assert js.contains("return l.length===1&&l[0]===el;") : "selector must match exactly the picked element";
        String a = src("VeloBrowserActivity.java");
        assert a.contains("if (zapper != null && zapper.isActive()) {") : "back closes the zapper";
    }

    private static void testOfflinePages() {
        assert VeloOfflinePages.safeName("Đà Nẵng: mưa lớn!").equals("Da_Nang_mua_lon") : VeloOfflinePages.safeName("Đà Nẵng: mưa lớn!");
        assert VeloOfflinePages.safeName("   ").equals("trang");
        assert VeloOfflinePages.safeName("../../etc").equals("etc");
        String dir = "/data/user/0/com.velo.browser/files/offline_pages";
        assert VeloOfflinePages.isOfflineUrl(dir, "file://" + dir + "/Bai_1_123.mht");
        assert !VeloOfflinePages.isOfflineUrl(dir, "file://" + dir + "/../shared_prefs/x.mht");
        assert !VeloOfflinePages.isOfflineUrl(dir, "file://" + dir + "/sub/x.mht");
        assert !VeloOfflinePages.isOfflineUrl(dir, "file://" + dir + "/index.tsv");
        assert !VeloOfflinePages.isOfflineUrl(dir, "file:///sdcard/x.mht");
        assert !VeloOfflinePages.isOfflineUrl(dir, "https://x.vn/a.mht");
        assert !VeloOfflinePages.isOfflineUrl(dir, null);
        assert VeloOfflinePages.parseIndex("a_1.mht\tTiêu\tđề\thttps://x.vn\t12").isEmpty()
                : "malformed line (tab in title) is skipped";
        List<VeloOfflinePages.Entry> ok = VeloOfflinePages.parseIndex("a_1.mht\tTiêu đề\thttps://x.vn\t12\n../x.mht\tx\tx\t1\nbad\n");
        assert ok.size() == 1 && ok.get(0).title.equals("Tiêu đề") && ok.get(0).timeMs == 12L;
    }

    private static void testMenuAndManifest() throws Exception {
        List<String> rows = OverflowMenu.menuRowLabels();
        assert rows.contains("Chế độ đọc") && rows.contains("Âm thanh & phát nhạc")
                && rows.contains("Lưu trang & ngoại tuyến") && rows.contains("Ẩn phần tử trên trang");
        String mf = file("app/AndroidManifest.xml");
        assert mf.contains("com.velo.browser.VeloReaderActivity");
        int inc = mf.indexOf("com.velo.browser.VeloIncognitoReaderActivity");
        assert inc > 0 && mf.indexOf("android:process=\":incognito\"", inc) > inc
                && mf.indexOf("android:process=\":incognito\"", inc) < mf.indexOf("/>", inc)
                : "incognito reader shares the incognito process";
        String rd = src("VeloReaderActivity.java");
        assert rd.contains("FLAG_SECURE") && rd.contains("speech.release()") : "1.1.8: voices released on close";
        String sheets = src("VeloSheets.java");
        assert sheets.contains("\"Mở trong tab nền\"") && sheets.contains("\"Sao chép địa chỉ hình ảnh\"");
        String a = src("VeloBrowserActivity.java");
        assert a.contains("s.setAllowFileAccess(VeloOfflinePages.isOfflineUrl(this, tab.url));")
                : "file access only for offline pages";
    }

    private static void testBuildScriptRGlob() throws Exception {
        String b = file("build_velo_apk.py");
        assert !b.contains("\"com\", \"velo\", \"browser\"") : "R.java glob must follow the package";
        assert b.contains("glob.glob(os.path.join(gen_src, \"**\", \"*.java\"), recursive=True)");
    }
}
