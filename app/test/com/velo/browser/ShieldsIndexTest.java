package com.velo.browser;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Verifies build-time prebuilt Shields binary index generation, 100% decision parity against text
 * rule parsing (including 1.2.7/1.2.9 pop-under & tap-hijack rules, $third-party, $popup, @@
 * exceptions, $ghide, and cosmetic CSS), custom-rule overlay parity, and corrupt-stream fallback.
 */
public class ShieldsIndexTest {

    public static void main(String[] args) throws Exception {
        testPrebuiltIndexParityAndOverlay();
        testCorruptOrWrongKeyFallback();
        testLazyWatchdogAndStartupShieldsFormat();
        testLiveRulesKeepPopUnderProtections();
        System.out.println("ALL_SHIELDS_INDEX_TESTS_PASSED");
    }

    private static void testLiveRulesKeepPopUnderProtections() throws Exception {
        String fakeDownloadedLiveList = "! Downloaded public filter list without bundled tail\n"
                + "||doubleclick.net^\n";
        ShieldsMatcher liveMatcher = new ShieldsMatcher();
        try (InputStream in = ShieldsEngine.withVeloExtraRules(
                new ByteArrayInputStream(fakeDownloadedLiveList.getBytes(StandardCharsets.UTF_8)))) {
            liveMatcher.loadRulesFromStream(in, true);
        }
        assert liveMatcher.shouldBlock("https://xceotlsa.in/orw/ag", "https://hoathinh3d.si/",
                false, false, ShieldsMatcher.TYPE_SCRIPT);
        assert liveMatcher.shouldBlock("https://cdn.rot-domain.example/sdk/v1/engine.js",
                "https://films.example/watch", false, false, ShieldsMatcher.TYPE_SCRIPT)
                : "1.2.9 engine.js rule must survive online list sync";
        assert liveMatcher.shouldBlock("https://cdn.rot-domain.example/sdk/v1/p.js",
                "https://films.example/watch", false, false, ShieldsMatcher.TYPE_SCRIPT)
                : "1.2.9 p.js rule must survive online list sync";
        assert liveMatcher.shouldBlock("https://cdn.rot-domain.example/sdk/v1/ms.js",
                "https://films.example/watch", false, false, ShieldsMatcher.TYPE_SCRIPT)
                : "1.2.9 ms.js rule must survive online list sync";
        assert liveMatcher.shouldBlockPopup("https://films.example/pop?url=https%3A%2F%2Fad.example",
                "https://films.example/watch", true)
                : "1.2.9 /pop?url=$popup rule must survive online list sync";
    }

    private static void testLazyWatchdogAndStartupShieldsFormat() {
        assert !VeloGemini.isSensitive("https://vnexpress.net/tin-moi");
        assert !VeloGemini.isWatchdogInitialized()
                : "Touching VeloGemini helpers must not allocate ScheduledExecutorService";
        assert VeloGemini.ensureWatchdog() != null && VeloGemini.isWatchdogInitialized();

        assert "".equals(ShieldsEngine.formatStartupSummary(-1L, "none"));
        assert " \u00B7 b\u1ed9 l\u1ecdc QC 38 ms (d\u1ef1ng s\u1eb5n)"
                .equals(ShieldsEngine.formatStartupSummary(38L, "prebuilt-asset"));
        assert " \u00B7 b\u1ed9 l\u1ecdc QC 42 ms (l\u01b0u s\u1eb5n)"
                .equals(ShieldsEngine.formatStartupSummary(42L, "saved-index"));
        assert " \u00B7 b\u1ed9 l\u1ecdc QC 310 ms (ph\u00e2n t\u00edch)"
                .equals(ShieldsEngine.formatStartupSummary(310L, "parsed-text"));
    }

    private static void testPrebuiltIndexParityAndOverlay() throws Exception {
        File assetRules = new File("app/assets/shields_rules.txt");
        assert assetRules.isFile() && assetRules.length() > 200_000L : "Missing app/assets/shields_rules.txt";

        File tmpDir = Files.createTempDirectory("velo_shields_idx_test").toFile();
        File outBin = new File(tmpDir, "shields_index.bin");
        try {
            long tBuild0 = System.nanoTime();
            int builtRules = ShieldsEngine.buildBundledIndex(assetRules, outBin);
            long buildMs = (System.nanoTime() - tBuild0) / 1_000_000L;
            assert outBin.isFile() && outBin.length() > 100_000L : "Prebuilt index was not written";
            assert builtRules > 40_000 : "Unexpectedly small rule count: " + builtRules;
            try (InputStream kin = new FileInputStream(outBin)) {
                assert ShieldsEngine.BUNDLED_ASSET_INDEX_KEY.equals(ShieldsMatcher.readIndexKey(kin))
                        : "Stored index key mismatch";
            }

            // Reference matcher: full text parse + VELO_EXTRA_RULES (legacy cold-start behavior)
            long tParse0 = System.nanoTime();
            ShieldsMatcher textMatcher = new ShieldsMatcher();
            try (InputStream tin = ShieldsEngine.withVeloExtraRules(new FileInputStream(assetRules))) {
                textMatcher.loadRulesFromStream(tin, true);
            }
            long textParseMs = (System.nanoTime() - tParse0) / 1_000_000L;

            // Prebuilt matcher: runtime binary index load
            long tLoad0 = System.nanoTime();
            ShieldsMatcher binMatcher = new ShieldsMatcher();
            try (InputStream bin = new FileInputStream(outBin)) {
                assert ShieldsEngine.loadBundledIndexInto(binMatcher, bin, null)
                        : "loadBundledIndexInto failed on valid prebuilt index";
            }
            long binLoadMs = (System.nanoTime() - tLoad0) / 1_000_000L;

            assert textMatcher.getRuleCount() == builtRules : "builtRules mismatch";
            assert binMatcher.getRuleCount() == textMatcher.getRuleCount()
                    : "Rule count mismatch: bin=" + binMatcher.getRuleCount() + " text=" + textMatcher.getRuleCount();

            System.out.println("ShieldsIndex benchmark: rules=" + builtRules
                    + " binSize=" + (outBin.length() / 1024) + "KB"
                    + " build=" + buildMs + "ms textParse=" + textParseMs + "ms binLoad=" + binLoadMs + "ms");

            assertFullDecisionParity(textMatcher, binMatcher, assetRules);

            // Specific high-value regression probes (1.2.7 extra rules + 1.2.9 pop-under rules)
            assert binMatcher.shouldBlock("https://xceotlsa.in/orw/ag", "https://hoathinh3d.si/",
                    false, false, ShieldsMatcher.TYPE_SCRIPT) : "1.2.7 extra third-party rule missing";
            assert !binMatcher.shouldBlock("https://xceotlsa.in/self.js", "https://xceotlsa.in/",
                    false, false, ShieldsMatcher.TYPE_SCRIPT) : "$third-party must not block 1st-party";
            assert binMatcher.shouldBlock("https://cdn.rotating-ad.example/sdk/v1/engine.js",
                    "https://films.example/v/1", false, false, ShieldsMatcher.TYPE_SCRIPT)
                    : "1.2.9 engine.js rule missing";
            assert binMatcher.shouldBlock("https://cdn.rotating-ad.example/sdk/v1/p.js",
                    "https://films.example/v/1", false, false, ShieldsMatcher.TYPE_SCRIPT)
                    : "1.2.9 p.js rule missing";
            assert binMatcher.shouldBlock("https://cdn.rotating-ad.example/sdk/v1/ms.js",
                    "https://films.example/v/1", false, false, ShieldsMatcher.TYPE_SCRIPT)
                    : "1.2.9 ms.js rule missing";
            assert binMatcher.shouldBlockPopup("https://films.example/pop?url=https%3A%2F%2Fad.example",
                    "https://films.example/v/1", true) : "1.2.9 /pop?url=$popup rule missing";
            assert !binMatcher.shouldBlock("https://films.example/pop?url=1",
                    "https://films.example/v/1", false, true, ShieldsMatcher.TYPE_XHR)
                    : "$popup rule must not block subresource XHR";

            // Custom rules overlay on top of prebuilt binary index vs text parse + custom rules
            String customRules = String.join("\n",
                    "||custom-Overlay-Ad.example^$third-party",
                    "@@||googlesyndication.com^$domain=allowads.example",
                    "vnexpress.net##.velo-zapped-hero-box",
                    "/custom-pop-jump?$popup"
            );
            textMatcher.loadRulesFromString(customRules, false);

            ShieldsMatcher binPlusCustom = new ShieldsMatcher();
            try (InputStream bin = new FileInputStream(outBin);
                 InputStream cust = new ByteArrayInputStream(customRules.getBytes(StandardCharsets.UTF_8))) {
                assert ShieldsEngine.loadBundledIndexInto(binPlusCustom, bin, cust)
                        : "loadBundledIndexInto with custom overlay failed";
            }
            assert binPlusCustom.getRuleCount() == textMatcher.getRuleCount()
                    : "Custom overlay rule count mismatch";
            assert binPlusCustom.shouldBlock("https://custom-overlay-ad.example/tag.js",
                    "https://vnexpress.net/", false, false, ShieldsMatcher.TYPE_SCRIPT);
            assert !binPlusCustom.shouldBlock("https://www.googlesyndication.com/pagead/js/adsbygoogle.js",
                    "https://allowads.example/post", false, true, ShieldsMatcher.TYPE_SCRIPT);
            assert binPlusCustom.buildCosmeticCss("https://vnexpress.net/tin", false)
                    .contains(".velo-zapped-hero-box");
            assert binPlusCustom.shouldBlockPopup("https://tracker.example/custom-pop-jump?x=1",
                    "https://vnexpress.net/", true);
            assertFullDecisionParity(textMatcher, binPlusCustom, assetRules);
        } finally {
            deleteTree(tmpDir);
        }
    }

    private static void assertFullDecisionParity(ShieldsMatcher expected, ShieldsMatcher actual, File assetRules)
            throws Exception {
        String[][] fixedProbes = {
                {"https://securepubads.g.doubleclick.net/gampad/ads?iu=/123", "https://vnexpress.net/thoi-su"},
                {"https://www.googlesyndication.com/pagead/js/adsbygoogle.js", "https://dantri.com.vn/"},
                {"https://www.googlesyndication.com/pagead/js/adsbygoogle.js", "https://allowads.example/post"},
                {"https://adi.admicro.vn/adt/banners/banner.js", "https://dantri.com.vn/xa-hoi.htm"},
                {"https://adi.admicro.vn/static/logo.png", "https://admicro.vn/index.html"},
                {"https://jsc.mgid.com/site/123.js", "https://24h.com.vn/"},
                {"https://cdn.taboola.com/libtrc/impl.js", "https://tinhte.vn/"},
                {"https://static.criteo.net/banners/atrk.gif", "https://24h.com.vn/"},
                {"https://fastly.net/app.js", "https://github.com/"},
                {"https://acdn.cnstrc.com/constructorio.js", "https://shop.com/"},
                {"https://www.gstatic.com/recaptcha/releases/v1/r.js", "https://news.vn/"},
                {"https://www.dailymotion.com/ads/vast.xml", "https://www.dailymotion.com/video/x1"},
                {"https://ads.exoclick.com/ad.js", "https://uflash.tv/"},
                {"https://www.rte.ie/images/logo.png", "https://www.rte.ie/"},
                {"https://www.booking.com/logo.png", "https://www.viamichelin.com/"},
                {"https://ad-redirect.xyz/jump", "https://truyenfull.live/chuong-1"},
                {"https://xceotlsa.in/orw/ag", "https://hoathinh3d.si/"},
                {"https://cdn.rot.example/sdk/v1/engine.js", "https://films.example/watch"},
                {"https://cdn.rot.example/sdk/v1/p.js", "https://films.example/watch"},
                {"https://cdn.rot.example/sdk/v1/ms.js", "https://films.example/watch"},
                {"https://films.example/pop?url=https%3A%2F%2Fad.example", "https://films.example/watch"},
                {"https://vnexpress.net/thoi-su", "https://vnexpress.net/"},
                {"https://m.youtube.com/watch?v=123", "https://m.youtube.com/"}
        };

        List<String[]> allProbes = new ArrayList<String[]>(Arrays.asList(fixedProbes));
        // Sample 400 diverse host/pattern probes directly from shields_rules.txt
        List<String> lines = Files.readAllLines(assetRules.toPath(), StandardCharsets.UTF_8);
        int step = Math.max(1, lines.size() / 400);
        String[] samplePages = {
                "https://vnexpress.net/bai-1",
                "https://dantri.com.vn/kinh-doanh",
                "https://truyenfull.live/chuong-2",
                "https://m.youtube.com/watch?v=abc",
                "https://www.dailymotion.com/video/x9"
        };
        int pIdx = 0;
        for (int i = 0; i < lines.size(); i += step) {
            String l = lines.get(i).trim();
            if (l.isEmpty() || l.charAt(0) == '!' || l.charAt(0) == '[' || l.contains("#")) {
                continue;
            }
            String body = l.startsWith("@@") ? l.substring(2) : l;
            int d = body.indexOf('$');
            if (d >= 0) {
                body = body.substring(0, d);
            }
            if (body.startsWith("||")) {
                String rem = body.substring(2).replace("^", "/ad.js");
                if (!rem.isEmpty() && rem.indexOf('*') < 0) {
                    String url = "https://" + (rem.contains("/") ? rem : rem + "/script.js");
                    allProbes.add(new String[]{url, samplePages[pIdx++ % samplePages.length]});
                }
            }
        }

        int[] types = {
                ShieldsMatcher.TYPE_SCRIPT,
                ShieldsMatcher.TYPE_IMAGE,
                ShieldsMatcher.TYPE_XHR,
                ShieldsMatcher.TYPE_SUBDOCUMENT,
                ShieldsMatcher.TYPE_DOCUMENT
        };
        int decisions = 0;
        for (String[] pair : allProbes) {
            String url = pair[0];
            String page = pair[1];
            for (boolean agg : new boolean[]{false, true}) {
                boolean expPop = expected.shouldBlockPopup(url, page, agg);
                boolean actPop = actual.shouldBlockPopup(url, page, agg);
                assert expPop == actPop : "Popup mismatch url=" + url + " page=" + page + " agg=" + agg;
                decisions++;
                for (int t : types) {
                    boolean mainFrame = (t == ShieldsMatcher.TYPE_DOCUMENT);
                    boolean expNet = expected.shouldBlock(url, page, mainFrame, agg, t);
                    boolean actNet = actual.shouldBlock(url, page, mainFrame, agg, t);
                    assert expNet == actNet : "Net mismatch url=" + url + " page=" + page
                            + " type=" + t + " agg=" + agg + " exp=" + expNet + " act=" + actNet;
                    decisions++;
                }
            }
        }
        assert decisions > 2000 : "Too few parity decisions checked: " + decisions;

        String[] cosmeticPages = {
                "https://vnexpress.net/thoi-su",
                "https://dantri.com.vn/xa-hoi.htm",
                "https://24h.com.vn/",
                "https://m.youtube.com/",
                "https://www.dailymotion.com/video/x1",
                "https://m.facebook.com/",
                "https://example.org/"
        };
        for (String cp : cosmeticPages) {
            for (boolean cookie : new boolean[]{false, true}) {
                String expCss = expected.buildCosmeticCss(cp, cookie);
                String actCss = actual.buildCosmeticCss(cp, cookie);
                assert expCss.equals(actCss) : "Cosmetic CSS mismatch on " + cp + " cookie=" + cookie;
            }
        }
    }

    private static void testCorruptOrWrongKeyFallback() throws Exception {
        ShieldsMatcher m = new ShieldsMatcher();
        m.loadRulesFromString("||preserve-existing.example^\n", true);

        byte[] garbage = "corrupt-index-bytes".getBytes(StandardCharsets.UTF_8);
        assert !ShieldsEngine.loadBundledIndexInto(m, new ByteArrayInputStream(garbage), null)
                : "Corrupt stream must return false";
        assert m.shouldBlock("https://preserve-existing.example/a.js", "https://news.vn/",
                false, true, ShieldsMatcher.TYPE_SCRIPT)
                : "Failed index load must preserve existing rules";

        // Wrong key index must also be rejected
        ShieldsMatcher wrong = new ShieldsMatcher();
        wrong.loadRulesFromString("||wrong-key.example^\n", true);
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        wrong.writeIndex(bos, "wrong-source-key");
        assert !ShieldsEngine.loadBundledIndexInto(m, new ByteArrayInputStream(bos.toByteArray()), null)
                : "Mismatched key must return false";
        assert m.shouldBlock("https://preserve-existing.example/a.js", "https://news.vn/",
                false, true, ShieldsMatcher.TYPE_SCRIPT);
    }

    private static void deleteTree(File f) {
        if (f == null || !f.exists()) {
            return;
        }
        File[] children = f.listFiles();
        if (children != null) {
            for (File c : children) {
                deleteTree(c);
            }
        }
        // noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}
