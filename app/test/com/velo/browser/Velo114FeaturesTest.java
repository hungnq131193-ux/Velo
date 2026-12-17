package com.velo.browser;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** 1.1.4 Capsule Bar, tab carousel, tab strip, + menu, reading island: math and wiring contracts. */
public class Velo114FeaturesTest {

    public static void main(String[] args) throws Exception {
        carouselScaleAndRubber();
        commitDecision();
        springConvergesWithoutOvershoot();
        stripAndDots();
        badges();
        copiedLinks();
        swipeContracts();
        capsuleWiring();
        noAllocationPerFrame();
        framesOnlyWhileMoving();
        System.out.println("Velo114FeaturesTest OK");
    }

    static boolean near(float a, float b, float eps) {
        return Math.abs(a - b) <= eps;
    }

    static void carouselScaleAndRubber() {
        assert near(VeloMotionSpec.carouselScale(0f), 1f, 1e-6f) : "full size at rest";
        assert near(VeloMotionSpec.carouselScale(1f), 1f, 1e-6f) : "full size once the neighbour is in place";
        assert near(VeloMotionSpec.carouselScale(0.5f), 1f - VeloMotionSpec.CAROUSEL_SCALE_DROP, 1e-6f);
        assert near(VeloMotionSpec.carouselScale(-0.5f), VeloMotionSpec.carouselScale(0.5f), 1e-6f) : "symmetric";
        float prev = 1.01f;
        for (float p = 0f; p <= VeloMotionSpec.CAROUSEL_SCALE_EDGE; p += 0.01f) {
            float s = VeloMotionSpec.carouselScale(p);
            assert s <= prev : "shrinks steadily as the drag starts";
            prev = s;
        }
        assert VeloMotionSpec.carouselScale(2f) == 1f && VeloMotionSpec.carouselScale(-3f) == 1f : "clamped";

        float limit = 54f;
        assert VeloMotionSpec.rubberBand(0f, limit) == 0f;
        float last = 0f;
        for (float dx = 10f; dx < 2000f; dx += 10f) {
            float r = VeloMotionSpec.rubberBand(dx, limit);
            assert r > last && r < limit : "gives way less and less, never reaching the limit";
            assert near(VeloMotionSpec.rubberBand(-dx, limit), -r, 1e-4f) : "sign follows the drag";
            last = r;
        }
        assert VeloMotionSpec.rubberBand(100f, 0f) == 0f;
        assert VeloMotionSpec.CAROUSEL_RUBBER_LIMIT > 0f && VeloMotionSpec.CAROUSEL_RUBBER_LIMIT <= 0.2f;
    }

    static void commitDecision() {
        float travel = 1000f;
        float fling = 600f;
        assert !VeloMotionSpec.carouselCommits(-300f, 0f, travel, fling, true) : "short drag settles back";
        assert VeloMotionSpec.carouselCommits(-400f, 0f, travel, fling, true) : "40 % takes the neighbour";
        assert VeloMotionSpec.carouselCommits(450f, 0f, travel, fling, true) : "either direction";
        assert VeloMotionSpec.carouselCommits(-80f, -900f, travel, fling, true) : "a fling toward it is enough";
        assert !VeloMotionSpec.carouselCommits(-700f, 900f, travel, fling, true) : "a fling back cancels";
        assert !VeloMotionSpec.carouselCommits(-900f, 0f, travel, fling, false) : "no neighbour, no switch";
        assert !VeloMotionSpec.carouselCommits(0f, -2000f, travel, fling, true) : "nothing carried";
        assert !VeloMotionSpec.carouselCommits(-80f, -300f, travel, fling, true) : "slow small drag settles back";
        assert VeloMotionSpec.CAROUSEL_PREWARM < VeloMotionSpec.CAROUSEL_COMMIT : "wake before the commit point";
        assert VeloMotionSpec.SWIPE_START_DP <= 12f : "starts within a finger's slop (was 24 dp)";
        assert ToolbarSwipeController.swipeTargetIndex(1, 3, -5f) == 2 && ToolbarSwipeController.swipeTargetIndex(1, 3, 5f) == 0;
    }

    static void springConvergesWithoutOvershoot() {
        // commit from 45 % with the finger still moving on: lands within ~450 ms at 60 fps
        float travel = 1100f;
        float[] st = {-0.45f * travel, -2500f};
        float target = -travel;
        boolean above = st[0] > target;
        int frames = 0;
        boolean pinned = false;
        while (frames < 200) {
            VeloMotionSpec.springStep(st, target, VeloMotionSpec.SPRING_STIFFNESS, VeloMotionSpec.SPRING_DAMPING_RATIO, 1f / 60f);
            pinned = VeloMotionSpec.carouselClamp(st, target, above, travel);
            assert st[0] >= -travel - 0.001f && st[0] <= 0.001f : "never past the full travel nor across";
            assert !Float.isNaN(st[0]) && !Float.isNaN(st[1]);
            frames++;
            if (pinned || VeloMotionSpec.springSettled(st[0], st[1], target)) {
                break;
            }
        }
        assert frames <= 27 : "commit lands in ~450 ms, took " + frames + " frames";
        assert near(st[0], target, 0.5f);

        // cancel from 25 % with no speed: back to 0 without crossing to the other side
        float[] c = {-0.25f * travel, 0f};
        frames = 0;
        while (frames < 200) {
            VeloMotionSpec.springStep(c, 0f, VeloMotionSpec.SPRING_STIFFNESS, VeloMotionSpec.SPRING_DAMPING_RATIO, 1f / 60f);
            boolean p = VeloMotionSpec.carouselClamp(c, 0f, false, travel);
            assert c[0] <= 0.001f : "never crosses to the other neighbour";
            frames++;
            if (p || VeloMotionSpec.springSettled(c[0], c[1], 0f)) {
                break;
            }
        }
        assert frames <= 36 && near(c[0], 0f, 0.5f) : "settles back in ~600 ms, took " + frames;

        // fully carried, then flung back: the motion starts at the travel end and must not jump
        float[] back = {-travel, 3000f};
        VeloMotionSpec.springStep(back, 0f, VeloMotionSpec.SPRING_STIFFNESS, VeloMotionSpec.SPRING_DAMPING_RATIO, 1f / 60f);
        boolean p = VeloMotionSpec.carouselClamp(back, 0f, false, travel);
        assert !p && back[0] > -travel && back[0] < -travel * 0.8f : "first frame moves a little, no jump: " + back[0];

        // a late frame (300 ms) is capped and stays stable
        float[] late = {-500f, 0f};
        VeloMotionSpec.springStep(late, 0f, VeloMotionSpec.SPRING_STIFFNESS, VeloMotionSpec.SPRING_DAMPING_RATIO, 0.3f);
        assert late[0] < 0f && late[0] > -500f && !Float.isNaN(late[1]) : "capped step";
        float[] zero = {-10f, 0f};
        VeloMotionSpec.springStep(zero, 0f, 380f, 0.85f, 0f);
        assert zero[0] == -10f : "no time, no motion";
    }

    static void stripAndDots() {
        assert VeloMotionSpec.stripIndexForX(0f, 300f, 3) == 0;
        assert VeloMotionSpec.stripIndexForX(150f, 300f, 3) == 1;
        assert VeloMotionSpec.stripIndexForX(299.9f, 300f, 3) == 2;
        assert VeloMotionSpec.stripIndexForX(-50f, 300f, 3) == 0 && VeloMotionSpec.stripIndexForX(999f, 300f, 3) == 2 : "clamped";
        assert VeloMotionSpec.stripIndexForX(10f, 300f, 0) == -1;
        assert VeloMotionSpec.stripIndexForX(10f, 0f, 4) == 0;
        // 40 tabs stay reachable: every index is hit somewhere across the width
        boolean[] hit = new boolean[40];
        for (float x = 0f; x < 360f; x += 0.5f) {
            hit[VeloMotionSpec.stripIndexForX(x, 360f, 40)] = true;
        }
        for (boolean h : hit) {
            assert h : "every tab reachable by scrubbing";
        }
        assert VeloMotionSpec.stripPullDirection(true) == 1 && VeloMotionSpec.stripPullDirection(false) == -1;

        int max = VeloMotionSpec.TAB_DOTS_MAX;
        assert VeloMotionSpec.tabDotsWindowStart(5, 4, max) == 0 : "all dots shown";
        assert VeloMotionSpec.tabDotsWindowStart(20, 0, max) == 0;
        assert VeloMotionSpec.tabDotsWindowStart(20, 10, max) == 10 - max / 2 : "current one centred";
        assert VeloMotionSpec.tabDotsWindowStart(20, 19, max) == 20 - max : "window ends at the last tab";
        for (int a = 0; a < 20; a++) {
            int s = VeloMotionSpec.tabDotsWindowStart(20, a, max);
            assert a >= s && a < s + max : "current tab always inside the window";
        }
    }

    static void badges() {
        assert "V".equals(VeloMotionSpec.badgeLetter("vnexpress.net"));
        assert "Y".equals(VeloMotionSpec.badgeLetter("m.youtube.com")) : "m. skipped";
        assert "G".equals(VeloMotionSpec.badgeLetter("www.google.com"));
        assert "F".equals(VeloMotionSpec.badgeLetter("mobile.facebook.com"));
        assert "1".equals(VeloMotionSpec.badgeLetter("192.168.1.1"));
        assert "?".equals(VeloMotionSpec.badgeLetter("")) && "?".equals(VeloMotionSpec.badgeLetter(null));
        assert "M".equals(VeloMotionSpec.badgeLetter("m.")) : "a bare prefix is the host itself";
        int c = VeloMotionSpec.badgeColor("vnexpress.net");
        assert c == VeloMotionSpec.badgeColor("vnexpress.net") : "stable per host";
        assert (c >>> 24) == 0xFF : "opaque";
    }

    static void copiedLinks() {
        assert "https://vnexpress.net/a".equals(VeloBrowserActivity.copiedLinkFrom("  https://vnexpress.net/a \n"));
        assert "http://x.vn".equals(VeloBrowserActivity.copiedLinkFrom("http://x.vn"));
        assert "https://example.com/path".equals(VeloBrowserActivity.copiedLinkFrom("example.com/path"));
        assert VeloBrowserActivity.copiedLinkFrom("hello world") == null : "text with spaces";
        assert VeloBrowserActivity.copiedLinkFrom("javascript:alert(1)") == null;
        assert VeloBrowserActivity.copiedLinkFrom("intent://scan/#Intent;end") == null;
        assert VeloBrowserActivity.copiedLinkFrom("data:text/html,hi") == null;
        assert VeloBrowserActivity.copiedLinkFrom("file:///sdcard/a.html") == null;
        assert VeloBrowserActivity.copiedLinkFrom("ftp://host/a") == null : "only web links";
        assert VeloBrowserActivity.copiedLinkFrom("12345") == null;
        assert VeloBrowserActivity.copiedLinkFrom("a.b") == null : "one-letter TLD";
        assert VeloBrowserActivity.copiedLinkFrom("line1\nline2.com") == null;
        assert VeloBrowserActivity.copiedLinkFrom("") == null && VeloBrowserActivity.copiedLinkFrom(null) == null;
        assert VeloBrowserActivity.copiedLinkFrom("https://") == null : "no host";
    }

    static void swipeContracts() throws Exception {
        String swipe = src("ToolbarSwipeController.java");
        assert !swipe.contains("* 0.3f") && !swipe.contains("setTranslationX(") : "the carousel moves the page, 1:1";
        assert swipe.contains("host.carousel().begin()") && swipe.contains("host.carousel().drag(dx)")
                && swipe.contains("host.carousel().release(vx");
        assert swipe.contains("c.finishNow()") : "rapid swipes chain";
        assert swipe.contains("host.openStrip(") && swipe.contains("host.stripScrub(") && swipe.contains("host.stripEnd(");
        String act = src("VeloBrowserActivity.java");
        String sw = Velo113FeaturesTest.body(act, act.indexOf("private void switchToTab(int index)"));
        assert sw.contains("if (realSwitch && carouselCommitting) {") : "carousel switch covers only";
        int carouselBranch = sw.indexOf("if (realSwitch && carouselCommitting) {");
        int slip = sw.indexOf("slipOut(leaving, slipDir)");
        assert slip > carouselBranch && sw.substring(carouselBranch, slip).contains("} else if (realSwitch && !suppressSwitchCrossfade) {")
                : "no slipstream on top of the carousel (the 1.1.3 double animation)";
        assert sw.contains("if (realSwitch && !carouselCommitting) {\n            playGleam();");
        assert sw.contains("tabCarousel.abort()") : "a switch from elsewhere ends a running swipe";
        String car = src("TabCarousel.java");
        assert car.contains("host.commit(t); // the cover shows the same preview");
        assert car.contains("host.prewarm(target)") && car.contains("host.unprewarm(prewarmed)");
        assert car.contains("vp.setOutlineProvider(savedOutline)") && car.contains("vp.setClipToOutline(savedClip)")
                : "page outline restored";
        assert car.contains("overlayHost.getOverlay().remove(peek)") : "neighbour preview removed";
        String cm = Velo113FeaturesTest.body(act, act.indexOf("public void commit(int index)"));
        assert cm.contains("carouselCommitting = true;") && cm.contains("finally {\n                        carouselCommitting = false;");
        String allowed = Velo113FeaturesTest.body(act, act.indexOf("public boolean swipeAllowed()"));
        assert allowed.contains("!tabStrip.isOpen()") && allowed.contains("!plusMenu.isShowing()");
        String end = Velo113FeaturesTest.body(act, act.indexOf("private void endBarGestures()"));
        assert end.contains("tabCarousel.abort()") && end.contains("tabStrip.dismissNow()") && end.contains("plusMenu.dismiss()");
        String pause = Velo113FeaturesTest.body(act, act.indexOf("protected void onPause()"));
        assert pause.contains("endBarGestures();");
        assert !act.contains("thumbnail.recycle()") && !car.contains(".recycle()") && !src("TabStrip.java").replace("velocity.recycle()", "").contains(".recycle()")
                : "previews are never recycled (1.1.2 crash fix)";
    }

    static void capsuleWiring() throws Exception {
        String act = src("VeloBrowserActivity.java");
        String merged = Velo113FeaturesTest.body(act, act.indexOf("private void addMergedBarItems(LinearLayout bar)"));
        // 1.3.0: Back | capsule | tab box | menu (one tab button, mirrored for the left hand)
        assert merged.contains("items.add(capsuleFrame)") && merged.contains("items.add(tabCounterBtn)")
                && merged.contains("items.add(menuBtn)") && merged.contains("placeTabCounter(false)");
        assert !merged.contains("homeBtn") : "Home left the bar";
        assert merged.contains("if (VeloConfig.isShowBackButton(this)) {") : "Back only when chosen";
        String place = Velo113FeaturesTest.body(act, act.indexOf("private void applyToolbarPlacement()"));
        assert place.contains("(VeloConfig.isShowBackButton(this) ? 8 : 0)") : "the setting re-lays the bar";
        assert place.contains("placeTabCounter(!yt);") && place.contains("placeProgressBar(!yt);");
        assert place.contains("if (!progressInCapsule) {") : "no 2 dp strip while the ring shows progress";
        String prog = Velo113FeaturesTest.body(act, act.indexOf("private void applyProgressDrawable()"));
        assert prog.contains("ring.setId(1, android.R.id.progress)") : "ProgressBar drives the ring through setLevel";
        assert act.contains("laser.setId(1, android.R.id.progress)") : "the laser strip stays for YouTube app mode";
        assert act.contains("public void onReceivedIcon(WebView view, Bitmap icon)") && act.contains("if (side > 64) {");
        assert act.contains("return showTabHistory();") && act.contains("goBackOrForward(steps)");
        String plus = Velo113FeaturesTest.body(act, act.indexOf("private void showPlusMenu(View anchor)"));
        assert plus.contains("clipboardMayHoldLink()") : "the menu decides from the clip description";
        int read = plus.indexOf("copiedLink()");
        assert read > plus.indexOf("public void run()") : "clipboard text is read only when the item is picked";
        assert act.contains("public void onBarsHidden(boolean hidden) {\n                    setReadingIslandShown(hidden);");
        String hider = src("BarsAutoHider.java");
        assert hider.contains("host.onBarsHidden(true);") && hider.contains("host.onBarsHidden(false);");
        String cfg = src("VeloConfig.java");
        assert cfg.contains("getBoolean(KEY_SHOW_BACK, false)") : "Back hidden by default";
        String set = src("VeloSettingsActivity.java");
        assert set.contains("\"Hiện nút Quay lại trên thanh địa chỉ\"") && set.contains("VeloConfig.setShowBackButton(");
        String back = Velo113FeaturesTest.body(act, act.indexOf("public void onBackPressed()"));
        assert back.contains("plusMenu.dismiss()") && back.contains("tabStrip.close(-1)") : "Back closes the new layers";
        assert back.contains("cur.webView.goBack()") : "system Back still goes back in the page";
    }

    static void noAllocationPerFrame() throws Exception {
        Velo113FeaturesTest.assertNoNewIn("CapsuleBar.java", "public void draw(Canvas canvas)");
        Velo113FeaturesTest.assertNoNewIn("CapsuleBar.java", "protected void onDraw(Canvas canvas)");
        Velo113FeaturesTest.assertNoNewIn("CapsuleBar.java", "protected boolean onLevelChange(");
        Velo113FeaturesTest.assertNoNewIn("CapsuleBar.java", "private void rebuild()");
        Velo113FeaturesTest.assertNoNewIn("TabCarousel.java", "public void draw(Canvas canvas)");
        Velo113FeaturesTest.assertNoNewIn("TabCarousel.java", "private void apply()");
        Velo113FeaturesTest.assertNoNewIn("TabCarousel.java", "private void step()");
        Velo113FeaturesTest.assertNoNewIn("TabCarousel.java", "void setFrame(");
        Velo113FeaturesTest.assertNoNewIn("TabStrip.java", "protected void onDraw(Canvas canvas)");
        Velo113FeaturesTest.assertNoNewIn("TabStrip.java", "private void frame()");
        String act = src("VeloBrowserActivity.java");
        String prog = Velo113FeaturesTest.body(act, act.indexOf("private void onCarouselProgress(int target, float fraction)"));
        assert !prog.contains("new ") : "capsule follow-up allocates nothing per frame";
        String island = src("CapsuleBar.java");
        String draw = Velo113FeaturesTest.body(island, island.indexOf("static final class Island"));
        String onDraw = Velo113FeaturesTest.body(draw, draw.indexOf("protected void onDraw(Canvas canvas)"));
        assert !onDraw.contains("+ \"") && !onDraw.contains("\" +") : "no string building while drawing";
    }

    static void framesOnlyWhileMoving() throws Exception {
        String car = src("TabCarousel.java");
        assert !car.contains("ValueAnimator") && !car.contains("postDelayed(") && !car.contains("Handler")
                : "frames only from postOnAnimation while the spring runs";
        String step = Velo113FeaturesTest.body(car, car.indexOf("private void step()"));
        assert step.contains("finishNow();\n            return;") && step.contains("vp.postOnAnimation(frame)");
        assert step.contains("isAttachedToWindow()") : "stops when the page leaves the window";
        String strip = src("TabStrip.java");
        assert !strip.contains("ValueAnimator") && !strip.contains("postDelayed(");
        String fr = Velo113FeaturesTest.body(strip, strip.indexOf("private void frame()"));
        assert fr.contains("if (again && isAttachedToWindow()) {") : "the strip stops asking for frames when still";
        assert Velo113FeaturesTest.body(strip, strip.indexOf("protected void onDetachedFromWindow()")).contains("removeCallbacks(tick)");
        String ring = Velo113FeaturesTest.body(src("CapsuleBar.java"), src("CapsuleBar.java").indexOf("static final class Ring"));
        assert !ring.contains("invalidateSelf();\n        }\n\n        @Override\n        public void draw") : "the ring only redraws on a level change";
        assert !ring.contains("postOnAnimation") && !ring.contains("ValueAnimator");
    }

    static String src(String name) throws Exception {
        return new String(Files.readAllBytes(new File("app/src/com/velo/browser/" + name).toPath()),
                StandardCharsets.UTF_8);
    }
}
