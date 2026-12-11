package com.netease.cloudmusic;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public class Velo106FeaturesTest {

    public static void main(String[] args) throws Exception {
        testPreUpdatedAdblockRulesAndInstallSyncPolicy();
        testForegroundOnlyDnsLifecycleTracker();
        testVideoSnifferAndHlsParserFix();
        testPullToRefreshGestureMath();
        testDownloadsStorageIncognitoAndFormatting();
        testGithubOtaUpdaterJsonSemverAndApkValidation();
        testBatteryOptimizationContracts();
        System.out.println("ALL_VELO_106_FEATURES_TESTS_PASSED");
    }

    private static void testPreUpdatedAdblockRulesAndInstallSyncPolicy() throws Exception {
        assert ShieldsEngine.BUNDLED_RULES_TIMESTAMP_MS >= 1765000000000L
                : "Bundled ruleset must carry pre-updated epoch timestamp";

        // Fresh install (lastSyncedVCode == 0) -> auto sync
        assert ShieldsEngine.shouldAutoSyncOnInstall(10006, 0, 0L, 1_000_000L);
        // App upgrade (10005 -> 10006) -> auto sync
        assert ShieldsEngine.shouldAutoSyncOnInstall(10006, 10005, 999_000L, 1_000_000L);
        // Same version synced recently -> skip to save battery
        assert !ShieldsEngine.shouldAutoSyncOnInstall(10006, 10006, 900_000L, 1_000_000L);
        // Same version but > 7 days old -> refresh
        assert ShieldsEngine.shouldAutoSyncOnInstall(
                10006, 10006, 1_000_000L, 1_000_000L + 8L * 86_400_000L);

        File realAsset = new File("app/assets/shields_rules.txt");
        if (!realAsset.isFile()) {
            realAsset = new File("/opt/openclaw/velo-browser/app/assets/shields_rules.txt");
        }
        assert realAsset.isFile();
        ShieldsMatcher prod = new ShieldsMatcher();
        try (FileInputStream fis = new FileInputStream(realAsset)) {
            prod.loadRulesFromStream(fis, true);
        }
        assert prod.getRuleCount() >= 7500
                : "Pre-updated bundled standard + ABPVN ruleset must have >= 7500 active rules, got " + prod.getRuleCount();
        // Essential CDNs and Vietnamese news must remain unblocked
        assert !prod.shouldBlock("https://www.gstatic.com/ charts/loader.js".replace(" ", ""), "https://news.vn/", false, true);
        assert !prod.shouldBlock("https://cdn.jsdelivr.net/npm/vue@3/dist/vue.global.js", "https://app.vn/", false, true);
        assert !prod.shouldBlock("https://cdnjs.cloudflare.com/ajax/libs/jquery/3.7.1/jquery.min.js", "https://app.vn/", false, true);
        assert !prod.shouldBlock("https://vnexpress.net/thoi-su", "https://vnexpress.net/", true, true);
    }

    private static void testForegroundOnlyDnsLifecycleTracker() {
        VeloApp.DnsForegroundTracker tracker = new VeloApp.DnsForegroundTracker();
        assert !tracker.isDnsAllowedInForeground() : "DNS must not run before app opens";

        boolean startOnFirst = tracker.onMainActivityStarted();
        assert startOnFirst && tracker.isDnsAllowedInForeground() : "0 -> 1 must trigger DNS start";

        boolean startOnSecond = tracker.onMainActivityStarted();
        assert !startOnSecond && tracker.isDnsAllowedInForeground() : "1 -> 2 must keep DNS running without redundant start";

        tracker.onMainActivityStopped();
        assert tracker.isDnsAllowedInForeground() : "2 -> 1 intra-app transition must keep DNS alive";

        // Cross-process Incognito foreground keeps DNS alive even when main process count drops to 0
        tracker.setExternalProcessForeground(true);
        tracker.onMainActivityStopped();
        assert tracker.isDnsAllowedInForeground() : "Incognito foreground must keep DNS alive";

        // Closing Incognito while main process is 0 stops DNS
        tracker.setExternalProcessForeground(false);
        assert !tracker.isDnsAllowedInForeground() : "All Velo windows backgrounded must stop DNS";

        // A visible PiP window keeps DNS (and page loads) alive while the app is on the home screen
        tracker.onPipModeChanged(true);
        assert tracker.isDnsAllowedInForeground() : "PiP window must count as foreground for DNS";
        tracker.onPipModeChanged(false);
        assert !tracker.isDnsAllowedInForeground() : "Leaving PiP with no foreground window must stop DNS";
        tracker.onPipModeChanged(true);
        tracker.onPipModeChanged(true);
        tracker.onPipModeChanged(false);
        assert !tracker.isDnsAllowedInForeground() : "PiP flag must be idempotent, not a counter";
    }

    private static void testVideoSnifferAndHlsParserFix() {
        // 1. Extensionless CDN <video> stream with Sec-Fetch-Dest: video header MUST be captured
        int tiktokPrio = VeloVideoSniffer.classifyMediaUrl(
                "https://v16-webapp-prime.tiktok.com/video/tos/alisg/tos-alisg-pve-0037/oQ99887766",
                "video", "*/*");
        assert tiktokPrio >= 3 : "Extensionless Sec-Fetch-Dest: video stream must be captured, got " + tiktokPrio;

        // 2. MSE byte-range chunk (&range=0-245111) MUST NOT be false-captured as a full video
        int mseRangePrio = VeloVideoSniffer.classifyMediaUrl(
                "https://rr2---sn-abc.googlevideo.com/videoplayback?expire=1&mime=video%2Fmp4&range=0-245111",
                "empty", "*/*");
        assert mseRangePrio == 0 : "MSE byte-range chunk must be ignored, got " + mseRangePrio;

        // 3. Clean-URLs replaceState URL mismatch resilience + disguised #EXTM3U playlist capture
        VeloVideoSniffer sniffer = new VeloVideoSniffer();
        String dirtyPage = "https://motchill.example/xem-phim-tap-1?fbclid=IwAR998877&utm_source=fb";
        String cleanPage = "https://motchill.example/xem-phim-tap-1";
        String disguisedHls = "https://vip.opstream9.com/20261210/stream_api/998877.txt";
        sniffer.recordConfirmedHlsPlaylist(disguisedHls, dirtyPage);

        assert disguisedHls.equals(sniffer.resolveBestUrl(cleanPage, "blob:https://motchill.example/abcd-1234"))
                : "Stream captured before Clean-URLs replaceState must still resolve on cleaned URL";
        assert sniffer.isKnownHlsUrl(disguisedHls) : "Disguised #EXTM3U URL must be remembered as HLS";

        // 4. Master HLS playlist highest-bandwidth variant selection
        String masterM3u8 = "#EXTM3U\n"
                + "#EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360\n"
                + "360p/index.m3u8\n"
                + "#EXT-X-STREAM-INF:BANDWIDTH=2800000,RESOLUTION=1920x1080\n"
                + "1080p/index.txt\n"
                + "#EXT-X-STREAM-INF:BANDWIDTH=1400000,RESOLUTION=1280x720\n"
                + "720p/index.m3u8\n";
        String bestVariant = VeloHlsDownloader.selectBestVariantUrl(
                "https://vip.opstream9.com/vod/movie1/master.m3u8", masterM3u8);
        assert "https://vip.opstream9.com/vod/movie1/1080p/index.txt".equals(bestVariant)
                : "Expected 1080p variant, got " + bestVariant;

        // 5. Media HLS playlist parser (even with segments disguised as .jpg)
        String mediaM3u8 = "#EXTM3U\n"
                + "#EXT-X-VERSION:3\n"
                + "#EXT-X-TARGETDURATION:6\n"
                + "#EXT-X-MEDIA-SEQUENCE:10\n"
                + "#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\"\n"
                + "#EXTINF:5.0,\n"
                + "seg_001.jpg\n"
                + "#EXTINF:5.0,\n"
                + "https://cdn2.opstream9.com/seg_002.jpg\n"
                + "#EXT-X-ENDLIST\n";
        VeloHlsDownloader.ParsedMediaPlaylist parsed = VeloHlsDownloader.parseMediaPlaylist(
                "https://vip.opstream9.com/vod/movie1/1080p/index.txt", mediaM3u8);
        assert parsed != null && parsed.segments.size() == 2;
        assert parsed.mediaSequence == 10L;
        assert "https://vip.opstream9.com/vod/movie1/1080p/key.bin".equals(parsed.segments.get(0).keyUrl);
        assert "https://vip.opstream9.com/vod/movie1/1080p/seg_001.jpg".equals(parsed.segments.get(0).url);
        assert "https://cdn2.opstream9.com/seg_002.jpg".equals(parsed.segments.get(1).url);
    }

    private static void testPullToRefreshGestureMath() {
        assert PullToRefreshLayout.computeDragOffsetPx(12f, 24f, 280f) == 0f;
        float mid = PullToRefreshLayout.computeDragOffsetPx(184f, 24f, 280f);
        float far = PullToRefreshLayout.computeDragOffsetPx(500f, 24f, 280f);
        assert mid > 40f && mid < 160f : "Pull offset must be damped: " + mid;
        assert far > mid && far <= 280f : "Pull offset must cap at maxOffsetPx: " + far;

        // Multi-touch (pinch zoom) must NEVER trigger pull-to-refresh
        assert !PullToRefreshLayout.isEligibleVerticalPull(2f, 80f, 20f, 2, false, false);
        // Page scrolled down (childCanScrollUp == true) must NEVER trigger pull-to-refresh
        assert !PullToRefreshLayout.isEligibleVerticalPull(2f, 80f, 20f, 1, false, true);
        // Gesture that scrolled upward first must NEVER trigger pull-to-refresh on reverse
        assert !PullToRefreshLayout.isEligibleVerticalPull(2f, 80f, 20f, 1, true, false);
        // Horizontal swipe must NEVER trigger pull-to-refresh
        assert !PullToRefreshLayout.isEligibleVerticalPull(75f, 80f, 20f, 1, false, false);
        // Clean single-finger downward pull at top of page MUST be eligible
        assert PullToRefreshLayout.isEligibleVerticalPull(6f, 45f, 20f, 1, false, false);

        assert !PullToRefreshLayout.shouldTriggerRefresh(95f, 110f);
        assert PullToRefreshLayout.shouldTriggerRefresh(110f, 110f);
        assert !PullToRefreshLayout.isPullReversed(10f, 42f);
        assert PullToRefreshLayout.isPullReversed(60f, 42f);
    }

    private static void testDownloadsStorageIncognitoAndFormatting() throws Exception {
        File dir = Files.createTempDirectory("velo_dl_106").toFile();
        File tsv = new File(dir, "velo_downloads.tsv");
        // Write a legacy 3-column v1.0.5 line first to verify backward compatibility
        Files.write(tsv.toPath(), "old_report.pdf\thttps://vnexpress.net/old_report.pdf\t1700000100\n"
                .getBytes(StandardCharsets.UTF_8));

        BrowserStorage store = new BrowserStorage(dir);
        List<BrowserStorage.DownloadItem> legacy = store.loadDownloads(false);
        assert legacy.size() == 1 && "old_report.pdf".equals(legacy.get(0).fileName)
                && legacy.get(0).systemDownloadId == -1L;

        // Record rich 6-field normal download
        store.recordDownload(new BrowserStorage.DownloadItem(
                "Velo-1.0.6-vi.apk",
                "https://github.com/hungnq131193-ux/Velo/releases/download/v1.0.6/Velo-1.0.6-vi.apk",
                1700000200L,
                42L,
                265_420L,
                "content://downloads/public_downloads/42"
        ), false);

        List<BrowserStorage.DownloadItem> normalList = store.loadDownloads(false);
        assert normalList.size() == 2;
        BrowserStorage.DownloadItem top = normalList.get(0);
        assert "Velo-1.0.6-vi.apk".equals(top.fileName);
        assert top.systemDownloadId == 42L && top.sizeBytes == 265_420L;
        assert "content://downloads/public_downloads/42".equals(top.localUri);

        // Session-only Incognito download: visible in loadDownloads(true), NEVER persisted to disk
        BrowserStorage.clearIncognitoDownloads();
        store.recordDownload(new BrowserStorage.DownloadItem(
                "secret_photo.png", "data:image/png", 1700000300L, -1L, 12_800L, ""
        ), true);
        assert store.loadDownloads(true).size() == 1
                && "secret_photo.png".equals(store.loadDownloads(true).get(0).fileName);
        assert store.loadDownloads(false).size() == 2 : "Incognito download must not leak into normal list";
        String diskRaw = new String(Files.readAllBytes(tsv.toPath()), StandardCharsets.UTF_8);
        assert !diskRaw.contains("secret_photo.png") : "Incognito download must never touch disk";

        BrowserStorage.clearIncognitoDownloads();
        assert store.loadDownloads(true).isEmpty() : "Wiping incognito must clear session downloads";

        // Delete single normal item & clear
        store.deleteDownloadItem(1700000100L, "old_report.pdf", false);
        assert store.loadDownloads(false).size() == 1;
        store.clearDownloads(false);
        assert store.loadDownloads(false).isEmpty();

        // Clean UI formatting (fixes raw data:image/png & broken bullets)
        assert "Tệp trực tiếp (PNG)".equals(VeloDownloadsActivity.formatSourceLabel("data:image/png"));
        assert "web.telegram.org".equals(VeloDownloadsActivity.formatSourceLabel("blob:https://web.telegram.org/99aa-bb"));
        assert "github.com".equals(VeloDownloadsActivity.formatSourceLabel("https://github.com/hungnq131193-ux/Velo"));
        assert "259.2 KB".equals(VeloDownloadsActivity.formatFileSize(265_420L));
        assert "".equals(VeloDownloadsActivity.formatFileSize(-1L));

        String sub = VeloDownloadsActivity.buildItemSubtitle(265_420L, "Hoàn tất", "data:image/png", "08:45 10/12");
        assert "259.2 KB • Hoàn tất • Tệp trực tiếp (PNG) • 08:45 10/12".equals(sub) : "Got subtitle: " + sub;
    }

    private static void testGithubOtaUpdaterJsonSemverAndApkValidation() throws Exception {
        assert VeloUpdateManager.compareVersions("1.0.5", "v1.0.6") < 0;
        assert VeloUpdateManager.compareVersions("v1.0.6", "1.0.6") == 0;
        assert VeloUpdateManager.compareVersions("1.0.10", "v1.0.9") > 0;
        assert VeloUpdateManager.compareVersions("2.0.0", "1.9.99") > 0;

        String authenticGithubJson = "{"
                + "\"url\":\"https://api.github.com/repos/hungnq131193-ux/Velo/releases/499\","
                + "\"html_url\":\"https://github.com/hungnq131193-ux/Velo/releases/tag/v1.0.6\","
                + "\"author\":{\"login\":\"github-actions[bot]\",\"name\":\"Bot Nested Name\",\"html_url\":\"https://github.com/apps/github-actions\"},"
                + "\"tag_name\":\"v1.0.6\","
                + "\"name\":\"Velo Browser v1.0.6\","
                + "\"draft\":false,"
                + "\"prerelease\":false,"
                + "\"body\":\"## Điểm mới v1.0.6\\n- Vuốt xuống làm mới trang\\n- Cập nhật OTA từ GitHub\","
                + "\"assets\":["
                + "{\"name\":\"checksums.txt\",\"size\":128,\"browser_download_url\":\"https://github.com/hungnq131193-ux/Velo/releases/download/v1.0.6/checksums.txt\"},"
                + "{\"name\":\"Velo-1.0.6-vi.apk\",\"uploader\":{\"login\":\"github-actions[bot]\",\"name\":\"Uploader\"},\"size\":278528,"
                + "\"browser_download_url\":\"https://github.com/hungnq131193-ux/Velo/releases/download/v1.0.6/Velo-1.0.6-vi.apk\"}"
                + "]}";

        VeloUpdateManager.ReleaseInfo info = VeloUpdateManager.parseLatestReleaseJson(authenticGithubJson, "1.0.5");
        assert info != null && info.hasUpdate;
        assert "1.0.6".equals(info.version) : "Got version: " + info.version;
        assert "Velo-1.0.6-vi.apk".equals(info.apkName) : "Got apkName: " + info.apkName;
        assert info.apkSizeBytes == 278528L;
        assert "https://github.com/hungnq131193-ux/Velo/releases/download/v1.0.6/Velo-1.0.6-vi.apk".equals(info.downloadUrl);
        assert info.releaseNotes.contains("Vuốt xuống làm mới trang") && info.releaseNotes.contains("\n");

        // Same version -> hasUpdate == false
        VeloUpdateManager.ReleaseInfo upToDate = VeloUpdateManager.parseLatestReleaseJson(authenticGithubJson, "1.0.6");
        assert upToDate != null && !upToDate.hasUpdate;

        // Untrusted host must be rejected
        String evilJson = authenticGithubJson.replace(
                "https://github.com/hungnq131193-ux/Velo/releases/download/v1.0.6/Velo-1.0.6-vi.apk",
                "https://evil-mirror.example.com/Velo-1.0.6-vi.apk");
        VeloUpdateManager.ReleaseInfo rejected = VeloUpdateManager.parseLatestReleaseJson(evilJson, "1.0.5");
        assert rejected == null || (!rejected.hasUpdate && rejected.downloadUrl == null)
                : "Untrusted APK download host must never be accepted";

        // Draft release must be ignored
        String draftJson = authenticGithubJson.replace("\"draft\":false", "\"draft\":true");
        VeloUpdateManager.ReleaseInfo draftInfo = VeloUpdateManager.parseLatestReleaseJson(draftJson, "1.0.5");
        assert draftInfo == null || !draftInfo.hasUpdate;

        // Downloaded APK integrity validator
        File tmpDir = Files.createTempDirectory("velo_ota_zip").toFile();
        File badApk = new File(tmpDir, "bad.apk");
        Files.write(badApk.toPath(), "not-a-zip".getBytes(StandardCharsets.UTF_8));
        assert !VeloUpdateManager.isValidDownloadedApkFile(badApk, badApk.length());

        File validApk = new File(tmpDir, "valid.apk");
        try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(validApk))) {
            zos.putNextEntry(new ZipEntry("AndroidManifest.xml"));
            zos.write(new byte[]{1, 2, 3, 4});
            zos.closeEntry();
            zos.putNextEntry(new ZipEntry("classes.dex"));
            zos.write("dex\n035\0".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        assert VeloUpdateManager.isValidDownloadedApkFile(validApk, validApk.length());
        assert !VeloUpdateManager.isValidDownloadedApkFile(validApk, validApk.length() + 100L)
                : "Size mismatch (truncated download) must fail APK validation";
    }

    private static void testBatteryOptimizationContracts() {
        String scriptlet = ShieldsScriptlets.buildPageScriptletSource(true);
        assert scriptlet.contains("MutationObserver") : "YouTube ad skipper must be event-driven with MutationObserver";
        assert !scriptlet.contains("setInterval(") : "Eternal 500ms setInterval polling must be eliminated for battery savings";

        // Global WebView timer freezing only when no PiP, no fullscreen video, and no background audio playing
        assert VeloBrowserActivity.shouldFreezeWebViewTimersOnBackground(false, false, false);
        assert !VeloBrowserActivity.shouldFreezeWebViewTimersOnBackground(true, false, false);
        assert !VeloBrowserActivity.shouldFreezeWebViewTimersOnBackground(false, true, false);
        assert !VeloBrowserActivity.shouldFreezeWebViewTimersOnBackground(false, false, true);

        // Background tab hibernation: 6 tabs, active=5, live=[T,T,T,T,T,T], keepAwake=[T,F,F,F,F,F], seq=[1,2,3,4,5,6], maxLive=4
        // Tab 0 is oldest (seq=1) BUT playing background audio (keepAwake=true), so Tab 1 (seq=2) MUST be selected!
        int victim = VeloBrowserActivity.selectTabIndexToHibernate(
                6,
                5,
                new boolean[]{true, true, true, true, true, true},
                new boolean[]{true, false, false, false, false, false},
                new long[]{1L, 2L, 3L, 4L, 5L, 6L},
                4
        );
        assert victim == 1 : "Expected oldest non-awake background tab 1, got " + victim;

        // Within cap (3 live <= 4 maxLive) -> -1 (no hibernation needed)
        int none = VeloBrowserActivity.selectTabIndexToHibernate(
                4,
                3,
                new boolean[]{false, true, true, true},
                new boolean[]{false, false, false, false},
                new long[]{1L, 2L, 3L, 4L},
                4
        );
        assert none == -1;
    }
}
