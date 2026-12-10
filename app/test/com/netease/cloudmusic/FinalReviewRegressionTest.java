package com.netease.cloudmusic;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

public class FinalReviewRegressionTest {
    public static void main(String[] args) throws Exception {
        // 1. Critical #1: API 24-27 Incognito close must NEVER scrub shared app_webview cookies/storage; API 28+ must scrub
        assert !VeloIncognitoActivity.shouldScrubProcessWebStorage(24);
        assert !VeloIncognitoActivity.shouldScrubProcessWebStorage(27);
        assert VeloIncognitoActivity.shouldScrubProcessWebStorage(28);
        assert VeloIncognitoActivity.shouldScrubProcessWebStorage(35);

        // 2. Critical #2: VeloVideoBridge must only enter OS PiP on WebView when __veloEnterOsPip() returned "true"
        assert VeloVideoBridge.isDomPipIsolatedResult("true");
        assert !VeloVideoBridge.isDomPipIsolatedResult("false");
        assert !VeloVideoBridge.isDomPipIsolatedResult("null");
        assert !VeloVideoBridge.isDomPipIsolatedResult("");
        assert !VeloVideoBridge.isDomPipIsolatedResult(null);

        // 3. Important #4: Incognito URLs must never persist into ShieldsEngine.lastActivePageUrl
        ShieldsEngine.setIncognitoProcess(false);
        ShieldsEngine.setLastActivePageUrl("https://vnexpress.net/tin-tuc");
        assert "vnexpress.net".equals(ShieldsEngine.getLastActiveDomain());
        ShieldsEngine.setIncognitoProcess(true);
        ShieldsEngine.setLastActivePageUrl("https://secret-incognito.example/private");
        assert "vnexpress.net".equals(ShieldsEngine.getLastActiveDomain())
                : "Incognito navigation must never overwrite ShieldsEngine.lastActivePageUrl";
        ShieldsEngine.setIncognitoProcess(false);

        // 4. Important #6: External HTTP -> HTTPS auto-upgrade loop break & TLS failure fallback notice
        assert UrlClassifier.shouldFallbackToHttpsNotice("legacy.example", "http://legacy.example/login");
        assert UrlClassifier.shouldFallbackToHttpsNotice("legacy.example", "https://www.legacy.example/index.html");
        assert !UrlClassifier.shouldFallbackToHttpsNotice("legacy.example", "https://unrelated.org/");
        assert !UrlClassifier.shouldFallbackToHttpsNotice(null, "https://legacy.example/");
        assert !UrlClassifier.shouldFallbackToHttpsNotice("", "http://127.0.0.1:8080/");

        // 5. Important #7: WindowInsetsHelper must suppress fallback status-bar padding when DecorView already offset viewScreenY > 0
        assert WindowInsetsHelper.resolveTopInsetPx(0, 0, 56, 48) == 0
                : "Must not add duplicate fallback padding when DecorView already offset root below status bar";
        assert WindowInsetsHelper.resolveTopInsetPx(0, 0, 56, 0) == 56
                : "Edge-to-Edge window at y=0 with zero reported insets must use fallback";
        assert WindowInsetsHelper.resolveTopInsetPx(72, 84, 56, 0) == 84;
        assert WindowInsetsHelper.resolveTopInsetPx(48, 0, 56, 48) == 0
                : "A window already below the status bar must not be padded twice (fullscreen exit gap)";
        assert WindowInsetsHelper.resolveTopInsetPx(96, 0, 56, 48) == 48;

        // 6. Important #8: data: URI decoding for direct data:/blob: downloads
        BrowserStorage.DecodedDataUri txt = BrowserStorage.decodeDataUri("data:text/plain;base64,VmVsbyAxLjAuMw==");
        assert txt != null && "text/plain".equals(txt.mimeType) && ".txt".equals(txt.extension);
        assert "Velo 1.0.3".equals(new String(txt.bytes, StandardCharsets.UTF_8));

        BrowserStorage.DecodedDataUri urlEnc = BrowserStorage.decodeDataUri("data:image/svg+xml,%3Csvg%20id%3D'v'%2F%3E");
        assert urlEnc != null && ".svg".equals(urlEnc.extension);
        assert "<svg id='v'/>".equals(new String(urlEnc.bytes, StandardCharsets.UTF_8));
        assert BrowserStorage.decodeDataUri("https://example.com/file.bin") == null;

        // 7. Important #10.3: DoHClient chunked hex parser must convert malformed or oversized hex to IOException
        assert DoHClient.parseChunkSizeHex("1a;ext=foo") == 26;
        boolean threwOnGarbage = false;
        try {
            DoHClient.parseChunkSizeHex("zz_not_hex");
        } catch (IOException expected) {
            threwOnGarbage = true;
        }
        assert threwOnGarbage : "Malformed chunk size must throw IOException, not unchecked NumberFormatException";

        boolean threwOnHuge = false;
        try {
            DoHClient.parseChunkSizeHex("100000"); // 1 MiB > 65536 DoH limit
        } catch (IOException expected) {
            threwOnHuge = true;
        }
        assert threwOnHuge : "Oversized DoH chunk must throw IOException";

        System.out.println("FINAL_REVIEW_REGRESSION_TEST_PASSED");
    }
}
