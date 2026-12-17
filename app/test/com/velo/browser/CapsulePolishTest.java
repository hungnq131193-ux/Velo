package com.velo.browser;

/**
 * 1.3.0 r4: Magic Capsule (CapsuleBar.Island, CapsuleBar.Badge) and BarChip display & per-frame polish:
 * - Long host names ellipsize cleanly at the end instead of clipping the leading characters.
 * - Soundwave frames (20 fps) never read SharedPreferences, never run JNI measureText, and only
 *   rebuild the rim segment when reading/media progress or size actually changed.
 * - Play / Pause prefix width stays stable so toggling playback never jitters the pill width.
 * - BarChip tone discs keep their full 40 dp diameter inside 42 dp split/YouTube slots (no phantom
 *   halo margin subtracted when no halo is drawn) and skip redundant setAlpha invalidations.
 */
public final class CapsulePolishTest {

    public static void main(String[] args) throws Exception {
        testBarChipRadiusRule();
        testMediaWidthAndAccessibilityStability();
        testIslandZeroPerFrameOverheadAndEllipsize();
        testBadgeAndChipAlphaHygiene();
        System.out.println("CapsulePolishTest OK");
    }

    static void testBarChipRadiusRule() {
        // 42 dp button at 1x density (42 px), 40 px tone disc, 2.5 px halo:
        // tone has NO halo -> full 20 px radius (40 px diameter), not squeezed to 18.5 px (37 px diameter).
        float toneIn42 = BarChip.discRadius(42, 42, 40f, 2.5f, false);
        assert Math.abs(toneIn42 - 20f) < 0.01f : "tone disc keeps full 40dp in 42dp slot, got r=" + toneIn42;

        // hero HAS a 2.5 px outer halo -> leaves 2 * 2.5 = 5 px room -> (42 - 5)/2 = 18.5 px so halo stays unclipped.
        float heroIn42 = BarChip.discRadius(42, 42, 38f, 2.5f, true);
        assert Math.abs(heroIn42 - 18.5f) < 0.01f : "hero disc leaves room for halo in 42dp slot, got r=" + heroIn42;

        // In a 48 dp button (48 px), hero reaches its full 38 dp diameter (r = 19 px, plus 2.5 px halo = 43 px <= 48 px).
        float heroIn48 = BarChip.discRadius(48, 48, 38f, 2.5f, true);
        assert Math.abs(heroIn48 - 19f) < 0.01f : "hero disc reaches 38dp in 48dp slot, got r=" + heroIn48;
    }

    static void testMediaWidthAndAccessibilityStability() {
        // Play vs Pause at the same timestamp: accessibility description must not change every second tick,
        // only when mode or play/pause state changes.
        String playDesc = CapsuleBar.mediaAccessibilityDescription(true);
        String pauseDesc = CapsuleBar.mediaAccessibilityDescription(false);
        assert !playDesc.equals(pauseDesc) && playDesc.contains("ch\u1ea1m \u0111\u1ec3 \u0111i\u1ec1u khi\u1ec3n");

        // Measured media label width uses max("\u25B6 ", "\u2016 ") + time so Play <-> Pause never jitters width.
        float wPlay = CapsuleBar.stableMediaTextWidth(14f, 10f, 42f);
        float wPause = CapsuleBar.stableMediaTextWidth(10f, 14f, 42f);
        assert Math.abs(wPlay - 56f) < 0.001f && wPlay == wPause : "stable width across Play/Pause";
    }

    static void testIslandZeroPerFrameOverheadAndEllipsize() throws Exception {
        String cap = Velo113FeaturesTest.src("CapsuleBar.java");
        int islandIdx = cap.indexOf("static final class Island");
        assert islandIdx > 0;
        String isl = cap.substring(islandIdx, cap.indexOf("static final class MediaDeck"));

        String onSize = Velo113FeaturesTest.body(isl, isl.indexOf("protected void onSizeChanged("));
        assert !onSize.contains("new ") : "Island.onSizeChanged must not allocate RectF per resize";
        assert onSize.contains("bg.setCornerRadius(h / 2f)") : "pill corner radius matches 28dp and 30dp height";

        String onDraw = Velo113FeaturesTest.body(isl, isl.indexOf("protected void onDraw(Canvas canvas)"));
        assert !onDraw.contains("VeloMotion.mode(") : "Island.onDraw must not read SharedPreferences at 20 fps";
        assert !onDraw.contains("measureText(") : "Island.onDraw must not call JNI measureText every frame";
        assert !onDraw.contains("maxHostWidth() - hw") : "long hosts must not right-align and chop leading letters";
        assert onDraw.contains("if (rimDirty)") && onDraw.contains("getSegment(") && onDraw.contains("rLineTo(0f, 0f)")
                : "rim segment rebuilt only when dirty, with Android 7 hardware-path guard";

        String setContent = Velo113FeaturesTest.body(isl, isl.indexOf("void setContent("));
        assert setContent.contains("TextUtils.TruncateAt.END") : "long hosts ellipsize cleanly at the end";
        assert isl.contains("dim.setFontFeatureSettings(\"tnum\")") : "tabular figures for tab index counter";
    }

    static void testBadgeAndChipAlphaHygiene() throws Exception {
        String chip = Velo113FeaturesTest.src("BarChip.java");
        String setAlpha = Velo113FeaturesTest.body(chip, chip.indexOf("public void setAlpha(int alpha)"));
        assert setAlpha.contains("appliedAlpha") : "BarChip.setAlpha skips redundant invalidateSelf()";

        String cap = Velo113FeaturesTest.src("CapsuleBar.java");
        String badge = cap.substring(cap.indexOf("static final class Badge"), cap.indexOf("static final class Island"));
        assert !badge.contains("Typeface.create(") : "Badge reuses a shared static bold Typeface";
        String badgeAlpha = Velo113FeaturesTest.body(badge, badge.indexOf("public void setAlpha(int a)"));
        assert badgeAlpha.contains("ring.setAlpha(") : "Badge.setAlpha scales ring stroke alpha too";
    }
}
