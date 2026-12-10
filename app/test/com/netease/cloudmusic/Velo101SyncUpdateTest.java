package com.netease.cloudmusic;

import java.io.File;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;

/** 1.0.1: search history backup/restore, Google sign-in fallback helpers, update popup rules. */
public class Velo101SyncUpdateTest {

    public static void main(String[] args) throws Exception {
        testExtractSearchQuery();
        testSearchStoreAndBackupRoundTrip();
        testClearHistoryAlsoClearsSearches();
        testSignInRefusalDetection();
        testGeckoIdentity();
        testEmailFromPage();
        testUpdatePromptRules();
        testReleaseNotesToPlain();
        testReleaseNotesOnlyNewestSection();
        testCloudOverwriteGuard();
        testSearchQueryGoogleHosts();
        System.out.println("ALL_VELO_101_SYNC_UPDATE_TESTS_PASSED");
    }

    private static void testExtractSearchQuery() {
        assert "thời tiết hà nội".equals(UrlClassifier.extractSearchQuery(
                "https://www.google.com/search?q=th%E1%BB%9Di+ti%E1%BA%BFt+h%C3%A0+n%E1%BB%99i&oq=x"));
        assert "abc".equals(UrlClassifier.extractSearchQuery("https://www.google.com.vn/search?hl=vi&q=abc#ip=1"));
        assert "cats".equals(UrlClassifier.extractSearchQuery("https://www.bing.com/search?q=cats"));
        assert "lofi".equals(UrlClassifier.extractSearchQuery("https://m.youtube.com/results?search_query=lofi"));
        assert "".equals(UrlClassifier.extractSearchQuery("https://www.google.com/maps?q=abc"));
        assert "".equals(UrlClassifier.extractSearchQuery("https://example.com/search?q=abc"));
        assert "".equals(UrlClassifier.extractSearchQuery("http://www.google.com/search?q=abc"));
        assert "".equals(UrlClassifier.extractSearchQuery(null));
    }

    private static File tempDir() throws Exception {
        File d = Files.createTempDirectory("velo101").toFile();
        d.deleteOnExit();
        return d;
    }

    private static void testSearchStoreAndBackupRoundTrip() throws Exception {
        BrowserStorage oldPhone = new BrowserStorage(tempDir());
        oldPhone.recordSearch("giá vàng hôm nay", 1000L, false);
        oldPhone.recordSearch("  lịch   âm  ", 2000L, false);
        oldPhone.recordSearch("Giá vàng hôm nay", 3000L, false); // same query, newer
        oldPhone.recordSearch("bí mật", 4000L, true);             // incognito: never stored
        List<BrowserStorage.SearchItem> qs = oldPhone.loadSearches();
        assert qs.size() == 2 : qs.size();
        assert "Giá vàng hôm nay".equals(qs.get(0).query) && qs.get(0).timestampMs == 3000L;
        assert "lịch âm".equals(qs.get(1).query) : qs.get(1).query;
        oldPhone.recordHistory("Trang", "https://vnexpress.net/", 5000L, false);

        String backup = VeloGoogleSyncManager.exportSyncPayloadJson("", oldPhone);
        assert backup.contains("\"searches\":[") : backup;

        BrowserStorage newPhone = new BrowserStorage(tempDir());
        newPhone.recordSearch("tin mới", 6000L, false);
        int n = VeloGoogleSyncManager.importSyncPayloadJson(backup, newPhone);
        assert n >= 3 : n;
        List<BrowserStorage.SearchItem> merged = newPhone.loadSearches();
        assert merged.size() == 3 : merged.size();
        assert "tin mới".equals(merged.get(0).query);
        assert newPhone.loadHistory().size() == 1;
        // importing twice changes nothing
        assert VeloGoogleSyncManager.importSyncPayloadJson(backup, newPhone) == 0;

        // a search deleted on one phone stays deleted after syncing
        newPhone.deleteSearch("lịch âm");
        String again = VeloGoogleSyncManager.exportSyncPayloadJson("", newPhone);
        VeloGoogleSyncManager.importSyncPayloadJson(again, oldPhone);
        for (BrowserStorage.SearchItem it : oldPhone.loadSearches()) {
            assert !"lịch âm".equals(it.query) : "deleted search came back";
        }
        // tricky characters survive the round trip
        BrowserStorage a = new BrowserStorage(tempDir());
        a.recordSearch("say \"hi\" \\ there", 10L, false);
        BrowserStorage b = new BrowserStorage(tempDir());
        VeloGoogleSyncManager.importSyncPayloadJson(VeloGoogleSyncManager.exportSyncPayloadJson("", a), b);
        assert "say \"hi\" \\ there".equals(b.loadSearches().get(0).query) : b.loadSearches().get(0).query;
    }

    private static void testClearHistoryAlsoClearsSearches() throws Exception {
        BrowserStorage s = new BrowserStorage(tempDir());
        s.recordSearch("old", 1L, false);
        s.clearHistory();
        assert s.loadSearches().isEmpty();
        // older searches from a backup do not come back after "clear"
        BrowserStorage other = new BrowserStorage(tempDir());
        other.recordSearch("old", 1L, false);
        VeloGoogleSyncManager.importSyncPayloadJson(VeloGoogleSyncManager.exportSyncPayloadJson("", other), s);
        assert s.loadSearches().isEmpty();
    }

    private static void testSignInRefusalDetection() {
        assert VeloGoogleSyncManager.isSignInRejectedUrl(
                "https://accounts.google.com/v3/signin/rejected?continue=https%3A%2F%2Fmyaccount.google.com");
        assert VeloGoogleSyncManager.isSignInRejectedUrl(
                "https://accounts.google.com/signin/v2/deniedsigninrejected?hl=vi");
        assert VeloGoogleSyncManager.isSignInRejectedUrl(
                "https://accounts.google.com/o/oauth2/auth?error=disallowed_useragent");
        assert !VeloGoogleSyncManager.isSignInRejectedUrl(
                "https://accounts.google.com/ServiceLogin?continue=https%3A%2F%2Fx.com%2Frejected");
        assert !VeloGoogleSyncManager.isSignInRejectedUrl("https://example.com/signin/rejected");
        assert VeloGoogleSyncManager.REJECTED_PAGE_PROBE_JS.contains("may not be secure");
    }

    private static void testGeckoIdentity() {
        long dec2026 = 1796947200000L; // 2026-12-10
        int v = VeloGoogleSyncManager.geckoMajorFor(dec2026);
        assert v >= 155 && v <= 160 : v;
        assert VeloGoogleSyncManager.geckoMajorFor(0L) == 140;
        String ua = VeloGoogleSyncManager.buildGeckoMobileUserAgent(dec2026);
        assert ua.contains("Firefox/" + v + ".0") && ua.contains("rv:" + v + ".0") && !ua.contains("wv") : ua;
        assert !ua.contains("Chrome") && !ua.contains("AppleWebKit");
        String shim = VeloGoogleSyncManager.buildGeckoShim();
        assert shim.contains("userAgentData") && shim.contains("window.chrome");
    }

    private static void testEmailFromPage() {
        assert "an.nguyen@gmail.com".equals(VeloGoogleSyncManager.parseEmailFromJsResult("\"an.nguyen@gmail.com\""));
        assert "".equals(VeloGoogleSyncManager.parseEmailFromJsResult("\"\""));
        assert "".equals(VeloGoogleSyncManager.parseEmailFromJsResult(null));
        assert VeloGoogleSyncManager.PAGE_EMAIL_PROBE_JS.contains("\\.");
    }

    private static void testUpdatePromptRules() {
        long now = 10_000_000_000L;
        assert VeloUpdateManager.shouldPromptAutomatically("1.0.2", "", "", 0L, now);
        assert !VeloUpdateManager.shouldPromptAutomatically("1.0.2", "v1.0.2", "", 0L, now);
        assert VeloUpdateManager.shouldPromptAutomatically("1.0.3", "1.0.2", "", 0L, now);
        // "Để sau": same version again only after a day
        assert !VeloUpdateManager.shouldPromptAutomatically("1.0.2", "", "1.0.2", now - 3600_000L, now);
        assert VeloUpdateManager.shouldPromptAutomatically("1.0.2", "", "1.0.2",
                now - VeloUpdateManager.REMIND_LATER_MS, now);
        assert VeloUpdateManager.shouldPromptAutomatically("1.0.3", "", "1.0.2", now, now);
        assert !VeloUpdateManager.shouldPromptAutomatically("", "", "", 0L, now);
    }

    private static void testReleaseNotesToPlain() {
        String md = "## Có gì mới\r\n\r\n- **Sao lưu** lịch sử\n* Xem [trang](https://x.y/z) `mới`\n---\nHết";
        String plain = VeloUpdateManager.releaseNotesToPlain(md);
        assert plain.equals("• Sao lưu lịch sử\n• Xem trang mới\nHết") : plain;
        assert "".equals(VeloUpdateManager.releaseNotesToPlain(null));
        assert Arrays.asList(plain.split("\n")).size() == 3;
    }

    private static void testReleaseNotesOnlyNewestSection() {
        String md = "# Changelog\n\n## v1.0.2 (2026-12-20)\n\n- Mới A\n- Mới B\n\n## v1.0.1 (2026-12-10)\n\n- Cũ";
        String plain = VeloUpdateManager.releaseNotesToPlain(md);
        assert plain.equals("\u2022 Mới A\n\u2022 Mới B") : plain;
    }

    private static void testCloudOverwriteGuard() {
        assert !VeloGoogleSyncManager.isSafeToOverwriteCloudFile(null);            // read failed
        assert VeloGoogleSyncManager.isSafeToOverwriteCloudFile("");               // new empty backup file
        assert VeloGoogleSyncManager.isSafeToOverwriteCloudFile("  \n");
        assert VeloGoogleSyncManager.isSafeToOverwriteCloudFile(
                "{\"schema\":\"velo_google_sync_v2\",\"account\":\"\"}");
        assert !VeloGoogleSyncManager.isSafeToOverwriteCloudFile("{\"name\":\"my notes\"}"); // wrong file
        assert !VeloGoogleSyncManager.isSafeToOverwriteCloudFile("PK\u0003\u0004binary");
    }

    private static void testSearchQueryGoogleHosts() {
        assert "a".equals(UrlClassifier.extractSearchQuery("https://google.com/search?q=a"));
        assert "a".equals(UrlClassifier.extractSearchQuery("https://www.google.co.jp/search?q=a"));
        assert "a".equals(UrlClassifier.extractSearchQuery("https://www.google.de/search?q=a"));
        assert "".equals(UrlClassifier.extractSearchQuery("https://google.evil.com/search?q=a"));
        assert "".equals(UrlClassifier.extractSearchQuery("https://www.google.com.evil.io/search?q=a"));
    }
}
