package com.velo.browser;

/** 1.3.7 liquid glass: text stays readable on every tint, page colours take the bars over without a jump. */
public final class Velo137GlassTest {

    private static double contrast(int a, int b) {
        double x = PageTint.luminance(a);
        double y = PageTint.luminance(b);
        return (Math.max(x, y) + 0.05) / (Math.min(x, y) + 0.05);
    }

    private static int over(int tint, int picture) {
        return PageTint.blend(picture | 0xFF000000, tint | 0xFF000000, (tint >>> 24) / 255f);
    }

    public static void main(String[] args) throws Exception {
        // typical bright and dark parts of the three pictures, softened as they are behind text
        int[][] parts = {{0xFF05060F, 0xFF23348F}, {0xFFB9C6EE, 0xFFF7F1F5}, {0xFF0B0911, 0xFF4B3C79}};
        for (int mode = VeloGlass.DARK; mode <= VeloGlass.INCOGNITO; mode++) {
            boolean light = mode == VeloGlass.LIGHT;
            int text = light ? VeloTheme.LIGHT_TEXT : VeloTheme.DARK_TEXT;
            int second = light ? VeloTheme.GLASS_LIGHT_SECONDARY : VeloTheme.GLASS_DARK_SECONDARY;
            int accent = light ? VeloTheme.GLASS_LIGHT_ACCENT : VeloTheme.GLASS_DARK_ACCENT;
            for (int part : parts[mode]) {
                for (int tint : new int[]{VeloGlass.bodyTint(mode), VeloGlass.controlTint(mode), VeloGlass.chosenTint(mode)}) {
                    int bg = over(tint, part);
                    assert contrast(text, bg) >= 4.5 && contrast(second, bg) >= 4.5 && contrast(accent, bg) >= 4.5
                            : "readable: mode " + mode + " on " + Integer.toHexString(bg);
                    assert (tint >>> 24) < 0xC0 : "the picture still shows";
                }
            }
        }
        assert BrowserBarColors.barTone(VeloTheme.DARK_TOOLBAR, VeloTheme.DARK_TOOLBAR) >>> 24 == 0 : "theme bar = the picture itself";
        assert BrowserBarColors.barTone(0xFFCC0000, VeloTheme.LIGHT_TOOLBAR) == 0xFFCC0000 : "a page's colour takes over";
        String bars = Velo113FeaturesTest.src("BrowserBarColors.java");
        String paint = Velo113FeaturesTest.body(bars, bars.indexOf("void paintBarColors("));
        assert paint.contains("b.plain(bar)") && paint.contains("ytStatusSpacer.setBackgroundColor(bar)")
                && paint.contains("setStatusBarColor(bar)") : "bars and status bar share one flat colour";
        float speed = 0f;
        for (int i = 0; i < 60; i++) {
            speed = BarWaves.ease(speed, true, 0.033f);
        }
        assert speed == 1f && BarWaves.ease(1f, false, 0.033f) < 1f && BarWaves.ease(0.01f, false, 0.1f) == 0f
                : "waves ease in and come to rest";
        String waves = Velo113FeaturesTest.src("BarWaves.java");
        assert waves.contains("VeloMotion.spatial(") && waves.contains("VeloGlass.on(")
                && waves.contains("now >= activeUntil") && bars.contains("hasWindowFocus()") && bars.contains("isHidden()") : "no waves when nobody looks";
        String glass = Velo113FeaturesTest.src("VeloGlass.java");
        String follow = Velo113FeaturesTest.body(glass, glass.indexOf("private void follow("));
        assert follow.indexOf("drawnX = atX") > 0 && follow.indexOf("drawnX = atX") < follow.indexOf("invalidateSelf()")
                : "one redraw per move, no endless frames";
        // the default look is Velo's own; liquid is a choice, and only its menu sheet lets the buttons move
        assert !VeloGlass.on(null) && VeloGlass.pick(null, 1, 2) == 2 && VeloTheme.lit(null, 0xFF000000) == 0 : "default look";
        VeloGlass.setOn(true);
        assert VeloGlass.on(null) && VeloGlass.pick(null, 1f, 2f) == 1f && VeloTheme.lit(null, 5) == 5
                && VeloTheme.accent(null, true) == VeloTheme.GLASS_DARK_ACCENT : "liquid look";
        VeloGlass.setOn(false);
        assert VeloTheme.accent(null, true) == VeloTheme.DARK_ACCENT : "back to the default look";
        assert Velo113FeaturesTest.src("VeloConfig.java").contains("getBoolean(\"velo_liquid_look\", false)") : "off by default";
        assert Velo113FeaturesTest.src("SiteCardMenu.java").contains(".flowing()") : "menu buttons flow";
        String sheet = Velo113FeaturesTest.src("VeloSheet.java");
        assert sheet.contains(".plain(VeloTheme.surfaceElevated(") && sheet.contains("dialog.isShowing()")
                : "the menu sheet stays flat, waves stop with it";
        String theme = Velo113FeaturesTest.src("VeloTheme.java");
        assert Velo113FeaturesTest.body(theme, theme.indexOf("static void header(")).contains("if (line != null)")
                : "an overlay built in the liquid look has no header line; switching the look back must not crash";
        assert Velo113FeaturesTest.body(glass, glass.indexOf("private void drawStill(")).contains("if (stillOf != b)")
                : "before Android 13 a pane follows its bar from the dark picture to the pale one";
        System.out.println("Velo137GlassTest OK");
    }
}
