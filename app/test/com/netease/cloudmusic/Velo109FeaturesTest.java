package com.netease.cloudmusic;

import java.util.Arrays;
import java.util.List;

/** 1.0.9: page translation, YouTube app mode, web dark mode and Google sign-in helpers. */
public class Velo109FeaturesTest {

    public static void main(String[] args) throws Exception {
        testTranslateResponseParsing();
        testTranslateLanguages();
        testTranslatorPageScriptSafety();
        testWebViewCompatMetadata();
        testYoutubeAppModeLayout();
        testWebDarkCss();
        testGoogleSignInHelpers();
        System.out.println("ALL_VELO_109_FEATURES_TESTS_PASSED");
    }

    private static void testTranslateResponseParsing() throws Exception {
        String[] lang = new String[1];
        List<String> out = VeloTranslator.parseResponse(
                "[[\"Xin chào thế giới\",\"en\"],[\"Bạn hôm nay thế nào?\",\"en\"]]", 2, lang);
        assert out.equals(Arrays.asList("Xin chào thế giới", "Bạn hôm nay thế nào?")) : out;
        assert "en".equals(lang[0]);

        String[] lang2 = new String[1];
        List<String> single = VeloTranslator.parseResponse("[[\"Chào buổi sáng\",\"en\"]]", 1, lang2);
        assert single.size() == 1 && "Chào buổi sáng".equals(single.get(0)) && "en".equals(lang2[0]);

        String[] lang3 = new String[1];
        List<String> flat = VeloTranslator.parseResponse("[\"Chào\",\"en\"]", 1, lang3);
        assert flat.size() == 1 && "Chào".equals(flat.get(0)) && "en".equals(lang3[0]) : flat;

        List<String> fixed = VeloTranslator.parseResponse("[\"Một\",\"Hai\"]", 2, new String[1]);
        assert fixed.equals(Arrays.asList("Một", "Hai")) : fixed;

        List<String> tricky = Arrays.asList("a\"b", "c\\d", "line\nbreak", "</script>", "tab\t");
        String enc = VeloTranslator.toJsonArray(tricky);
        assert !enc.contains("</") : enc;
        assert VeloTranslator.parseStringArray(enc).equals(tricky) : enc;
        assert VeloTranslator.parseStringArray("[\"\\u00e9\",null,\"x\"]").equals(Arrays.asList("é", "", "x"));
        try {
            VeloTranslator.parseResponse("<html>error</html>", 1, new String[1]);
            assert false : "HTML error page must be rejected";
        } catch (IllegalArgumentException expected) {
            // ok
        }

        String body = VeloTranslator.buildRequestBody(Arrays.asList("a b", "c&d"));
        assert body.equals("q=a+b&q=c%26d") : body;
    }

    private static void testTranslateLanguages() {
        assert VeloTranslator.isSupportedTarget("vi") && VeloTranslator.isSupportedTarget("zh-CN");
        assert !VeloTranslator.isSupportedTarget("xx") && !VeloTranslator.isSupportedTarget(null);
        assert VeloTranslator.TARGET_CODES.length == VeloTranslator.TARGET_LABELS.length;
        assert "Tiếng Anh".equals(VeloTranslator.labelFor("en"));
        assert "Tiếng Việt".equals(VeloTranslator.labelFor("vi"));
        assert VeloTranslator.sameLanguage("en-US", "en") && VeloTranslator.sameLanguage("vi", "vi");
        assert !VeloTranslator.sameLanguage("zh-TW", "zh-CN") && !VeloTranslator.sameLanguage("ja", "vi");
    }

    private static void testTranslatorPageScriptSafety() {
        String js = VeloTranslator.buildPageScript("tok123");
        assert !js.contains(".innerHTML") : "Translation must only touch text nodes";
        assert js.contains("var TOKEN='tok123'") && js.contains("B.request(TOKEN,");
        assert js.contains("if(window.__veloTr)return;") : "Must be idempotent";
        assert js.contains("restore:") && js.contains("n.nodeValue=n.__veloOrig") : "Original text must be restorable";
        assert js.contains("SCRIPT:1") && js.contains("TEXTAREA:1") && js.contains("notranslate");
        assert js.contains("inflight<3") : "Concurrent requests must be capped";
        assert !js.contains("__veloTrQ=undefined;pump") : "Failed batches must not be re-sent in a loop";
        assert js.contains("if(t<=4)") && js.contains("cool=Math.max(cool,Date.now()+800*t*t)")
                : "Failed batches are retried with back-off";
        assert js.contains("n.shadowRoot") && js.contains("contentDocument") : "Shadow DOM and same-origin frames";
        assert js.contains("attr(n,'placeholder')") : "Placeholders are translated too";
        assert VeloTranslator.DEFAULT_UA.startsWith("Mozilla/5.0") : "Dalvik UA is rate-limited by the translate endpoint";
    }

    private static void testWebViewCompatMetadata() {
        java.util.Map<String, Object> md = VeloWebViewCompat.buildUaMetadata("131", "14.0.0");
        String[][] brands = (String[][]) md.get("BRAND_VERSION_LIST");
        assert brands.length == 3 && "Google Chrome".equals(brands[1][0]) && "131".equals(brands[1][1])
                && "131.0.0.0".equals(brands[1][2]);
        assert Boolean.TRUE.equals(md.get("MOBILE")) && "Android".equals(md.get("PLATFORM"));
        for (String[] b : brands) {
            assert !b[0].contains("WebView") : "Client hints must not announce WebView";
        }
        assert "131".equals(UrlClassifier.chromeMajor("x Chrome/131.0.1 y")) && "134".equals(UrlClassifier.chromeMajor(null));
        String shim = VeloGoogleSyncManager.buildUaDataShim("Chrome/131.0.0.0");
        assert shim.contains("if(!window.chrome)") : "Sign-in pages expect window.chrome";
    }

    private static void testYoutubeAppModeLayout() {
        String[] yt = VeloBrowserActivity.computeBarsChildOrder(true, true);
        List<String> l = Arrays.asList(yt);
        assert !l.contains("address_bar") : "YouTube mode hides the address bar";
        assert "status_spacer".equals(yt[0]) && "bottom_toolbar".equals(yt[yt.length - 1])
                : "Tabs/menu/search stay reachable from the bottom bar";
        assert Arrays.asList(VeloBrowserActivity.computeBarsChildOrder(false, true)).contains("bottom_toolbar")
                : "Even in top-toolbar mode YouTube gets the bottom bar";
        assert Arrays.asList(VeloBrowserActivity.computeBarsChildOrder(false)).contains("translate");
        assert VeloBrowserActivity.isYoutubeAppHost("https://m.youtube.com/watch?v=1");
        assert VeloBrowserActivity.isYoutubeAppHost("https://www.youtube.com/");
        assert !VeloBrowserActivity.isYoutubeAppHost("https://youtube.com.evil.net/");
        assert !VeloBrowserActivity.isYoutubeAppHost("https://vnexpress.net/");
        assert VeloBrowserActivity.YOUTUBE_APP_JS.contains("ytm-mealbar-promo-renderer")
                && VeloBrowserActivity.YOUTUBE_APP_JS.contains("getComputedStyle(els[i]).backgroundColor");
    }

    private static void testWebDarkCss() {
        String on = VeloBrowserActivity.buildWebDarkCssJs(true);
        assert on.contains("__velo_dark") && on.contains("invert(") && on.contains("l<0.4)return")
                : "Already-dark pages must not be inverted";
        assert on.contains("img,video,picture") : "Media must be re-inverted";
        String off = VeloBrowserActivity.buildWebDarkCssJs(false);
        assert off.contains("remove()");
    }

    private static void testGoogleSignInHelpers() {
        String la = "[\"gaia.l.a.r\",[[\"gaia.l.a\",1,\"Nguyen Van A\",\"someone.test@gmail.com\",\"https://lh3/x\",1,1,0,null,1,\"123\"]]]";
        assert "someone.test@gmail.com".equals(VeloGoogleSyncManager.parseListAccountsEmail(la));
        assert "".equals(VeloGoogleSyncManager.parseListAccountsEmail("[\"gaia.l.a.r\",[]]"));
        assert "".equals(VeloGoogleSyncManager.parseListAccountsEmail(null));
        String shim = VeloGoogleSyncManager.buildUaDataShim(
                "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36");
        assert shim.contains("'Google Chrome',version:'131'") && shim.contains("WebView")
                && shim.contains("getHighEntropyValues");
        assert VeloGoogleSyncManager.isGoogleAccountHost("https://accounts.google.com/v3/signin");
        assert !VeloGoogleSyncManager.isGoogleAccountHost("https://accounts.google.com.evil.io/");
    }
}
