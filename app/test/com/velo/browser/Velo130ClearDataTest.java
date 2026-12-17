package com.velo.browser;

import java.io.File;
import java.nio.file.Files;
import java.util.List;

/**
 * 1.3.0: "Xoá dữ liệu duyệt web" — pick items, time range for history, clear on exit, per-site cookies
 * (Secure / domain-wide / path cookies too).
 */
public class Velo130ClearDataTest {

    public static void main(String[] args) throws Exception {
        ranges();
        exitModes();
        cookieDomainsAndPaths();
        expireLines();
        names();
        historySince();
        rangeCounts();
        wiring();
        System.out.println("Velo130ClearDataTest OK");
    }

    static void ranges() {
        long now = 10_000_000_000L;
        assert VeloClearData.sinceFor(0, now) == now - 3600_000L : "1 giờ";
        assert VeloClearData.sinceFor(1, now) == now - 24 * 3600_000L : "24 giờ";
        assert VeloClearData.sinceFor(3, now) == now - 28L * 24 * 3600_000L : "4 tuần";
        assert VeloClearData.sinceFor(VeloClearData.RANGE_ALL, now) == 0L : "mọi lúc = 0";
        assert VeloClearData.sinceFor(-1, now) == 0L && VeloClearData.sinceFor(99, now) == 0L : "bad index = all";
        assert VeloClearData.RANGE_LABELS.length == VeloClearData.RANGE_MS.length;
    }

    static void exitModes() {
        assert VeloClearData.exitMask(VeloClearData.EXIT_OFF) == 0;
        assert VeloClearData.exitMask(VeloClearData.EXIT_HISTORY) == VeloClearData.HISTORY;
        assert VeloClearData.exitMask(VeloClearData.EXIT_COOKIES_CACHE) == (VeloClearData.COOKIES | VeloClearData.CACHE);
        int all = VeloClearData.exitMask(VeloClearData.EXIT_ALL);
        assert (all & VeloClearData.HISTORY) != 0 && (all & VeloClearData.COOKIES) != 0 && (all & VeloClearData.CACHE) != 0;
        assert (all & VeloClearData.TABS) == 0 : "exit never closes tabs";
        assert VeloClearData.EXIT_LABELS.length == 4;
        assert VeloClearData.summary(VeloClearData.HISTORY | VeloClearData.CACHE).equals("Lịch sử • Bộ nhớ đệm");
        assert VeloClearData.summary(0).isEmpty();
    }

    static void cookieDomainsAndPaths() {
        List<String> d = VeloClearData.cookieDomains("m.shop.example.com");
        assert d.get(0).isEmpty() : "host-only first";
        assert d.contains("m.shop.example.com") && d.contains(".m.shop.example.com");
        assert d.contains("shop.example.com") && d.contains(".shop.example.com");
        assert d.contains("example.com") && d.contains(".example.com") : "down to the site " + d;
        assert !d.contains("com") && !d.contains(".com") : "never the public suffix";
        List<String> ip = VeloClearData.cookieDomains("192.168.1.2");
        assert ip.size() == 1 : "IP: host-only";
        List<String> p = VeloClearData.cookiePaths("/a/b/c");
        assert p.get(0).equals("/") && p.contains("/a") && p.contains("/a/b") && p.contains("/a/b/c") : p.toString();
        assert VeloClearData.cookiePaths("/").size() == 1;
        assert VeloClearData.cookiePaths(null).size() == 1;
        assert VeloClearData.cookiePaths("/x/").contains("/x");
    }

    static void expireLines() {
        String l = VeloClearData.expireLine("sid", ".example.com", "/", true);
        assert l.startsWith("sid=; Max-Age=0;") && l.contains("Path=/") && l.contains("Domain=.example.com")
                && l.endsWith("; Secure") : l;
        String hostOnly = VeloClearData.expireLine("__Host-a", "", "/", true);
        assert !hostOnly.contains("Domain=") : "__Host- cookies are host-only";
        assert !VeloClearData.expireLine("a", "", "/", false).contains("Secure");
    }

    static void names() {
        List<String> n = VeloClearData.cookieNames("a=1; b=2=3;  c ; a=4");
        assert n.size() == 3 && n.get(0).equals("a") && n.get(1).equals("b") && n.get(2).equals("c") : n.toString();
        assert VeloClearData.cookieNames(null).isEmpty() && VeloClearData.cookieNames("").isEmpty();
    }

    static void historySince() throws Exception {
        File dir = Files.createTempDirectory("velo-clear").toFile();
        BrowserStorage st = new BrowserStorage(dir);
        long now = System.currentTimeMillis();
        st.recordHistory("old", "https://old.example/", now - 10 * 24 * 3600_000L, false);
        st.recordHistory("new", "https://new.example/", now - 60_000L, false);
        st.recordSearch("tìm cũ", now - 10 * 24 * 3600_000L, false);
        st.recordSearch("tìm mới", now - 60_000L, false);
        int removed = st.clearHistorySince(now - 3600_000L);
        assert removed == 1 : "only the last hour, got " + removed;
        List<BrowserStorage.HistoryItem> left = st.loadHistory();
        assert left.size() == 1 && left.get(0).url.equals("https://old.example/") : "old page kept";
        assert st.loadSearches().size() == 1 && st.loadSearches().get(0).query.equals("tìm cũ") : "old search kept";
        boolean tomb = false;
        for (BrowserStorage.Tombstone t : st.loadTombstones()) {
            if (t.kind.equals(BrowserStorage.Tombstone.KIND_HISTORY) && t.url.equals("https://new.example/")) {
                tomb = true;
            }
        }
        assert tomb : "sync tombstone for the removed page";
        assert st.clearHistorySince(0L) == 1 && st.loadHistory().isEmpty() && st.loadSearches().isEmpty() : "all time";
    }

    static void rangeCounts() {
        long now = 1_000_000_000L;
        long[] t = {2, now - 1000L, now - 9_000_000L, now - 500L};
        assert VeloClearData.historyLine(t, 0L).equals("2 trang đã xem, 1 lượt tìm");
        assert VeloClearData.historyLine(t, now - 3600_000L).equals("1 trang đã xem, 1 lượt tìm") : "1 giờ";
        assert VeloClearData.historyLine(t, now).equals("Trống");
        assert VeloClearData.historyLine(new long[]{0}, 0L).equals("Trống");
        String cd = "";
        try {
            cd = Velo129Test.src("VeloClearData.java");
        } catch (Exception e) {
            throw new AssertionError(e);
        }
        int exit = cd.indexOf("static void onBrowserExit(");
        assert cd.indexOf("putBoolean(K_DIRTY, false).commit()", exit) > cd.indexOf("new Runnable()", exit)
                : "dirty mark cleared only after the clear finished";
    }

    static void wiring() throws Exception {
        String sheets = Velo129Test.src("VeloSheets.java");
        assert sheets.contains("VeloClearData.show(act, incognito") : "history sheet opens the new sheet";
        assert sheets.contains("VeloClearData.clearSite(currentUrl)") && sheets.contains("VeloClearData.showSiteCookies(");
        assert !sheets.contains("confirmClearBrowsingData") : "old all-or-nothing dialog gone";
        String act = Velo129Test.src("VeloBrowserActivity.java");
        assert act.contains("VeloClearData.onBrowserCreate(this, this)") : "missed exit clear on next start";
        assert act.contains("isFinishing() && !isChangingConfigurations()") && act.contains("VeloClearData.onBrowserExit(this, this)");
        int exit = act.indexOf("VeloClearData.onBrowserExit(this, this)");
        int destroyTabs = act.indexOf("destroyTabWebView(t);", exit);
        assert exit > 0 && destroyTabs > exit : "exit clear runs while tabs still have WebViews";
        assert act.contains("VeloClearData.consumePendingCloseTabs(this)");
        assert act.contains("case OverflowMenu.ACTION_CLEAR_DATA:");
        String cd = Velo129Test.src("VeloClearData.java");
        assert cd.contains("removeAllCookies(new ValueCallback<Boolean>()") : "wait for cookies before 'done'";
        assert cd.contains("wv = new WebView(ctx);") : "cache clears even without a live tab";
        assert MenuTools.DEFAULT_ORDER.contains(MenuTools.CLEAR_DATA);
        assert !MenuTools.available(MenuTools.CLEAR_DATA, true, true, false) : "not in incognito";
        assert MenuTools.action(MenuTools.CLEAR_DATA) == OverflowMenu.ACTION_CLEAR_DATA;
        String set = Velo129Test.src("VeloSettingsActivity.java");
        assert set.contains("\"Xoá dữ liệu duyệt web\"") && set.contains("\"Xoá dữ liệu khi thoát\"");
    }
}
