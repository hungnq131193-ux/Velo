package com.netease.cloudmusic;

/** 1.1.6 review fixes: stale previews, tab close order, stored icons per site, screen-on for muted video. */
public class Velo116FixesTest {

    public static void main(String[] args) throws Exception {
        activeTabAfterClose();
        restoredPreviewsRefresh();
        iconsKeyedBySite();
        closedTabsLeaveNoPreview();
        mutedVideoLetsScreenSleep();
        mirrorLoopStopsInBackground();
        multipleFileUpload();
        janitorPolicy();
        janitorSites();
        janitorWiring();
        readingRim();
        sleepingTabs();
        System.out.println("Velo116FixesTest OK");
    }

    static void activeTabAfterClose() throws Exception {
        // [A,B,C] on B: closing A keeps B (now index 0)
        assert VeloMotionSpec.activeAfterClose(1, 0, 2) == 0 : "left neighbour closed: same tab stays in front";
        // closing the front tab hands over to the right neighbour
        assert VeloMotionSpec.activeAfterClose(1, 1, 2) == 1;
        // closing the last tab while on it: the new last tab
        assert VeloMotionSpec.activeAfterClose(2, 2, 2) == 1;
        // closing a tab on the right changes nothing
        assert VeloMotionSpec.activeAfterClose(0, 2, 2) == 0;
        assert VeloMotionSpec.activeAfterClose(0, 0, 0) == 0 : "no tabs left";
        String act = Velo113FeaturesTest.src("VeloBrowserActivity.java");
        String close = Velo113FeaturesTest.body(act, act.indexOf("private void closeTabAt("));
        assert close.contains("VeloMotionSpec.activeAfterClose(") : "closeTabAt uses the shared rule";
    }

    static void restoredPreviewsRefresh() throws Exception {
        String act = Velo113FeaturesTest.src("VeloBrowserActivity.java");
        String target = Velo113FeaturesTest.body(act, act.indexOf("private Bitmap thumbTarget("));
        assert target.contains("!b.isMutable()") : "a preview read from disk is immutable: never draw into it";
    }

    static void iconsKeyedBySite() {
        String a = TabThumbStore.faviconSuffix("m.youtube.com");
        assert a != null && a.startsWith(".f-") && a.endsWith(".png");
        assert a.equals(TabThumbStore.faviconSuffix("M.YouTube.com")) : "host case does not matter";
        assert !a.equals(TabThumbStore.faviconSuffix("vnexpress.net")) : "another site, another file";
        assert TabThumbStore.faviconSuffix("") == null && TabThumbStore.faviconSuffix(null) == null;
        assert "abc".equals(TabThumbStore.stemOf("abc" + a)) : "prune still finds the tab";
        assert TabThumbStore.isStaleFavicon("abc.f.png", "abc", "abc" + a) : "1.1.5 icon name is replaced";
        assert TabThumbStore.isStaleFavicon("abc.f-1.png", "abc", "abc" + a) : "older site icon is replaced";
        assert !TabThumbStore.isStaleFavicon("abc" + a, "abc", "abc" + a) : "the new one stays";
        assert !TabThumbStore.isStaleFavicon("abc.t.jpg", "abc", "abc" + a) : "preview untouched";
        assert !TabThumbStore.isStaleFavicon("abcd.f.png", "abc", "abc" + a) : "another tab untouched";
        assert !TabThumbStore.isStaleFavicon("abc.f-1.png.tmp", "abc", "abc" + a) : "a write in flight untouched";
    }

    static void closedTabsLeaveNoPreview() throws Exception {
        String act = Velo113FeaturesTest.src("VeloBrowserActivity.java");
        String close = Velo113FeaturesTest.body(act, act.indexOf("private void closeTabAt("));
        String all = Velo113FeaturesTest.body(act, act.indexOf("private void closeAllTabs("));
        assert close.contains("forgetStoredThumbs()") && all.contains("forgetStoredThumbs()");
        String forget = Velo113FeaturesTest.body(act, act.indexOf("private void forgetStoredThumbs("));
        assert forget.contains("isIncognitoMode()") : "incognito never touches the folder";
    }

    static void mutedVideoLetsScreenSleep() throws Exception {
        assert VeloVideoBridge.shouldKeepScreenOn(false, true, false) : "video with sound keeps the screen on";
        assert !VeloVideoBridge.shouldKeepScreenOn(false, true, true) : "muted autoplay preview: normal timeout";
        assert VeloVideoBridge.shouldKeepScreenOn(true, false, true) : "fullscreen always keeps it on";
        String b = Velo113FeaturesTest.src("VeloBrowserActivity.java");
        String sync = Velo113FeaturesTest.body(b, b.indexOf("void syncKeepScreenOn()"));
        assert sync.contains("isAudibleVideoPlaying(") && sync.contains("keepScreenOnApplied");
        String v = Velo113FeaturesTest.src("VeloVideoBridge.java");
        String ms = v.substring(v.indexOf("public void onMediaSession("));
        assert ms.indexOf("state.mediaMuted = info.muted") < ms.indexOf("isIncognito()") : "muted state tracked in incognito too";
    }

    static void mirrorLoopStopsInBackground() throws Exception {
        String m = Velo113FeaturesTest.src("SettingsMirror.java");
        String loop = Velo113FeaturesTest.body(m, m.indexOf("private void updateLoop()"));
        assert loop.contains("getWindowVisibility() == VISIBLE");
        assert m.contains("protected void onWindowVisibilityChanged(");
    }

    static void multipleFileUpload() throws Exception {
        String act = Velo113FeaturesTest.src("VeloBrowserActivity.java");
        String chooser = Velo113FeaturesTest.body(act, act.indexOf("public boolean onShowFileChooser("));
        assert chooser.contains("EXTRA_ALLOW_MULTIPLE") && chooser.contains("MODE_OPEN_MULTIPLE");
        String picked = Velo113FeaturesTest.body(act, act.indexOf("private static Uri[] chosenFiles("));
        assert picked.contains("getClipData()") && picked.contains("parseResult(") : "all picked files reach the page";
    }

    static final long MB = VeloCacheJanitor.MB;
    static final long GB = VeloCacheJanitor.GB;
    static final long DAY = 24L * 3600L * 1000L;

    static void janitorPolicy() {
        assert VeloCacheJanitor.capBytes(500 * MB) == 48 * MB : "phone almost full: small cache";
        assert VeloCacheJanitor.capBytes(2 * GB) == 128 * MB;
        assert VeloCacheJanitor.capBytes(20 * GB) == 256 * MB;
        assert VeloCacheJanitor.due(0L, 1000L) : "first run";
        assert !VeloCacheJanitor.due(1000L, 1000L + 3600_000L) : "not again within 12 h";
        assert VeloCacheJanitor.due(1000L, 1000L + 13 * 3600_000L);
        assert VeloCacheJanitor.due(5000L, 1000L) : "clock moved back: run";
        long h = 3600_000L;
        assert VeloCacheJanitor.isStaleTemp("yt_v_123.mp4", 7 * h) && VeloCacheJanitor.isStaleTemp("yt_mux_1.mp4", 7 * h);
        assert !VeloCacheJanitor.isStaleTemp("yt_a_123.m4a", 1 * h) : "a download may still be writing";
        assert VeloCacheJanitor.isStaleTemp("velo_fast_9.tmp", 7 * h) && !VeloCacheJanitor.isStaleTemp("velo_fast_9.mp4", 7 * h);
        assert VeloCacheJanitor.isStaleTemp("velo-update.apk", 25 * h) && !VeloCacheJanitor.isStaleTemp("velo-update.apk", 2 * h);
        assert !VeloCacheJanitor.isStaleTemp("WebView", 99 * h) && !VeloCacheJanitor.isStaleTemp(null, 99 * h);
        assert "0 MB".equals(VeloCacheJanitor.formatBytes(0)) && "84 MB".equals(VeloCacheJanitor.formatBytes(84 * MB));
        assert "1,2 GB".equals(VeloCacheJanitor.formatBytes(GB + GB / 5)) : VeloCacheJanitor.formatBytes(GB + GB / 5);
        assert "2 GB".equals(VeloCacheJanitor.formatBytes(2 * GB));
        assert VeloCacheJanitor.levelColor(0.3f) == 0xFF22C55E && VeloCacheJanitor.levelColor(0.7f) == 0xFFF59E0B
                && VeloCacheJanitor.levelColor(1.4f) == 0xFFEF4444;
        VeloCacheJanitor.Report r = new VeloCacheJanitor.Report();
        r.httpCache = 84 * MB;
        r.cap = 256 * MB;
        r.siteData = 120 * MB;
        String line = VeloCacheJanitor.storageLine(r, GB + GB / 5, true);
        assert line.contains("84 MB") && line.contains("256 MB") && line.contains("120 MB") && line.contains("1,2 GB") : line;
        assert VeloCacheJanitor.storageLine(r, 0, false).contains("tắt");
    }

    static void janitorSites() {
        assert "m.example.com".equals(VeloCacheJanitor.hostOfOrigin("https://m.example.com:8443/"));
        assert "a.vn".equals(VeloCacheJanitor.hostOfOrigin("http://A.vn"));
        assert VeloCacheJanitor.hostOfOrigin("file:///sdcard") == null && VeloCacheJanitor.hostOfOrigin("chrome://x") == null;
        assert VeloCacheJanitor.sameSite("m.facebook.com", "www.facebook.com");
        assert VeloCacheJanitor.sameSite("static.xx.vn", "xx.vn") && !VeloCacheJanitor.sameSite("evilxx.vn", "xx.vn");
        long now = 400 * DAY;
        java.util.Map<String, Long> visits = new java.util.HashMap<String, Long>();
        visits.put("www.oldsite.com", now - 60 * DAY);
        visits.put("fresh.vn", now - 2 * DAY);
        java.util.Set<String> keep = new java.util.HashSet<String>();
        keep.add("bookmarked.net");
        assert VeloCacheJanitor.lastVisitFor("m.oldsite.com", visits) == now - 60 * DAY;
        assert VeloCacheJanitor.shouldClearSite("m.oldsite.com", 80 * MB, now - 60 * DAY, now, keep) : "big + 60 days idle";
        assert !VeloCacheJanitor.shouldClearSite("m.oldsite.com", 10 * MB, now - 60 * DAY, now, keep) : "small: kept";
        assert !VeloCacheJanitor.shouldClearSite("fresh.vn", 300 * MB, now - 2 * DAY, now, keep) : "used lately: kept";
        assert !VeloCacheJanitor.shouldClearSite("m.bookmarked.net", 300 * MB, 0L, now, keep) : "bookmark: kept";
        assert !VeloCacheJanitor.shouldClearSite("www.youtube.com", 900 * MB, 0L, now, keep) : "YouTube always kept";
        assert !VeloCacheJanitor.shouldClearSite("accounts.google.com", 900 * MB, 0L, now, keep) : "sign-in kept";
        assert !VeloCacheJanitor.shouldClearSite(null, 900 * MB, 0L, now, keep);
        // history must reach back 45 days, else no site is judged idle
        java.util.List<BrowserStorage.HistoryItem> young = new java.util.ArrayList<BrowserStorage.HistoryItem>();
        young.add(new BrowserStorage.HistoryItem("a", "https://fresh.vn/x", now - 3 * DAY));
        assert VeloCacheJanitor.visitsFrom(young, now) == null : "short history: unknown";
        assert VeloCacheJanitor.visitsFrom(new java.util.ArrayList<BrowserStorage.HistoryItem>(), now) == null : "cleared history";
        java.util.List<BrowserStorage.HistoryItem> old = new java.util.ArrayList<BrowserStorage.HistoryItem>(young);
        old.add(new BrowserStorage.HistoryItem("b", "https://www.oldsite.com/", now - 90 * DAY));
        old.add(new BrowserStorage.HistoryItem("c", "https://www.oldsite.com/2", now - 50 * DAY));
        java.util.Map<String, Long> v = VeloCacheJanitor.visitsFrom(old, now);
        assert v != null && v.get("www.oldsite.com") == now - 50 * DAY && v.get("fresh.vn") == now - 3 * DAY;
    }

    static void janitorWiring() throws Exception {
        String act = Velo113FeaturesTest.src("VeloBrowserActivity.java");
        String stop = Velo113FeaturesTest.body(act, act.indexOf("protected void onStop()"));
        assert stop.contains("runCacheJanitor(") && stop.contains("!isIncognitoMode()") : "background only, never incognito";
        String j = Velo113FeaturesTest.src("VeloCacheJanitor.java");
        String clean = Velo113FeaturesTest.body(j, j.indexOf("private static void cleanOnMain("));
        assert clean.contains("!host.mediaBusy()") : "never while media plays in the background";
        assert clean.contains("visits != null &&") : "site storage only with a long enough history";
        assert !j.contains("CookieManager") && !j.contains("removeAllCookies") : "logins are never touched";
        assert j.contains("VeloExecutors.io(") : "file walking off the UI thread";
        String set = Velo113FeaturesTest.src("VeloSettingsActivity.java");
        assert set.contains("buildStorageRows(gApp)") && set.contains("new SettingsTank(") && set.contains("cleanNow(");
        String clean2 = Velo113FeaturesTest.body(set, set.indexOf("private void cleanNow("));
        assert clean2.contains("helper.destroy()") : "the helper WebView is released";
        String tank = Velo113FeaturesTest.src("SettingsTank.java");
        String draw = Velo113FeaturesTest.body(tank, tank.indexOf("protected void onDraw("));
        assert !draw.contains("new Path(") && !draw.contains("new Paint(") : "no allocation per frame";
        assert draw.contains("changeAt = 0L") : "stops drawing once settled";
        assert tank.contains("VeloMotion.enabled(") : "still when motion is off";
    }

    static void readingRim() throws Exception {
        assert VeloMotionSpec.readFraction(-1) < 0f && VeloMotionSpec.readFraction(500) == 0.5f
                && VeloMotionSpec.readFraction(1400) == 1f;
        String act = Velo113FeaturesTest.src("VeloBrowserActivity.java");
        int js = act.indexOf("static final String BARS_SCROLL_JS");
        String script = act.substring(js, act.indexOf("private final class BarsScrollBridge"));
        assert script.contains("window.__veloBars.p(") && script.contains("requestAnimationFrame") : "rAF-throttled progress";
        assert act.contains("public void p(final int permille)");
        String upd = Velo113FeaturesTest.body(act, act.indexOf("private void updateReadingIsland()"));
        assert upd.contains("setProgress(");
        String cap = Velo113FeaturesTest.src("CapsuleBar.java");
        String isl = cap.substring(cap.indexOf("static final class Island"));
        String draw = Velo113FeaturesTest.body(isl, isl.indexOf("protected void onDraw("));
        assert draw.contains("getSegment(") && !draw.contains("new android.graphics.Path(") : "rim light, no allocation";
    }

    static void sleepingTabs() throws Exception {
        String act = Velo113FeaturesTest.src("VeloBrowserActivity.java");
        String cards = Velo113FeaturesTest.body(act, act.indexOf("private void refreshTabSwitcherCards()"));
        assert cards.contains("card.sleeping = ") && cards.contains("t.webView == null");
        String sw = Velo113FeaturesTest.src("TabSwitcherView.java");
        assert sw.contains("bindSleep(ctx, m.sleeping && !m.selected)") && sw.contains("VeloIcons.MOON");
    }
}
