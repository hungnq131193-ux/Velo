package com.netease.cloudmusic;

/** 1.1.7 "Hiệu ứng sáng tạo" (creative effects) + review fixes. */
public class Velo117FxTest {

    public static void main(String[] args) throws Exception {
        gate();
        deckOfCards();
        particles();
        satellites();
        inkProgress();
        tiltAndClock();
        eclipseAndDye();
        energyRing();
        noAllocationPerFrame();
        wiring();
        readingPositionFix();
        youtubeIdFix();
        noStuckDoubleSpeed();
        System.out.println("Velo117FxTest OK");
    }

    static void gate() {
        assert PlayFxSpec.allowed(VeloMotionSpec.MODE_FULL, true);
        assert !PlayFxSpec.allowed(VeloMotionSpec.MODE_REDUCED, true) : "reduced motion: no playful effects";
        assert !PlayFxSpec.allowed(VeloMotionSpec.MODE_OFF, true);
        assert !PlayFxSpec.allowed(VeloMotionSpec.MODE_FULL, false) : "switch off";
    }

    static void deckOfCards() throws Exception {
        assert PlayFxSpec.dealt(0) && PlayFxSpec.dealt(7) && !PlayFxSpec.dealt(8) : "only the first 8 cards";
        assert !PlayFxSpec.dealt(-1);
        // test2: the fan is held long enough to be seen, then cards leave one by one
        assert PlayFxSpec.FAN_HOLD_MS >= PlayFxSpec.FAN_OPEN_MS : "the fan is fully open before the first deal";
        assert PlayFxSpec.dealDelay(0) == PlayFxSpec.FAN_HOLD_MS;
        assert PlayFxSpec.dealDelay(1) - PlayFxSpec.dealDelay(0) >= 60L : "cards leave visibly one by one";
        assert PlayFxSpec.dealDelay(50) == PlayFxSpec.dealDelay(7) : "cascade capped";
        assert PlayFxSpec.DEAL_MS >= 450L : "each flight slow enough to follow";
        long whole = PlayFxSpec.dealTotal(8);
        assert whole >= 900L && whole <= 1350L : "visible but not tiring: " + whole;
        assert PlayFxSpec.dealTotal(1) == PlayFxSpec.FAN_HOLD_MS + PlayFxSpec.DEAL_MS;
        assert PlayFxSpec.dealTotal(0) == 0L;
        // the fan: symmetric, left to right, capped
        assert PlayFxSpec.fanAngle(0, 1) == 0f : "one card: straight";
        assert PlayFxSpec.fanAngle(0, 2) < 0f && PlayFxSpec.fanAngle(1, 2) > 0f;
        assert PlayFxSpec.fanAngle(0, 5) == -PlayFxSpec.fanAngle(4, 5) && PlayFxSpec.fanAngle(2, 5) == 0f;
        for (int k = 1; k < 8; k++) {
            assert PlayFxSpec.fanAngle(k, 8) > PlayFxSpec.fanAngle(k - 1, 8) : "spread left to right";
        }
        assert Math.abs(PlayFxSpec.fanAngle(0, 8)) <= PlayFxSpec.FAN_MAX_DEG + 1e-3f : "never wider than the cap";
        assert Math.abs(PlayFxSpec.fanAngle(0, 3)) >= 8f : "a small hand is still clearly fanned";
        assert PlayFxSpec.HAND_SCALE < 0.9f;
        assert PlayFxSpec.swipeTilt(0f, 300f) == 0f;
        assert PlayFxSpec.swipeTilt(150f, 300f) > 0f && PlayFxSpec.swipeTilt(-150f, 300f) < 0f;
        assert PlayFxSpec.swipeTilt(10000f, 300f) == PlayFxSpec.SWIPE_TILT_MAX : "capped";
        assert PlayFxSpec.swipeTilt(50f, 0f) == 0f : "unmeasured card";
        String sw = Velo113FeaturesTest.src("TabSwitcherView.java");
        String deal = Velo113FeaturesTest.body(sw, sw.indexOf("public void dealIn()"));
        assert deal.contains("PlayFxSpec.fanAngle(") && deal.contains("removeCallbacks(holder.dealRun)")
                : "fan, and a reopened switcher drops the old deal";
        String touch = Velo113FeaturesTest.body(sw, sw.indexOf("public boolean onTouch("));
        assert touch.contains("cancelDeal()") : "a card grabbed mid-deal settles under the finger";
        String dismiss = Velo113FeaturesTest.body(sw, sw.indexOf("void dismissCard("));
        assert dismiss.contains("removeCallbacks(dealRun)") : "a card closed in the hand is not dealt afterwards";
    }

    static void particles() {
        float[] o = new float[5];
        PlayFxSpec.particleAt(10f, 20f, 0.1f, -0.2f, 0.5f, 0.002f, 0f, 500L, true, o);
        assert o[0] == 10f && o[1] == 20f && o[2] == 0f && o[3] == 1f && o[4] == 1f : "starts in place, opaque";
        PlayFxSpec.particleAt(10f, 20f, 0.1f, -0.2f, 0.5f, 0.002f, 500f, 500L, true, o);
        assert o[4] == 0f : "gone at the end of its life";
        assert Math.abs(o[0] - 60f) < 0.01f : "x = x0 + vx·t";
        assert Math.abs(o[1] - (20f - 100f + 250f)) < 0.01f : "gravity pulls down: " + o[1];
        assert o[3] < 1f : "shards shrink";
        PlayFxSpec.particleAt(0f, 0f, 0f, 0f, 0f, 0f, 250f, 500L, false, o);
        assert o[3] == 1f && o[4] > 0.7f : "confetti keeps size, still visible mid-flight";

        java.util.Random r = new java.util.Random(1);
        float[] s = new float[5];
        // corner shards fly outward from the card centre
        PlayFxSpec.shardLaunch(0, 0, 300f, 400f, 0f, false, 1f, r, s);
        assert s[0] < 150f && s[1] < 200f;
        assert s[2] < 0f && s[3] < 0f : "top-left piece flies up-left";
        PlayFxSpec.shardLaunch(PlayFxSpec.SHARD_COLS - 1, PlayFxSpec.SHARD_ROWS - 1, 300f, 400f, 0f, false, 1f, r, s);
        assert s[2] > 0f : "right piece flies right";
        // a swipe to the right pushes every piece right
        float sum = 0f;
        for (int c = 0; c < PlayFxSpec.SHARD_COLS; c++) {
            PlayFxSpec.shardLaunch(c, 3, 300f, 400f, 1f, false, 1f, r, s);
            sum += s[2];
        }
        assert sum > 0f : "swipe direction carries the pieces";
        // incognito ghost: slow, rising smoke
        for (int i = 0; i < 20; i++) {
            PlayFxSpec.shardLaunch(i % PlayFxSpec.SHARD_COLS, i % PlayFxSpec.SHARD_ROWS, 300f, 400f, 0f, true, 1f, r, s);
            assert s[3] < 0f : "ghost pieces rise";
            assert Math.abs(s[2]) < 0.1f && Math.abs(s[3]) < 0.15f : "and drift slowly";
        }
        for (int i = 0; i < 50; i++) {
            PlayFxSpec.confettiLaunch(1f, r, s);
            assert s[1] < 0f : "confetti shoots up";
        }
        float[] p = new float[2];
        PlayFxSpec.rotateAround(0f, 0f, 90f, 1f, 0f, p);
        assert Math.abs(p[0]) < 1e-4f && Math.abs(p[1] - 1f) < 1e-4f : "rotation matches the card's (clockwise, y down)";
        PlayFxSpec.rotateAround(5f, 5f, 0f, 7f, 9f, p);
        assert p[0] == 7f && p[1] == 9f;
        assert PlayFxSpec.SHARD_COLS * PlayFxSpec.SHARD_ROWS <= 48 : "few pieces: cheap to draw";
        assert PlayFxSpec.SHATTER_MS <= 600L && PlayFxSpec.GHOST_MS <= 800L && PlayFxSpec.CONFETTI_MS <= 1600L;
    }

    static void satellites() {
        assert PlayFxSpec.satellites(0) == 0 : "nothing blocked: no satellites";
        assert PlayFxSpec.satellites(-3) == 0;
        assert PlayFxSpec.satellites(5) == 5;
        assert PlayFxSpec.satellites(500) == PlayFxSpec.SAT_MAX;
        float a0 = PlayFxSpec.satAngle(0, 4, 0L);
        float a1 = PlayFxSpec.satAngle(1, 4, 0L);
        assert Math.abs(a1 - a0 - 90f) < 0.01f : "evenly spaced";
        assert PlayFxSpec.satAngle(0, 4, 1000L) != a0 : "they orbit";
        assert PlayFxSpec.satRadius(10f, 1f) < PlayFxSpec.satRadius(10f, 0f) : "orbit tightens as the pull charges";
        assert PlayFxSpec.absorb(0L) == 0f && PlayFxSpec.absorb(PlayFxSpec.ABSORB_MS) == 1f;
        assert PlayFxSpec.absorb(PlayFxSpec.ABSORB_MS / 2) < 0.5f : "ease-in: slow start, swallowed fast";
    }

    static void inkProgress() {
        assert PlayFxSpec.shieldHeat(0) == 0f;
        assert PlayFxSpec.shieldHeat(20) == 0.5f;
        assert PlayFxSpec.shieldHeat(400) == 1f;
        int base = 0xFF3B82F6;
        assert PlayFxSpec.inkColor(base, 0f) == base : "no ads blocked: page colour unchanged";
        int hot = PlayFxSpec.inkColor(base, 1f);
        assert hot != base && hot != PlayFxSpec.INK_HOT : "drifts toward violet, never fully";
        assert (hot >>> 24) == 0xFF;
        assert PlayFxSpec.dropBehind(1, 2f) > PlayFxSpec.dropBehind(0, 2f) : "second drop further back";
    }

    static void tiltAndClock() {
        assert PlayFxSpec.tiltOffset(5f, 5f, 20f) == 0f : "held as usual: no offset";
        assert PlayFxSpec.tiltOffset(5f + PlayFxSpec.TILT_FULL_G * 3, 5f, 20f) == 20f : "capped";
        assert PlayFxSpec.tiltOffset(3f, 5f, 20f) < 0f;
        assert PlayFxSpec.lowPass(0f, 10f, 0.25f) == 2.5f;
        assert PlayFxSpec.lowPass(0f, 10f, 5f) == 10f : "k clamped";
        float[] h = PlayFxSpec.handAngles(15, 30);
        assert h[0] == 105f && h[1] == 180f : "3:30 → hour 105°, minute 180°";
        h = PlayFxSpec.handAngles(0, 0);
        assert h[0] == 0f && h[1] == 0f;
        h = PlayFxSpec.handAngles(23, 59);
        assert h[0] == 11 * 30f + 29.5f && h[1] == 354f;
        assert PlayFxSpec.msToNextMinute(60_000L) == 60_000L;
        assert PlayFxSpec.msToNextMinute(61_500L) == 58_500L;
    }

    static void eclipseAndDye() {
        float maxR = PlayFxSpec.maxRadius(1080f, 2400f, 540f, 1000f);
        assert maxR > 1400f : "reaches the farthest corner";
        assert PlayFxSpec.eclipseCloseHole(0L, 100f) == 100f : "starts fully open";
        assert PlayFxSpec.eclipseCloseHole(PlayFxSpec.ECLIPSE_CLOSE_MS, 100f) == 0f : "ends in full night";
        assert PlayFxSpec.eclipseOpenHole(0L, 100f) == 0f;
        assert PlayFxSpec.eclipseOpenHole(PlayFxSpec.ECLIPSE_OPEN_MS, 100f) == 100f;
        assert PlayFxSpec.eclipseOpenHole(PlayFxSpec.ECLIPSE_OPEN_MS / 2, 100f) > 50f : "ease-out";
        assert PlayFxSpec.ECLIPSE_CLOSE_MS <= 350L : "never delays incognito much";
        assert PlayFxSpec.dyeRadius(0L, 100f) == 0f;
        assert PlayFxSpec.dyeRadius(PlayFxSpec.DYE_MS, 100f) >= 100f : "covers the whole screen at the end";
        for (int i = 0; i < 64; i++) {
            float w = PlayFxSpec.dyeWobble(i * 0.1, i * 37L);
            assert w > 0.92f && w < 1.08f : "gentle watercolour edge";
        }
    }

    static void energyRing() {
        assert PlayFxSpec.ringSweep(0) == 0f && PlayFxSpec.ringSweep(50) == 180f && PlayFxSpec.ringSweep(150) == 360f;
        assert PlayFxSpec.ringSweep(-5) == 0f;
        assert PlayFxSpec.ringChanged(-1, 0) : "first icon";
        assert !PlayFxSpec.ringChanged(40, 41) : "1 % steps reuse the icon";
        assert PlayFxSpec.ringChanged(40, 42);
        assert PlayFxSpec.ringChanged(99, 100) : "the end always shows";
        assert !PlayFxSpec.ringChanged(42, 42);
    }

    static void noAllocationPerFrame() throws Exception {
        Velo113FeaturesTest.assertNoNewIn("VeloPlayFx.java", "public void draw(Canvas canvas)");
        Velo113FeaturesTest.assertNoNewIn("VeloPlayFx.java", "protected void onDraw(Canvas canvas)");
        Velo113FeaturesTest.assertNoNewIn("PullToRefreshLayout.java", "private void drawSatellites(");
        Velo113FeaturesTest.assertNoNewIn("CapsuleBar.java", "public void draw(Canvas canvas)");
        Velo113FeaturesTest.assertNoNewIn("VeloWarpBackdrop.java", "private void drawStars(");
        String fx = Velo113FeaturesTest.src("VeloPlayFx.java");
        assert !fx.contains("new Thread") && !fx.contains("Timer(") : "no threads or timers";
        assert fx.contains("SENSOR_DELAY_UI") : "tilt sensor at UI rate, not game rate";
        assert fx.contains("unregisterListener") : "sensor released";
        String ntp = Velo113FeaturesTest.src("NewTabPageView.java");
        String detach = Velo113FeaturesTest.body(ntp, ntp.indexOf("protected void onDetachedFromWindow()"));
        assert detach.contains("tilt.stop()") : "no sensor after the page goes away";
        String tick = Velo113FeaturesTest.body(ntp, ntp.indexOf("private final Runnable breathTick"));
        assert tick.contains("tilt.stop()") : "covered page: sensor off";
    }

    static void wiring() throws Exception {
        String act = Velo113FeaturesTest.src("VeloBrowserActivity.java");
        assert act.contains("tabSwitcherOverlay.dealIn()");
        assert act.contains("openIncognitoWithEclipse()");
        assert act.contains("VeloPlayFx.consumeEclipse(this)");
        String stop = Velo113FeaturesTest.body(act, act.indexOf("protected void onStop()"));
        assert stop.contains("VeloPlayFx.clearEclipse(rootStack)") : "the night never stays on the normal screen";
        String pause = Velo113FeaturesTest.body(act, act.indexOf("protected void onPause()"));
        assert pause.contains("VeloPlayFx.clearCelebrator(") : "no confetti for a screen in the background";
        assert act.contains("setShieldCounter(");
        assert act.contains("setMorphSource(");
        assert act.contains("pillRing.setHeat(");
        String sw = Velo113FeaturesTest.src("TabSwitcherView.java");
        String dismiss = Velo113FeaturesTest.body(sw, sw.indexOf("void dismissCard("));
        assert dismiss.contains("shatter(") : "close = shatter when effects are on";
        assert dismiss.contains("setStartDelay(0)") : "a dealt card must not inherit the deal delay";
        assert sw.contains(".setStartDelay(0)");
        String sh = Velo113FeaturesTest.body(sw, sw.indexOf("private boolean shatter("));
        assert sh.contains("return false") : "falls back to the slide when the card cannot be drawn";
        String fx = Velo113FeaturesTest.src("VeloPlayFx.java");
        String snap = Velo113FeaturesTest.body(fx, fx.indexOf("static Bitmap snapshot("));
        assert snap.contains("catch (RuntimeException | OutOfMemoryError") : "hardware bitmaps never crash the close";
        String motion = Velo113FeaturesTest.src("VeloMotion.java");
        assert motion.contains("new VeloPlayFx.Dye(");
        String set = Velo113FeaturesTest.src("VeloSettingsActivity.java");
        assert set.contains("\"Hiệu ứng sáng tạo\"") && set.contains("VeloConfig.setPlayFx(");
        assert set.contains("recreateWithFade(a, themePicker[0])");
        String notifier = Velo113FeaturesTest.src("VeloDownloadNotifier.java");
        assert notifier.contains("VeloPlayFx.downloadFinished(") && notifier.contains("setLargeIcon(");
        String manifest = new String(java.nio.file.Files.readAllBytes(
                java.nio.file.Paths.get("app/AndroidManifest.xml")), "UTF-8");
        int inc = manifest.indexOf("VeloIncognitoActivity\"");
        assert manifest.indexOf("@style/VeloIncognitoTheme", inc) - inc < 120 : "incognito cold start is dark";
        String ntp = Velo113FeaturesTest.src("NewTabPageView.java");
        assert ntp.contains("VeloPlayFx.on(ctx) + \"|\"") : "switching effects rebuilds the new tab page";
    }

    static void readingPositionFix() throws Exception {
        String act = Velo113FeaturesTest.src("VeloBrowserActivity.java");
        String remember = Velo113FeaturesTest.body(act, act.indexOf("private void rememberReadingPosition("));
        assert remember.contains("t.readUrl") : "saved under the page actually read";
        int ps = act.indexOf("public void onPageStarted(WebView view, String url, Bitmap favicon)");
        String started = Velo113FeaturesTest.body(act, ps);
        assert started.contains("!url.equals(tab.readUrl)") && started.contains("tab.readUrl = url");
        String close = Velo113FeaturesTest.body(act, act.indexOf("private void closeTabAt("));
        assert close.indexOf("rememberReadingPosition(removed)") < close.indexOf("destroyTabWebView(removed)")
                && close.contains("rememberReadingPosition(removed)") : "closed tab keeps its place";
    }

    static void youtubeIdFix() {
        assert "abcdefghijk".equals(ContinueWatching.youtubeId("https://m.youtube.com/watch?lv=1&v=abcdefghijk"))
                : "the v parameter after another one ending in v";
        assert "abcdefghijk".equals(ContinueWatching.youtubeId("https://www.youtube.com/watch?v=abcdefghijk&t=30s"));
        assert "abcdefghijk".equals(ContinueWatching.youtubeId("https://youtu.be/abcdefghijk?si=x"));
        assert ContinueWatching.youtubeId("https://m.youtube.com/shorts/abcdefghijk") == null;
    }

    /** test3: YouTube Shorts swiped to the next video played at 2x (hold-to-speed-up never released). */
    static void noStuckDoubleSpeed() throws Exception {
        String js = VeloVideoScriptBuilder.buildContentScript("tok", true, true, "");
        assert js.contains("var o={passive:true,capture:true}") && js.contains("w.addEventListener('touchmove',lpMove,o)")
                && js.contains("w.addEventListener('touchend',lpUp,o)")
                : "the hold is watched on the whole window, passively (never blocks scrolling)";
        assert js.contains("lpW.removeEventListener('touchmove',lpMove,o)") && js.contains("lpWatch(null)")
                : "and only while a finger rests on a playing video";
        assert js.contains("if(lpAllowed()){lpWatch(w);lpT=setTimeout(") : "watch starts with the hold timer";
        assert js.contains("if(dx*dx+dy*dy>144){clearTimeout(lpT);lpT=null;lpWatch(null);}") : "a moving finger never starts 2x";
        assert js.contains("if(Math.abs(dy)>40&&Math.abs(dy)>Math.abs(dx))endHold();") : "swiping to the next video ends it";
        assert js.contains("/\\/shorts\\//")
                : "no hold-to-2x on Shorts";
        assert js.contains("if(lpDown&&skCand") : "only while the finger is still down";
        assert js.contains("addEventListener('loadstart',function(e){if(lpOn&&e.target===lpVid)endHold();},true)")
                : "a reused player gets its speed back before the next clip";
        assert js.contains("if(document.hidden&&lpOn)endHold()");
        assert js.contains("window.__veloFx.ru=location.href");
        String fx = VeloMediaFx.installCore();
        assert fx.contains("fx.ru=W.location.href") && fx.contains("if(fx.r&&fx.ru!==W.location.href){fx.r=0;}")
                : "a chosen speed does not follow you to the next video";
        // both scripts must still parse
        java.io.File dir = java.nio.file.Files.createTempDirectory("velojs").toFile();
        java.io.File a = new java.io.File(dir, "content.js");
        java.io.File b = new java.io.File(dir, "fx.js");
        java.nio.file.Files.write(a.toPath(), js.getBytes("UTF-8"));
        java.nio.file.Files.write(b.toPath(), fx.getBytes("UTF-8"));
        for (java.io.File f : new java.io.File[]{a, b}) {
            Process pr;
            try {
                pr = new ProcessBuilder("node", "-e",
                        "new Function(require('fs').readFileSync(process.argv[1],'utf8'))", f.getPath())
                        .redirectErrorStream(true).start();
            } catch (java.io.IOException noNode) {
                System.out.println("Velo117FxTest: node not installed, JS parse check skipped");
                return;
            }
            String out = new String(readAll(pr.getInputStream()), "UTF-8");
            assert pr.waitFor() == 0 : f.getName() + " does not parse: " + out;
            f.delete();
        }
        dir.delete();
    }

    private static byte[] readAll(java.io.InputStream in) throws java.io.IOException {
        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) > 0) {
            o.write(buf, 0, n);
        }
        return o.toByteArray();
    }
}
