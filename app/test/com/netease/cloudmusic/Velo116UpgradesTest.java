package com.netease.cloudmusic;

import java.util.ArrayList;
import java.util.List;

/** 1.1.6 upgrades A–F: per-site text/dark, "Đọc tiếp", "Xem tiếp", tab search, smart tab sleep, OTA hash + XHR scope. */
public class Velo116UpgradesTest {

    public static void main(String[] args) throws Exception {
        perSiteRules();
        perSiteWiring();
        readingPositions();
        readingWiring();
        continueWatching();
        continueWiring();
        tabSearch();
        tabSleep();
        otaDigest();
        xhrScope();
        System.out.println("Velo116UpgradesTest OK");
    }

    static final long DAY = 24L * 3600L * 1000L;

    // ---- A
    static void perSiteRules() {
        VeloSiteRules.resetExtraForTest();
        assert VeloSiteRules.textZoom(null, "https://vnexpress.net/a") == 100 : "default 100 %";
        VeloSiteRules.setTextZoom(null, "https://m.vnexpress.net/a", 130, true);
        assert VeloSiteRules.textZoom(null, "https://vnexpress.net/b") == 130 : "same site, any page";
        assert VeloSiteRules.textZoom(null, "https://tuoitre.vn/") == 100 : "other site untouched";
        VeloSiteRules.setTextZoom(null, "https://vnexpress.net/", 100, true);
        assert VeloSiteRules.textZoom(null, "https://vnexpress.net/b") == 100 : "back to default drops the entry";
        assert VeloSiteRules.stepZoom(100, 1) == 110 && VeloSiteRules.stepZoom(100, -1) == 90;
        assert VeloSiteRules.stepZoom(200, 1) == 200 && VeloSiteRules.stepZoom(70, -1) == 70 : "clamped 70..200";
        assert VeloSiteRules.stepZoom(115, 1) == 130 || VeloSiteRules.stepZoom(115, 1) == 120;
        assert VeloSiteRules.effectiveDark(null, true) && !VeloSiteRules.effectiveDark(null, false);
        assert !VeloSiteRules.effectiveDark(Boolean.FALSE, true) && VeloSiteRules.effectiveDark(Boolean.TRUE, false);
        VeloSiteRules.setDark(null, "https://a.com/", false, true, true);
        assert Boolean.FALSE.equals(VeloSiteRules.darkOverride(null, "https://www.a.com/x")) : "off for this site only";
        VeloSiteRules.setDark(null, "https://a.com/", true, true, true);
        assert VeloSiteRules.darkOverride(null, "https://a.com/") == null : "same as global: no override kept";
        java.util.Set<String> e = new java.util.HashSet<String>();
        e.add("a.com=120");
        e.add("broken");
        e.add("b.vn=x");
        java.util.Map<String, Integer> m = VeloSiteRules.parseMap(e);
        assert m.size() == 1 && m.get("a.com") == 120;
        assert VeloSiteRules.toEntries(m).contains("a.com=120");
    }

    static void perSiteWiring() throws Exception {
        String act = Velo113FeaturesTest.src("VeloBrowserActivity.java");
        assert act.contains("private boolean webDarkFor(String url)");
        String apply = Velo113FeaturesTest.body(act, act.indexOf("private void applyWebDarkSettings(WebView wv, String url)"));
        assert apply.contains("webDarkFor(url)");
        assert act.contains("public int changeTextZoom(int dir)") && act.contains("setTextZoom(VeloSiteRules.textZoom(");
        String menu = Velo113FeaturesTest.src("SiteCardMenu.java");
        assert menu.contains("textSizeRow()") && menu.contains("int changeTextZoom(int dir);");
        assert SiteCardMenu.darkSiteState(true, true).contains("trang này") && SiteCardMenu.darkSiteState(false, false).equals("Tắt");
    }

    // ---- B
    static void readingPositions() {
        assert "https://a.vn/x?id=2".equals(ReadingPositions.key("https://a.vn/x?utm_source=fb&id=2#top"));
        assert "https://a.vn/x".equals(ReadingPositions.key("https://a.vn/x?fbclid=1"));
        assert ReadingPositions.key("velo://newtab") == null && ReadingPositions.key(null) == null;
        long[] d = ReadingPositions.decode(ReadingPositions.encode(420, 99L));
        assert d != null && d[0] == 420 && d[1] == 99L;
        assert ReadingPositions.decode("x|y") == null && ReadingPositions.decode("7") == null;
        long now = 100 * DAY;
        assert ReadingPositions.worthResuming(420, now - DAY, now);
        assert !ReadingPositions.worthResuming(20, now - DAY, now) : "near the top: nothing to continue";
        assert !ReadingPositions.worthResuming(995, now - DAY, now) : "finished";
        assert !ReadingPositions.worthResuming(420, now - 40 * DAY, now) : "too old";
        String js = ReadingPositions.resumeScript(420);
        assert js.contains("0.42") && js.contains("scrollTo") && js.contains(">ih*0.3") : "never fights a user who already scrolled";
    }

    static void readingWiring() throws Exception {
        String act = Velo113FeaturesTest.src("VeloBrowserActivity.java");
        String resume = Velo113FeaturesTest.body(act, act.indexOf("private void maybeResumeReading("));
        assert resume.contains("isIncognitoMode()") && resume.contains("Về đầu trang");
        String remember = Velo113FeaturesTest.body(act, act.indexOf("private void rememberReadingPosition("));
        assert remember.contains("isIncognitoMode()") : "incognito never stores positions";
        String bridge = Velo113FeaturesTest.body(act, act.indexOf("public void s(final int dy, final int top)"));
        assert bridge.contains("isAutoHideBars") : "the always-on scroll script moves bars only with auto-hide";
        String stop = Velo113FeaturesTest.body(act, act.indexOf("protected void onStop()"));
        assert stop.contains("rememberReadingPosition(front)");
    }

    // ---- C
    static void continueWatching() {
        assert "dQw4w9WgXcQ".equals(ContinueWatching.youtubeId("https://m.youtube.com/watch?v=dQw4w9WgXcQ&t=10s"));
        assert "dQw4w9WgXcQ".equals(ContinueWatching.youtubeId("https://youtu.be/dQw4w9WgXcQ?si=x"));
        assert ContinueWatching.youtubeId("https://m.youtube.com/shorts/abcdefghijk") == null : "Shorts never";
        assert ContinueWatching.youtubeId("https://phim.vn/xem?v=1") == null;
        assert "yt:dQw4w9WgXcQ".equals(ContinueWatching.key("https://www.youtube.com/watch?v=dQw4w9WgXcQ&list=x"));
        assert ContinueWatching.classify(100, 120) == 0 : "short clip ignored";
        assert ContinueWatching.classify(10, 3600) == 0 : "barely started";
        assert ContinueWatching.classify(600, 3600) == 1;
        assert ContinueWatching.classify(3570, 3600) == -1 : "finished";
        long now = 50 * DAY;
        List<ContinueWatching.Entry> l = ContinueWatching.apply(new ArrayList<ContinueWatching.Entry>(),
                "https://m.youtube.com/watch?v=dQw4w9WgXcQ", "Phim A", 600, 3600, now);
        assert l != null && l.size() == 1 && l.get(0).positionS == 600;
        assert ContinueWatching.apply(l, "https://m.youtube.com/watch?v=dQw4w9WgXcQ", "Phim A", 605, 3600, now + 5000) == null
                : "throttled while playing";
        List<ContinueWatching.Entry> l2 = ContinueWatching.apply(l, "https://phim.vn/tap-2", "Tập 2", 900, 2700, now + 60_000);
        assert l2.size() == 2 && l2.get(0).title.equals("Tập 2") : "newest first";
        List<ContinueWatching.Entry> l3 = ContinueWatching.apply(l2, "https://youtu.be/dQw4w9WgXcQ", "", 3590, 3600, now + 90_000);
        assert l3.size() == 1 && l3.get(0).url.contains("phim.vn") : "finished video leaves the list";
        List<ContinueWatching.Entry> big = new ArrayList<ContinueWatching.Entry>();
        for (int i = 0; i < 12; i++) {
            big = ContinueWatching.apply(big, "https://p.vn/" + i, "x", 600, 3600, now + i * 60_000L);
        }
        assert big.size() == ContinueWatching.MAX : "capped";
        List<ContinueWatching.Entry> round = ContinueWatching.decode(ContinueWatching.encode(l2));
        assert round.size() == 2 && round.get(1).durationS == 3600 && round.get(0).title.equals("Tập 2");
        assert ContinueWatching.decode("broken\nline").isEmpty();
        String r = ContinueWatching.resumeUrl(l.get(0));
        assert r.contains("v=dQw4w9WgXcQ") && r.contains("&t=597s") : r;
        assert ContinueWatching.resumeUrl(l2.get(0)).equals("https://phim.vn/tap-2");
        assert ContinueWatching.remaining(l.get(0)).equals("còn 50 phút");
        assert ContinueWatching.clean("a\tb\nc").equals("a b c");
    }

    static void continueWiring() throws Exception {
        String v = Velo113FeaturesTest.src("VeloVideoBridge.java");
        String ms = v.substring(v.indexOf("public void onMediaSession("));
        assert ms.indexOf("ContinueWatching.record(") > ms.indexOf("isIncognito()") : "never in incognito";
        assert ms.contains("info.muted ? null") : "muted previews never listed";
        String ntp = Velo113FeaturesTest.src("NewTabPageView.java");
        assert ntp.contains("buildContinueWatching(ctx, dark)") && ntp.contains("ContinueWatching.signature(ctx)");
        String sb = Velo113FeaturesTest.src("VeloVideoScriptBuilder.java");
        assert sb.contains("setInterval(function(){if(msEl&&!msEl.paused&&!document.hidden)msReport();},15000)");
    }

    // ---- D
    static void tabSearch() throws Exception {
        assert TabSwitcherView.matches("Tin tức hôm nay", "https://vnexpress.net/", "tin tuc");
        assert TabSwitcherView.matches("Video", "https://m.youtube.com/watch", "youtube");
        assert TabSwitcherView.matches("A", "b", "  ");
        assert !TabSwitcherView.matches("Tin tức", "https://vnexpress.net/", "bong da");
        assert TabSwitcherView.matches("Bóng đá Việt Nam", "https://x.vn", "viet bong") : "every word, any order";
        String sw = Velo113FeaturesTest.src("TabSwitcherView.java");
        assert sw.contains("c.getVisibility() != GONE") : "hidden cards take no grid space";
        assert sw.contains("m.sleeping = h.model.sleeping") : "preview refresh keeps icon and sleep state";
        String act = Velo113FeaturesTest.src("VeloBrowserActivity.java");
        assert act.contains("\"Tìm tab\"") && act.contains("tabSwitcherOverlay.openSearch()");
        String hide = Velo113FeaturesTest.body(act, act.indexOf("private void hideTabSwitcher()"));
        assert hide.contains("resetSearch()");
    }

    // ---- E
    static void tabSleep() throws Exception {
        long now = 10 * DAY;
        long idle = MemoryGuard.TAB_IDLE_SLEEP_MS;
        assert MemoryGuard.shouldSleepIdleTab(false, true, false, now - idle - 1, now);
        assert !MemoryGuard.shouldSleepIdleTab(true, true, false, now - idle - 1, now) : "front tab never";
        assert !MemoryGuard.shouldSleepIdleTab(false, true, true, now - idle - 1, now) : "playing / loading never";
        assert !MemoryGuard.shouldSleepIdleTab(false, false, false, now - idle - 1, now) : "already asleep";
        assert !MemoryGuard.shouldSleepIdleTab(false, true, false, now - 60_000L, now) : "used a minute ago";
        assert !MemoryGuard.shouldSleepIdleTab(false, true, false, 0L, now) : "unknown time";
        String act = Velo113FeaturesTest.src("VeloBrowserActivity.java");
        String sleep = Velo113FeaturesTest.body(act, act.indexOf("private int sleepIdleTabs()"));
        assert sleep.contains("VeloConfig.isTabSleep(") && sleep.contains("rememberReadingPosition(t)")
                && sleep.contains("shouldKeepWebViewAwake");
        String sw = Velo113FeaturesTest.body(act, act.indexOf("private void switchToTab(int index)"));
        assert sw.contains("sleepIdleTabs()");
        String stop = Velo113FeaturesTest.body(act, act.indexOf("protected void onStop()"));
        assert stop.contains("sleepIdleTabs()");
    }

    // ---- F
    static void otaDigest() throws Exception {
        String hex = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
        assert hex.equals(VeloUpdateManager.sha256FromDigest("sha256:" + hex.toUpperCase()));
        assert VeloUpdateManager.sha256FromDigest("sha1:abc").isEmpty() && VeloUpdateManager.sha256FromDigest(null).isEmpty();
        assert VeloUpdateManager.sha256FromDigest("sha256:zz").isEmpty();
        assert VeloUpdateManager.digestMatches("", "whatever") : "old releases without digest still update";
        assert VeloUpdateManager.digestMatches(hex, hex) && !VeloUpdateManager.digestMatches(hex, "");
        String json = "{\"tag_name\":\"v9.9.9\",\"draft\":false,\"prerelease\":false,\"body\":\"x\",\"assets\":[{"
                + "\"name\":\"Velo-9.9.9.apk\",\"size\":12,\"digest\":\"sha256:" + hex + "\","
                + "\"browser_download_url\":\"https://github.com/hungnq131193-ux/Velo/releases/download/v9.9.9/Velo.apk\"}]}";
        VeloUpdateManager.ReleaseInfo ri = VeloUpdateManager.parseLatestReleaseJson(json, "1.1.5");
        assert ri != null && ri.hasUpdate && hex.equals(ri.sha256) : "digest read from the release";
        java.io.File f = java.io.File.createTempFile("velo", ".bin");
        java.nio.file.Files.write(f.toPath(), "abc".getBytes("UTF-8"));
        assert "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad".equals(VeloUpdateManager.sha256Hex(f));
        f.delete();
        String um = Velo113FeaturesTest.src("VeloUpdateManager.java");
        assert um.contains("digestMatches(info.sha256, sha256Hex(targetFile))");
    }

    static void xhrScope() {
        assert VeloXhrRelay.isDirectHost("https://m.youtube.com/youtubei/v1/next");
        assert VeloXhrRelay.isDirectHost("https://www.facebook.com/api/graphql/");
        assert !VeloXhrRelay.isDirectHost("https://sangtacviet.vip/index.php") : "reader sites keep the relay";
        assert !VeloXhrRelay.isDirectHost("https://notyoutube.com/x");
        assert VeloXhrRelay.register("POST", "https://m.youtube.com/x", "a", true, "", "", "https://m.youtube.com/", 1L).isEmpty();
    }
}
