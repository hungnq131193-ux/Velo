package com.netease.cloudmusic;

import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

public class Velo107FeaturesTest {

    public static void main(String[] args) throws Exception {
        testOmniboxCopyLinkQuickRowLogic();
        testToolbarPlacementOrderAndPopupDirection();
        testYoutubeVideoIdParserAndFormatSelection();
        testParallelRangePlannerAndNotificationThrottle();
        testDownloadNotificationFormatting();
        testGoogleSyncCookieDetectionAndBackupJson();
        testGoogleSignOutHeadersAndTwoWayCloudMerge();
        testVideoSwipeToSeekGestureMathAndScript();
        testSwipeHomeVideoContinuityAndPipTransition();
        testPopupAndAutoRedirectBlockerPolicies();
        testAdGuardFilterEngineAndBundledRuleset();
        testChangelogAndReadmeBrandSanitization();
        System.out.println("ALL_VELO_107_FEATURES_TESTS_PASSED");
    }

    private static void testOmniboxCopyLinkQuickRowLogic() {
        // Active HTTP/HTTPS page with blank search box (just tapped omnibox) -> MUST show quick Copy/Share/Edit row
        assert OmniboxOverlay.shouldShowCurrentPageQuickRow("https://vnexpress.net/thoi-su", "");
        // Still matching current URL (after tapping Edit) -> MUST keep showing quick Copy row
        assert OmniboxOverlay.shouldShowCurrentPageQuickRow("https://vnexpress.net/thoi-su", "https://vnexpress.net/thoi-su");
        // User started typing a new query -> hide current page row so search suggestions lead
        assert !OmniboxOverlay.shouldShowCurrentPageQuickRow("https://vnexpress.net/thoi-su", "tin tuc moi");
        // New Tab Page (velo://newtab) or blank -> MUST NOT show Copy Link row
        assert !OmniboxOverlay.shouldShowCurrentPageQuickRow("velo://newtab", "");
        assert !OmniboxOverlay.shouldShowCurrentPageQuickRow("", "");
    }

    private static void testToolbarPlacementOrderAndPopupDirection() {
        // Top mode: unified address_bar at top (index 0), viewport last, no bottom_toolbar
        String[] topOrder = VeloBrowserActivity.computeBarsChildOrder(false);
        assert "address_bar".equals(topOrder[0]) : "Top mode must keep address_bar first";
        assert "viewport".equals(topOrder[topOrder.length - 1]) : "Top mode must keep viewport last";
        assert !Arrays.asList(topOrder).contains("bottom_toolbar");

        // Bottom mode: address_bar STAYS AT TOP (index 0), viewport in the middle, bottom_toolbar at very bottom!
        String[] bottomOrder = VeloBrowserActivity.computeBarsChildOrder(true);
        assert "address_bar".equals(bottomOrder[0])
                : "Address bar MUST remain at the top of the screen even when bottom toolbar is enabled!";
        assert "bottom_toolbar".equals(bottomOrder[bottomOrder.length - 1])
                : "Bottom navigation toolbar must be last child in bottom mode";
        int addrIdx = Arrays.asList(bottomOrder).indexOf("address_bar");
        int vpIdx = Arrays.asList(bottomOrder).indexOf("viewport");
        int btbIdx = Arrays.asList(bottomOrder).indexOf("bottom_toolbar");
        assert addrIdx == 0 && vpIdx > addrIdx && vpIdx < btbIdx
                : "Viewport must sit below top address bar and above bottom navigation toolbar";

        // Overflow menu popup opens downward when toolbar at top, upward when toolbar at bottom
        assert !OverflowMenu.shouldAnchorPopupUpward(120, 2400);
        assert OverflowMenu.shouldAnchorPopupUpward(2240, 2400);
    }

    private static void testYoutubeVideoIdParserAndFormatSelection() {
        assert "dQw4w9WgXcQ".equals(VeloYoutubeExtractor.extractVideoId("https://m.youtube.com/watch?v=dQw4w9WgXcQ&pp=ygU"));
        assert "dQw4w9WgXcQ".equals(VeloYoutubeExtractor.extractVideoId("https://www.youtube.com/watch?t=12&v=dQw4w9WgXcQ"));
        assert "dQw4w9WgXcQ".equals(VeloYoutubeExtractor.extractVideoId("https://youtu.be/dQw4w9WgXcQ?si=abc123"));
        assert "dQw4w9WgXcQ".equals(VeloYoutubeExtractor.extractVideoId("https://m.youtube.com/shorts/dQw4w9WgXcQ?feature=share"));
        assert "dQw4w9WgXcQ".equals(VeloYoutubeExtractor.extractVideoId("https://www.youtube.com/embed/dQw4w9WgXcQ"));
        assert VeloYoutubeExtractor.extractVideoId("https://m.youtube.com/") == null;
        assert VeloYoutubeExtractor.extractVideoId("https://vnexpress.net/watch?v=dQw4w9WgXcQ") == null;

        String samplePlayerJson = "{"
                + "\"playabilityStatus\":{\"status\":\"OK\"},"
                + "\"videoDetails\":{\"videoId\":\"dQw4w9WgXcQ\",\"title\":\"Rick Test Video\"},"
                + "\"streamingData\":{"
                + "\"formats\":[{\"itag\":18,\"url\":\"https://rr1.googlevideo.com/videoplayback?itag=18\",\"mimeType\":\"video/mp4; codecs=\\\"avc1.42001E, mp4a.40.2\\\"\",\"qualityLabel\":\"360p\",\"height\":360,\"contentLength\":\"12000000\"}],"
                + "\"adaptiveFormats\":["
                + "{\"itag\":137,\"url\":\"https://rr1.googlevideo.com/videoplayback?itag=137\",\"mimeType\":\"video/mp4; codecs=\\\"avc1.640028\\\"\",\"qualityLabel\":\"1080p\",\"height\":1080,\"contentLength\":\"50000000\"},"
                + "{\"itag\":399,\"url\":\"https://rr1.googlevideo.com/videoplayback?itag=399\",\"mimeType\":\"video/mp4; codecs=\\\"av01.0.08M.08\\\"\",\"qualityLabel\":\"1080p\",\"height\":1080,\"contentLength\":\"30000000\"},"
                + "{\"itag\":136,\"url\":\"https://rr1.googlevideo.com/videoplayback?itag=136\",\"mimeType\":\"video/mp4; codecs=\\\"avc1.4D401F\\\"\",\"qualityLabel\":\"720p\",\"height\":720,\"contentLength\":\"25000000\"},"
                + "{\"itag\":140,\"url\":\"https://rr1.googlevideo.com/videoplayback?itag=140\",\"mimeType\":\"audio/mp4; codecs=\\\"mp4a.40.2\\\"\",\"bitrate\":128000,\"contentLength\":\"3400000\"}"
                + "]}}";

        VeloYoutubeExtractor.ExtractionResult res = VeloYoutubeExtractor.parsePlayerResponseJson(samplePlayerJson);
        assert res != null && "Rick Test Video".equals(res.title);
        assert !res.options.isEmpty() : "Must expose downloadable YouTube quality options";
        // Highest option should be 1080p H.264 (avc1) paired with AAC audio (itag=140)
        VeloYoutubeExtractor.DownloadOption top = res.options.get(0);
        assert top.height == 1080 && top.needsMux() : "Top option must be 1080p muxed MP4";
        assert top.videoUrl.contains("itag=137") && top.audioUrl.contains("itag=140");
        // Must also include progressive 360p and audio-only M4A
        boolean has360 = false;
        boolean hasAudioOnly = false;
        for (VeloYoutubeExtractor.DownloadOption opt : res.options) {
            if (opt.height == 360 && !opt.needsMux() && !opt.audioOnly) has360 = true;
            if (opt.audioOnly) hasAudioOnly = true;
        }
        assert has360 : "Must include direct progressive 360p MP4";
        assert hasAudioOnly : "Must include M4A audio-only option";

        // Non-YouTube Facebook/CDN progressive MP4 with bytestart/byteend must strip byte range and be accepted
        String fbDirty = "https://video.fsgn2-1.fna.fbcdn.net/v/t42.1790-2/12345.mp4?_nc_cat=1&bytestart=0&byteend=512000";
        String fbClean = VeloVideoSniffer.stripProgressiveByteRangeParams(fbDirty);
        assert !fbClean.contains("bytestart=") && !fbClean.contains("byteend=");
        assert VeloVideoSniffer.classifyMediaUrl(fbClean) == 4;
    }

    private static void testParallelRangePlannerAndNotificationThrottle() {
        long[][] ranges = VeloYoutubeExtractor.planParallelRanges(20_000_000L, 4, 2_097_152L);
        assert ranges.length == 4 : "Expected 4 parallel ranges for 20 MB video, got " + ranges.length;
        assert ranges[0][0] == 0L;
        assert ranges[3][1] == 19_999_999L;
        for (int i = 1; i < ranges.length; i++) {
            assert ranges[i][0] == ranges[i - 1][1] + 1L : "Ranges must be contiguous with 0 gap/overlap";
        }

        long[][] small = VeloYoutubeExtractor.planParallelRanges(500_000L, 4, 2_097_152L);
        assert small.length == 1 && small[0][0] == 0L && small[0][1] == 499_999L;

        // Notification throttle prevents Binder spam (<400ms suppressed except 0% and >=97%)
        assert !VeloDownloadNotifier.shouldEmitProgressUpdate(1000L, 1150L, 20, 21);
        assert VeloDownloadNotifier.shouldEmitProgressUpdate(1000L, 1450L, 20, 21);
        assert VeloDownloadNotifier.shouldEmitProgressUpdate(1000L, 1050L, -1, 0);
        assert VeloDownloadNotifier.shouldEmitProgressUpdate(1000L, 1050L, 96, 98);

        String spd = VeloDownloadNotifier.formatSpeedBytesPerSec(4_194_304L, 1000L);
        assert "4.0 MB/s".equals(spd) : "Expected 4.0 MB/s, got " + spd;
    }

    private static void testDownloadNotificationFormatting() {
        String p1 = VeloDownloadNotifier.formatProgressText(45, 4_500_000L, 10_000_000L, null);
        assert p1.contains("45%") && p1.contains("4.3 MB") && p1.contains("9.5 MB") : "Got: " + p1;

        String p2 = VeloDownloadNotifier.formatProgressText(-1, 2_097_152L, -1L, "Đang tải video");
        assert p2.contains("Đang tải video") && p2.contains("2.0 MB") : "Got: " + p2;
    }

    private static void testGoogleSyncCookieDetectionAndBackupJson() throws Exception {
        assert !VeloGoogleSyncManager.hasGoogleAuthCookies(null);
        assert !VeloGoogleSyncManager.hasGoogleAuthCookies("NID=511=abcdef; CONSENT=YES+VN");
        assert VeloGoogleSyncManager.hasGoogleAuthCookies("NID=123; SID=g.a0001xyz; HSID=abc");
        assert VeloGoogleSyncManager.hasGoogleAuthCookies("PREF=f1=1; __Secure-1PSID=g.a0009secure");

        File dir1 = Files.createTempDirectory("velo_gsync_1").toFile();
        BrowserStorage s1 = new BrowserStorage(dir1);
        s1.recordHistory("VnExpress", "https://vnexpress.net", 1700001000L, false);
        s1.toggleBookmark("GitHub Velo", "https://github.com/hungnq131193-ux/Velo");

        String json = VeloGoogleSyncManager.exportSyncPayloadJson("user@gmail.com", s1);
        assert json.contains("user@gmail.com") && json.contains("https://vnexpress.net")
                && json.contains("GitHub Velo");

        File dir2 = Files.createTempDirectory("velo_gsync_2").toFile();
        BrowserStorage s2 = new BrowserStorage(dir2);
        int imported = VeloGoogleSyncManager.importSyncPayloadJson(json, s2);
        assert imported >= 2 : "Expected >= 2 synced items imported, got " + imported;
        assert !s2.loadHistory().isEmpty() && "https://vnexpress.net".equals(s2.loadHistory().get(0).url);
        assert s2.isBookmarked("https://github.com/hungnq131193-ux/Velo");
    }

    private static void testGoogleSignOutHeadersAndTwoWayCloudMerge() throws Exception {
        // __Host- prefixed Google cookies MUST NEVER set Domain= (RFC 6265bis rejects Domain= on __Host-)
        List<String> hostClears = VeloGoogleSyncManager.buildCookieClearHeaders(
                "__Host-1PLSID", "https://accounts.google.com");
        assert !hostClears.isEmpty();
        for (String h : hostClears) {
            assert !h.toLowerCase(Locale.ROOT).contains("domain=")
                    : "__Host- cookie expiration must not include Domain=: " + h;
            assert h.contains("Max-Age=0") && h.contains("Secure");
        }

        // __Secure-1PSID must include Secure + Domain=.google.com variant
        List<String> secClears = VeloGoogleSyncManager.buildCookieClearHeaders(
                "__Secure-1PSID", "https://www.google.com");
        boolean hasDotGoogle = false;
        for (String h : secClears) {
            assert h.contains("Secure") && h.contains("Max-Age=0");
            if (h.contains("Domain=.google.com")) hasDotGoogle = true;
        }
        assert hasDotGoogle : "Must expire .google.com domain cookie";

        // Two-way cloud merge when switching phones: Phone A cloud JSON + Phone B local storage -> merged union!
        File dirA = Files.createTempDirectory("velo_phone_a").toFile();
        BrowserStorage phoneA = new BrowserStorage(dirA);
        phoneA.recordHistory("Old Phone Search", "https://www.google.com/search?q=velo+browser", 1700002000L, false);
        phoneA.toggleBookmark("Old Phone Bookmark", "https://tinhte.vn");
        String cloudFromPhoneA = VeloGoogleSyncManager.exportSyncPayloadJson("hung@gmail.com", phoneA);

        File dirB = Files.createTempDirectory("velo_phone_b").toFile();
        BrowserStorage phoneB = new BrowserStorage(dirB);
        phoneB.recordHistory("New Phone Page", "https://tuoitre.vn", 1700005000L, false);
        phoneB.toggleBookmark("New Phone Bookmark", "https://dantri.com.vn");

        String mergedCloud = VeloGoogleSyncManager.mergeTwoWaySyncJson("hung@gmail.com", cloudFromPhoneA, phoneB);
        // Phone B now has BOTH Phone A and Phone B history & bookmarks!
        assert phoneB.isBookmarked("https://tinhte.vn") && phoneB.isBookmarked("https://dantri.com.vn");
        assert phoneB.loadHistory().size() >= 2;
        // And merged cloud JSON written back to Google Drive ALSO contains BOTH phones' data!
        assert mergedCloud.contains("https://tinhte.vn") && mergedCloud.contains("https://dantri.com.vn")
                && mergedCloud.contains("velo+browser") && mergedCloud.contains("https://tuoitre.vn");

        // Personalized Google suggest parser handles both JSON response cleanly
        List<String> parsed = OmniboxOverlay.parseSuggestJsonArray(
                "[\"velo\",[\"velo browser\",\"velo 1.0.7 apk\",\"tin tuc\"],[],{\"google:suggesttype\":[\"PERSONALIZED_QUERY\",\"QUERY\",\"QUERY\"]}]");
        assert parsed.size() == 3 && "velo browser".equals(parsed.get(0));
    }

    private static void testVideoSwipeToSeekGestureMathAndScript() {
        // Horizontal swipe right +50% of width on 200s video from 30s -> +60s (capped at 120s span) -> 90s
        int target = VeloCinemaPlayerActivity.computeSwipeSeekTargetMs(30_000, 200_000, 500f, 1000);
        assert target == 90_000 : "Expected 90000ms, got " + target;

        // Unknown duration (-1) still allows forward/backward relative seek clamped >= 0
        int unknownDurFwd = VeloCinemaPlayerActivity.computeSwipeSeekTargetMs(20_000, -1, 250f, 1000);
        assert unknownDurFwd > 20_000 : "Unknown duration must still seek forward, got " + unknownDurFwd;
        int unknownDurRw = VeloCinemaPlayerActivity.computeSwipeSeekTargetMs(10_000, -1, -500f, 1000);
        assert unknownDurRw == 0 : "Backward seek must clamp to 0, got " + unknownDurRw;

        // WebView injected script MUST capture on window, walk shadowRoot & iframes, avoid broad slider false-positives, and bridge cross-origin iframe seek
        String js = VeloVideoScriptBuilder.buildContentScript("tok123", true, true, "");
        assert js.contains("__velo_seek_hud") && js.contains("currentTime")
                : "WebView video script must include horizontal swipe-to-seek HUD";
        // 1.1.2: touchstart is captured (passively) on the window; the blocking touchmove sits on the
        // player box around each video, still in the capture phase before player overlays.
        assert js.contains("w.addEventListener('touchstart',onSwipeStart,{passive:true,capture:true})")
                && js.contains("el.addEventListener('touchmove',onSwipeMove,{passive:false,capture:true})")
                : "Must capture touch gestures before player overlays stopPropagation";
        assert js.contains("shadowRoot") && js.contains("composedPath")
                : "Must locate videos inside Shadow DOM web components";
        assert js.contains("onIframeSwipeSeek")
                : "Must bridge horizontal swipe-to-seek over cross-origin video iframes";
        assert !js.contains("/progress|scrub|seek|slider|ytp-chrome-bottom/i")
                : "Must not disable swipe-to-seek on .swiper-slider / full-player containers";
    }

    private static void testSwipeHomeVideoContinuityAndPipTransition() {
        // Cross-origin iframe video (jsPlaying=false, hasVideo=true) MUST stay awake on swipe-home when bgPlay is ON
        assert VeloVideoBridge.shouldKeepTabMediaAwakeOnBackground(true, false, true, false);
        // Main-frame playing video MUST stay awake when bgPlay is ON
        assert VeloVideoBridge.shouldKeepTabMediaAwakeOnBackground(true, true, true, false);
        // Active fullscreen -> PiP gesture transition MUST keep WebView awake even when bgPlay is OFF
        assert VeloVideoBridge.shouldKeepTabMediaAwakeOnBackground(false, false, true, true);
        // Normal webpage without video or with bgPlay OFF & not in PiP MUST NOT stay awake (saves battery)
        assert !VeloVideoBridge.shouldKeepTabMediaAwakeOnBackground(true, false, false, false);
        assert !VeloVideoBridge.shouldKeepTabMediaAwakeOnBackground(false, true, true, false);

        String js = VeloVideoScriptBuilder.buildContentScript("tok123", true, true, "");
        assert js.contains("__veloPreparePipTransition") && js.contains("pipGuardUntil")
                : "Must guard video playback across Android gesture-swipe-home fullscreen->PiP transition";
    }

    private static void testPopupAndAutoRedirectBlockerPolicies() {
        // 1. Background / timer popup without real user touch -> BLOCKED
        assert !VeloBrowserActivity.shouldAllowPopupWindow(
                true, false, false, false, false, "https://promo-casino.example/pop");
        // 2. Click-hijack popunder flagged by AdGuard $popup even with touch -> BLOCKED
        assert !VeloBrowserActivity.shouldAllowPopupWindow(
                true, true, true, false, true, "https://ad-redirect.xyz/jump");
        // 3. Google OAuth popup right after user tap -> ALLOWED
        assert VeloBrowserActivity.shouldAllowPopupWindow(
                true, true, true, false, false, "https://accounts.google.com/o/oauth2/v2/auth");
        // 4. Legitimate user-tapped target="_blank" link -> ALLOWED
        assert VeloBrowserActivity.shouldAllowPopupWindow(
                true, true, true, false, false, "https://github.com/hungnq131193-ux/Velo");

        // 5. External app auto-jump (intent:// / shopeevn://) without user touch -> BLOCKED
        assert VeloBrowserActivity.shouldBlockAutoRedirectOrJump(
                true, true, false, false, true, false, false, false);
        // 6. External app link WITH direct user gesture & recent touch -> NOT auto-blocked (prompts confirmation)
        assert !VeloBrowserActivity.shouldBlockAutoRedirectOrJump(
                true, true, true, false, false, true, false, false);
        // 7. Idle loaded page trying to JS auto-redirect location.href to another domain without touch -> BLOCKED
        assert VeloBrowserActivity.shouldBlockAutoRedirectOrJump(
                true, false, false, false, false, false, false, false);
        // 8. Normal server HTTP 302 redirect during active page load -> ALLOWED
        assert !VeloBrowserActivity.shouldBlockAutoRedirectOrJump(
                true, false, false, true, true, false, false, false);
        // 9. Same-site SPA/internal navigation -> ALLOWED
        assert !VeloBrowserActivity.shouldBlockAutoRedirectOrJump(
                true, false, false, false, false, false, true, false);

        // 10. Page-level popup guard scriptlet present when enabled
        String guardJs = ShieldsScriptlets.buildPageScriptletSource(true, true);
        assert guardJs.contains("window.open=function") : "Trusted-gesture window.open guard must be injected";
    }

    private static void testAdGuardFilterEngineAndBundledRuleset() throws Exception {
        ShieldsMatcher m = new ShieldsMatcher();
        String rules = ""
                + "! AdGuard ruleset features test\n"
                + "||doubleclick.net^$important\n"
                + "@@||doubleclick.net^$domain=news.vn\n"
                + "||cdn-media.example.com^\n"
                + "@@||cdn-media.example.com^$image\n"
                + "*/ads/banner/*.js$script\n"
                + "news.vn##.ad-top-banner\n"
                + "news.vn#@#.ad-top-banner\n"
                + "##.global-ad-slot\n"
                + "##.poisoned-ext:-abp-contains(Sponsored)\n"
                + "news.vn#$#.popup-overlay { display: none !important; }\n"
                + "news.vn#%#//scriptlet('set-constant', 'ads', 'false')\n";
        m.loadRulesFromString(rules, true);

        // 1. $important MUST override @@ exception!
        assert m.shouldBlock("https://securepubads.g.doubleclick.net/gampad/ads", "https://news.vn/",
                false, true, ShieldsMatcher.TYPE_SCRIPT)
                : "$important rule must override @@ site exception";

        // 2. @@||domain^$image MUST allow images ONLY, while STILL blocking scripts from that domain!
        assert !m.shouldBlock("https://cdn-media.example.com/logo.png", "https://news.vn/",
                false, true, ShieldsMatcher.TYPE_IMAGE)
                : "@@ $image exception must allow image request";
        assert m.shouldBlock("https://cdn-media.example.com/ad_loader.js", "https://news.vn/",
                false, true, ShieldsMatcher.TYPE_SCRIPT)
                : "@@ $image exception must NOT whitelist script requests on that domain!";

        // 3. Wildcard pattern */ads/banner/*.js$script MUST block matching script URL!
        assert m.shouldBlock("https://static.randomsite.org/v2/ads/banner/pop_v9.js", "https://news.vn/",
                false, true, ShieldsMatcher.TYPE_SCRIPT)
                : "Wildcard * script pattern must block matching script";
        assert !m.shouldBlock("https://static.randomsite.org/v2/ads/banner/pop_v9.js", "https://news.vn/",
                false, true, ShieldsMatcher.TYPE_IMAGE)
                : "$script rule must not block image resource type";

        // 4. Cosmetic CSS: #@#, #$#, and extended selector filtering + scriptlet #%# exclusion
        String css = m.buildCosmeticCss("https://news.vn/bai-viet", true);
        assert css.contains(".global-ad-slot") : "Valid generic selector must be present";
        assert !css.contains(":-abp-contains") : "Invalid extended pseudo-selector must be filtered out";
        assert !css.contains(".ad-top-banner") : "#@# cosmetic exception must unhide .ad-top-banner on news.vn";
        assert css.contains(".popup-overlay { display: none !important; }") : "AdGuard #$# CSS rule must be injected";
        assert !m.shouldBlock("https://news.vn/scriptlet/test", "https://news.vn/",
                false, true, ShieldsMatcher.TYPE_SCRIPT)
                : "#%# scriptlet line must NEVER leak into network rule buckets";

        // 5. Real bundled AdGuard ruleset audit
        File realAsset = new File("app/assets/shields_rules.txt");
        if (!realAsset.isFile()) {
            realAsset = new File("/opt/openclaw/velo-browser/app/assets/shields_rules.txt");
        }
        assert realAsset.isFile();
        ShieldsMatcher prod = new ShieldsMatcher();
        try (FileInputStream fis = new FileInputStream(realAsset)) {
            prod.loadRulesFromStream(fis, true);
        }
        assert prod.getRuleCount() >= 30000
                : "Bundled AdGuard ruleset must contain >= 30,000 active AdGuard rules, got " + prod.getRuleCount();
        // Major global & Vietnamese ad networks MUST be blocked
        for (String adUrl : new String[]{
                "https://securepubads.g.doubleclick.net/gampad/ads?iu=/123",
                "https://www.googlesyndication.com/pagead/js/adsbygoogle.js",
                "https://adi.admicro.vn/adt/banners/nam2015/4043/min_html5/banner.js",
                "https://jsc.mgid.com/t/i/tinhte.vn.12345.js",
                "https://cdn.taboola.com/libtrc/impl.js",
                "https://static.criteo.net/banners/atrk.gif",
                "https://mc.yandex.ru/metrika/tag.js"
        }) {
            assert prod.shouldBlock(adUrl, "https://vnexpress.net/", false, true, ShieldsMatcher.TYPE_SCRIPT)
                    : "AdGuard ruleset failed to block real ad script: " + adUrl;
        }
    }

    private static void testChangelogAndReadmeBrandSanitization() throws Exception {
        // Other browser names, base64-encoded so the guard itself does not spell them out.
        String[] encoded = {"dmlh", "Y2hyb21l", "Y2hvcm1l", "Y+G7kWMgY+G7kWM=", "Y29jY29j", "YnJhdmU="};
        String[] forbidden = new String[encoded.length];
        for (int i = 0; i < encoded.length; i++) {
            forbidden[i] = new String(java.util.Base64.getDecoder().decode(encoded[i]), StandardCharsets.UTF_8);
        }
        for (String relPath : new String[]{"CHANGELOG.md", "README.md"}) {
            File f = new File(relPath);
            if (!f.isFile()) {
                f = new File("/opt/openclaw/velo-browser/" + relPath);
            }
            assert f.isFile() : "Missing " + relPath;
            String lower = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8).toLowerCase(Locale.ROOT);
            for (String word : forbidden) {
                if (word.length() == 3) {
                    // whole word only, so ordinary substrings do not false-match
                    assert !lower.matches("(?s).*\\b" + word + "\\b.*")
                            : relPath + " must not mention another browser by name";
                } else {
                    assert !lower.contains(word)
                            : relPath + " must not mention another browser by name";
                }
            }
        }
    }
}
