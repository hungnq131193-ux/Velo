package com.velo.browser;

/** 1.3.8: "Ẩn hẳn" keeps the bars away until called; gentle waves move the picture and its glass as one. */
public final class Velo138Test {

    public static void main(String[] args) throws Exception {
        assert BarsHandle.shift(0.5f, 1100, 100) == 500f && BarsHandle.shift(2f, 1100, 100) == 920f
                && BarsHandle.shift(-1f, 1100, 100) == 80f && BarsHandle.shift(0.7f, 50, 100) == 0f : "the handle stays on screen";
        String hider = Velo113FeaturesTest.src("BarsAutoHider.java");
        String scrolled = Velo113FeaturesTest.body(hider, hider.indexOf("void onPageScrolled("));
        assert scrolled.indexOf("host.hideFully()") > 0 && scrolled.indexOf("host.hideFully()") < scrolled.indexOf("show(true)")
                : "no scrolling brings fully hidden bars back";
        assert !Velo113FeaturesTest.body(hider, hider.indexOf("private void hideOnMove(")).contains("show(") : "only hides";
        String restore = Velo113FeaturesTest.src("VeloBrowserActivity.java");
        assert Velo113FeaturesTest.body(restore, restore.indexOf("void restoreBrowserBars(")).contains("island.refreshIslandVisibility()")
                : "after a video the handle is back";
        String cfg = Velo113FeaturesTest.src("VeloConfig.java");
        assert cfg.contains("getBoolean(KEY_HIDE_BARS_FULLY, false)") : "a choice, off by default";
        String glass = Velo113FeaturesTest.src("VeloGlass.java");
        assert glass.split("wavy\\(", -1).length - 1 == 3 : "floor and lens bend the picture with the same waves";
        assert glass.contains("v.hasWindowFocus()") && BarWaves.CALM_FRAME_MS > BarWaves.FRAME_MS : "gentle waves only in front";
        System.out.println("Velo138Test OK");
    }
}
