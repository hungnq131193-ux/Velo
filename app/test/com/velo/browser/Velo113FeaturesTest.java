package com.velo.browser;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** 1.1.3 "Action Light": light math, idle-zero-cost contracts and where the light is wired in. */
public class Velo113FeaturesTest {

    public static void main(String[] args) throws Exception {
        envelopes();
        orbitAndPulse();
        gravityAndSwipe();
        shimmerLaserShock();
        photonGateAndTone();
        noAllocationPerFrame();
        stopsWhenDetachedOrIdle();
        wiring();
        zapperPlasma();
        firstPageAfterUpdate();
        System.out.println("Velo113FeaturesTest OK");
    }

    static boolean near(float a, float b) {
        return Math.abs(a - b) < 0.001f;
    }

    static void envelopes() {
        long at = VeloMotionSpec.PHOTON_ATTACK_MS;
        long de = VeloMotionSpec.PHOTON_DECAY_MS;
        assert at >= 80 && at <= 120 : "attack 80-120 ms";
        assert de >= 280 && de <= 400 : "decay 280-400 ms";
        assert near(VeloMotionSpec.attackDecay(0, at, de), 0f);
        assert near(VeloMotionSpec.attackDecay(at, at, de), 1f);
        assert near(VeloMotionSpec.attackDecay(at / 2, at, de), 0.5f);
        assert near(VeloMotionSpec.attackDecay(at + de, at, de), 0f);
        assert VeloMotionSpec.attackDecay(-1, at, de) == 0f;
        assert VeloMotionSpec.attackDecay(at + de + 1, at, de) == 0f;
        float prev = 2f;
        for (long t = at; t <= at + de; t += 10) {
            float v = VeloMotionSpec.attackDecay(t, at, de);
            assert v <= prev + 1e-6f : "decay never rises again at " + t;
            prev = v;
        }
        assert VeloMotionSpec.attackDecay(5, 0, 100) <= 1f;
        assert VeloMotionSpec.attackDecay(5, 10, 0) >= 0f;
    }

    static void orbitAndPulse() {
        long d = VeloMotionSpec.ORBIT_SWEEP_MS;
        assert d == 420;
        assert near(VeloMotionSpec.orbitAngle(0, d), -90f) : "a lap starts at the top centre";
        assert near(VeloMotionSpec.orbitAngle(d, d), 270f) : "and makes one full turn";
        assert near(VeloMotionSpec.orbitAngle(d * 3, d), 270f) : "clamped after the lap";
        assert VeloMotionSpec.orbitAngle(d / 2, d) > 90f : "fast start (ease-out)";
        assert near(VeloMotionSpec.orbitAngle(10, 0), 270f);
        long idle = VeloMotionSpec.PULSE_IDLE_MS;
        assert idle == 600;
        assert VeloMotionSpec.pulseLevel(0, idle, 300) == 1f;
        assert VeloMotionSpec.pulseLevel(idle, idle, 300) == 1f;
        assert near(VeloMotionSpec.pulseLevel(idle + 150, idle, 300), 0.5f);
        assert VeloMotionSpec.pulseLevel(idle + 300, idle, 300) == 0f : "dark again after the decay";
        assert VeloMotionSpec.pulseLevel(-5, idle, 300) == 0f;
    }

    static void gravityAndSwipe() {
        // leans toward the finger, never past RAY_BEND_MAX of the distance, capped in px
        float o = VeloMotionSpec.rayBendOffset(100f, 300f, 1f, 1000f);
        assert near(o, 200f * VeloMotionSpec.RAY_BEND_MAX) : o;
        assert VeloMotionSpec.rayBendOffset(100f, 0f, 1f, 1000f) < 0f : "left of the focal -> negative";
        assert near(VeloMotionSpec.rayBendOffset(100f, 300f, 0f, 1000f), 0f) : "no touch, no bend";
        assert near(VeloMotionSpec.rayBendOffset(0f, 5000f, 1f, 56f), 56f) : "capped";
        assert near(VeloMotionSpec.rayBendOffset(0f, -5000f, 1f, 56f), -56f);
        assert near(VeloMotionSpec.rayBendOffset(0f, 100f, 3f, 0f), 100f * VeloMotionSpec.RAY_BEND_MAX) : "strength clamped";
        // swipe glow: 0 at rest, 1 at the switch threshold, same both ways, eased
        assert VeloMotionSpec.swipeGlowIntensity(0f, 84f) == 0f;
        assert near(VeloMotionSpec.swipeGlowIntensity(84f, 84f), 1f);
        assert near(VeloMotionSpec.swipeGlowIntensity(-84f, 84f), 1f);
        assert near(VeloMotionSpec.swipeGlowIntensity(500f, 84f), 1f);
        assert VeloMotionSpec.swipeGlowIntensity(42f, 84f) > 0.5f : "ease-out: half way is already bright";
        assert VeloMotionSpec.swipeGlowIntensity(10f, 0f) == 0f;
        float prev = -1f;
        for (int dx = 0; dx <= 84; dx += 4) {
            float v = VeloMotionSpec.swipeGlowIntensity(dx, 84f);
            assert v >= prev;
            prev = v;
        }
        // dragging left goes to the next tab, which comes from the right edge
        assert VeloMotionSpec.swipeGlowSide(-30f) == 1;
        assert VeloMotionSpec.swipeGlowSide(30f) == -1;
        assert ToolbarSwipeController.swipeTargetIndex(0, 3, -30f) == 1;
    }

    static void shimmerLaserShock() {
        long s = VeloMotionSpec.SHIMMER_MS;
        assert s == 650;
        assert near(VeloMotionSpec.shimmerProgress(0, s), 0f);
        assert near(VeloMotionSpec.shimmerProgress(s / 2, s), 0.5f);
        assert near(VeloMotionSpec.shimmerProgress(s, s), 1f);
        assert VeloMotionSpec.shimmerProgress(s + 1, s) < 0f : "one pass, then it stops";
        assert VeloMotionSpec.shimmerProgress(-1, s) < 0f;
        assert near(VeloMotionSpec.SHIMMER_ANGLE_DEG, 25f);

        assert near(VeloMotionSpec.laserHead(0, 400f), 0f);
        assert near(VeloMotionSpec.laserHead(5000, 400f), 200f);
        assert near(VeloMotionSpec.laserHead(10000, 400f), 400f);
        assert near(VeloMotionSpec.laserHead(20000, 400f), 400f);
        assert near(VeloMotionSpec.laserHead(-3, 400f), 0f);
        assert near(VeloMotionSpec.laserHead(5000, -1f), 0f);

        long w = VeloMotionSpec.SHOCKWAVE_MS;
        assert near(VeloMotionSpec.shockRadius(0, w, 100f), 0f);
        assert near(VeloMotionSpec.shockRadius(w, w, 100f), 100f);
        assert VeloMotionSpec.shockRadius(w / 2, w, 100f) > 50f : "rings open fast, then slow";
        assert VeloMotionSpec.shockAlpha(0, w) == 1f;
        assert VeloMotionSpec.shockAlpha(w, w) == 0f : "a finished ring stops asking for frames";
        assert VeloMotionSpec.shockAlpha(w / 2, w) > 0f && VeloMotionSpec.shockAlpha(w / 2, w) < 1f;
        assert VeloMotionSpec.TOGGLE_PULSE_MS == 320;
        assert VeloMotionSpec.ZAP_MS == 180;
    }

    static void photonGateAndTone() {
        assert VeloMotionSpec.photonAllowed(VeloMotionSpec.MODE_FULL, true);
        assert !VeloMotionSpec.photonAllowed(VeloMotionSpec.MODE_REDUCED, true) : "reduced motion: no light";
        assert !VeloMotionSpec.photonAllowed(VeloMotionSpec.MODE_OFF, true);
        assert !VeloMotionSpec.photonAllowed(VeloMotionSpec.MODE_FULL, false) : "setting off";

        int accent = 0xFF8AB4F8;
        assert VeloMotionSpec.photonTone(0, accent, true) == accent : "no page colour -> accent";
        assert VeloMotionSpec.photonTone(0xFFFFFFFF, accent, true) == accent : "white page has no hue";
        assert VeloMotionSpec.photonTone(0xFF202124, accent, true) == accent : "grey page has no hue";
        int red = VeloMotionSpec.photonTone(0xFFCC0000, accent, true);
        int r = (red >> 16) & 0xFF;
        int g = (red >> 8) & 0xFF;
        int b = red & 0xFF;
        assert r > g && r > b : "keeps the page hue";
        assert r >= 200 : "bright enough to glow on the dark UI: " + Integer.toHexString(red);
        assert g > 20 : "saturation capped below 0.85 (not a laser-pure red)";
        int deepGreen = VeloMotionSpec.photonTone(0xFF003300, accent, true);
        assert ((deepGreen >> 8) & 0xFF) >= 200 : "dark brand colours are lifted on the dark UI";
        int onLight = VeloMotionSpec.photonTone(0xFFFFEE00, accent, false);
        int maxC = Math.max((onLight >> 16) & 0xFF, Math.max((onLight >> 8) & 0xFF, onLight & 0xFF));
        assert maxC <= 205 : "yellow is deepened to show on a light UI: " + Integer.toHexString(onLight);
        assert (onLight >>> 24) == 0xFF;
    }

    /** Bodies of every {@code draw(Canvas ...)}-like method named in {@code methods}. */
    static String body(String code, int from) {
        int open = code.indexOf('{', from);
        int depth = 0;
        for (int i = open; i < code.length(); i++) {
            char c = code.charAt(i);
            if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return code.substring(open, i + 1);
                }
            }
        }
        throw new AssertionError("unbalanced braces");
    }

    static void assertNoNewIn(String file, String signature) throws Exception {
        String code = src(file);
        int at = 0;
        int found = 0;
        while ((at = code.indexOf(signature, at)) >= 0) {
            String b = body(code, at);
            assert !b.contains("new ") : file + ": allocation in a per-frame method " + signature;
            found++;
            at += signature.length();
        }
        assert found > 0 : file + " has no " + signature;
    }

    static void noAllocationPerFrame() throws Exception {
        assertNoNewIn("VeloActionLight.java", "public void draw(Canvas canvas)");
        assertNoNewIn("VeloWarpBackdrop.java", "public void draw(Canvas canvas)");
        assertNoNewIn("VeloWarpBackdrop.java", "private void drawMeteors(");
        assertNoNewIn("VeloWarpBackdrop.java", "private void buildRays(");
        assertNoNewIn("PullToRefreshLayout.java", "private void drawPhotonCore(");
        assertNoNewIn("VeloWordmark.java", "public void draw(Canvas canvas)");
        assertNoNewIn("VeloActionLight.java", "protected boolean onLevelChange(");
    }

    static void stopsWhenDetachedOrIdle() throws Exception {
        String a = src("VeloActionLight.java");
        // every layer only re-invalidates while something is still fading
        assert a.contains("if (animating) {\n                invalidateSelf();") : "orbit stops when dark";
        assert a.contains("if (any) {\n                invalidateSelf();") : "shockwave stops when rings are done";
        assert !a.contains("postDelayed(") && !a.contains("Handler") : "no timers: frames come only from invalidation";
        assert !a.contains("ValueAnimator") : "no free-running animators";
        String ntp = src("NewTabPageView.java");
        String det = body(ntp, ntp.indexOf("protected void onDetachedFromWindow()"));
        assert det.contains("removeCallbacks(touchTick)") && det.contains("removeCallbacks(shimmerSoon)")
                : "NTP touch light and shimmer stop on detach";
        String tick = body(ntp, ntp.indexOf("private final Runnable touchTick"));
        assert tick.contains("if (fingerDown || s > 0f)") : "touch tick ends when the pull has faded";
        assert tick.contains("!isAttachedToWindow()");
        String breathe = body(ntp, ntp.indexOf("private boolean shouldBreathe()"));
        assert breathe.contains("backdrop.isStealth()") : "incognito aura stays still (no loop)";
        String ptr = src("PullToRefreshLayout.java");
        String core = body(ptr, ptr.indexOf("private void drawPhotonCore("));
        assert core.contains("if (again && isShown())") : "spinner frames only while refreshing or flashing";
    }

    static void wiring() throws Exception {
        String cfg = src("VeloConfig.java");
        assert cfg.contains("\"photon_fx_v113\"") && cfg.contains("isPhotonFx(Context ctx)");
        assert cfg.contains("getBoolean(KEY_PHOTON_FX, true)") : "on by default";
        String set = src("VeloSettingsActivity.java");
        assert set.contains("\"Hiệu ứng ánh sáng động\"") && set.contains("VeloConfig.setPhotonFx(");
        String light = src("VeloActionLight.java");
        assert light.contains("VeloMotionSpec.photonAllowed(VeloMotion.mode(ctx), VeloConfig.isPhotonFx(ctx))");

        String omni = src("OmniboxOverlay.java");
        assert omni.contains("pillLight.pulse()") && omni.contains("pillLight.surge()") : "omnibox orbit on open/typing/submit";
        String act = Velo113FeaturesTest.browserSrc();
        assert act.contains("new VeloActionLight.LaserProgress(") : "laser progress bar";
        assert act.contains("laser.setId(1, android.R.id.progress)") : "ProgressBar drives the laser through setLevel";
        assert act.contains("omniboxOverlay.setLightTint(");
        assert act.contains("public int lightColor(int index)");
        String gleam = body(act, act.indexOf("void playGleam()"));
        assert gleam.contains("photonTone(gleamTab.pageTint") : "gleam takes the page colour";
        String swipe = src("ToolbarSwipeController.java");
        assert swipe.contains("g.burst(") && swipe.contains("releaseGlow()") && swipe.contains("swipeGlowIntensity(dx, dp(84))");
        String ptr = src("PullToRefreshLayout.java");
        assert ptr.contains("fireShockwave(finalOffset)") && ptr.contains("armedAt = SystemClock.uptimeMillis()");
        String ntp = src("NewTabPageView.java");
        assert ntp.contains("spawnTargetedMeteor(") && ntp.contains("VeloWordmark.shimmer(wordmarkDrawable)");
        assert ntp.contains("new VeloWarpBackdrop(getResources().getDisplayMetrics().density, true, true)") : "stealth aura";
        String bd = src("VeloWarpBackdrop.java");
        assert bd.contains("this.bgColor = stealth ? VeloTheme.INCOGNITO_BG") : "incognito keeps its UI-contract colour";
        String tabs = src("TabSwitcherView.java");
        assert !tabs.contains("removeAllViews()") && !tabs.contains("thumbnail.recycle()") && !tabs.contains("Bmp.recycle()") : "card reuse contract";
        assert tabs.contains("light.flash()") && tabs.contains("h.light.surge()");
        assert src("VeloSheet.java").contains("VeloActionLight.rim(ctx, 24f, true)");
        String menu = src("SiteCardMenu.java");
        assert menu.contains("shields.confirm(st.shieldsOn)") && menu.contains("darkT.confirm(false)");
        assert !menu.contains("VeloConfig.set") && !menu.contains("ShieldsEngine.set") : "menu changes go through the host";
        String fs = src("FullscreenVideoLayer.java");
        assert fs.contains("edgeColumn(-1, b, BRIGHTNESS_LIGHT)") && fs.contains("edgeColumn(1, v / (float) maxVolume, VOLUME_LIGHT)");
        assert fs.contains("seekRipple(deltaSec >= 0 ? 1 : -1)");
        // the light layers are views' overlays/foregrounds: no new views in the layout
        assert light.contains("host.getOverlay().add(layer)");
    }

    static void zapperPlasma() throws Exception {
        String js = VeloZapper.PICKER_JS;
        assert !js.contains(".innerHTML");
        assert js.contains("var FX=window.__veloZapFx!==0;");
        assert js.contains("function plasma(r)") && js.contains("setTimeout(gone,180)") : "shrink + flash, then hide";
        assert js.contains("}else{gone();}") : "without light the element hides at once";
        assert js.contains("corner(1,1);corner(1,0);corner(0,1);corner(0,0);");
        assert js.contains("return s||'-';") : "selector still returned synchronously";
        assert src("VeloZapper.java").contains("window.__veloZapFx=0;");
    }

    /** After an update the first pages (YouTube) must not hang waiting for the ad-block rules. */
    static void firstPageAfterUpdate() throws Exception {
        assert ShieldsEngine.REQUEST_WAIT_FOR_RULES_MS <= 5_000L : "cold-start request wait stays short";
        assert ShieldsEngine.AUTO_SYNC_DELAY_MS >= 30_000L : "post-update list download waits for first pages";
        String e = src("ShieldsEngine.java");
        assert e.contains("MATCHER.readIndex(idxIn, null)") : "an older saved index serves while re-parsing";
        assert e.contains("onStaleServing.run();");
        int sleep = e.indexOf("Thread.sleep(AUTO_SYNC_DELAY_MS)");
        assert sleep > 0 && sleep < e.indexOf("autoSyncOnInstallIfNeeded(appContext);");
    }

    /**
     * 1.3.4: the browser screen is split into one class per topic. Contracts on its code read all of them as
     * one text, without the links between the parts ("ui.", "pip."...), so moving code does not break them.
     */
    static String browserSrc() throws Exception {
        StringBuilder all = new StringBuilder(src("VeloBrowserActivity.java"));
        String[] names = new File("app/src/com/velo/browser").list();
        java.util.Arrays.sort(names);
        StringBuilder links = new StringBuilder("ui");
        java.util.regex.Matcher m = java.util.regex.Pattern.compile(
                "(?m)^    final Browser\\w+ (\\w+) = new Browser\\w+\\(this\\);").matcher(all);
        while (m.find()) {
            links.append('|').append(m.group(1));
        }
        for (String n : names) {
            if (n.startsWith("Browser") && !n.equals("BrowserStorage.java")) {
                all.append('\n').append(src(n));
                links.append('|').append(n.replace(".java", ""));
            }
        }
        return all.toString().replaceAll("\\bui\\.(?=\\w)|\\bVeloBrowserActivity\\.(?=[A-Z]+_)", "")
                .replaceAll("(?m)^( *)private ", "$1").replaceAll("\\b(?:" + links + ")\\.(?=\\w)", "");
    }

    static String src(String name) throws Exception {
        return new String(Files.readAllBytes(new File("app/src/com/velo/browser/" + name).toPath()),
                StandardCharsets.UTF_8);
    }
}
