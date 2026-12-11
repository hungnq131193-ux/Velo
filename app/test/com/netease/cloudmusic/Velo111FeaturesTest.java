package com.netease.cloudmusic;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/** 1.1.1: saved ad-block index, storage write-behind, page tint colours, video gesture math, memory policy. */
public class Velo111FeaturesTest {

    public static void main(String[] args) throws Exception {
        shieldsIndexRoundTripMatchesParsedRules();
        shieldsIndexRejectsStaleOrBrokenData();
        storageWriteBehindKeepsDataAndCoalesces();
        pageTintParsesAndPicksColours();
        memoryGuardBudgets();
        videoGestureMath();
        structureContracts();
        wordmarkSvgIsLettersOnly();
        youtubeQualityCaps();
        pageTintSiteMemory();
        pageInjectProbe();
        System.out.println("Velo111FeaturesTest OK");
    }

    // ------------------------------------------------------------------ ad-block index

    static void shieldsIndexRoundTripMatchesParsedRules() throws Exception {
        File asset = new File("app/assets/shields_rules.txt");
        assert asset.isFile() : "bundled rules missing";
        String custom = "||custom-ads.example^\nexample.org##.custom-banner\n@@||allowed.doubleclick.net^\n";

        long t0 = System.nanoTime();
        ShieldsMatcher parsed = new ShieldsMatcher();
        try (InputStream in = new FileInputStream(asset)) {
            parsed.loadRulesFromStream(in, true);
        }
        parsed.loadRulesFromString(custom, false);
        long parseMs = (System.nanoTime() - t0) / 1_000_000L;

        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        parsed.writeIndex(bos, "k1");
        byte[] blob = bos.toByteArray();

        long t1 = System.nanoTime();
        ShieldsMatcher loaded = new ShieldsMatcher();
        assert loaded.readIndex(new ByteArrayInputStream(blob), "k1");
        long loadMs = (System.nanoTime() - t1) / 1_000_000L;
        // warm second pass gives a fairer JIT-free comparison
        long t2 = System.nanoTime();
        ShieldsMatcher loaded2 = new ShieldsMatcher();
        assert loaded2.readIndex(new ByteArrayInputStream(blob), "k1");
        long load2Ms = (System.nanoTime() - t2) / 1_000_000L;
        long t3 = System.nanoTime();
        ShieldsMatcher parsed2 = new ShieldsMatcher();
        try (InputStream in = new FileInputStream(asset)) {
            parsed2.loadRulesFromStream(in, true);
        }
        long parse2Ms = (System.nanoTime() - t3) / 1_000_000L;
        System.out.println("rules=" + parsed.getRuleCount() + " index=" + (blob.length / 1024) + "KB parse="
                + parseMs + "/" + parse2Ms + "ms load=" + loadMs + "/" + load2Ms + "ms");

        assert loaded.getRuleCount() == parsed.getRuleCount();

        // every filter decision must be identical
        List<String> hosts = new ArrayList<String>();
        for (String line : new String(Files.readAllBytes(asset.toPath()), StandardCharsets.UTF_8).split("\n")) {
            if (line.startsWith("||") && hosts.size() < 4000) {
                int end = 2;
                while (end < line.length() && "^/$*|".indexOf(line.charAt(end)) < 0) {
                    end++;
                }
                hosts.add(line.substring(2, end));
            }
        }
        hosts.add("custom-ads.example");
        hosts.add("allowed.doubleclick.net");
        hosts.add("www.google.com");
        hosts.add("vnexpress.net");
        String[] paths = {"/", "/ads/banner.js", "/pagead/js/adsbygoogle.js", "/static/app.css", "/track?utm_source=x",
                "/video/preroll_1.mp4", "/img/logo.png"};
        String[] pages = {"https://vnexpress.net/a", "https://example.org/x", "https://m.youtube.com/watch?v=1"};
        int checked = 0;
        int blocked = 0;
        for (String h : hosts) {
            for (String p : paths) {
                for (String page : pages) {
                    String url = "https://" + h + p;
                    for (int mode = 0; mode < 2; mode++) {
                        boolean a = parsed.shouldBlock(url, page, false, mode == 1);
                        boolean b = loaded.shouldBlock(url, page, false, mode == 1);
                        assert a == b : "decision differs for " + url + " on " + page;
                        checked++;
                        if (a) {
                            blocked++;
                        }
                    }
                }
            }
        }
        assert blocked > checked / 10 : "sample too weak: " + blocked + "/" + checked;
        for (String page : new String[]{"https://example.org/", "https://vnexpress.net/", "https://dantri.com.vn/",
                "https://m.facebook.com/", "https://www.youtube.com/"}) {
            assert parsed.buildCosmeticCss(page, true).equals(loaded.buildCosmeticCss(page, true)) : page;
            assert parsed.buildCosmeticCss(page, false).equals(loaded.buildCosmeticCss(page, false)) : page;
        }
        assert loaded.buildCosmeticCss("https://example.org/", false).contains(".custom-banner");
        System.out.println("index parity: " + checked + " decisions, " + blocked + " blocked");
    }

    static void shieldsIndexRejectsStaleOrBrokenData() throws Exception {
        ShieldsMatcher m = new ShieldsMatcher();
        m.loadRulesFromString("||ads.example^\n", true);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        m.writeIndex(bos, "key-A");
        byte[] blob = bos.toByteArray();
        assert "key-A".equals(ShieldsMatcher.readIndexKey(new ByteArrayInputStream(blob)));

        ShieldsMatcher other = new ShieldsMatcher();
        other.loadRulesFromString("||keep.example^\n", true);
        assert !other.readIndex(new ByteArrayInputStream(blob), "key-B") : "stale key must be refused";
        byte[] cut = java.util.Arrays.copyOf(blob, blob.length - 9);
        assert !other.readIndex(new ByteArrayInputStream(cut), "key-A") : "truncated index must be refused";
        assert !other.readIndex(new ByteArrayInputStream("not an index".getBytes(StandardCharsets.UTF_8)), null);
        // the refused loads kept the old rules
        assert other.shouldBlock("https://keep.example/x.js", "https://a.vn/", false, true);
        assert other.readIndex(new ByteArrayInputStream(blob), "key-A");
        assert other.shouldBlock("https://ads.example/x.js", "https://a.vn/", false, true);
        assert !other.shouldBlock("https://keep.example/x.js", "https://a.vn/", false, true);

        String k1 = ShieldsEngine.buildIndexSourceKey(5L, false, 0, 0, 10, 100);
        assert !k1.equals(ShieldsEngine.buildIndexSourceKey(6L, false, 0, 0, 10, 100)) : "app update";
        assert !k1.equals(ShieldsEngine.buildIndexSourceKey(5L, true, 9, 9, 10, 100)) : "live list";
        assert !k1.equals(ShieldsEngine.buildIndexSourceKey(5L, false, 0, 0, 11, 100)) : "custom rules";
    }

    // ------------------------------------------------------------------ storage

    static void storageWriteBehindKeepsDataAndCoalesces() throws Exception {
        File dir = Files.createTempDirectory("velo111").toFile();
        BrowserStorage st = new BrowserStorage(dir);
        long now = 1_700_000_000_000L;
        for (int i = 0; i < 200; i++) {
            st.recordHistory("T" + i, "https://site" + (i % 50) + ".vn/p", now + i, false);
        }
        File hist = new File(dir, "velo_history.tsv");
        // memory has it at once, and another instance on the same folder sees it too
        List<BrowserStorage.HistoryItem> h = new BrowserStorage(dir).loadHistory();
        assert h.size() == 50 : "dedup by url: " + h.size();
        assert h.get(0).url.equals("https://site49.vn/p") && h.get(0).title.equals("T199");
        // nothing written yet (one write after the burst), or at most a few
        BrowserStorage.flushPending();
        assert hist.isFile();
        String disk = new String(Files.readAllBytes(hist.toPath()), StandardCharsets.UTF_8);
        assert disk.split("\n").length == 50 : "flushed lines";
        assert disk.startsWith("T199\thttps://site49.vn/p\t");

        // a change by another process (file rewritten on disk) is picked up
        Thread.sleep(1100);
        Files.write(hist.toPath(), "Other\thttps://other.vn/\t5\n".getBytes(StandardCharsets.UTF_8));
        List<BrowserStorage.HistoryItem> h2 = st.loadHistory();
        assert h2.size() == 1 && h2.get(0).url.equals("https://other.vn/") : "external change not seen";

        // clear goes through the cache too: a pending write must not bring old entries back
        st.recordHistory("A", "https://a.vn/", now, false);
        st.clearHistory();
        BrowserStorage.flushPending();
        assert st.loadHistory().isEmpty();
        assert new String(Files.readAllBytes(hist.toPath()), StandardCharsets.UTF_8).trim().isEmpty();

        // the scheduled flush happens by itself
        st.toggleBookmark("B", "https://b.vn/");
        File bm = new File(dir, "velo_bookmarks.tsv");
        long deadline = System.currentTimeMillis() + BrowserStorage.FLUSH_DELAY_MS + 3000;
        while (!(bm.isFile() && bm.length() > 0) && System.currentTimeMillis() < deadline) {
            Thread.sleep(50);
        }
        assert bm.isFile() && bm.length() > 0 : "debounced flush did not run";
        BrowserStorage.trimMemory();
        assert new BrowserStorage(dir).isBookmarked("https://b.vn/");
    }

    // ------------------------------------------------------------------ page tint

    static void pageTintParsesAndPicksColours() {
        assert PageTint.parseCssColor("#fff") == 0xFFFFFFFF;
        assert PageTint.parseCssColor("#FF0000") == 0xFFFF0000;
        assert PageTint.parseCssColor(" rgb(255, 0, 0) ") == 0xFFFF0000;
        assert PageTint.parseCssColor("rgb(10 20 30 / 80%)") == 0xFF0A141E;
        assert PageTint.parseCssColor("rgba(0, 0, 0, 0)") == 0 : "transparent";
        assert PageTint.parseCssColor("rgba(10, 20, 30, 0.5)") == 0 : "translucent";
        assert PageTint.parseCssColor("#00000000") == 0;
        assert PageTint.parseCssColor("#1234") == 0 : "alpha 0x44 is translucent";
        assert PageTint.parseCssColor("var(--x)") == 0;
        assert PageTint.parseCssColor("#12") == 0;
        assert PageTint.parseCssColor(null) == 0;

        // evaluateJavascript hands back a JSON string
        assert PageTint.pick("\"#ff0000|rgb(1, 2, 3)|rgb(255, 255, 255)\"") == 0xFFFF0000 : "meta first";
        assert PageTint.pick("\"|rgb(1, 2, 3)|rgb(255, 255, 255)\"") == 0xFF010203 : "then the header";
        assert PageTint.pick("\"||rgb(250, 250, 250)\"") == 0xFFFAFAFA : "then the page";
        assert PageTint.pick("\"bad|rgba(0, 0, 0, 0)|\"") == 0;
        assert PageTint.pick("null") == 0;
        assert PageTint.PROBE_JS.contains("theme-color") && PageTint.PROBE_JS.contains("elementFromPoint");

        assert PageTint.isLight(0xFFFFFFFF) && !PageTint.isLight(0xFF000000);
        assert !PageTint.isLight(0xFF0F0F0F) && PageTint.isLight(0xFFF2F2F2);
        int[] samples = {0xFFFFFFFF, 0xFF000000, 0xFFFF0000, 0xFF1877F2, 0xFFEE4D2D, 0xFF00B14F, 0xFF808080,
                0xFF0F0F0F, 0xFFFFC107, 0xFF3557E8, 0xFF7B2D26};
        for (int c : samples) {
            int fg = PageTint.foregroundFor(c);
            double l1 = PageTint.luminance(c);
            double l2 = PageTint.luminance(fg);
            double contrast = (Math.max(l1, l2) + 0.05) / (Math.min(l1, l2) + 0.05);
            assert contrast >= 3.0 : Integer.toHexString(c) + " contrast " + contrast;
            assert PageTint.pillFor(c) != c && PageTint.dividerFor(c) != c;
        }
        assert PageTint.blend(0xFF000000, 0xFFFFFFFF, 0.5f) == 0xFF808080;
        assert PageTint.blend(0xFF102030, 0xFF405060, 0f) == 0xFF102030;
        assert PageTint.blend(0xFF102030, 0xFF405060, 1f) == 0xFF405060;
    }

    // ------------------------------------------------------------------ memory

    static void memoryGuardBudgets() {
        int moderate = android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE;
        int low = android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW;
        int critical = android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL;
        int hidden = android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN;
        int complete = android.content.ComponentCallbacks2.TRIM_MEMORY_COMPLETE;
        assert MemoryGuard.liveTabBudget(moderate, 6) == 5;
        assert MemoryGuard.liveTabBudget(low, 6) == 2;
        assert MemoryGuard.liveTabBudget(critical, 6) == 1;
        assert MemoryGuard.liveTabBudget(hidden, 6) == 6 : "leaving the app is not memory pressure";
        assert MemoryGuard.liveTabBudget(complete, 4) == 1;
        assert MemoryGuard.shouldDropThumbnails(critical) && !MemoryGuard.shouldDropThumbnails(low);
        assert !MemoryGuard.shouldDropThumbnails(hidden);
        assert MemoryGuard.shouldTrimCaches(low) && !MemoryGuard.shouldTrimCaches(moderate);

        MemoryGuard g = new MemoryGuard();
        assert g.effectiveBudget(6, 0) == 6;
        assert g.onTrim(low, 6, 1000) == 2;
        assert g.effectiveBudget(6, 1000 + MemoryGuard.PRESSURE_HOLD_MS - 1) == 2 : "held after a warning";
        assert g.onTrim(hidden, 6, 2000) == 2 : "a milder event does not raise it early";
        assert g.effectiveBudget(6, 2000 + MemoryGuard.PRESSURE_HOLD_MS) == 6 : "restored later";

        // the activity releases tabs one by one until the budget holds
        boolean[] live = {true, true, true, true, true};
        boolean[] awake = {false, false, true, false, false};
        long[] seq = {5, 1, 0, 3, 4};
        int released = 0;
        while (true) {
            int v = VeloBrowserActivity.selectTabIndexToHibernate(5, 4, live, awake, seq, 2);
            if (v < 0) {
                break;
            }
            live[v] = false;
            released++;
        }
        assert released == 3 && live[4] && live[2] : "active and media tabs stay alive";
    }

    // ------------------------------------------------------------------ fullscreen video gestures

    static void videoGestureMath() {
        // edges belong to the system (back / home / notifications)
        assert !FullscreenVideoLayer.inGestureArea(10, 500, 1080, 2000, 28, 56, 24);
        assert !FullscreenVideoLayer.inGestureArea(540, 1990, 1080, 2000, 28, 56, 24);
        assert !FullscreenVideoLayer.inGestureArea(540, 10, 1080, 2000, 28, 56, 24);
        assert FullscreenVideoLayer.inGestureArea(540, 1000, 1080, 2000, 28, 56, 24);

        assert FullscreenVideoLayer.sideOf(100, 900) == -1;
        assert FullscreenVideoLayer.sideOf(450, 900) == 0;
        assert FullscreenVideoLayer.sideOf(800, 900) == 1;

        // up = brighter / louder; 70 % of the height spans the whole range
        float b = FullscreenVideoLayer.brightnessAfterDrag(0.5f, -700f * 0.25f, 1000);
        assert Math.abs(b - 0.75f) < 0.001f : b;
        assert FullscreenVideoLayer.brightnessAfterDrag(0.5f, 5000f, 1000) == 0.02f : "never fully black";
        assert FullscreenVideoLayer.brightnessAfterDrag(0.5f, -5000f, 1000) == 1f;
        assert FullscreenVideoLayer.volumeAfterDrag(5, 15, -700f, 1000) == 15;
        assert FullscreenVideoLayer.volumeAfterDrag(5, 15, 700f, 1000) == 0;
        assert FullscreenVideoLayer.volumeAfterDrag(5, 15, -70f, 1000) == 7 : "fine steps";

        // a full-width drag covers half the video (90 s .. 10 min)
        assert FullscreenVideoLayer.seekDeltaSec(1000, 1000, 600) == 300;
        assert FullscreenVideoLayer.seekDeltaSec(1000, 1000, 60) == 90;
        assert FullscreenVideoLayer.seekDeltaSec(-500, 1000, 7200) == -300;
        assert FullscreenVideoLayer.seekDeltaSec(100, 1000, 0) == 9;
        assert FullscreenVideoLayer.clampTarget(-5, 100) == 0;
        assert FullscreenVideoLayer.clampTarget(500, 100) == 99.5;

        assert FullscreenVideoLayer.formatTime(83).equals("01:23");
        assert FullscreenVideoLayer.formatTime(3725).equals("1:02:05");
        assert FullscreenVideoLayer.seekLabel(15, 98, 600).equals("+15s  01:38 / 10:00") : FullscreenVideoLayer.seekLabel(15, 98, 600);
        assert FullscreenVideoLayer.seekLabel(-75, 25, 0).equals("-01:15  00:25") : FullscreenVideoLayer.seekLabel(-75, 25, 0);
        assert FullscreenVideoLayer.formatSpeed(1f).equals("1x");
        assert FullscreenVideoLayer.formatSpeed(1.25f).equals("1.25x");
        assert FullscreenVideoLayer.formatSpeed(0.5f).equals("0.5x");

        double[] info = FullscreenVideoLayer.parseInfo("\"12.5,600,1,1080,1920\"");
        assert info != null && info[0] == 12.5 && info[1] == 600 && info[4] == 1920;
        assert FullscreenVideoLayer.parseInfo("\"\"") == null && FullscreenVideoLayer.parseInfo("null") == null;
        assert FullscreenVideoLayer.PICK_VIDEO_JS.contains("fullscreenElement");
        // portrait clips (Shorts, TikTok-style) open in portrait
        assert VideoFitMath.orientationForVideoSize((int) info[3], (int) info[4], false, 6) == VideoFitMath.ORIENTATION_PORTRAIT;
    }

    // ------------------------------------------------------------------ structure

    static String src(String name) throws Exception {
        return new String(Files.readAllBytes(new File("app/src/com/netease/cloudmusic/" + name).toPath()),
                StandardCharsets.UTF_8);
    }

    static void structureContracts() throws Exception {
        // background work goes through VeloExecutors only
        File dir = new File("app/src/com/netease/cloudmusic");
        for (File f : dir.listFiles()) {
            if (!f.getName().endsWith(".java") || f.getName().equals("VeloExecutors.java")) {
                continue;
            }
            String s = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            assert !s.contains("new Thread(") : "raw thread in " + f.getName();
            // a per-download segment pool is fine when its threads come from VeloExecutors
            assert !s.contains("Executors.newFixedThreadPool") || s.contains("VeloExecutors.newThread(")
                    : "own pool in " + f.getName();
        }
        String act = src("VeloBrowserActivity.java");
        // modules the browser screen delegates to
        for (String m : new String[]{"BarsAutoHider", "ToolbarSwipeController", "VeloDesktopMode", "PageDownloads",
                "PageTintController", "FullscreenVideoLayer", "MemoryGuard"}) {
            assert act.contains(m) : m + " not wired";
        }
        assert act.contains("public void onTrimMemory(int level)");
        assert act.contains("BrowserStorage.flushPendingAsync()");
        assert !act.contains("private void hideBars()") : "auto-hide logic belongs to BarsAutoHider";
        assert !src("VeloVideoBridge.java").contains("createFullscreenVideoContainer");
        assert src("VeloApp.java").contains("VeloCrashLog.install(this)");
        // data: downloads are decoded and written off the UI thread
        String pd = src("PageDownloads.java");
        assert pd.contains("VeloExecutors.io(") && pd.contains("saveDataUriBlocking");
        assert src("VeloSettingsActivity.java").contains("Màu thanh theo trang web");
    }

    // ------------------------------------------------------------------ test2 additions

    static void wordmarkSvgIsLettersOnly() throws Exception {
        String svg = new String(java.nio.file.Files.readAllBytes(new File("app/assets/" + VeloWordmark.ASSET).toPath()),
                java.nio.charset.StandardCharsets.UTF_8);
        assert !svg.contains("<image") && !svg.contains("<rect") && !svg.contains("data:") : "wordmark must be letters only";
        VeloWordmark.Shape sh = VeloWordmark.parseSvg(svg);
        assert sh != null && sh.paths.size() == 4 : "V, E, L, O paths expected";
        assert sh.vbW > 3 * sh.vbH : "wide wordmark aspect";
        for (String d : sh.paths) {
            assert !SvgPathParser.parse(d).isEmpty() : "path must parse";
        }
        assert VeloWordmark.parseSvg("<svg></svg>") == null;
        assert VeloWordmark.parseSvg(null) == null;
        String ntp = new String(java.nio.file.Files.readAllBytes(
                new File("app/src/com/netease/cloudmusic/NewTabPageView.java").toPath()), java.nio.charset.StandardCharsets.UTF_8);
        assert ntp.contains("VeloWordmark.drawable(") && !ntp.contains("\"velo_logo\"") : "NTP shows the vector letters";
    }

    static void youtubeQualityCaps() {
        assert VeloYoutubeHd.effectiveCap(0, false) == 0 : "auto leaves YouTube alone";
        assert VeloYoutubeHd.effectiveCap(1, false) == 720;
        assert VeloYoutubeHd.effectiveCap(2, false) == 1080;
        assert VeloYoutubeHd.effectiveCap(2, true) == 720 : "mobile data saver";
        assert VeloYoutubeHd.effectiveCap(3, true) == 4320 : "highest ignores data saver";
        assert VeloYoutubeHd.effectiveCap(99, false) == 4320 && VeloYoutubeHd.effectiveCap(-4, false) == 0;
        String js = VeloYoutubeHd.buildScript(1080);
        assert js.contains("cap:1080") && js.contains("setPlaybackQualityRange") && js.contains("__veloFx.ao") : js;
        assert js.indexOf('(') >= 0 && count(js, '(') == count(js, ')') && count(js, '{') == count(js, '}') : "balanced";
        assert VeloYoutubeHd.isYoutubePage("https://m.youtube.com/watch?v=x");
        assert !VeloYoutubeHd.isYoutubePage("https://evil.com/https://m.youtube.com/");
        assert VeloYoutubeHd.LABELS.length == VeloYoutubeHd.CAPS.length;
    }

    private static int count(String s, char c) {
        int n = 0;
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) == c) {
                n++;
            }
        }
        return n;
    }

    static void pageTintSiteMemory() {
        PageTint.forgetAll();
        assert PageTint.recall("vnexpress.net") == null;
        PageTint.remember("vnexpress.net", 0xFF9F224E);
        PageTint.remember("plain.example", 0);
        assert PageTint.recall("vnexpress.net") == 0xFF9F224E;
        assert PageTint.recall("plain.example") == 0 : "theme colour remembered as 0";
        for (int i = 0; i < 200; i++) {
            PageTint.remember("h" + i + ".example", 0xFF000000 | i);
        }
        assert PageTint.recall("vnexpress.net") == null : "bounded memory evicts old sites";
        assert PageTint.recall("h199.example") != null;
        PageTint.forgetAll();
    }

    static void pageInjectProbe() throws Exception {
        assert PageInject.has("\"mc\"", PageInject.MEDIA) && PageInject.has("\"mc\"", PageInject.COSMETIC);
        assert !PageInject.has("\"\"", PageInject.MEDIA) : "empty page has nothing";
        assert PageInject.has("\"c\"", PageInject.COSMETIC) && !PageInject.has("\"c\"", PageInject.MEDIA);
        assert !PageInject.has("null", PageInject.MEDIA) && !PageInject.has(null, PageInject.COSMETIC) : "failure = resend";
        String js = PageInject.PROBE_JS;
        assert js.contains("__veloMediaBooted") && js.contains("__veloCosmHost") && js.contains("__velo_cosmetic");
        // the probe must test the very flags the payloads set
        String media = VeloVideoScriptBuilder.buildContentScript("t", true, true, "");
        assert media.startsWith("(function(){if(window.__veloMediaBooted)return;window.__veloMediaBooted=true;");
        String act = new String(java.nio.file.Files.readAllBytes(
                new File("app/src/com/netease/cloudmusic/VeloBrowserActivity.java").toPath()), java.nio.charset.StandardCharsets.UTF_8);
        assert act.contains("window.__veloCosmHost=h") && act.contains("ex.id='__velo_cosmetic'");
        assert act.contains("injectHeavyScriptsOnce(view, url)") && act.contains("armLoadWatchdog(tab, view)");
    }
}
