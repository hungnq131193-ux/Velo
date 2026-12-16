package com.velo.browser;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

/**
 * 1.2.7: ad scripts that catch any tap on the page (hoathinh3d.si: new tabs, jumps to Shopee) no longer get
 * past "Chặn cửa sổ bật lên" / "Chặn tự nhảy trang".
 */
public class Velo127TapHijackTest {

    static final int UNKNOWN = 0;
    static final int IMAGE = 5;
    static final int ANCHOR = 7;
    static final int IMAGE_ANCHOR = 8;
    static final int EDIT_TEXT = 9;
    static final String PAGE = "https://hoathinh3d.si/phim/tien-nghich";

    public static void main(String[] args) throws Exception {
        hitTestConstantsMatchAndroid();
        refusesHijackedTaps();
        keepsRealTaps();
        appLinks();
        popupPathChecksTappedLink();
        jumpPathChecksTappedLink();
        oldPoliciesUnchanged();
        extraRulesBlockAdNetwork();
        System.out.println("Velo127TapHijackTest OK");
    }

    static String src(String name) throws Exception {
        return new String(Files.readAllBytes(Paths.get("app/src/com/velo/browser/" + name)), StandardCharsets.UTF_8);
    }

    static String between(String s, String from, String to) {
        int a = s.indexOf(from);
        assert a >= 0 : from;
        int b = s.indexOf(to, a);
        assert b > a : to;
        return s.substring(a, b);
    }

    static boolean hijack(boolean tap, int hit, String link, String page, String target) {
        return VeloBrowserActivity.isTapHijack(tap, hit, link, page, target);
    }

    static void hitTestConstantsMatchAndroid() {
        assert android.webkit.WebView.HitTestResult.UNKNOWN_TYPE == UNKNOWN;
        assert android.webkit.WebView.HitTestResult.IMAGE_TYPE == IMAGE;
        assert android.webkit.WebView.HitTestResult.SRC_ANCHOR_TYPE == ANCHOR;
        assert android.webkit.WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE == IMAGE_ANCHOR;
        assert android.webkit.WebView.HitTestResult.EDIT_TEXT_TYPE == EDIT_TEXT;
    }

    static void refusesHijackedTaps() {
        // tap on the video area (no link) -> page jumps to Shopee
        assert hijack(true, UNKNOWN, null, PAGE, "https://s.shopee.vn/abc123");
        // tap on an episode link of the site -> script opens an ad network window
        assert hijack(true, ANCHOR, "https://hoathinh3d.si/xem/tap-1", PAGE, "https://xceotlsa.in/click?id=1");
        // tap on a poster (image link) of the site -> shopee affiliate
        assert hijack(true, IMAGE_ANCHOR, "https://hoathinh3d.si/phim/a", PAGE, "https://shope.ee/xyz");
        // tap on an image that is not a link
        assert hijack(true, IMAGE, null, PAGE, "https://ad-redirect.example/go");
        // "#" / javascript: links that a script turns into a jump elsewhere
        assert hijack(true, ANCHOR, "https://hoathinh3d.si/phim/tien-nghich#", PAGE, "https://shopee.vn/");
        assert hijack(true, ANCHOR, "javascript:void(0)", PAGE, "https://shopee.vn/");
        assert hijack(true, UNKNOWN, "", "http://hoathinh3d.si/", "http://ads.example/x");
    }

    static void keepsRealTaps() {
        // not started by a tap on this page (redirect chains, timers: other rules decide)
        assert !hijack(false, UNKNOWN, null, PAGE, "https://s.shopee.vn/abc123");
        // same site
        assert !hijack(true, UNKNOWN, null, PAGE, "https://hoathinh3d.si/xem/tap-2");
        assert !hijack(true, UNKNOWN, null, "https://www.example.com/a", "https://m.example.com/b");
        // tap on a link to that site (tracking parameters and other pages of it included)
        assert !hijack(true, ANCHOR, "https://www.youtube.com/watch?v=1", PAGE, "https://m.youtube.com/watch?v=1&pp=x");
        assert !hijack(true, IMAGE_ANCHOR, "https://shopee.vn/sp-1", PAGE, "https://shopee.vn/sp-1?utm=velo");
        assert !hijack(true, ANCHOR, "HTTPS://GitHub.com/x", PAGE, "https://github.com/x/y");
        // sign-in buttons
        assert !hijack(true, UNKNOWN, null, PAGE, "https://accounts.google.com/o/oauth2/v2/auth?client_id=1");
        assert !hijack(true, UNKNOWN, null, PAGE, "https://www.facebook.com/dialog/oauth?x=1");
        // typing in a field (search box: Enter)
        assert !hijack(true, EDIT_TEXT, null, PAGE, "https://www.google.com/search?q=hh3d");
        // no page (new tab page) or no target
        assert !hijack(true, UNKNOWN, null, "velo://newtab", "https://shopee.vn/");
        assert !hijack(true, UNKNOWN, null, PAGE, null);
        assert !hijack(true, UNKNOWN, null, PAGE, "   ");
    }

    static void appLinks() {
        assert hijack(true, UNKNOWN, null, PAGE, "shopeevn://home?x=1");
        assert hijack(true, ANCHOR, "https://hoathinh3d.si/xem/tap-1", PAGE, "intent://open#Intent;scheme=shopeevn;end");
        assert !hijack(true, ANCHOR, "intent://share#Intent;scheme=zalo;end", PAGE, "intent://share#Intent;scheme=zalo;end");
        assert !hijack(true, ANCHOR, "TG://resolve?domain=x", PAGE, "tg://resolve?domain=x");
        assert !hijack(false, UNKNOWN, null, PAGE, "shopeevn://home");
    }

    static void popupPathChecksTappedLink() throws Exception {
        String act = src("VeloBrowserActivity.java");
        String win = between(act, "public boolean onCreateWindow(", "public void onCloseWindow(");
        assert win.contains("if (!TextUtils.isEmpty(extra) && !blockPopupsOn) {")
                : "with pop-up blocking on, a tapped link no longer opens itself in place of the real window";
        assert win.contains("pop.popupTappedLink = tappedLinkUrl(view);")
                && win.contains("pop.popupHitType = hitType;")
                && win.contains("pop.popupTapOnPage = tapOnCurrentPage(tab, view);");
        String res = between(act, "private boolean resolvePendingPopup(", "public static boolean isTapHijack(");
        int policy = res.indexOf("shouldAllowPopupWindow(pop.popupBlockOn, pop.popupGesture, pop.popupTouch, sameSite, adPopup, u)");
        int check = res.indexOf("isTapHijack(pop.popupTapOnPage, pop.popupHitType, pop.popupTappedLink,");
        int app = res.indexOf("maybeOpenInApp(opener, u, true, false)");
        assert policy > 0 && check > policy && app > check : "hijacked windows are refused before any app opens";
        String block = res.substring(check - 40, app);
        assert block.contains("pop.popupBlockOn") && block.contains("dropPendingPopup(pop)")
                && block.contains("createNewTab(blockedUrl, true)") : "refused, with a button to open it anyway";
    }

    static void jumpPathChecksTappedLink() throws Exception {
        String act = src("VeloBrowserActivity.java");
        String nav = between(act, "public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {",
                "public void onPageStarted(");
        int scheme = nav.indexOf("confirmExternalSchemeJump(view, target);");
        int first = nav.indexOf("isTapHijack(tapOnCurrentPage(tab, view)");
        int second = nav.indexOf("isTapHijack(tapOnCurrentPage(tab, view)", first + 1);
        int app = nav.indexOf("maybeOpenInApp(tab, target");
        assert first > 0 && first < scheme : "app links: checked before the confirmation dialog";
        assert second > first && second < app : "web jumps: checked before a site's app is opened";
        assert nav.substring(second - 200, second).contains("!request.isRedirect()")
                && nav.substring(first - 120, first).contains("!request.isRedirect()") : "server redirects are not taps";
        assert nav.contains("view.loadUrl(jumpTo);") : "\"Vẫn mở\" goes there anyway";
        assert act.contains("tab.docStartUptime = android.os.SystemClock.uptimeMillis();")
                : "taps on the previous page do not count for the next one";
        String helper = between(act, "private static boolean tapOnCurrentPage(", "private static int hitType(");
        assert helper.contains("lastTouchUptime(view) >= tab.docStartUptime");
        String link = between(act, "private static String tappedLinkUrl(", "private void offerBlockedJump(");
        assert link.contains("requestFocusNodeHref") : "image links: the link, not the image";
    }

    static void oldPoliciesUnchanged() {
        assert !VeloBrowserActivity.shouldAllowPopupWindow(true, false, false, false, false, "https://ads.example/x");
        assert VeloBrowserActivity.shouldAllowPopupWindow(true, true, true, false, false, "https://github.com/x");
        assert VeloBrowserActivity.shouldAllowPopupWindow(false, false, false, false, false, "https://example.com/");
        assert VeloBrowserActivity.shouldBlockAutoRedirectOrJump(true, false, false, false, false, false, false, false);
        assert !VeloBrowserActivity.shouldBlockAutoRedirectOrJump(false, false, false, false, false, false, false, false);
    }

    static void extraRulesBlockAdNetwork() throws Exception {
        assert ShieldsEngine.VELO_EXTRA_RULES.contains("||xceotlsa.in^");
        String list = "||excavatenearbywand.com^"; // last line without a line break
        ShieldsMatcher m = new ShieldsMatcher();
        try (InputStream in = ShieldsEngine.withVeloExtraRules(
                new ByteArrayInputStream(list.getBytes(StandardCharsets.UTF_8)))) {
            m.loadRulesFromStream(in, true);
        }
        assert m.shouldBlock("https://xceotlsa.in/orw/ag", "https://hoathinh3d.si/", false, false,
                ShieldsMatcher.TYPE_SCRIPT) : "ad network script blocked";
        assert m.shouldBlock("https://excavatenearbywand.com/on.js", "https://hoathinh3d.si/", false, false,
                ShieldsMatcher.TYPE_SCRIPT) : "the list's own last rule still parses";
        assert !m.shouldBlock("https://hoathinh3d.si/wp-includes/js/jquery/jquery.min.js", "https://hoathinh3d.si/",
                false, false, ShieldsMatcher.TYPE_SCRIPT) : "the site itself is untouched";
        String eng = src("ShieldsEngine.java");
        assert eng.contains("withVeloExtraRules(new FileInputStream(liveFile))")
                && eng.contains("withVeloExtraRules(ctx.getAssets().open(ASSET_RULES))")
                : "the extra rules follow both the live and the bundled list";
    }
}
