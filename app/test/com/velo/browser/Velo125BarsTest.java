package com.velo.browser;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * 1.2.5: smooth auto-hiding bars. The page box is stretched under the bars before they move, so the frame
 * where the bars collapse (and the island comes up) no longer resizes the WebView.
 */
public class Velo125BarsTest {

    public static void main(String[] args) throws Exception {
        collapseKeepsPageSize();
        islandComesUpWithTheBars();
        interruptionsAreSafe();
        System.out.println("Velo125BarsTest OK");
    }

    static String read(String path) throws Exception {
        File f = new File(path);
        if (!f.exists()) {
            f = new File(path.replaceFirst("^app/", ""));
        }
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    static String between(String s, String from, String to) {
        int a = s.indexOf(from);
        assert a >= 0 : "missing " + from;
        int b = s.indexOf(to, a + from.length());
        assert b > a : "missing " + to;
        return s.substring(a, b);
    }

    static void collapseKeepsPageSize() throws Exception {
        String h = read("app/src/com/velo/browser/BarsAutoHider.java");
        String hide = between(h, "    void hide() {", "    /** Shows the bars again");
        assert hide.indexOf("if (!stretched) {") > 0 && hide.indexOf("if (!stretched) {") < hide.indexOf("VeloMotion.animate(")
                && !hide.contains("stretch()") : "1.3.6: not sized yet = the bars stay; no resize in the middle of a swipe";
        assert !hide.contains("setLayoutParams") && !hide.contains("setFixedHeight") : "hide is translation only";
        String show = between(h, "    void show(boolean animate) {", "    /** Layout changes");
        String animated = show.substring(show.indexOf("Interpolator curve"));
        assert !animated.contains("unstretch()") && !animated.contains("setLayoutParams") : "show is translation only";
        // LinearLayout clamps a weighted child's negative margin: the box gets a fixed height instead
        String st = between(h, "    private boolean stretch() {", "    private void unstretch() {");
        assert st.contains("lp.weight = 0f;") && st.contains("lp.height = boxBaseH + top + bottom;");
        assert st.contains("setMargin(stretchedAfterBox, true, -bottom);") && st.contains("blp.height = bar.getHeight();");
        String scroll = between(h, "    void onPageScrolled(int y, int oldY) {", "    /** Scroll inside an element");
        assert !scroll.contains("stretch()") : "never resized during a scroll (the page re-anchors and bounces)";
        assert st.contains("ignoreScrollUntil = SystemClock.uptimeMillis() + 300;");
        String act = Velo113FeaturesTest.browserSrc();
        assert act.contains("barsHider().pageSettled();");
    }

    static void islandComesUpWithTheBars() throws Exception {
        String h = read("app/src/com/velo/browser/BarsAutoHider.java");
        String hide = between(h, "    void hide() {", "    /** Shows the bars again");
        assert hide.indexOf("host.onBarsHidden(true);") < hide.indexOf("VeloMotion.animate(");
        String act = Velo113FeaturesTest.browserSrc();
        assert act.contains(".setStartDelay(barsAutoHiddenForIsland ? d / 3 : 0L)");
        assert act.contains("barsHider().onTouch(ev.getActionMasked(), ");
        // top / split layouts: the capsule slides on its own layer like the bottom bar (no plain alpha fade)
        assert hide.contains("VeloMotion.animate(c, d, curve, true).alpha(0f).translationY(-stretchTop)");
        assert h.contains("VeloMotion.animate(c, d, curve, true).alpha(restAlpha(c)).translationY(0f)");
        assert !h.contains("VeloMotion.animate(c, d, curve, false).alpha(");
        // split layout: the address bar stays, only the bottom toolbar hides
        String tch = between(h, "    private int topContentHeight() {", "    private int bottomContentHeight() {");
        assert tch.contains("if (host.keepTopBar()) {\n            return 0;");
        assert act.contains("VeloConfig.getToolbarLayout(VeloBrowserActivity.this) == VeloConfig.LAYOUT_SPLIT");
    }

    static void interruptionsAreSafe() throws Exception {
        String h = read("app/src/com/velo/browser/BarsAutoHider.java");
        String settle = between(h, "    private final Runnable settle", "    private final Runnable hideEnd");
        assert settle.contains("fingerDown || animating || wait > 0") && settle.contains("unstretch();")
                && settle.contains("if (want && !stretched) {") : "box changes size only when the page is still";
        String show = between(h, "    void show(boolean animate) {", "    /** Layout changes");
        assert show.contains("if (!animate && stretched) {") : "mode changes get the plain layout at once";
        String reset = between(h, "    void reset() {", "    /** A disabled Home");
        assert reset.contains("unstretch();");
        assert h.contains("addOnLayoutChangeListener") && h.contains("boxBaseH += delta;") : "keyboard / rotation";
    }
}
