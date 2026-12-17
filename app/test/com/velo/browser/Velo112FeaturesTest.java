package com.velo.browser;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashSet;

/** 1.1.2: "Thẻ trang web" menu sheet, per-site rules, and the recycled tab preview crash. */
public class Velo112FeaturesTest {

    public static void main(String[] args) throws Exception {
        hintPriorities();
        cardHelpers();
        siteRules();
        tabPreviewsAreNeverRecycled();
        menuContracts();
        smoothScrollingAndPlayback();
        System.out.println("Velo112FeaturesTest OK");
    }

    static void hintPriorities() {
        // playing media wins over everything
        SiteCardMenu.Hint h = SiteCardMenu.chooseHint("\"en|2000|1\"", true, false, "vi", "Tab cũ");
        assert h.kind == SiteCardMenu.HINT_MEDIA : h.kind;
        // English page, not translated yet
        h = SiteCardMenu.chooseHint("\"en-US|100|0\"", true, false, "vi", null);
        assert h.kind == SiteCardMenu.HINT_TRANSLATE : h.kind;
        assert h.text.contains("tiếng Anh") && h.text.contains("tiếng Việt") : h.text;
        // already translated: next is the long-article hint
        h = SiteCardMenu.chooseHint("\"en|1500|0\"", true, true, "vi", null);
        assert h.kind == SiteCardMenu.HINT_READER && h.text.contains("7 phút") : h.text;
        // Vietnamese page: never a translate hint
        h = SiteCardMenu.chooseHint("\"vi|100|0\"", true, false, "vi", null);
        assert h.kind == SiteCardMenu.HINT_NONE;
        // unknown language code (no label) is not offered
        h = SiteCardMenu.chooseHint("\"xx|100|0\"", true, false, "vi", null);
        assert h.kind == SiteCardMenu.HINT_NONE;
        // Chinese page while the target is Chinese: no hint
        h = SiteCardMenu.chooseHint("\"zh|100|0\"", true, false, "zh-CN", null);
        assert h.kind == SiteCardMenu.HINT_NONE;
        // unknown language, short page -> recently closed tab
        h = SiteCardMenu.chooseHint("\"|50|0\"", true, false, "vi", "Báo mới");
        assert h.kind == SiteCardMenu.HINT_REOPEN && h.text.contains("Báo mới");
        // broken / missing probe results
        assert SiteCardMenu.chooseHint(null, true, false, "vi", null).kind == SiteCardMenu.HINT_NONE;
        assert SiteCardMenu.chooseHint("null", true, false, "vi", null).kind == SiteCardMenu.HINT_NONE;
        assert SiteCardMenu.chooseHint("\"en|abc\"", true, false, "vi", null).kind == SiteCardMenu.HINT_NONE;
        assert SiteCardMenu.chooseHint("\"en|x|0\"", true, false, "vi", null).kind == SiteCardMenu.HINT_TRANSLATE;
        // New Tab page: only the reopen hint is possible
        assert SiteCardMenu.chooseHint("\"en|2000|1\"", false, false, "vi", null).kind == SiteCardMenu.HINT_NONE;
        assert SiteCardMenu.chooseHint(null, false, false, "vi", "A").kind == SiteCardMenu.HINT_REOPEN;
        // threshold
        assert SiteCardMenu.chooseHint("\"vi|699|0\"", true, false, "vi", null).kind == SiteCardMenu.HINT_NONE;
        assert SiteCardMenu.chooseHint("\"vi|700|0\"", true, false, "vi", null).kind == SiteCardMenu.HINT_READER;
    }

    static void cardHelpers() {
        assert SiteCardMenu.monogram("www.zingnews.vn").equals("Z");
        assert SiteCardMenu.monogram("m.facebook.com").equals("F");
        assert SiteCardMenu.monogram("123.vn").equals("1");
        assert SiteCardMenu.monogram("").equals("V") && SiteCardMenu.monogram(null).equals("V");
        assert SiteCardMenu.monogram("đà.vn").equals("Đ");
        assert SiteCardMenu.readingMinutes(0) == 0 && SiteCardMenu.readingMinutes(50) == 1
                && SiteCardMenu.readingMinutes(2200) == 10;
        assert SiteCardMenu.unquote("\"a|b\"").equals("a|b") && SiteCardMenu.unquote(null).isEmpty()
                && SiteCardMenu.unquote("null").isEmpty();
        assert SiteCardMenu.fallbackTint("a.vn") == SiteCardMenu.fallbackTint("a.vn");
        assert (SiteCardMenu.fallbackTint("x.vn") >>> 24) == 0xFF : "opaque";
        assert SiteCardMenu.shieldsState(false, 9).equals("Tắt ở trang này");
        assert SiteCardMenu.shieldsState(true, 9).equals("Đã chặn 9");
        assert SiteCardMenu.shieldsState(true, 0).equals("Đang bật");
        assert SiteCardMenu.desktopState(true, true).contains("Luôn");
        assert SiteCardMenu.translateState(false, true).contains("Luôn");
        assert SiteCardMenu.translateState(true, false).equals("Đang dịch");
        assert SiteCardMenu.darkState(true).equals("Mọi trang web");
        assert SiteCardMenu.PROBE_JS.startsWith("(function(){") && SiteCardMenu.PROBE_JS.endsWith("})()");
    }

    static void siteRules() {
        assert VeloSiteRules.siteKey("https://m.zingnews.vn/a/b").equals("zingnews.vn");
        assert VeloSiteRules.siteKey("https://www.zingnews.vn").equals("zingnews.vn");
        assert VeloSiteRules.siteKey("velo://newtab").isEmpty();
        assert VeloSiteRules.siteKey(null).isEmpty();
        assert VeloSiteRules.siteKey("file:///sdcard/a.html").isEmpty();

        VeloSiteRules.resetForTest(new HashSet<String>(), new HashSet<String>());
        VeloSiteRules.setDesktopSite(null, "https://m.example.vn/x", true, true);
        assert VeloSiteRules.isDesktopSite(null, "https://www.example.vn/other") : "same site, other host";
        assert !VeloSiteRules.isDesktopSite(null, "https://example.com/");
        assert !VeloSiteRules.isDesktopSite(null, "velo://newtab");
        VeloSiteRules.setDesktopSite(null, "https://example.vn/", false, true);
        assert !VeloSiteRules.isDesktopSite(null, "https://www.example.vn/");

        VeloSiteRules.setAutoTranslateSite(null, "https://news.example.co.uk/a", true, true);
        assert VeloSiteRules.isAutoTranslateSite(null, "https://www.example.co.uk/");
        VeloSiteRules.setAutoTranslateSite(null, "https://example.co.uk/", false, true);
        assert !VeloSiteRules.isAutoTranslateSite(null, "https://www.example.co.uk/");

        HashSet<String> s = new HashSet<String>();
        assert !VeloSiteRules.update(s, "", true) && !VeloSiteRules.update(null, "a", true);
        for (int i = 0; i < VeloSiteRules.MAX_SITES; i++) {
            assert VeloSiteRules.update(s, "s" + i + ".vn", true);
        }
        assert !VeloSiteRules.update(s, "over.vn", true) : "capped";
        assert VeloSiteRules.update(s, "s1.vn", false);
        VeloSiteRules.resetForTest(null, null);
    }

    static void tabPreviewsAreNeverRecycled() throws Exception {
        File dir = new File("app/src/com/velo/browser");
        File[] files = dir.listFiles();
        assert files != null && files.length > 20;
        for (File f : files) {
            if (!f.getName().endsWith(".java")) {
                continue;
            }
            String code = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            assert !code.contains("thumbnail.recycle()") : "tab previews must not be recycled: " + f.getName();
            assert !code.contains("thumbnail != null && !removed.thumbnail.isRecycled()") : f.getName();
        }
        String sw = src("TabSwitcherView.java");
        int dismiss = sw.indexOf("void dismissCard(");
        assert dismiss > 0;
        String body = sw.substring(dismiss, sw.indexOf("}).start();", dismiss));
        int firstRelease = body.indexOf("releasePreview();");
        int firstClose = body.indexOf("listener.onCloseTab(index)");
        assert firstRelease > 0 && firstRelease < firstClose : "instant path releases before closing";
        int lastRelease = body.lastIndexOf("releasePreview();");
        // 1.1.7: the animated path closes the card's live index (liveIndex()), not the one captured at start
        int lastClose = body.lastIndexOf("listener.onCloseTab(");
        assert lastRelease < lastClose && lastRelease > firstRelease : "animated path releases before closing";
        String act = src("VeloBrowserActivity.java");
        int close = act.indexOf("private void closeTabAt(int index)");
        String closeBody = act.substring(close, act.indexOf("persistNormalTabs();", close));
        assert closeBody.contains("removed.thumbnail = null;");
    }

    static void menuContracts() throws Exception {
        String menu = src("SiteCardMenu.java") + src("MenuTools.java"); // 1.3.0: tool labels in MenuTools
        for (String l : OverflowMenu.quickActionLabels()) {
            assert menu.contains("\"" + l + "\"") : "quick label not shown: " + l;
        }
        for (String l : OverflowMenu.siteToggleLabels()) {
            assert menu.contains("\"" + l + "\"") : "toggle label not shown: " + l;
        }
        for (String l : OverflowMenu.menuRowLabels()) {
            assert menu.contains("\"" + l + "\"") : "grid label not shown: " + l;
        }
        String om = src("OverflowMenu.java");
        assert !om.contains("PopupWindow") : "old popup removed";
        String act = src("VeloBrowserActivity.java");
        int open = act.indexOf("private void openOverflowMenu()");
        assert open > 0 && act.indexOf("SiteCardMenu.show(", open) > open;
        // per-site rules are applied on every entry path
        assert act.contains("VeloConfig.isDesktopDefault(this) || VeloSiteRules.isDesktopSite(this, target)");
        assert act.contains("!request.isRedirect() && !tab.desktopMode");
        assert act.contains("VeloSiteRules.isAutoTranslateSite(this, url)");
        // sheet actions run only after the sheet closed
        String sheet = src("VeloSheet.java");
        assert sheet.contains("public void dismissThen(final Runnable after)");
        assert sheet.contains("WindowInsets.Type.navigationBars()");
        // every toggle in the sheet goes through the host (no direct prefs writes from the view)
        assert !menu.contains("VeloConfig.set") && !menu.contains("ShieldsEngine.set");
    }

    static void smoothScrollingAndPlayback() throws Exception {
        // no blocking touch listener on the whole window (it made every scroll wait for page JS)
        String js = VeloVideoScriptBuilder.buildContentScript("T", true, true, null);
        assert !js.contains("window.addEventListener('touchmove'") : "window touchmove listener";
        // 1.1.7: the only window-level move/end listeners are the passive hold watch, attached only while a
        // finger rests on a playing video (lpWatch) and removed right after; nothing blocking on the window
        assert !js.contains("w.addEventListener('touchmove',onSwipeMove") : "window touchmove listener (frames)";
        assert !js.contains("w.addEventListener('touchend',finishSeek") : "window touchend listener";
        assert js.contains("var o={passive:true,capture:true}") && js.contains("w.addEventListener('touchmove',lpMove,o)")
                : "hold watch is passive";
        assert js.contains("w.addEventListener('touchstart',onSwipeStart,{passive:true,capture:true})");
        assert js.contains("el.addEventListener('touchmove',onSwipeMove,{passive:false,capture:true})")
                : "blocking touchmove only on the player box";
        assert js.contains("bindSwipeHost(all[i].v)") && js.contains("!vidKnown(w)");
        assert js.contains("videosForTouch()") && js.contains("vidCache=null;");
        assert !js.contains("scrollRT)return;scrollRT=setTimeout") : "scroll rect reads are debounced, not throttled";
        // WebView's grey play poster is replaced
        String act = src("VeloBrowserActivity.java");
        assert act.contains("public Bitmap getDefaultVideoPoster()")
                && act.contains("VeloVideoBridge.transparentVideoPoster()");
        assert act.contains("tab.loading || VeloVideoBridge.isVideoPlaying(tab.webView)");
        String vb = src("VeloVideoBridge.java");
        assert vb.contains("PIP_RECT_MIN_INTERVAL_MS") && vb.contains("VeloMediaService.isActiveIn(webView)");
        assert vb.contains("VeloMediaService.onSessionNavigated(webView)");
        // background playback survives short pauses (next video, ads, buffering)
        long g = MediaKeepAlive.PAUSE_GRACE_MS;
        assert g >= 60_000L;
        assert MediaKeepAlive.inPauseGrace(1000L, 1000L + g - 1);
        assert !MediaKeepAlive.inPauseGrace(1000L, 1000L + g);
        assert !MediaKeepAlive.inPauseGrace(0L, 5000L) : "never played";
        assert !MediaKeepAlive.inPauseGrace(5000L, 1000L) : "clock before last play";
    }

    static String src(String name) throws Exception {
        return new String(Files.readAllBytes(new File("app/src/com/velo/browser/" + name).toPath()),
                StandardCharsets.UTF_8);
    }
}
