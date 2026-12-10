package com.netease.cloudmusic;

import android.view.View;
import java.io.File;
import java.nio.file.Files;
import java.util.Arrays;

/**
 * Regression tests for the 1.0.8 fixes: sync deletions, history clear, sync JSON parsing,
 * auto-sync throttling, download retry policy and system-bar icon flags.
 */
public class Velo108FixesTest {

    public static void main(String[] args) throws Exception {
        testDeletedBookmarkIsNotResurrectedBySync();
        testBookmarkReaddedAfterDeletionSurvivesSync();
        testDeletedAndClearedHistoryStayDeleted();
        testSyncJsonKeyLookupIgnoresMatchingValues();
        testHistoryBatchMergeKeepsNewestAndCaps();
        testAutoSyncThrottle();
        testRetryableHttpCodes();
        testSystemBarIconFlags();
        testLegacyBookmarkFileStillLoads();
        testPipAllowedForPlayingInlineVideo();
        testDesktopViewportOverride();
        testVideoBarIsTapOnlyAndOutsideVideo();
        testPipScalingKeepsPageLayout();
        testNoDoublePipEntryOnAndroid12();
        testCropPipNeverResizesPage();
        testPipScriptAvoidsMainThreadChurn();
        testMediaSessionScript();
        testDesktopFitUsesRealPageWidth();
        testLegacySettingsMigration();
        System.out.println("ALL_VELO_108_FIXES_TESTS_PASSED");
    }

    private static BrowserStorage fresh(String name) throws Exception {
        return new BrowserStorage(Files.createTempDirectory(name).toFile());
    }

    private static void testDeletedBookmarkIsNotResurrectedBySync() throws Exception {
        BrowserStorage phone = fresh("velo108_bm_del");
        phone.toggleBookmark("Tinh Te", "https://tinhte.vn");
        String cloud = VeloGoogleSyncManager.exportSyncPayloadJson("a@b.c", phone);

        // User removes the bookmark; the Drive file still lists it.
        assert !phone.toggleBookmark("Tinh Te", "https://tinhte.vn");
        String merged = VeloGoogleSyncManager.mergeTwoWaySyncJson("a@b.c", cloud, phone);
        assert !phone.isBookmarked("https://tinhte.vn") : "Sync must not bring back a deleted bookmark";

        // A second device importing the merged file must drop it too.
        BrowserStorage other = fresh("velo108_bm_other");
        other.saveBookmarks(Arrays.asList(new BrowserStorage.BookmarkItem("Tinh Te", "https://tinhte.vn", 1L)));
        VeloGoogleSyncManager.importSyncPayloadJson(merged, other);
        assert !other.isBookmarked("https://tinhte.vn") : "Deletion must propagate to other devices";
    }

    private static void testBookmarkReaddedAfterDeletionSurvivesSync() throws Exception {
        BrowserStorage a = fresh("velo108_bm_a");
        a.toggleBookmark("X", "https://example.org/x");
        a.toggleBookmark("X", "https://example.org/x"); // delete -> tombstone
        String cloudWithTombstone = VeloGoogleSyncManager.exportSyncPayloadJson("", a);
        Thread.sleep(3L);

        BrowserStorage b = fresh("velo108_bm_b");
        VeloGoogleSyncManager.importSyncPayloadJson(cloudWithTombstone, b);
        assert b.toggleBookmark("X", "https://example.org/x") : "Re-adding must create the bookmark";
        VeloGoogleSyncManager.mergeTwoWaySyncJson("", cloudWithTombstone, b);
        assert b.isBookmarked("https://example.org/x") : "A bookmark added after the deletion must survive";
    }

    private static void testDeletedAndClearedHistoryStayDeleted() throws Exception {
        BrowserStorage s = fresh("velo108_hist");
        long t0 = System.currentTimeMillis() - 60_000L;
        s.recordHistory("A", "https://a.example", t0, false);
        s.recordHistory("B", "https://b.example", t0 + 1, false);
        String cloud = VeloGoogleSyncManager.exportSyncPayloadJson("", s);

        s.deleteHistoryItem("https://a.example");
        VeloGoogleSyncManager.mergeTwoWaySyncJson("", cloud, s);
        for (BrowserStorage.HistoryItem h : s.loadHistory()) {
            assert !h.url.equals("https://a.example") : "Deleted history entry came back after sync";
        }

        s.clearHistory();
        VeloGoogleSyncManager.mergeTwoWaySyncJson("", cloud, s);
        assert s.loadHistory().isEmpty() : "Cleared history came back after sync: " + s.loadHistory().size();

        // A visit made after the clear is kept.
        s.recordHistory("C", "https://c.example", System.currentTimeMillis() + 5L, false);
        VeloGoogleSyncManager.mergeTwoWaySyncJson("", cloud, s);
        assert s.loadHistory().size() == 1 && s.loadHistory().get(0).url.equals("https://c.example");
    }

    private static void testSyncJsonKeyLookupIgnoresMatchingValues() throws Exception {
        BrowserStorage src = fresh("velo108_json_src");
        // Titles equal to JSON keys used to make the parser read the wrong array.
        src.recordHistory("bookmarks", "https://h.example", 1000L, false);
        src.toggleBookmark("history", "https://bm.example");
        src.toggleBookmark("deleted", "https://bm2.example");
        String json = VeloGoogleSyncManager.exportSyncPayloadJson("", src);

        BrowserStorage dst = fresh("velo108_json_dst");
        VeloGoogleSyncManager.importSyncPayloadJson(json, dst);
        assert dst.isBookmarked("https://bm.example") && dst.isBookmarked("https://bm2.example");
        assert !dst.isBookmarked("https://h.example") : "History URL must not be parsed as a bookmark";
        assert dst.loadHistory().size() == 1 && dst.loadHistory().get(0).url.equals("https://h.example");
    }

    private static void testHistoryBatchMergeKeepsNewestAndCaps() throws Exception {
        BrowserStorage s = fresh("velo108_batch");
        s.recordHistory("old", "https://same.example", 1000L, false);
        java.util.List<BrowserStorage.HistoryItem> in = new java.util.ArrayList<BrowserStorage.HistoryItem>();
        in.add(new BrowserStorage.HistoryItem("newer", "https://same.example", 5000L));
        for (int i = 0; i < 700; i++) {
            in.add(new BrowserStorage.HistoryItem("p" + i, "https://p" + i + ".example", 2000L + i));
        }
        s.mergeHistoryBatch(in);
        java.util.List<BrowserStorage.HistoryItem> h = s.loadHistory();
        assert h.size() == 500 : "History must stay capped at 500, got " + h.size();
        assert h.get(0).url.equals("https://same.example") && h.get(0).timestampMs == 5000L;
        for (int i = 1; i < h.size(); i++) {
            assert h.get(i - 1).timestampMs >= h.get(i).timestampMs : "History must be newest-first";
        }
    }

    private static void testAutoSyncThrottle() {
        long now = 10_000_000L;
        assert VeloGoogleSyncManager.shouldAutoSyncAfterPageLoad(0L, now);
        assert !VeloGoogleSyncManager.shouldAutoSyncAfterPageLoad(now - 12_000L, now)
                : "Page loads must not rewrite the Drive file every 12 s";
        assert VeloGoogleSyncManager.shouldAutoSyncAfterPageLoad(
                now - VeloGoogleSyncManager.AUTO_SYNC_MIN_INTERVAL_MS, now);
        assert VeloGoogleSyncManager.shouldAutoSyncAfterPageLoad(now + 60_000L, now) : "Clock moved back";
    }

    private static void testRetryableHttpCodes() {
        assert VeloYoutubeExtractor.isRetryableHttp(500) && VeloYoutubeExtractor.isRetryableHttp(503);
        assert VeloYoutubeExtractor.isRetryableHttp(429) && VeloYoutubeExtractor.isRetryableHttp(408);
        assert !VeloYoutubeExtractor.isRetryableHttp(403) && !VeloYoutubeExtractor.isRetryableHttp(404);
        assert !VeloYoutubeExtractor.isRetryableHttp(410);
    }

    private static void testSystemBarIconFlags() {
        int light = VeloBrowserActivity.computeBrowserSystemUiFlags(false, 30);
        assert (light & View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR) != 0;
        assert (light & View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR) != 0
                : "Light theme needs dark navigation-bar icons";
        int dark = VeloBrowserActivity.computeBrowserSystemUiFlags(true, 30);
        assert (dark & (View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR)) == 0;
        int old = VeloBrowserActivity.computeBrowserSystemUiFlags(false, 24);
        assert (old & View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR) == 0 : "Flag is API 26+";
        int[] noFullscreen = {View.SYSTEM_UI_FLAG_FULLSCREEN, View.SYSTEM_UI_FLAG_HIDE_NAVIGATION,
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY};
        for (int f : noFullscreen) {
            assert (light & f) == 0 && (dark & f) == 0 : "Leaving fullscreen video must restore system bars";
        }
    }

    private static void testLegacyBookmarkFileStillLoads() throws Exception {
        File dir = Files.createTempDirectory("velo108_legacy").toFile();
        Files.write(new File(dir, "velo_bookmarks.tsv").toPath(),
                "Old\thttps://old.example\n".getBytes("UTF-8"));
        BrowserStorage s = new BrowserStorage(dir);
        assert s.isBookmarked("https://old.example");
        assert s.loadBookmarks().get(0).addedAtMs == 0L;
    }

    private static void testPipAllowedForPlayingInlineVideo() {
        assert VeloVideoBridge.shouldAllowOsPip(false, true) : "Playing inline video must go to PiP on Home";
        assert VeloVideoBridge.shouldAllowOsPip(true, false);
        assert !VeloVideoBridge.shouldAllowOsPip(false, false) : "A page without playing video must not shrink";
    }

    private static void testDesktopViewportOverride() {
        String js = VeloBrowserActivity.buildDesktopViewportJs(VeloBrowserActivity.DESKTOP_VIEWPORT_WIDTH);
        assert js.contains("width=1024") && js.contains("meta[name=") && js.contains("MutationObserver");
        assert js.contains("__veloDeskVp") : "Must be idempotent across repeated injections";
    }

    private static void testVideoBarIsTapOnlyAndOutsideVideo() {
        String js = VeloVideoScriptBuilder.buildContentScript("tok", true, true, "");
        assert !js.contains("if(BAR_ON)showBar(") && !js.contains("if(BAR_ON&&miniVid!==t)showBar(")
                : "Video bar must not pop up by itself on load/play";
        assert js.contains("r.bottom+6+bh") : "Video bar must sit below/above the video, not on it";
        assert js.contains(",3000);") : "Video bar auto-hides after 3 s";
    }

    private static void testPipScalingKeepsPageLayout() {
        // 1080px-wide page, 16:9 video, PiP window 480x270 -> page laid out 1080x608, scaled to fit.
        float[] t = VeloBrowserActivity.computePipScaling(1080, 16, 9, 480, 270);
        assert Math.round(t[3]) == 608 : "layout height " + t[3];
        assert Math.abs(t[0] - 270f / 608f) < 0.01f : "scale " + t[0];
        assert t[1] >= 0f && t[2] >= -0.5f : "content must be centred inside the PiP window";
        // Resizing the PiP window changes only the scale, never the layout size.
        float[] t2 = VeloBrowserActivity.computePipScaling(1080, 16, 9, 720, 405);
        assert t2[3] == t[3] && t2[0] > t[0];
    }

    private static void testNoDoublePipEntryOnAndroid12() {
        assert VeloVideoBridge.shouldLetSystemAutoEnter(31, true);
        assert VeloVideoBridge.shouldLetSystemAutoEnter(35, true);
        assert !VeloVideoBridge.shouldLetSystemAutoEnter(31, false) : "Not armed: must enter PiP manually";
        assert !VeloVideoBridge.shouldLetSystemAutoEnter(30, true) : "Android 11 has no auto-enter";
    }

    private static void testCropPipNeverResizesPage() {
        // 1080x1920 WebView, video area 1080x608 at y=300, PiP window 480x270: scale ~0.444,
        // video moved to the window origin, page layout untouched.
        float[] t = VeloBrowserActivity.computePipCrop(0, 300, 1080, 608, 480, 270);
        assert Math.abs(t[0] - 270f / 608f) < 0.002f : "scale " + t[0];
        assert Math.abs(t[2] + 300f * t[0]) < 1f : "video top must land at the window top, ty=" + t[2];
        assert t[1] >= 0f && t[1] < 2f : "tx " + t[1];
        // Bigger PiP window: only the transform changes.
        float[] t2 = VeloBrowserActivity.computePipCrop(0, 300, 1080, 608, 720, 405);
        assert t2[0] > t[0];
        String js = VeloVideoScriptBuilder.buildContentScript("tok", true, true, "");
        assert js.contains("window.__veloPipRect=") && js.contains("window.__veloPipHold=")
                : "Crop-mode PiP needs the rect query + playback hold";
        assert js.contains("window.scrollBy(0,r.top-oy-(vh-r.height)/2)")
                : "A partly hidden video is centred before cropping";
    }

    private static void testPipScriptAvoidsMainThreadChurn() {
        String js = VeloVideoScriptBuilder.buildContentScript("tok", true, true, "");
        assert js.contains("v.__veloSrcT&&Date.now()-v.__veloSrcT<4000")
                : "bestSrc must be cached (no DOM walk on every play/playing event)";
        assert js.contains("pipResumeLog.length<3") : "Auto-resume after a page pause must be rate limited";
        assert js.contains("function addedMedia(") : "Mutation rescans only for added video/iframe nodes";
        assert js.contains("if(fsPipActive&&pipTarget===t&&t.isConnected!==false)")
                : "Re-applying the fullscreen PiP isolation must be a no-op";
        assert js.contains("function reportRect(v){if(!v||fsPipActive||pipHold||!BRIDGE)return;");
    }

    private static void testMediaSessionScript() {
        String js = VeloVideoScriptBuilder.buildContentScript("tok", true, true, "");
        assert js.contains("window.__veloMediaCmd=") : "Notification controls need the page command hook";
        assert js.contains("if(!navigator.mediaSession)") : "WebView lacks the Media Session API: polyfill it";
        assert js.contains("BRIDGE.onMediaSession(") : "Audio and video state must reach the media service";
        assert js.contains("HTMLMediaElement.prototype.play=") : "Detached Audio() players must be tracked too";
        assert js.contains("m:!!(t.muted||t.volume===0)") : "Muted previews must not get media controls";
    }

    private static void testDesktopFitUsesRealPageWidth() {
        // 1080px screen, 1320px-wide desktop site: zoom must fit 1320, not just the 1024 viewport.
        float s = VeloBrowserActivity.computeDesktopFitScale(1080, 1320);
        assert Math.abs(s - 1080f / 1320f) < 0.001f : "scale " + s;
        assert Math.abs(VeloBrowserActivity.computeDesktopFitScale(1080, 600) - 1080f / 1024f) < 0.001f
                : "Never narrower than the desktop viewport";
    }

    private static void testLegacySettingsMigration() throws Exception {
        assert "shields_enabled".equals(VeloConfig.legacyShieldsKeyTarget("old_shields_enabled"));
        assert "clean_urls_enabled".equals(VeloConfig.legacyShieldsKeyTarget("old_clean_urls_enabled"));
        assert VeloConfig.legacyShieldsKeyTarget("shields_enabled") == null : "current key is not legacy";
        assert VeloConfig.legacyShieldsKeyTarget("velo_block_popups") == null;
        assert VeloConfig.legacyShieldsKeyTarget("dns_mode") == null;
        assert "custom_rules.txt".equals(ShieldsEngine.legacyRuleFileTarget("old_custom_rules.txt"));
        assert "filters_live.txt".equals(ShieldsEngine.legacyRuleFileTarget("old_shields_live.txt"));
        assert ShieldsEngine.legacyRuleFileTarget("adguard_shields_live.txt") == null : "retired list is deleted, not moved";
        assert ShieldsEngine.legacyRuleFileTarget("custom_rules.txt") == null;
        java.io.File dir = java.nio.file.Files.createTempDirectory("velo-rules").toFile();
        java.io.File old = new java.io.File(dir, "old_custom_rules.txt");
        java.nio.file.Files.write(old.toPath(), "||ads.example^".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        ShieldsEngine.migrateLegacyRuleFiles(dir);
        java.io.File moved = new java.io.File(dir, "custom_rules.txt");
        assert moved.isFile() && !old.exists() : "custom rules must be moved to the new name";
        moved.delete();
        dir.delete();
    }
}
