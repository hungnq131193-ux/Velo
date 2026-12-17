package com.velo.browser;

/**
 * 1.3.0: Foldables & large screens for TabSwitcherView, TabStrip, and NewTabPageView:
 * - TabSwitcherView adapts from 2 -> 3 -> 4 columns using actual container width, scales card
 *   preview height proportionally so cards never squash into landscape letterboxes, caps ultra-wide
 *   rows, and updates across fold / unfold without losing search query or card state.
 * - TabStrip centers and caps its card band and scrub span to VeloScreen.CONTENT_MAX_DP (720 dp)
 *   so one-handed scrubbing never requires stretching across a 900+ dp tablet, and re-anchors on resize.
 * - NewTabPageView centers its content column within VeloScreen.CONTENT_MAX_DP while keeping full-bleed
 *   VeloWarpBackdrop, scales shortcuts from 4 -> 5 -> 6 columns, and preserves scroll across folds.
 */
public final class FoldableViewsTest {

    public static void main(String[] args) throws Exception {
        testTabSwitcherResponsiveRules();
        testTabStripResponsiveSpan();
        testNewTabPageResponsiveRules();
        testFoldableSourceContracts();
        System.out.println("FoldableViewsTest OK");
    }

    static void testTabSwitcherResponsiveRules() {
        assert TabSwitcherView.gridColumnsForWidthDp(390) == 2 : "phone: 2 cols";
        assert TabSwitcherView.gridColumnsForWidthDp(600) == 3 : "unfolded foldable: 3 cols";
        assert TabSwitcherView.gridColumnsForWidthDp(840) == 3 : "unfolded portrait: 3 cols";
        assert TabSwitcherView.gridColumnsForWidthDp(960) == 4 : "tablet / landscape unfolded: 4 cols";

        // Proportional preview height: phone stays near ~154, wide columns grow up to max without squashing.
        int phoneH = TabSwitcherView.cardThumbHeightPx(160, 148, 224);
        int foldH = TabSwitcherView.cardThumbHeightPx(250, 148, 224);
        assert phoneH >= 148 && phoneH <= 160 : "phone card height: " + phoneH;
        assert foldH == 224 && foldH > phoneH : "wide column scales preview height up to cap: " + foldH;
        assert TabSwitcherView.cardThumbHeightPx(90, 148, 224) == 148 : "narrow split-screen respects min height";
    }

    static void testTabStripResponsiveSpan() {
        // Phone (411 px < 720 px max): full width, side inset == base margin (16 px).
        assert TabStrip.stripSpanPx(411, 720) == 411;
        assert Math.abs(TabStrip.stripSideInsetPx(411, 720, 16f) - 16f) < 0.01f;

        // Unfolded / tablet (900 px > 720 px max): span capped to 720 px, centered with (900-720)/2 + 16 = 106 px inset.
        assert TabStrip.stripSpanPx(900, 720) == 720;
        assert Math.abs(TabStrip.stripSideInsetPx(900, 720, 16f) - 106f) < 0.01f;
        // Gutter hit-testing: dimmed side gutters [0..90) and (810..900] must dismiss instead of hitting clipped cards.
        assert !TabStrip.inStripBand(40f, 900, 720);
        assert !TabStrip.inStripBand(860f, 900, 720);
        assert TabStrip.inStripBand(90f, 900, 720);
        assert TabStrip.inStripBand(450f, 900, 720);
        assert TabStrip.inStripBand(810f, 900, 720);
    }

    static void testNewTabPageResponsiveRules() {
        assert NewTabPageView.shortcutColumns(390) == 4 : "phone: 4 shortcut cols";
        assert NewTabPageView.shortcutColumns(700) == 5 : "unfolded: 5 shortcut cols";
        assert NewTabPageView.shortcutColumns(1024) == 6 : "tablet: 6 shortcut cols";

        // Centered content column padding: untouched on phone, centered gutter on wide screens.
        assert NewTabPageView.sidePaddingPx(400, 720, 20) == 20;
        assert NewTabPageView.sidePaddingPx(920, 720, 20) == 120; // (920 - 720) / 2 + 20
    }

    static void testFoldableSourceContracts() throws Exception {
        String sw = Velo113FeaturesTest.src("TabSwitcherView.java");
        assert !sw.contains("removeAllViews()") : "card reuse contract preserved";
        assert sw.contains("onConfigurationChanged(") && sw.contains("gridColumnsForWidthDp(")
                && sw.contains("syncWidePadding(") && !sw.contains("protected void onSizeChanged(")
                : "TabSwitcherView syncs wide padding in onMeasure before super.onMeasure";

        String strip = Velo113FeaturesTest.src("TabStrip.java");
        assert strip.contains("onSizeChanged(") && strip.contains("stripSideInsetPx(")
                && strip.contains("inStripBand(")
                : "TabStrip caps width, ignores clipped gutters, and re-anchors on fold/rotation";
        Velo113FeaturesTest.assertNoNewIn("TabStrip.java", "protected void onDraw(Canvas canvas)");

        String ntp = Velo113FeaturesTest.src("NewTabPageView.java");
        assert ntp.contains("onConfigurationChanged(") && ntp.contains("shortcutColumns(")
                && ntp.contains("VeloScreen.contentMaxWidthPx(") && !ntp.contains("protected void onSizeChanged(")
                : "NewTabPageView rebuilds in onMeasure before super.onMeasure on fold";
    }
}
