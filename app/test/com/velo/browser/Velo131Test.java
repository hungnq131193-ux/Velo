package com.velo.browser;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.io.File;

/**
 * 1.3.1 TDD suite:
 * 1. Fix auto-translate turning on unexpectedly when loading/opening pages:
 *    - Legacy pre-1.3.0 translate_sites_v112 entries are retired cleanly to translate_sites_v131.
 *    - Manual one-time translation is scoped to the current document (resets on navigating to another page/site/NTP,
 *      keeps only same-document #hash jumps).
 *    - Explicit "Luon dich" never auto-fires on pages already in the target language (e.g. Vietnamese pages on
 *      google.com / vi.wikipedia.org / facebook.com) or shells with too little text, and never triggers early in
 *      injectPageExtras before language verification.
 * 2. Performance, bug & battery fixes:
 *    - VeloUnblock never self-deadlocks VeloExecutors.net() and deduplicates concurrent subresource prechecks.
 *    - VeloVideoSniffer.canSkipHeaderRead matches classifyMediaUrl static exclusions 1:1.
 *    - VeloVideoScriptBuilder stops 4s full-DOM scans on non-media text mutations and uses on-demand play timers.
 *    - VeloMediaService releases VeloAudioDsp when paused in background; ClockView/NTP/Settings pause idle loops.
 */
public class Velo131Test {

    public static void main(String[] args) throws Exception {
        testTranslationNavigationReset();
        testAutoTranslateLanguageGate();
        testLegacyTranslateRulesRetiredAndClearable();
        testVideoSnifferHeaderSkipEquivalence();
        testVideoScriptNoUnconditional4sScanOrIdleInterval();
        testUnblockNoNetPoolSelfDeadlock();
        testBatteryAndResumeContracts();
        testMergedToolbarHasNewTabPlusButton();
        testAdmobAndPublisherConsolesNotBlockedByPopupOrFirstPartyRules();
        testOAuthProviderPostLoginReturnAndCleanSignInDom();
        testGoogleSignInContinueExtractionAndDesktopUaData();
        System.out.println("Velo131Test OK");
    }

    static void testTranslationNavigationReset() {
        // No active translation -> nothing to reset
        assert !VeloBrowserActivity.shouldResetTranslationOnNavigation(null, false,
                "https://bbc.com/news/1", "https://bbc.com/news/2");

        // Same document hash jump (#section) -> keep current one-time translation
        assert !VeloBrowserActivity.shouldResetTranslationOnNavigation("vi", false,
                "https://en.wikipedia.org/wiki/Java", "https://en.wikipedia.org/wiki/Java#History");

        // Navigating to a different page on the same site or another site -> reset one-time translation!
        assert VeloBrowserActivity.shouldResetTranslationOnNavigation("vi", false,
                "https://en.wikipedia.org/wiki/Java", "https://en.wikipedia.org/wiki/Python");
        assert VeloBrowserActivity.shouldResetTranslationOnNavigation("vi", false,
                "https://en.wikipedia.org/wiki/Java", "https://vi.wikipedia.org/wiki/Java");
        assert VeloBrowserActivity.shouldResetTranslationOnNavigation("vi", false,
                "https://github.com/torvalds/linux", "https://vnexpress.net/");

        // Going Home (NTP) or about:blank always resets both manual and auto translation
        assert VeloBrowserActivity.shouldResetTranslationOnNavigation("vi", false,
                "https://bbc.com/news", UrlClassifier.NTP_URL);
        assert VeloBrowserActivity.shouldResetTranslationOnNavigation("vi", true,
                "https://bbc.com/news", UrlClassifier.NTP_URL);
        assert VeloBrowserActivity.shouldResetTranslationOnNavigation("vi", true,
                "https://bbc.com/news", "about:blank");
    }

    static void testAutoTranslateLanguageGate() {
        // Vietnamese pages MUST NEVER auto-translate when target is "vi"
        assert !VeloBrowserActivity.shouldAutoTranslateProbe(
                "\"vi|Tin tức mới nhất trong ngày hôm nay tại Việt Nam với nhiều sự kiện quan trọng.\"", "vi");
        // Even if <html lang="en"> is misconfigured on a Vietnamese page, Vietnamese text must NOT auto-translate
        assert !VeloBrowserActivity.shouldAutoTranslateProbe(
                "\"en|Chào mừng bạn đến với trang thông tin điện tử tổng hợp tiếng Việt hôm nay.\"", "vi");
        // Too little text (login shell / empty frame / numbers) must NOT auto-translate
        assert !VeloBrowserActivity.shouldAutoTranslateProbe("\"en|Sign in 123\"", "vi");
        assert !VeloBrowserActivity.shouldAutoTranslateProbe(null, "vi");
        assert !VeloBrowserActivity.shouldAutoTranslateProbe("\"\"", "vi");
        // Unlabeled (<html lang="">) ASCII brand/menu shell without confident language signal must NOT auto-translate
        assert !VeloBrowserActivity.shouldAutoTranslateProbe(
                "\"|Velo Menu Home Login Account Profile Status 2026\"", "vi");

        // Real foreign article (English / Japanese) with clear language signal -> eligible when site opted in
        assert VeloBrowserActivity.shouldAutoTranslateProbe(
                "\"en|Breaking news from London today as the parliament debates the new technology bill and public policy.\"",
                "vi");
        assert VeloBrowserActivity.shouldAutoTranslateProbe(
                "\"ja|本日のニュースをお伝えします。新しい技術が発表され、多くの注目を集めています。\"",
                "vi");
        // Same target language ("en" -> "en") -> never auto-translate
        assert !VeloBrowserActivity.shouldAutoTranslateProbe(
                "\"en-US|Breaking news from London today as the parliament debates the new technology bill.\"",
                "en");
    }

    static void testLegacyTranslateRulesRetiredAndClearable() throws Exception {
        String rules = src("VeloSiteRules.java");
        assert rules.contains("\"translate_sites_v131\"") : "1.3.1 clean opt-in key";
        assert rules.contains("remove(\"translate_sites_v112\")") : "retires accidental pre-1.3.0 auto-translate sites";
        assert rules.contains("void clearAll(Context ctx)");

        String act = src("VeloBrowserActivity.java");
        int extras = act.indexOf("private void injectPageExtras(");
        assert extras > 0;
        String extrasBody = act.substring(extras, act.indexOf("\n    }", extras));
        assert !extrasBody.contains("startTranslation(")
                : "injectPageExtras (onPageCommitVisible) must not blindly start auto-translation before language check";
        assert act.contains("maybeAutoTranslate(") : "language-verified auto-translate gate on loaded document";
    }

    static void testVideoSnifferHeaderSkipEquivalence() {
        String[] skipUrls = {
                "https://cdn.example.com/app.bundle.js?v=123",
                "https://cdn.example.com/style.css",
                "https://img.example.com/photo.webp?w=800",
                "https://img.example.com/avatar.png",
                "https://img.example.com/banner.jpg",
                "https://fonts.gstatic.com/s/roboto/v30/font.woff2",
                "https://api.example.com/data.json",
                "https://vod.example.com/seg-12.ts",
                "https://vod.example.com/chunk.m4s",
                "https://rr1---sn.googlevideo.com/videoplayback?aitags=137&ump=1"
        };
        for (String u : skipUrls) {
            assert VeloVideoSniffer.classifyMediaUrl(u, "video", "video/mp4") == 0 : u;
            assert VeloVideoSniffer.canSkipHeaderRead(u) : "should skip JNI header map copy for: " + u;
        }
        String[] checkUrls = {
                "https://cdn.example.com/watch/stream",
                "https://cdn.example.com/video.mp4",
                "https://cdn.example.com/live/master.m3u8",
                "https://cdn.example.com/media?id=9981"
        };
        for (String u : checkUrls) {
            assert !VeloVideoSniffer.canSkipHeaderRead(u) : "must keep header inspection for: " + u;
        }
    }

    static void testVideoScriptNoUnconditional4sScanOrIdleInterval() {
        String js = VeloVideoScriptBuilder.buildContentScript("TOK", true, true, null);
        assert !js.contains("if(full){lastFullScan=Date.now();scheduleScan();return;}")
                : "text-only mutations must not trigger full DOM + ShadowRoot video scans every 4 seconds";
        assert js.contains("if(!msIv)msIv=setInterval(") && js.contains("clearInterval(msIv);msIv=0;")
                : "15s media-session report timer must run only while media plays, not on every idle tab/frame";
    }

    static void testUnblockNoNetPoolSelfDeadlock() throws Exception {
        String u = src("VeloUnblock.java");
        int sys = u.indexOf("private static List<String> systemLookup(");
        assert sys > 0;
        String sysBody = u.substring(sys, u.indexOf("\n    }", sys));
        assert !sysBody.contains("VeloExecutors.net().execute(")
                : "systemLookup must never submit to VeloExecutors.net() (self-deadlocks 4-thread net pool)";
        assert u.contains("IN_FLIGHT") : "concurrent subresource precheckAsync calls for the same host are deduplicated";
    }

    static void testBatteryAndResumeContracts() throws Exception {
        String ms = src("VeloMediaService.java");
        assert ms.contains("VeloAudioDsp.onBackgroundMediaChanged(this, false)")
                && ms.indexOf("VeloAudioDsp.onBackgroundMediaChanged(this, false)") < ms.indexOf("super.onDestroy()")
                : "paused background media notification must release global session-0 DSP before service destroy";

        String fx = src("VeloPlayFx.java");
        assert fx.contains("onWindowVisibilityChanged(") : "ClockView pauses minuteTick when NTP/window is hidden";

        String mirror = src("SettingsMirror.java");
        assert mirror.contains("0.002f") : "SettingsMirror skips invalidate() during flat resting phases of islandCycle";

        String sync = src("VeloGoogleSyncManager.java");
        int fn = sync.indexOf("public static void onPageLoadedCheckSync(");
        String body = sync.substring(fn, sync.indexOf("\n    }", fn));
        assert body.indexOf("shouldAutoSyncAfterPageLoad(") < body.indexOf("isGoogleSignedIn(ctx)")
                : "check 10-min interval before synchronous CookieManager reads on every page load";
    }

    static void testMergedToolbarHasNewTabPlusButton() throws Exception {
        String act = src("VeloBrowserActivity.java");
        String merged = Velo113FeaturesTest.body(act, act.indexOf("private void addMergedBarItems(LinearLayout bar)"));
        int tabIdx = merged.indexOf("items.add(tabCounterBtn)");
        int plusIdx = merged.indexOf("items.add(newTabBtn)");
        int menuIdx = merged.indexOf("items.add(menuBtn)");
        assert tabIdx > 0 && plusIdx > tabIdx && menuIdx > plusIdx
                : "single-row toolbar must include dedicated + newTabBtn between tabCounterBtn and menuBtn";

        String place = Velo113FeaturesTest.body(act, act.indexOf("private void placeTabCounter(boolean inSplit)"));
        assert place.contains("tabSplitBtn.addView(newTabBtn") && place.contains("detachFromParent(newTabBtn)")
                : "placeTabCounter moves newTabBtn cleanly between split pill and standalone disc";

        String fg = Velo113FeaturesTest.body(act, act.indexOf("private void applyBarForeground()"));
        assert fg.contains("newTabBtn.setBackground(chipFor(pri, dark))")
                : "standalone + button uses frosted BarChip disc matching Back and tab counter";

        String paint = Velo113FeaturesTest.body(act, act.indexOf("private void paintBarColors("));
        assert paint.lastIndexOf("tintIcon(newTabBtn, fg)") > paint.indexOf("} else {")
                : "standalone + button recolours smoothly with PageTint";
    }

    static void testAdmobAndPublisherConsolesNotBlockedByPopupOrFirstPartyRules() throws Exception {
        ShieldsMatcher m = new ShieldsMatcher();
        try (java.io.InputStream in = ShieldsEngine.withVeloExtraRules(
                new java.io.FileInputStream("app/assets/shields_rules.txt"))) {
            m.loadRulesFromStream(in, true);
        }

        // 1. Tapping "Dang nhap" / "Dang ky" (<a target="_blank" href="https://apps.admob.com/">) on admob.google.com
        //    and similar publisher / seller consoles must NOT be flagged as an ad popup by non-$popup subresource rules.
        String[][] consoleLinks = {
                {"https://apps.admob.com/", "https://admob.google.com/intl/vi/home/"},
                {"https://apps.admob.com/signup/", "https://admob.google.com/intl/vi/home/"},
                {"https://ads.zalo.me/client/", "https://zalo.me/"},
                {"https://ads.zalo.me/client/", "https://www.google.com/search?q=zalo+ads"},
                {"https://ads.lazada.vn/", "https://lazada.vn/"},
                {"https://ads.lazada.vn/", "https://www.google.com/search?q=lazada+ads"},
                {"https://ads.tiki.vn/", "https://tiki.vn/"},
                {"https://admicro.vn/", "https://vccorp.vn/"},
                {"https://eclick.vn/", "https://fptonline.net/"},
                {"https://apps.pubmatic.com/login", "https://pubmatic.com/"}
        };
        for (String[] pair : consoleLinks) {
            assert !m.shouldBlockPopup(pair[0], pair[1], true)
                    : "Publisher/ad console new-tab link must not be killed as ad popup: " + pair[0];
            assert VeloBrowserActivity.shouldAllowPopupWindow(
                    true, true, true, false, m.shouldBlockPopup(pair[0], pair[1], true), pair[0])
                    : "User-tapped target=_blank link to console must open: " + pair[0];
        }

        // 2. Visiting publisher/ad consoles directly as the main tab page must NOT self-block their own 1st-party JS/CSS/XHR,
        //    and cross-domain calls from admob.google.com <-> apps.admob.com must also be allowed.
        String[] consolePages = {
                "https://apps.admob.com/v2/home",
                "https://ads.lazada.vn/dashboard",
                "https://ads.tiki.vn/seller",
                "https://ads.zalo.me/client/",
                "https://admicro.vn/",
                "https://dashboard.mgid.com/user/signin",
                "https://apps.pubmatic.com/login"
        };
        for (String page : consolePages) {
            String host = ShieldsMatcher.extractHost(page);
            String base = "https://" + host;
            assert !m.shouldBlock(base + "/static/app.bundle.js", page, false, true, ShieldsMatcher.TYPE_SCRIPT)
                    : "1st-party console script must not be self-blocked on " + page;
            assert !m.shouldBlock(base + "/api/v2/session", page, false, true, ShieldsMatcher.TYPE_XHR)
                    : "1st-party console XHR must not be self-blocked on " + page;
            assert !m.shouldBlock(base + "/assets/main.css", page, false, true, ShieldsMatcher.TYPE_STYLESHEET)
                    : "1st-party console CSS must not be self-blocked on " + page;
        }
        assert !m.shouldBlock("https://apps.admob.com/v2/rpc", "https://admob.google.com/v2/home",
                false, true, ShieldsMatcher.TYPE_XHR)
                : "AdMob console apps.admob.com XHR from admob.google.com must not be blocked";

        // 3. Real 3rd-party ads AND explicit $popup ad networks MUST remain 100% blocked!
        assert m.shouldBlock("https://mm.admob.com/ad.js", "https://vnexpress.net/", false, true, ShieldsMatcher.TYPE_SCRIPT);
        assert m.shouldBlock("https://adi.admicro.vn/adt/banners/banner.js", "https://dantri.com.vn/", false, true, ShieldsMatcher.TYPE_SCRIPT);
        assert m.shouldBlock("https://ads.lazada.vn/banner.js", "https://lazada.vn/", false, true, ShieldsMatcher.TYPE_SCRIPT);
        assert m.shouldBlockPopup("https://syndication.realsrv.com/splash.php", "https://phim.vn/", true);
        assert m.shouldBlockPopup("https://ad.doubleclick.net/ddm/clk/123", "https://vnexpress.net/", true);
        assert m.shouldBlockPopup("https://admobe.com/pop", "https://phim.vn/", true);
        assert m.shouldBlockPopup("https://xceotlsa.in/click?id=1", "https://films.example/", true);
        assert m.shouldBlockPopup("https://films.example/pop?url=https%3A%2F%2Fad.example", "https://films.example/v/1", true);
    }

    static void testOAuthProviderPostLoginReturnAndCleanSignInDom() throws Exception {
        // 1. Leaving an OAuth/SSO identity provider back to the relying party after login/2FA must NEVER be blocked
        //    by tap-hijack (<2.2s button/account-row tap) or auto-redirect (>2.2s async auth/2FA) guards.
        String[] idpPages = {
                "https://accounts.google.com/v3/signin/challenge/pwd?service=admob",
                "https://accounts.youtube.com/accounts/SetSID",
                "https://appleid.apple.com/auth/authorize?client_id=1",
                "https://login.microsoftonline.com/common/oauth2/v2.0/authorize",
                "https://login.live.com/oauth20_authorize.srf",
                "https://id.zalo.me/account?continue=https%3A%2F%2Fads.zalo.me",
                "https://github.com/login/oauth/authorize?client_id=1",
                "https://www.facebook.com/v19.0/dialog/oauth?client_id=1"
        };
        for (String idp : idpPages) {
            assert VeloBrowserActivity.isTrustedOAuthOriginUrl(idp) : "Must trust OAuth origin: " + idp;
            assert !VeloBrowserActivity.isTapHijack(true, 0, null, idp, "https://apps.admob.com/v2/home")
                    : "Tapping Next/Account button on IdP must be allowed to return to relying party: " + idp;
        }
        assert !VeloBrowserActivity.isTrustedOAuthOriginUrl("https://films.example/watch/1");
        assert !VeloBrowserActivity.isTrustedOAuthOriginUrl("https://github.com/torvalds/linux");
        assert !VeloBrowserActivity.isTrustedOAuthOriginUrl("https://www.facebook.com/watch");

        String act = src("VeloBrowserActivity.java");
        assert act.contains("!isTrustedOAuthOriginUrl(tab.url)")
                : "shouldOverrideUrlLoading must exempt post-login redirects leaving OAuth identity providers";

        // 2. BotGuard-sensitive sign-in hosts must stay untouched by Velo's prototype-wrapping page scripts.
        assert VeloPageGuard.isCheckHost("accounts.google.com");
        assert VeloPageGuard.isCheckHost("appleid.apple.com");
        assert VeloPageGuard.isCheckHost("login.microsoftonline.com");
        assert VeloPageGuard.isCheckHost("login.live.com");
        assert VeloXhrRelay.isDirectHost("https://apps.admob.com/v2/rpc");
    }

    static void testGoogleSignInContinueExtractionAndDesktopUaData() {
        String admobSignin = "https://accounts.google.com/v3/signin/identifier?continue=https%3A%2F%2Fadmob.google.com%2Fv2%2F&followup=https%3A%2F%2Fadmob.google.com%2Fv2%2F&osid=1&passive=1209600&service=admob";
        assert "https://admob.google.com/v2/".equals(VeloGoogleSyncManager.extractContinueUrl(admobSignin));

        String nestedLogout = "https://accounts.google.com/Logout?continue=https%3A%2F%2Faccounts.google.com%2FServiceLogin%3Fcontinue%3Dhttps%253A%252F%252Fapps.admob.com%252Fv2%252Fhome";
        assert "https://apps.admob.com/v2/home".equals(VeloGoogleSyncManager.extractContinueUrl(nestedLogout));

        // Reject unsafe non-https schemes
        assert "".equals(VeloGoogleSyncManager.extractContinueUrl(
                "https://accounts.google.com/ServiceLogin?continue=javascript%3Aalert(1)"));
        assert "".equals(VeloGoogleSyncManager.extractContinueUrl(null));

        // Refusal handover resolves continue= even after tab.url has already changed to accounts.google.com
        assert "https://admob.google.com/v2/".equals(VeloBrowserActivity.resolveGoogleSignInReturnUrl(
                "https://accounts.google.com/v3/signin/rejected?rrk=46",
                admobSignin,
                "https://admob.google.com/intl/vi/home/"));
        assert "https://admob.google.com/intl/vi/home/".equals(VeloBrowserActivity.resolveGoogleSignInReturnUrl(
                "https://accounts.google.com/v3/signin/rejected?rrk=46",
                "https://accounts.google.com/v3/signin/rejected?rrk=46",
                "https://admob.google.com/intl/vi/home/"));

        // userAgentData shim adapts platform/mobile to Desktop Mode ("X11; Linux x86_64") so Client Hints never contradict UA
        String shim = VeloGoogleSyncManager.buildUaDataShim(
                "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36");
        assert shim.contains("'Linux'") && shim.contains("'Android'")
                : "buildUaDataShim must match both mobile Android and desktop Linux User-Agent modes";
    }

    static String src(String name) throws Exception {
        return new String(Files.readAllBytes(new File("app/src/com/velo/browser/" + name).toPath()),
                StandardCharsets.UTF_8);
    }
}
