package com.velo.browser;

/** 1.3.0 toolbar look: lenses follow the bar ink; the menu is the coloured main button. */
public final class BarChipTest {

    public static void main(String[] args) throws Exception {
        assert (BarChip.glassTint(0xFF202124) >>> 24) < 0x80 : "the lens stays see-through on pale bars";
        assert (BarChip.glassTint(0xFFFFFFFF) >>> 24) < 0x30 : "and thinner still on dark ones";
        String act = Velo113FeaturesTest.browserSrc();
        String fg = Velo113FeaturesTest.body(act, act.indexOf("void applyBarForeground()"));
        assert fg.contains("styleBarButton(navBackBtn") && fg.contains("styleBarButton(homeBtn")
                && fg.contains("tabCounterBtn.setBackground(chipFor(") : "every bar button on a disc";
        assert fg.contains("BarChip.hero(") : "menu = coloured main button";
        String paint = Velo113FeaturesTest.body(act, act.indexOf("void paintBarColors("));
        assert paint.contains(".setInk(fg)") && !paint.contains("tintIcon(menuBtn") : "discs follow the bar fade";
        String chip = Velo113FeaturesTest.src("BarChip.java");
        String draw = Velo113FeaturesTest.body(chip, chip.indexOf("public void draw(Canvas canvas)"));
        assert !draw.contains("new ") : "no allocation while drawing";
        System.out.println("BarChipTest OK");
    }
}
