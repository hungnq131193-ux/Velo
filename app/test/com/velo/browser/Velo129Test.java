package com.velo.browser;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * 1.2.9: "+" opens a plain new tab; incognito has clear ways back to the normal tabs; pages that move
 * to another site or open one after a tap on the video / play are stopped.
 */
public class Velo129Test {

    public static void main(String[] args) throws Exception {
        plusOpensPlainTab();
        backToNormalTabs();
        videoTapRules();
        videoTapWiring();
        playerGuard();
        docStartGuard();
        popUnderRules();
        System.out.println("Velo129Test OK");
    }

    static String src(String name) throws Exception {
        return new String(Files.readAllBytes(new File("app/src/com/velo/browser/" + name).toPath()),
                StandardCharsets.UTF_8);
    }

    static void plusOpensPlainTab() throws Exception {
        String act = src("VeloBrowserActivity.java");
        assert !act.contains("openNewTabTyping") : "+ no longer opens the address editor";
        String body = Velo113FeaturesTest.body(act, act.indexOf("private void openNewTab()"));
        assert body.contains("createNewTab(UrlClassifier.NTP_URL, true);") && !body.contains("openOmniboxEditor");
    }

    static void backToNormalTabs() throws Exception {
        String act = src("VeloBrowserActivity.java");
        String sw = Velo113FeaturesTest.body(act, act.indexOf("protected void switchToNormalTabs()"));
        assert sw.contains("persistNormalTabs();") && sw.contains("FLAG_ACTIVITY_REORDER_TO_FRONT");
        assert act.contains("\"Về tab thường\"") : "plus menu + tab menu";
        assert src("NewTabPageView.java").contains("listener.onSwitchToNormal()");
        assert src("SiteCardMenu.java").contains("st.incognito ? \"Tab thường\" : \"Tab mới\"");
        String store = src("IncognitoSessionStore.java");
        assert store.contains("return queuedWorth;") : "a save on its way counts before onDestroy scrubs";
    }

    static void videoTapRules() {
        // ad window to another site right after pressing play, no link tapped -> blocked
        assert VeloBrowserActivity.isVideoTapPopup(true, null, "https://phim.example/xem/1", "https://ads.example.net/x");
        // same site (player page, next episode) -> fine
        assert !VeloBrowserActivity.isVideoTapPopup(true, null, "https://phim.example/xem/1", "https://cdn.phim.example/p");
        // a real link to that site was tapped -> fine
        assert !VeloBrowserActivity.isVideoTapPopup(true, "https://other.example/a", "https://phim.example/", "https://other.example/a?b");
        // no video tap -> this rule stays out (1.2.8 behaviour)
        assert !VeloBrowserActivity.isVideoTapPopup(false, null, "https://phim.example/", "https://ads.example.net/");
        // Google / Facebook sign-in pop-ups are never caught
        assert !VeloBrowserActivity.isVideoTapPopup(true, null, "https://phim.example/", "https://accounts.google.com/o/oauth2");
        // the tap point test on the player rectangle
        assert !VeloVideoBridge.inRect(null, 10f, 10f, 0);
    }

    static void videoTapWiring() throws Exception {
        String act = src("VeloBrowserActivity.java");
        assert !act.contains("isScriptJump") : "1.2.9 test1's strict rule is gone (pages loaded slowly)";
        assert act.contains("VeloVideoBridge.recentVideoTap(view, VIDEO_TAP_GUARD_MS)");
        assert act.contains("isVideoTapPopup(pop.popupVideoTap,");
        String vb = src("VeloVideoBridge.java");
        assert vb.contains("state.lastVideoTapUptimeMs = state.lastTouchUptimeMs;");
        assert vb.contains("st.lastVideoTapUptimeMs = st.lastTouchUptimeMs;") : "play right after a tap counts";
    }

    static void playerGuard() throws Exception {
        // the latest tap was on the player: anything to another site is the ad (link over the video, redirects)
        assert VeloBrowserActivity.isVideoTapJump(false, true, true);
        assert VeloBrowserActivity.isVideoTapJump(true, true, false);
        // a later tap on a real link to that site, and its redirects -> fine
        assert !VeloBrowserActivity.isVideoTapJump(false, false, true);
        assert !VeloBrowserActivity.isVideoTapJump(true, false, false);
        // a script move with no link tapped since -> jump
        assert VeloBrowserActivity.isVideoTapJump(false, false, false);
        String g = VeloPlayerGuard.TOP_JS;
        assert g.contains("BRIDGE.onPlayerTap(TOKEN,location.href)") && g.contains("'pointer-events','none','important'");
        assert g.contains("/^(click|auxclick|mouse)/.test(e.type))e.preventDefault()") : "touchend must not cancel the click";
        assert !g.contains("innerHTML");
        String b = src("VeloVideoScriptBuilder.java");
        assert b.contains("VeloPlayerGuard.TOP_JS") && b.contains("VeloPlayerGuard.FRAME_JS");
        String vb = src("VeloVideoBridge.java");
        assert vb.contains("public void onPlayerTap(") && vb.contains("\"ptap\".equals(kind)");
        String act = src("VeloBrowserActivity.java");
        assert act.contains("VeloVideoBridge.clearVideoTap(view);") && act.contains("pop.popupOnPlayer ? null : pop.popupTappedLink");
    }

    static void docStartGuard() throws Exception {
        String d = VeloPlayerGuard.DOC_START_JS;
        assert d.startsWith("(function(){if(window.top!==window.self)return;");
        assert d.contains("W.open=function(u){if(armed()){note('open',u);return null;}");
        assert d.contains("A.click=function()") && d.contains("F.submit=function()") && d.contains("E.dispatchEvent=function(ev)");
        assert d.indexOf("__veloArmedTraps") < d.indexOf("__veloPlayerGuard") : "traps before page scripts copy window.open";
        assert !d.contains("innerHTML");
        String act = src("VeloBrowserActivity.java");
        assert act.contains("addDocumentStartScript(wv, VeloPageGuard.guard(VeloPlayerGuard.DOC_START_JS)");
        assert act.contains("wv.addJavascriptInterface(new VeloPlayerGuard.JumpBridge(wv), VeloPlayerGuard.JS_NAME);");
        assert act.contains("isPostJumpAfterPlay(view, pageUrl, request)") && act.contains("204, \"No Content\"");
        assert act.contains("// 1.2.9: the tap was on the video: no window of any site");
        // log keeps the last lines only and shortens long queries
        for (int i = 0; i < VeloJumpLog.MAX + 5; i++) {
            VeloJumpLog.add("t", "x", "https://a.example/p?" + i);
        }
        assert VeloJumpLog.size() == VeloJumpLog.MAX;
        assert VeloJumpLog.shortUrl("https://a.example/?" + new String(new char[200]).replace('\0', 'q')).length() < 100;
    }

    static void popUnderRules() throws Exception {
        ShieldsMatcher m = new ShieldsMatcher();
        m.loadRulesFromString(new String(Files.readAllBytes(new File("app/assets/shields_rules.txt").toPath()),
                StandardCharsets.UTF_8), true);
        // the pop-under SDK from a rotating domain is stopped by its fixed path
        assert m.shouldBlock("https://cdn.rotating-example.com/sdk/v1/engine.js", "https://films.example/v/1",
                false, false, ShieldsMatcher.TYPE_SCRIPT);
        assert m.shouldBlock("https://cdn.rotating-example.com/sdk/v1/p.js", "https://films.example/v/1",
                false, false, ShieldsMatcher.TYPE_SCRIPT);
        // the site's own "/pop?url=" window (first-party rules only bite in the aggressive mode)
        assert m.shouldBlockPopup("https://films.example/pop?url=https%3A%2F%2Fad.example", "https://films.example/v/1", true);
        String g = VeloPlayerGuard.DOC_START_JS;
        assert g.indexOf("__veloTapShield") < g.indexOf("__veloPlayerGuard") && g.contains("window.__veloPev=e;");
    }
}
