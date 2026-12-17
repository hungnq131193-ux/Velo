package com.velo.browser;

/** 1.3.0 toolbar look: frosted discs follow the bar ink; the menu is the gradient main button. */
public final class BarChipTest {

    public static void main(String[] args) throws Exception {
        int[] t = BarChip.toneColors(0xFF202124);
        assert t[0] == 0x17202124 && t[1] == 0x24202124 : "translucent tones of the ink colour";
        assert (BarChip.toneColors(0xFFFFFFFF)[0] >>> 24) < 0x30 : "light on dark bars stays subtle";
        String act = Velo113FeaturesTest.src("VeloBrowserActivity.java");
        String fg = Velo113FeaturesTest.body(act, act.indexOf("private void applyBarForeground()"));
        assert fg.contains("styleBarButton(navBackBtn") && fg.contains("styleBarButton(homeBtn")
                && fg.contains("tabCounterBtn.setBackground(chipFor(") : "every bar button on a disc";
        assert fg.contains("BarChip.hero(") : "menu = gradient main button";
        String paint = Velo113FeaturesTest.body(act, act.indexOf("private void paintBarColors("));
        assert paint.contains(".setInk(fg)") && !paint.contains("tintIcon(menuBtn") : "discs follow the bar fade";
        String chip = Velo113FeaturesTest.src("BarChip.java");
        String draw = Velo113FeaturesTest.body(chip, chip.indexOf("public void draw(Canvas canvas)"));
        assert !draw.contains("new ") : "no allocation while drawing";
        System.out.println("BarChipTest OK");
    }
}
