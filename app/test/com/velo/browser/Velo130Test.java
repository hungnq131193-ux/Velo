package com.velo.browser;

/**
 * 1.3.0: "Tùy chỉnh các cử chỉ" while watching a video — swipe sideways to seek, swipe up/down for
 * volume & brightness, touch and hold for 2x can each be switched off (all on by default).
 */
public class Velo130Test {

    public static void main(String[] args) throws Exception {
        prefsAndLabels();
        fullscreenLayerGates();
        cinemaPlayerGates();
        settingsRows();
        menuTools();
        menuSheet();
        oneHandBar();
        System.out.println("Velo130Test OK");
    }

    static void prefsAndLabels() throws Exception {
        String g = Velo129Test.src("VideoGestures.java");
        assert g.contains("getBoolean(KEY_SEEK, true)") && g.contains("getBoolean(KEY_VERTICAL, true)")
                && g.contains("getBoolean(KEY_HOLD, true)") : "all gestures stay on by default";
        assert g.contains("\"Tùy chỉnh các cử chỉ\"") && g.contains("\"Vuốt ngang để tua nhanh\"")
                && g.contains("\"Vuốt dọc để điều chỉnh âm lượng & ánh sáng\"")
                && g.contains("\"Nhấn giữ để phát nhanh 2x\"");
        assert g.contains("\"OK\"");
        assert VeloIconsParses(VideoGestures.ICON);
    }

    static boolean VeloIconsParses(String path) {
        return path.startsWith("M") && path.length() > 40;
    }

    static void fullscreenLayerGates() throws Exception {
        String f = Velo129Test.src("FullscreenVideoLayer.java");
        assert f.contains("if (!VideoGestures.vertical(act)) {") : "vertical swipe gate";
        assert f.contains("if (!VideoGestures.seek(act)) {") : "sideways swipe gate";
        assert f.contains("candidate && VideoGestures.hold(act)") && f.contains("|| !VideoGestures.hold(act)")
                : "hold-for-2x gate (post + run)";
        assert f.contains("iconBtn(VideoGestures.ICON, VideoGestures.TITLE") : "deck top bar button";
        assert f.contains("chip(VideoGestures.ICON, VideoGestures.TITLE") : "page-controls chip";
        assert f.contains("gesturePanel.getVisibility() == VISIBLE) {\n            return super.dispatchTouchEvent(ev);")
                : "the open panel gets the touches, not the player gestures";
        String act = Velo129Test.src("VeloBrowserActivity.java");
        assert act.contains("fullscreenVideoContainer.closeGesturePanel()") : "Back closes the panel first";
    }

    static void cinemaPlayerGates() throws Exception {
        String c = Velo129Test.src("VeloCinemaPlayerActivity.java");
        assert c.contains("VideoGestures.seek(VeloCinemaPlayerActivity.this)")
                && c.contains("VideoGestures.vertical(VeloCinemaPlayerActivity.this)")
                && c.contains("VideoGestures.hold(VeloCinemaPlayerActivity.this)");
        assert c.contains("\"Cử chỉ\"") && c.contains("closeGesturePanel()");
    }

    static void settingsRows() throws Exception {
        String s = Velo129Test.src("VeloSettingsActivity.java");
        assert s.contains("VideoGestures.LABEL_SEEK") && s.contains("VideoGestures.LABEL_VERTICAL")
                && s.contains("VideoGestures.LABEL_HOLD");
    }

    // ---- test2: ⋮ sheet

    static void menuTools() {
        java.util.List<String> d = MenuTools.mergeOrder(null);
        assert d.equals(MenuTools.DEFAULT_ORDER) : d;
        java.util.List<String> m = MenuTools.mergeOrder("history,new_tab,bogus,history");
        assert m.size() == MenuTools.DEFAULT_ORDER.size() : m;
        assert m.get(0).equals("history") && m.indexOf("incognito") == m.indexOf("new_tab") + 1 : m;
        assert MenuTools.parseHidden("video, x ,zapper").size() == 2;
        java.util.List<String> o = new java.util.ArrayList<>(MenuTools.DEFAULT_ORDER);
        MenuTools.move(o, 0, 3);
        assert o.get(3).equals(MenuTools.NEW_TAB) && o.get(0).equals(MenuTools.INCOGNITO);
        MenuTools.move(o, 99, 0); // out of range: no change
        assert o.get(3).equals(MenuTools.NEW_TAB);
        assert MenuTools.join(java.util.Arrays.asList("a", "b")).equals("a,b");
        // New Tab page: page tools hidden, desktop / dark tiles instead
        assert !MenuTools.available(MenuTools.READER, false, false, false)
                && MenuTools.available(MenuTools.DESKTOP, false, false, false)
                && !MenuTools.available(MenuTools.DESKTOP, true, false, false);
        assert !MenuTools.available(MenuTools.ASK, true, true, false) : "no page questions in incognito";
        assert !MenuTools.available(MenuTools.OPEN_APP, true, false, false)
                && MenuTools.available(MenuTools.OPEN_APP, true, false, true);
        for (String k : MenuTools.DEFAULT_ORDER) {
            assert MenuTools.action(k) != 0 : k;
            assert (MenuTools.color(k) >>> 24) == 0xFF : k;
        }
    }

    static void menuSheet() throws Exception {
        String m = Velo129Test.src("SiteCardMenu.java");
        assert m.contains("OverflowMenu.ACTION_SHARE") && m.contains("\"Sắp xếp\"") && m.contains("MenuTools.save(");
        assert m.contains("getParent().requestDisallowInterceptTouchEvent(true)") : "dragging tiles never drags the sheet";
        assert m.contains("host.toggleSiteTranslate()") : "hold Dịch = always translate the site";
        assert m.contains("OverflowMenu.ACTION_SHIELDS") && m.contains("OverflowMenu.ACTION_SECURE_DNS")
                && m.contains("OverflowMenu.ACTION_SETTINGS") : "footer";
        String act = Velo129Test.src("VeloBrowserActivity.java");
        assert act.contains("case OverflowMenu.ACTION_SHARE:") && act.contains("Intent.createChooser(send, \"Chia sẻ trang\")");
    }

    static void oneHandBar() throws Exception {
        String c = Velo129Test.src("VeloConfig.java");
        assert c.contains("setToolbarLayout(ctx, LAYOUT_BOTTOM_MERGED);") && c.contains("KEY_OFFER_BOTTOM_BAR");
        assert c.contains("return getToolbarLayout(ctx) == LAYOUT_BOTTOM_MERGED;") : "Back on by default at the bottom";
        String act = Velo129Test.src("VeloBrowserActivity.java");
        assert act.contains("VeloConfig.initToolbarDefaults(this, isFreshInstall())");
        assert act.indexOf("VeloConfig.initToolbarDefaults(") < act.indexOf("buildBrowserBars();\n        setContentView(rootStack);");
        assert act.contains("Collections.reverse(items);") : "left hand mirrors the bar";
        assert act.contains("new LinearLayout.LayoutParams(dp(48), dp(48))") : "48 dp buttons";
        assert act.contains("navBackBtn.setOnLongClickListener") : "hold Back = history";
        assert act.contains("(VeloConfig.isLeftHanded(this) ? 16 : 0)") : "the setting re-lays the bar";
    }
}
