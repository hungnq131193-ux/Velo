package com.velo.browser;

/** 1.3.7: nothing of the page stays behind the bottom toolbar, and the bars still hide on every page. */
public class Velo137Test {

    public static void main(String[] args) throws Exception {
        assert PageBottomFit.js(150, 2000, 1080).endsWith("(150,2000,1080)");
        assert ShieldsEngine.BLOCKED_PAGE.contains("Lá chắn") : "a refused page explains itself, never an empty document";
        String fit = PageBottomFit.js(150, 2000, 1080);
        assert fit.contains("b.top<=y&&b.bottom>=y&&(fix||!pinned)&&L.safe(e)") && fit.contains("if(p==='fixed')return false")
                : "a 0 px page root with a full-screen layer inside is never lifted (white page)";
        assert PageBottomFit.liftJs(true, 200L).contains("L.look();L.set(true,200)");
        assert !PageBottomFit.liftJs(false, 200L).contains("look");
        String h = Velo113FeaturesTest.src("BarsAutoHider.java");
        String settle = h.substring(h.indexOf("private final Runnable settle"), h.indexOf("private void sizeBox("));
        assert settle.indexOf("host.fitPageBottom(") > 0 && settle.contains("postDelayed(growBox, PAGE_ANSWER_MS)")
                : "the page is told first, but a busy page cannot keep the bars from hiding";
        String grow = settle.substring(settle.indexOf("Runnable growBox"));
        assert grow.indexOf("fingerDown || animating") < grow.indexOf("sizeBox(") : "never resized during a scroll";
        String hide = h.substring(h.indexOf("    void hide() {"), h.indexOf("    /** Shows the bars again"));
        String show = h.substring(h.indexOf("    /** Shows the bars again"), h.indexOf("    /** Layout changes"));
        assert hide.contains("hideWanted = true;") && h.contains("if (stretch()) {\n                if (hideWanted) {\n                    hide();")
                : "a swipe before the box is sized is remembered, not dropped";
        assert show.contains("hideWanted = false;");
        assert hide.contains("host.liftPageBottom(false, d);") && show.contains("host.liftPageBottom(true, d);");
        assert Velo113FeaturesTest.src("BrowserPageClient.java").contains("ui.barsHider().pageArrived();");
        System.out.println("Velo137Test OK");
    }
}
