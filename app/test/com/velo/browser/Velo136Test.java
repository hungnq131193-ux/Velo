package com.velo.browser;

/** 1.3.6: less stutter while scrolling on phones with little memory or an older Android. */
public class Velo136Test {

    static final long GB = 1L << 30;

    public static void main(String[] args) throws Exception {
        livePagesFollowRealMemory();
        ownMemoryCheck();
        pageDarkening();
        onlyAddedPartsAreScanned();
        System.out.println("Velo136Test OK");
    }

    static void livePagesFollowRealMemory() throws Exception {
        assert MemoryGuard.normalLiveTabs((long) (2.7 * GB), false, 256) == 2;
        assert MemoryGuard.normalLiveTabs((long) (3.6 * GB), false, 256) == 2 : "a 4 GB phone with a 256 MB heap got 6";
        assert MemoryGuard.normalLiveTabs((long) (5.6 * GB), false, 512) == 3;
        assert MemoryGuard.normalLiveTabs((long) (7.4 * GB), false, 256) == 6 : "large phones keep what they had";
        assert MemoryGuard.normalLiveTabs((long) (7.4 * GB), false, 192) == 4;
        assert MemoryGuard.normalLiveTabs(12 * GB, true, 512) == 2;
        assert !Velo113FeaturesTest.browserSrc().contains("setOffscreenPreRaster");
    }

    static void ownMemoryCheck() throws Exception {
        long t = 400L << 20;
        assert MemoryGuard.pressureLevel(3 * t, t, false) == 0;
        int low = MemoryGuard.pressureLevel(t + t / 4, t, false);
        int critical = MemoryGuard.pressureLevel(t, t, true);
        assert MemoryGuard.liveTabBudget(low, 6) == 2 && MemoryGuard.liveTabBudget(critical, 6) == 1;
        assert MemoryGuard.pressureLevel(t, 0L, false) == 0 : "unknown threshold is not pressure";
        String s = Velo113FeaturesTest.src("BrowserTabSleep.java");
        String still = Velo113FeaturesTest.body(s, s.indexOf("private void relieveWhenStill("));
        assert still.indexOf("scrollIsFromUser()") > 0
                && still.indexOf("scrollIsFromUser()") < still.indexOf("ui.relieveMemory(level)") : "never during a scroll";
    }

    static void pageDarkening() throws Exception {
        assert VeloWebViewCompat.canDarken(33, false) && VeloWebViewCompat.canDarken(35, false);
        assert VeloWebViewCompat.canDarken(29, true) && VeloWebViewCompat.canDarken(32, true);
        assert !VeloWebViewCompat.canDarken(32, false) && !VeloWebViewCompat.canDarken(28, true);
    }

    static void onlyAddedPartsAreScanned() throws Exception {
        String js = VeloVideoScriptBuilder.buildContentScript("t", true, true, "");
        assert js.contains("var addQ=[],addAll=true;") : "the first look covers the whole page";
        assert js.indexOf("var addQ=[],addAll=true;") < js.indexOf("else scanVideos();") : "set before the first scan";
        assert js.contains("if(addedMedia(an[j],false))queueScan(an[j]);");
        assert js.contains("pendHiddenScan=0;addAll=true;") : "changes made while hidden need a full look";
    }
}
