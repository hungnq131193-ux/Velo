package com.netease.cloudmusic;

/** 1.1.5 Settings redesign: drawer drag maths, accent-free search and wiring contracts. */
public class Velo115FeaturesTest {

    public static void main(String[] args) throws Exception {
        dragFollowsFinger();
        settleRules();
        tickAndDuration();
        foldAndMatch();
        summaries();
        settingsWiring();
        noAllocationPerFrame();
        islandLoop();
        thumbStoreNames();
        thumbWiring();
        mirrorWiring();
        effects();
        keepScreenOnWhileVideoPlays();
        mirrorControl();
        segmentLabelsAbovePill();
        System.out.println("Velo115FeaturesTest OK");
    }

    static boolean near(float a, float b) {
        return Math.abs(a - b) <= 1e-5f;
    }

    static void dragFollowsFinger() {
        assert near(SettingsSpec.dragProgress(0f, 50f, 200f), 0.25f) : "1:1 with the finger";
        assert near(SettingsSpec.dragProgress(1f, -100f, 200f), 0.5f) : "closing from open";
        assert SettingsSpec.dragProgress(0f, -40f, 200f) == 0f : "never below closed";
        float over = SettingsSpec.dragProgress(0f, 400f, 200f);
        assert over > 1f && over <= 1f + SettingsSpec.OVERPULL_MAX + 1e-6f : "rubber band past open: " + over;
        assert SettingsSpec.dragProgress(0f, 210f, 200f) < SettingsSpec.dragProgress(0f, 260f, 200f) : "still moves a bit";
        assert SettingsSpec.dragProgress(0.4f, 10f, 0f) == 0f && SettingsSpec.dragProgress(0.6f, 0f, 0f) == 1f : "no height";
    }

    static void settleRules() {
        assert !SettingsSpec.settleOpen(false, 0.2f, 0f) : "short pull springs back";
        assert SettingsSpec.settleOpen(false, 0.4f, 0f) : "past 35% opens";
        assert SettingsSpec.settleOpen(false, 0.05f, 900f) : "flick down opens";
        assert !SettingsSpec.settleOpen(false, 0.9f, -900f) : "flick up wins over distance";
        assert SettingsSpec.settleOpen(true, 0.8f, 0f) : "small push keeps it open";
        assert !SettingsSpec.settleOpen(true, 0.6f, 0f) : "pushed 40% closes";
        assert !SettingsSpec.settleOpen(true, 0.95f, -800f) : "flick up closes";
    }

    static void tickAndDuration() {
        assert SettingsSpec.crossedTick(0.3f, 0.4f) && SettingsSpec.crossedTick(0.4f, 0.3f);
        assert !SettingsSpec.crossedTick(0.1f, 0.2f) && !SettingsSpec.crossedTick(0.6f, 0.9f);
        assert SettingsSpec.settleDuration(280, 0f, 1f) == 280;
        assert SettingsSpec.settleDuration(300, 0.9f, 1f) == 100 : "never shorter than a third";
        assert SettingsSpec.settleDuration(0, 0f, 1f) == 0 : "motion off";
    }

    static void foldAndMatch() {
        assert SettingsSpec.fold("Làm TỐI trang  web ").equals("lam toi trang web");
        assert SettingsSpec.fold("Đường dẫn").equals("duong dan");
        assert SettingsSpec.fold(null).isEmpty();
        String hay = SettingsSpec.fold("Chặn quảng cáo & riêng tư Chặn cửa sổ bật lên");
        assert SettingsSpec.matches(hay, "quang cao") : "typing without accents finds it";
        assert SettingsSpec.matches(hay, "Bật lên chặn") : "word order free";
        assert !SettingsSpec.matches(hay, "youtube");
        assert SettingsSpec.matches(hay, "   ") : "blank query shows everything";
    }

    static void summaries() {
        assert SettingsSpec.summary(3, "Tối", null, "", "Màu theo trang").equals("Tối • Màu theo trang");
        assert SettingsSpec.summary(2, "a", "b", "c").equals("a • b");
        assert SettingsSpec.summary(2).isEmpty();
    }

    static void settingsWiring() throws Exception {
        String set = Velo113FeaturesTest.src("VeloSettingsActivity.java");
        assert !set.contains("AlertDialog") : "every choice is made in place, no pop-up lists";
        assert set.contains("implements SettingsKit.DrawerHost");
        for (String k : new String[]{"\"Giao diện\"", "\"Thanh địa chỉ & cử chỉ\"", "\"Tìm kiếm & trang web\"",
                "\"Video & YouTube\"", "\"Chặn quảng cáo & riêng tư\"", "\"Tải xuống & ứng dụng\"", "\"Tài khoản & bảo mật\""}) {
            assert set.contains(k) : "drawer " + k;
        }
        // Every setting of 1.1.4 is still reachable.
        for (String call : new String[]{"VeloConfig.setThemeMode(", "VeloConfig.setPageTint(", "VeloConfig.setWebDarkForced(",
                "VeloConfig.setMotionMode(", "VeloConfig.setPhotonFx(", "VeloConfig.setToolbarLayout(",
                "VeloConfig.setAutoHideBars(", "VeloConfig.setShowBackButton(", "VeloConfig.setSearchEngineIndex(",
                "VeloConfig.setTranslateTarget(", "VeloConfig.setDesktopDefault(", "VeloConfig.setYoutubeQuality(",
                "VeloConfig.setYoutubeAppMode(", "VeloConfig.setVideoBarEnabled(", "VeloConfig.setBgPlayEnabled(",
                "VeloConfig.setBlockPopupsEnabled(", "VeloConfig.setBlockAutoRedirectsEnabled(",
                "VeloShieldsActivity.launch(", "VeloSecureDnsActivity.launch(", "VeloDownloadsActivity.launch(",
                "VeloHomeShortcut.requestPin(", "VeloUpdateManager.checkForUpdatesInteractive(",
                "VeloGoogleSyncActivity.launch(", "VeloVaultActivity.launch(", "VeloDefaultBrowser.request("}) {
            assert set.contains(call) : "missing " + call;
        }
        String resume = Velo113FeaturesTest.body(set, set.indexOf("protected void onResume()"));
        assert !resume.contains("buildContent") && !resume.contains("setContentView") : "resume keeps the open drawer and scroll";
        assert set.contains("STATE_OPEN") && set.contains("STATE_SCROLL") : "theme change reopens the same drawer";

        String kit = Velo113FeaturesTest.src("SettingsKit.java");
        String header = Velo113FeaturesTest.body(kit, kit.indexOf("public boolean onTouchEvent(MotionEvent e)"));
        assert header.contains("requestDisallowInterceptTouchEvent(true)") : "header owns the gesture until it decides";
        assert header.contains("requestDisallowInterceptTouchEvent(false)") : "pull the other way scrolls the page";
        assert header.contains("ACTION_CANCEL") : "drag cancels the tap";
        assert kit.contains("SettingsSpec.settleOpen(") && kit.contains("SettingsSpec.dragProgress(");
        assert kit.contains("VeloMotion.duration(") : "drawer honours the motion setting";
    }

    static void noAllocationPerFrame() throws Exception {
        Velo113FeaturesTest.assertNoNewIn("SettingsKit.java", "public void draw(Canvas c)");
        Velo113FeaturesTest.assertNoNewIn("SettingsKit.java", "protected void dispatchDraw(Canvas canvas)");
        Velo113FeaturesTest.assertNoNewIn("SettingsMirror.java", "protected void onDraw(Canvas c)");
    }

    static void islandLoop() {
        assert SettingsSpec.islandCycle(0f) == 0f && SettingsSpec.islandCycle(0.2f) == 0f : "bars shown first";
        assert near(SettingsSpec.islandCycle(0.6f), 1f) : "then folded into the island";
        assert SettingsSpec.islandCycle(0.95f) == 0f && near(SettingsSpec.islandCycle(1.6f), 1f) : "loops";
        float prev = 0f;
        for (float t = 0.35f; t <= 0.45f; t += 0.01f) {
            float v = SettingsSpec.islandCycle(t);
            assert v >= prev - 1e-6f && v >= 0f && v <= 1f : "folds smoothly";
            prev = v;
        }
    }

    static void thumbStoreNames() {
        assert "ab-12_x".equals(TabThumbStore.safeName("ab-12_x"));
        assert "etcpasswd".equals(TabThumbStore.safeName("../../etc/passwd")) : "an id never leaves the folder";
        assert TabThumbStore.safeName("") == null && TabThumbStore.safeName("../") == null && TabThumbStore.safeName(null) == null;
        assert "abc".equals(TabThumbStore.stemOf("abc.t.jpg")) && "abc".equals(TabThumbStore.stemOf("abc.f.png.tmp"));
        assert TabThumbStore.stemOf(".hidden") == null && TabThumbStore.stemOf(null) == null;
    }

    static void thumbWiring() throws Exception {
        String act = Velo113FeaturesTest.src("VeloBrowserActivity.java");
        String store = Velo113FeaturesTest.body(act, act.indexOf("private void storeThumbnail("));
        assert store.contains("TabThumbStore.saveThumb(") && store.contains("!isIncognitoMode()") : "previews saved, never in incognito";
        assert act.contains("TabThumbStore.saveFavicon(") : "site icons saved too";
        String restore = Velo113FeaturesTest.body(act, act.indexOf("private void restoreOrInitTabs("));
        assert restore.contains("TabThumbStore.prune(") && restore.contains("reloadStoredThumbs(true)") : "restored tabs get their previews";
        String open = Velo113FeaturesTest.body(act, act.indexOf("private void openTabSwitcherNow()"));
        assert open.contains("reloadStoredThumbs(false)") : "previews dropped on low memory come back from disk";
        String pause = Velo113FeaturesTest.body(act, act.indexOf("protected void onPause()"));
        assert pause.contains("captureThumbnailAsync(activeTab(), false)") : "fresh preview when leaving the app";
        String ts = Velo113FeaturesTest.src("TabThumbStore.java");
        assert ts.contains("VeloExecutors.io(") && !ts.contains("new Thread(") : "file work off the UI thread";
        assert ts.contains(".tmp") && ts.contains("renameTo(") : "atomic writes";
        String sw = Velo113FeaturesTest.src("TabSwitcherView.java");
        assert sw.contains("bindPlaceholder(ctx, m)") && sw.contains("new CapsuleBar.Badge(") : "placeholder shows the site badge";
    }

    static void mirrorWiring() throws Exception {
        String set = Velo113FeaturesTest.src("VeloSettingsActivity.java");
        assert set.contains("new SettingsMirror(") && set.contains("syncMirror();") : "live mirror in the header";
        String sum = Velo113FeaturesTest.body(set, set.indexOf("private void refreshSummaries()"));
        assert sum.contains("syncMirror()") : "every change reaches the mirror";
        String m = Velo113FeaturesTest.src("SettingsMirror.java");
        assert m.contains("onDetachedFromWindow") && m.contains("loop.cancel()") : "demo loop stops off screen";
        assert m.contains("VeloMotion.enabled(getContext())") : "no loop when motion is off";
        String kit = Velo113FeaturesTest.src("SettingsKit.java");
        assert kit.contains("rim.surge()") && kit.contains("int hue") : "each drawer has its hue and lights up on open";
    }

    static void effects() throws Exception {
        assert near(SettingsSpec.ringRadius(0f, 70f, false), 0f) && near(SettingsSpec.ringRadius(1f, 70f, false), 70f);
        assert near(SettingsSpec.ringRadius(0f, 36f, true), 36f) && near(SettingsSpec.ringRadius(1f, 36f, true), 0f)
                : "douse ring closes in";
        assert SettingsSpec.ringRadius(0.3f, 70f, false) > 35f : "ring rolls out fast first";
        assert near(SettingsSpec.sparkAlpha(0.1f), 1f) && near(SettingsSpec.sparkAlpha(1f), 0f);
        assert SettingsSpec.sparkAlpha(0.5f) > SettingsSpec.sparkAlpha(0.8f) : "sparks fade out";
        for (int i = 0; i < 3; i++) {
            for (float t = 0f; t < 120f; t += 0.7f) {
                float x = SettingsSpec.auroraX(t, i);
                assert x > -0.2f && x < 1.2f : "aurora light stays near the screen";
            }
        }
        Velo113FeaturesTest.assertNoNewIn("SettingsFx.java", "protected void onDraw(Canvas c)");
        String fx = Velo113FeaturesTest.src("SettingsFx.java");
        assert fx.contains("onWindowVisibilityChanged") && fx.contains("VeloMotion.enabled(getContext())")
                : "aurora stops off screen and with motion off";
        assert fx.contains("setClickable(false)") : "sparks never steal touches";
        String set = Velo113FeaturesTest.src("VeloSettingsActivity.java");
        assert !set.contains("Phong cách nhanh") && !set.contains("SettingsPresets") : "quick styles removed";
        assert set.contains("sparks.ignite(b, hue") && set.contains("sparks.douse(b, hue)") : "every switch fires";
        assert set.contains("aurora.tintTo(opening.hue)") : "the room takes the open drawer's colour";
        String kit = Velo113FeaturesTest.src("SettingsKit.java");
        assert kit.contains("host.onDrawerBurst(") && kit.contains("host.onDrawerClosing(") && kit.contains("cascade()");
    }

    static void keepScreenOnWhileVideoPlays() throws Exception {
        assert VeloVideoBridge.shouldKeepScreenOn(true, false) && VeloVideoBridge.shouldKeepScreenOn(false, true);
        assert !VeloVideoBridge.shouldKeepScreenOn(false, false) : "paused / no video: normal timeout";
        String b = Velo113FeaturesTest.src("VeloBrowserActivity.java");
        String sync = Velo113FeaturesTest.body(b, b.indexOf("void syncKeepScreenOn()"));
        assert sync.contains("addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)")
                && sync.contains("clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)");
        assert b.contains("public void onVideoPlayingChanged(") : "play/pause from the page reaches the window";
        String sw = Velo113FeaturesTest.body(b, b.indexOf("private void switchToTab(int index)"));
        assert sw.contains("syncKeepScreenOn()") : "switching tab re-evaluates";
        String v = Velo113FeaturesTest.src("VeloVideoBridge.java");
        assert !v.contains("state.playing = ") && !v.contains("st.playing = !") : "every playing change goes through setPlaying";
    }

    static void mirrorControl() throws Exception {
        assert SettingsSpec.dropLayout(10f, 170f) == 0 && SettingsSpec.dropLayout(160f, 170f) == 1;
        assert SettingsSpec.nextLayout(0) == 1 && SettingsSpec.nextLayout(1) == 2 && SettingsSpec.nextLayout(2) == 0;
        String m = Velo113FeaturesTest.src("SettingsMirror.java");
        String touch = Velo113FeaturesTest.body(m, m.indexOf("public boolean onTouchEvent("));
        assert touch.contains("requestDisallowInterceptTouchEvent(true)") && touch.contains("onBarDropped(");
    }

    static void segmentLabelsAbovePill() throws Exception {
        String kit = Velo113FeaturesTest.src("SettingsKit.java");
        String seg = kit.substring(kit.indexOf("static final class Segmented"), kit.indexOf("static final class Chips"));
        assert seg.contains("labels.setElevation(") : "selected label must draw above the elevated pill (light theme)";
    }
}
