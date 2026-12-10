package com.netease.cloudmusic;

import java.io.File;
import java.io.FileInputStream;

public class ShieldsMatcherTest {

    public static void main(String[] args) throws Exception {
        String sampleRules = String.join("\n",
                "! Velo Shields Test Rules",
                "||doubleclick.net^",
                "||googlesyndication.com^",
                "||google-analytics.com^$third-party",
                "||admicro.vn^$third-party",
                "||widget.adnet.io^$domain=news.vn|~safe.news.vn",
                "@@||allow.doubleclick.net^",
                "/ads/preroll_",
                "##.ad-slot-banner",
                "vnexpress.net,dantri.com.vn##.box_quangcao",
                "othernews.com##.other_only_ad",
                "!#cookie ##.cookie-banner-modal"
        );

        ShieldsMatcher matcher = new ShieldsMatcher();
        matcher.loadRulesFromString(sampleRules, true);

        assert matcher.shouldBlock(
                "https://securepubads.g.doubleclick.net/gampad/ads?iu=/123",
                "https://vnexpress.net/thoi-su", false, true);
        assert !matcher.shouldBlock(
                "https://allow.doubleclick.net/pixel.gif",
                "https://vnexpress.net/thoi-su", false, true);
        assert matcher.shouldBlock(
                "https://adi.admicro.vn/adt/banners/banner.js",
                "https://dantri.com.vn/xa-hoi.htm", false, false);
        assert !matcher.shouldBlock(
                "https://adi.admicro.vn/static/logo.png",
                "https://admicro.vn/index.html", false, false);
        assert matcher.shouldBlock(
                "https://widget.adnet.io/load.js",
                "https://sport.news.vn/bai-1", false, true);
        assert !matcher.shouldBlock(
                "https://widget.adnet.io/load.js",
                "https://safe.news.vn/bai-1", false, true);
        assert matcher.shouldBlock(
                "https://cdn.videohost.vn/ads/preroll_720p.mp4",
                "https://phimexample.vn/xem", false, true);

        matcher.setSiteShieldsEnabled("https://video.vnexpress.net/watch", false);
        assert !matcher.isSiteShieldsEnabled("https://vnexpress.net/tin-moi");
        assert !matcher.shouldBlock(
                "https://securepubads.g.doubleclick.net/gampad/ads",
                "https://vnexpress.net/tin-moi", false, true);
        matcher.setSiteShieldsEnabled("https://vnexpress.net/", true);
        assert matcher.isSiteShieldsEnabled("https://vnexpress.net/");

        String cssWithCookie = matcher.buildCosmeticCss("https://video.vnexpress.net/clip", true);
        assert cssWithCookie.contains(".ad-slot-banner");
        assert cssWithCookie.contains(".box_quangcao");
        assert cssWithCookie.contains(".cookie-banner-modal");
        assert !cssWithCookie.contains(".other_only_ad");

        String dirtyUrl = "https://vnexpress.net/bai-viet.html?id=99&utm_source=facebook&fbclid=IwAR998877&page=2&gclid=abc";
        assert "https://vnexpress.net/bai-viet.html?id=99&page=2".equals(ShieldsMatcher.cleanTrackingUrl(dirtyUrl));

        File realAsset = new File("app/assets/shields_rules.txt");
        if (!realAsset.isFile()) {
            realAsset = new File("/opt/openclaw/velo-browser/app/assets/shields_rules.txt");
        }
        assert realAsset.isFile() && realAsset.length() > 50_000 : "Missing app/assets/shields_rules.txt";
        ShieldsMatcher prod = new ShieldsMatcher();
        try (FileInputStream fis = new FileInputStream(realAsset)) {
            prod.loadRulesFromStream(fis, true);
        }
        assert prod.getRuleCount() > 4000;
        assert prod.shouldBlock("https://www.googlesyndication.com/pagead/js/adsbygoogle.js", "https://dantri.com.vn/", false, true);
        assert prod.shouldBlock("https://jsc.mgid.com/v/n/site.js", "https://24h.com.vn/", false, true);
        assert !prod.shouldBlock("https://vnexpress.net/thoi-su", "https://vnexpress.net/", true, true);

        // Regression 1: $badfilter rules must NEVER false-block legitimate CDNs (cnstrc.com, fastly.net)
        // and must actively cancel an earlier plain domain block rule when $badfilter appears later
        assert !prod.shouldBlock("https://fastly.net/app.js", "https://github.com/", false, true)
                : "fastly.net must not be blocked on general sites";
        assert !prod.shouldBlock("https://acdn.cnstrc.com/constructorio.js", "https://shop.com/", false, true)
                : "$badfilter rule must not false-block cnstrc.com";
        ShieldsMatcher bfCancel = new ShieldsMatcher();
        bfCancel.loadRulesFromString("||broken-cdn.example^\n||broken-cdn.example^$badfilter", true);
        assert !bfCancel.shouldBlock("https://broken-cdn.example/app.js", "https://news.vn/", false, true)
                : "$badfilter must cancel earlier plain domain block";

        // Regression 2: @@||domain^$ghide disables ONLY generic cosmetic CSS on that site, NOT network ad-blocking
        String dmCss = prod.buildCosmeticCss("https://www.dailymotion.com/video/x123", true);
        assert dmCss.isEmpty() || !dmCss.contains("##") : "$ghide cosmetic check";
        ShieldsMatcher ghideTest = new ShieldsMatcher();
        ghideTest.loadRulesFromString(String.join("\n",
                "||dailymotion.com/ads/^",
                "@@||dailymotion.com^$ghide",
                "##.generic-ad-box",
                "dailymotion.com##.dm-specific-ad"
        ), true);
        assert ghideTest.shouldBlock("https://www.dailymotion.com/ads/vast.xml", "https://www.dailymotion.com/video/x1", false, true)
                : "@@||domain^$ghide must NOT whitelist network ads on that domain";
        String ghideCss = ghideTest.buildCosmeticCss("https://www.dailymotion.com/video/x1", true);
        assert !ghideCss.contains(".generic-ad-box") && ghideCss.contains(".dm-specific-ad")
                : "@@||domain^$ghide must suppress generic cosmetics while keeping domain-specific cosmetics";

        // Regression 3: $redirect= blocks ads, while $redirect-rule= does NOT block on its own
        assert prod.shouldBlock("https://ads.exoclick.com/ad.js", "https://uflash.tv/", false, true)
                : "$redirect=noopjs rule must block ad request";
        assert !prod.shouldBlock("https://www.rte.ie/images/logo.png", "https://www.rte.ie/", false, true)
                : "$redirect-rule= alone must not block 1st-party images";

        // Regression 4: $denyallow= blocks unlisted 3p hosts while allowing listed CDNs/CAPTCHAs
        ShieldsMatcher deny = new ShieldsMatcher();
        deny.loadRulesFromString("*$3p,denyallow=gstatic.com|google.com|googleapis.com|cloudflare.com|jsdelivr.net|cdnjs.cloudflare.com,domain=slink.bid", true);
        assert deny.shouldBlock("https://evil-pop.xyz/ad.js", "https://slink.bid/abc", false, true)
                : "$denyallow rule must block unlisted 3p ad host";
        assert !deny.shouldBlock("https://www.gstatic.com/recaptcha/releases/v1/r.js", "https://slink.bid/abc", false, true)
                : "$denyallow rule must allow listed gstatic.com host";
        assert !prod.shouldBlock("https://www.gstatic.com/recaptcha/releases/v1/r.js", "https://news.vn/", false, true)
                : "reCAPTCHA CDN must stay unblocked on normal sites";

        // Regression 5: $popup / $popunder rules block popups without false-blocking subresources
        assert !prod.shouldBlock("https://www.booking.com/logo.png", "https://www.viamichelin.com/", false, true)
                : "$popunder rule must not block normal subresources";
        assert prod.shouldBlockPopup("https://ad-redirect.xyz/jump", "https://truyenfull.live/chuong-1", true)
                : "$popup,domain=truyenfull.live must block 3p ad popups";
        ShieldsMatcher pop = new ShieldsMatcher();
        pop.loadRulesFromString(String.join("\n",
                "||booking.com^$popunder,domain=viamichelin.com",
                "*$popup,3p,domain=motchill.tv"), true);
        assert !pop.shouldBlock("https://www.booking.com/logo.png", "https://www.viamichelin.com/", false, true)
                : "$popunder rule must not block normal subresources";
        assert pop.shouldBlockPopup("https://www.booking.com/deal", "https://www.viamichelin.com/", true)
                : "$popunder rule must block popup window";
        assert pop.shouldBlockPopup("https://ad-redirect.xyz/jump", "https://motchill.tv/xem-phim", true)
                : "$popup rule must block 3p ad popups";

        // Regression 6: Core Vietnamese & global ad/popunder networks blocked out-of-the-box
        assert prod.shouldBlock("https://syndication.realsrv.com/splash.php", "https://phim.vn/", false, true);
        assert prod.shouldBlock("https://acscdn.com/script/aclib.js", "https://truyen.vn/", false, true);
        assert prod.shouldBlock("https://pl12345.profitablegatecpm.com/abc.js", "https://phim.vn/", false, true);
        assert prod.shouldBlock("https://ads.pubmatic.com/AdServer/js/pwt/12345/pwt.js", "https://shop.vn/", false, true);

        System.out.println("ALL_SHIELDS_MATCHER_TESTS_PASSED (rules=" + prod.getRuleCount() + ")");
    }
}
