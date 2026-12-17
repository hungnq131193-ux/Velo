package com.velo.browser;

/** 1.3.0: bars move only with the user's own scrolling; a translated page keeps them steady. */
public final class BarsSteadyTest {

    public static void main(String[] args) throws Exception {
        String act = Velo113FeaturesTest.src("VeloBrowserActivity.java");
        assert act.contains("if (tab == activeTab() && scrollIsFromUser())") : "page-driven scroll ignored";
        String user = Velo113FeaturesTest.body(act, act.indexOf("private boolean scrollIsFromUser()"));
        assert user.contains("isFingerDown()") && user.contains("lastPageTouchMs") : "finger or its fling";
        assert VeloBrowserActivity.USER_SCROLL_WINDOW_MS >= 1000L && VeloBrowserActivity.USER_SCROLL_WINDOW_MS <= 2500L;
        String upd = Velo113FeaturesTest.body(act, act.indexOf("private void updateTranslateBar()"));
        assert upd.contains("showBars(false)") : "translate bar in/out resets the page box";
        assert act.contains("translateBar.getVisibility() != View.VISIBLE)") : "no auto-hide on a translated page";
        System.out.println("BarsSteadyTest OK");
    }
}
