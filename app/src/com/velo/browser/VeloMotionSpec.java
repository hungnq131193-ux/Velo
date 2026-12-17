package com.velo.browser;

/** Motion durations as pure Java (no Android classes) so they are unit-tested; see {@link VeloMotion}. */
public final class VeloMotionSpec {

    public static final int MODE_FULL = 0;
    public static final int MODE_REDUCED = 1;
    public static final int MODE_OFF = 2;
    public static final long PRESS_MS = 90;
    public static final long SMALL_MS = 160;
    public static final long LARGE_MS = 220;
    public static final long SCREEN_MS = 250;
    public static final float HIDE_FACTOR = 0.7f;
    public static final long TAB_CROSSFADE_MS = 120;
    public static final long PROGRESS_MS = 200;
    public static final long PROGRESS_FADE_MS = 250;
    public static final long THEME_FADE_MS = 200;
    public static final long STAGGER_MS = 15;
    public static final int STAGGER_MAX = 6;
    public static final float PRESS_SCALE = 0.96f;
    /** Velo Warp (1.0.7): NTP warp-out on search, tab slipstream, gleam sweep, aura breathing. */
    public static final long WARP_MS = 180;
    public static final long SLIPSTREAM_MS = 200;
    public static final long GLEAM_MS = 280;
    public static final long BREATH_MS = 4500;
    public static final float SLIP_OUT_SCALE = 0.94f;
    public static final float SLIP_OUT_ALPHA = 0.7f;
    public static final float SLIP_OUT_SHIFT = 0.15f;
    public static final float SLIP_IN_SCALE_X = 1.04f;
    public static final float SLIP_IN_SHIFT = 0.10f;
    public static final float WARP_SCALE = 1.15f;
    public static final float SHEET_BACK_SCALE = 0.96f;
    /** Emphasised "warp" curve: ~70 % of the distance almost at once, then a long soft brake. */
    public static final float[] WARP_CURVE = {0.05f, 0.9f, 0.1f, 1.0f};
    /** Parallax of the NTP light layers against the scrolled content. */
    public static final float PARALLAX = 0.3f;
    /** "Giảm": fades only, 60 % of the time. */
    public static final float REDUCED_FACTOR = 0.6f;

    /** Action light (1.1.3): every light flares fast on a touch and fades softly after it. */
    public static final long ORBIT_SWEEP_MS = 420;
    public static final long PULSE_IDLE_MS = 600;
    public static final long SHIMMER_MS = 650;
    public static final long SHOCKWAVE_MS = 520;
    public static final long TOGGLE_PULSE_MS = 320;
    public static final long EDGE_FADE_MS = 260;
    public static final long LASER_FLASH_MS = 240;
    public static final long ZAP_MS = 180;
    public static final long PHOTON_ATTACK_MS = 100;
    public static final long PHOTON_DECAY_MS = 340;
    /** Orbit speed while typing: degrees per millisecond (one turn in 0.8 s). */
    public static final float PULSE_DEG_PER_MS = 0.45f;
    /** Largest bend of the NTP light toward a finger, as a fraction of the finger distance. */
    public static final float RAY_BEND_MAX = 0.22f;
    /** Shimmer band angle across the wordmark, degrees from vertical. */
    public static final float SHIMMER_ANGLE_DEG = 25f;

    private VeloMotionSpec() {
    }

    /**
     * Photon attack-decay envelope: 0 at t=0, 1 after {@code attackMs}, back to 0 after
     * {@code attackMs + decayMs} (quadratic ease-out fall). Outside the window it is 0.
     */
    public static float attackDecay(long t, long attackMs, long decayMs) {
        if (t < 0 || t > attackMs + decayMs) {
            return 0f;
        }
        if (t < attackMs) {
            return attackMs <= 0 ? 1f : t / (float) attackMs;
        }
        if (decayMs <= 0) {
            return 0f;
        }
        float d = (t - attackMs) / (float) decayMs;
        return (1f - d) * (1f - d);
    }

    /** Angle in degrees (-90 = top centre) of the orbit head during one surge of {@code durMs}. */
    public static float orbitAngle(long t, long durMs) {
        if (durMs <= 0) {
            return 270f;
        }
        float p = Math.max(0f, Math.min(1f, t / (float) durMs));
        float e = 1f - (1f - p) * (1f - p) * (1f - p);
        return -90f + 360f * e;
    }

    /** Brightness of the orbit while typing: full until {@code idleMs} after the last key, then fades in decay. */
    public static float pulseLevel(long sinceLastKey, long idleMs, long decayMs) {
        if (sinceLastKey < 0) {
            return 0f;
        }
        if (sinceLastKey <= idleMs) {
            return 1f;
        }
        if (decayMs <= 0 || sinceLastKey >= idleMs + decayMs) {
            return 0f;
        }
        return 1f - (sinceLastKey - idleMs) / (float) decayMs;
    }

    /**
     * How far the light leans toward a finger (px along one axis): proportional to the distance, at most
     * {@link #RAY_BEND_MAX} of it, and capped at {@code capPx}; scaled by the touch strength 0..1.
     */
    public static float rayBendOffset(float focal, float touch, float strength, float capPx) {
        float s = Math.max(0f, Math.min(1f, strength));
        float d = (touch - focal) * RAY_BEND_MAX * s;
        if (capPx > 0f) {
            d = Math.max(-capPx, Math.min(capPx, d));
        }
        return d;
    }

    /** Glow of the swipe ribbon for a drag of {@code dx} px: 0 at rest, 1 at {@code thresholdPx}, eased. */
    public static float swipeGlowIntensity(float dx, float thresholdPx) {
        if (thresholdPx <= 0f) {
            return 0f;
        }
        float p = Math.min(1f, Math.abs(dx) / thresholdPx);
        return p * (2f - p);
    }

    /** Which edge lights for a toolbar drag: dragging left (next tab) lights the right edge (+1), else left (-1). */
    public static int swipeGlowSide(float dx) {
        return dx < 0f ? 1 : -1;
    }

    /** Shimmer band centre, as a fraction of (width + 2 band widths), for elapsed {@code t}; -1 when done. */
    public static float shimmerProgress(long t, long durMs) {
        if (t < 0 || durMs <= 0 || t > durMs) {
            return -1f;
        }
        float p = t / (float) durMs;
        return p < 0.5f ? 2f * p * p : 1f - (float) Math.pow(-2f * p + 2f, 2) / 2f;
    }

    /** Laser progress head position in px for a ProgressBar level (0..10000). */
    public static float laserHead(int level, float width) {
        float l = Math.max(0, Math.min(10000, level)) / 10000f;
        return l * Math.max(0f, width);
    }

    /** Shockwave ring radius (eased out) and alpha for elapsed {@code t}; alpha 0 means finished. */
    public static float shockRadius(long t, long durMs, float maxRadius) {
        if (durMs <= 0 || t < 0) {
            return 0f;
        }
        float p = Math.min(1f, t / (float) durMs);
        return maxRadius * (1f - (1f - p) * (1f - p));
    }

    public static float shockAlpha(long t, long durMs) {
        if (durMs <= 0 || t < 0 || t >= durMs) {
            return 0f;
        }
        float p = t / (float) durMs;
        return (1f - p) * (float) Math.sqrt(1f - p);
    }

    /** Light effects run only in full motion mode with the setting on. */
    public static boolean photonAllowed(int mode, boolean settingOn) {
        return settingOn && mode == MODE_FULL;
    }

    /** Direction of the slipstream: +1 = the new tab comes from the right (higher index), -1 = from the left. */
    public static int slipDirection(int fromIndex, int toIndex) {
        return toIndex >= fromIndex ? 1 : -1;
    }

    /**
     * (1.1.6) Active tab index after the tab at {@code closed} is removed ({@code sizeAfter} tabs left):
     * a tab on the left closing keeps the same tab in front; the front tab closing hands over to its
     * right neighbour (or the new last tab).
     */
    public static int activeAfterClose(int active, int closed, int sizeAfter) {
        if (sizeAfter <= 0) {
            return 0;
        }
        int a = closed < active ? active - 1 : active;
        return Math.max(0, Math.min(a, sizeAfter - 1));
    }

    /** (1.1.6) Island rim light: ‰ from the page → 0..1, negative (hidden) when unknown. */
    public static float readFraction(int permille) {
        if (permille < 0) {
            return -1f;
        }
        return Math.min(1000, permille) / 1000f;
    }

    /** Aura breathing phase (0..1..0 over one period) for an elapsed time; smooth cosine, never jumps. */
    public static float breathPhase(long elapsedMs, long periodMs) {
        if (periodMs <= 0) {
            return 0f;
        }
        double t = (elapsedMs % periodMs) / (double) periodMs;
        return (float) (0.5 - 0.5 * Math.cos(t * 2.0 * Math.PI));
    }

    public static long durationFor(int mode, long base, boolean hiding) {
        if (mode == MODE_OFF) {
            return 0L;
        }
        long d = hiding ? Math.round(base * HIDE_FACTOR) : base;
        return mode == MODE_REDUCED ? Math.round(d * REDUCED_FACTOR) : d;
    }

    /**
     * The light colour for a page tint: hue of the page, saturation kept in 0.35..0.85 and brightness high
     * enough to glow (dark UI) or deep enough to show on white (light UI). {@code tint == 0} gives the
     * fallback (theme accent) unchanged.
     */
    public static int photonTone(int tint, int fallback, boolean dark) {
        if (tint == 0) {
            return fallback;
        }
        float r = ((tint >> 16) & 0xFF) / 255f;
        float g = ((tint >> 8) & 0xFF) / 255f;
        float b = (tint & 0xFF) / 255f;
        float max = Math.max(r, Math.max(g, b));
        float min = Math.min(r, Math.min(g, b));
        float d = max - min;
        if (d < 0.06f) {
            return fallback; // grey / white / black pages: no hue to borrow
        }
        float h;
        if (max == r) {
            h = ((g - b) / d) % 6f;
        } else if (max == g) {
            h = (b - r) / d + 2f;
        } else {
            h = (r - g) / d + 4f;
        }
        h *= 60f;
        if (h < 0f) {
            h += 360f;
        }
        float sat = max <= 0f ? 0f : d / max;
        sat = Math.max(0.35f, Math.min(0.85f, sat));
        float val = dark ? Math.max(0.82f, max) : Math.max(0.50f, Math.min(0.80f, max));
        float c = val * sat;
        float x = c * (1f - Math.abs((h / 60f) % 2f - 1f));
        float m = val - c;
        float rr;
        float gg;
        float bb;
        if (h < 60f) {
            rr = c; gg = x; bb = 0f;
        } else if (h < 120f) {
            rr = x; gg = c; bb = 0f;
        } else if (h < 180f) {
            rr = 0f; gg = c; bb = x;
        } else if (h < 240f) {
            rr = 0f; gg = x; bb = c;
        } else if (h < 300f) {
            rr = x; gg = 0f; bb = c;
        } else {
            rr = c; gg = 0f; bb = x;
        }
        return 0xFF000000 | (Math.round((rr + m) * 255f) << 16) | (Math.round((gg + m) * 255f) << 8)
                | Math.round((bb + m) * 255f);
    }

    // ------------------------------------------------------------------ 1.1.4 Capsule Bar + tab carousel

    /** Horizontal drag (px) on a bar before a tab swipe starts. */
    public static final float SWIPE_START_DP = 10f;
    /** A swipe must be this much more horizontal than vertical to start. */
    public static final float SWIPE_AXIS_RATIO = 1.2f;
    /** Vertical drag (px) away from the bar's screen edge that opens the tab strip. */
    public static final float STRIP_START_DP = 12f;
    /** Pages shrink by up to this much while they are carried sideways. */
    public static final float CAROUSEL_SCALE_DROP = 0.06f;
    /** Part of the travel over which the shrink fades in / out at both ends. */
    public static final float CAROUSEL_SCALE_EDGE = 0.12f;
    /** Gap (dp) between two pages in the carousel. */
    public static final float CAROUSEL_GAP_DP = 12f;
    /** Released past this part of the travel, the neighbour tab is taken. */
    public static final float CAROUSEL_COMMIT = 0.33f;
    /** ...or flung at least this fast (dp/s) in the travel direction. */
    public static final float CAROUSEL_FLING_DP_S = 450f;
    /** The neighbour WebView is woken up once the drag passes this part of the travel. */
    public static final float CAROUSEL_PREWARM = 0.25f;
    /** Pull toward a side with no tab: the page gives way at most this part of the width. */
    public static final float CAROUSEL_RUBBER_LIMIT = 0.15f;
    public static final float SPRING_STIFFNESS = 380f;
    public static final float SPRING_DAMPING_RATIO = 0.85f;
    /** Largest integration step (s): a late frame never makes the spring jump. */
    public static final float SPRING_MAX_DT = 1f / 30f;
    /** Most dots shown under the address (more tabs: a window around the current one). */
    public static final int TAB_DOTS_MAX = 7;

    /**
     * Page scale for a carousel offset: 1 at rest and when the neighbour is fully in place, dipping to
     * 1 - {@link #CAROUSEL_SCALE_DROP} in between. {@code progress} = |offset| / travel.
     */
    public static float carouselScale(float progress) {
        float p = Math.max(0f, Math.min(1f, Math.abs(progress)));
        float edge = CAROUSEL_SCALE_EDGE;
        float bump = Math.min(1f, Math.min(p / edge, (1f - p) / edge));
        return 1f - CAROUSEL_SCALE_DROP * Math.max(0f, bump);
    }

    /**
     * Pull toward a side without a tab: the page follows less and less, approaching
     * {@code limitPx} but never reaching it.
     */
    public static float rubberBand(float dx, float limitPx) {
        if (limitPx <= 0f || dx == 0f) {
            return 0f;
        }
        float a = Math.abs(dx);
        float r = limitPx * (1f - 1f / (a * 0.55f / limitPx + 1f));
        return dx < 0f ? -r : r;
    }

    /**
     * Whether a released carousel goes on to the neighbour tab: there must be one, and the page was
     * carried past {@link #CAROUSEL_COMMIT} of the travel or flung toward it (a fling back cancels).
     */
    public static boolean carouselCommits(float offsetPx, float velocityPxS, float travelPx, float flingMinPxS,
                                          boolean hasTarget) {
        if (!hasTarget || travelPx <= 0f || offsetPx == 0f) {
            return false;
        }
        boolean flungBack = Math.abs(velocityPxS) >= flingMinPxS && Math.signum(velocityPxS) != Math.signum(offsetPx);
        if (flungBack) {
            return false;
        }
        boolean flungOn = Math.abs(velocityPxS) >= flingMinPxS && Math.signum(velocityPxS) == Math.signum(offsetPx);
        return flungOn || Math.abs(offsetPx) >= CAROUSEL_COMMIT * travelPx;
    }

    /**
     * One step of a damped spring (mass 1), semi-implicit Euler. {@code state} = {position, velocity},
     * updated in place; {@code dt} in seconds is capped at {@link #SPRING_MAX_DT}.
     */
    public static void springStep(float[] state, float target, float stiffness, float dampingRatio, float dt) {
        float h = Math.max(0f, Math.min(SPRING_MAX_DT, dt));
        if (h == 0f) {
            return;
        }
        // sub-steps keep a stiff spring stable at 30 fps
        int n = (int) Math.ceil(h / (1f / 240f));
        float sh = h / n;
        float c = 2f * dampingRatio * (float) Math.sqrt(stiffness);
        for (int i = 0; i < n; i++) {
            float a = -stiffness * (state[0] - target) - c * state[1];
            state[1] += a * sh;
            state[0] += state[1] * sh;
        }
    }

    /**
     * Ends a carousel spring the moment it reaches its target instead of overshooting: the page never
     * crosses to the other side (no preview there) and the neighbour never slides past its place.
     * {@code startedAbove} = the motion began at a larger offset than the target. Offsets also stay
     * within +/- {@code travel}. Returns true when the state was pinned at the target.
     */
    public static boolean carouselClamp(float[] state, float target, boolean startedAbove, float travel) {
        if (startedAbove ? state[0] <= target : state[0] >= target) {
            state[0] = target;
            state[1] = 0f;
            return true;
        }
        if (state[0] > travel || state[0] < -travel) {
            state[0] = Math.max(-travel, Math.min(travel, state[0]));
            state[1] = 0f;
        }
        return false;
    }

    /** The spring is at rest: within half a pixel of the target and slower than 30 px/s. */
    public static boolean springSettled(float x, float v, float target) {
        return Math.abs(x - target) < 0.5f && Math.abs(v) < 30f;
    }

    /** Tab strip scrubbing: the finger's x across the whole strip width picks a tab (clamped). */
    public static int stripIndexForX(float x, float width, int count) {
        if (count <= 0) {
            return -1;
        }
        if (width <= 0f) {
            return 0;
        }
        int i = (int) Math.floor(Math.max(0f, Math.min(width - 0.001f, x)) / width * count);
        return Math.max(0, Math.min(count - 1, i));
    }

    /** First tab shown by the dots when there are more tabs than {@link #TAB_DOTS_MAX}: keeps the current one centred. */
    public static int tabDotsWindowStart(int count, int active, int maxDots) {
        if (count <= maxDots || maxDots <= 0) {
            return 0;
        }
        int start = active - maxDots / 2;
        return Math.max(0, Math.min(count - maxDots, start));
    }

    /** Which way the tab strip opens from a bar: up from a bottom bar (-1), down from a top bar (+1). */
    public static int stripPullDirection(boolean barAtTop) {
        return barAtTop ? 1 : -1;
    }

    // ---- 1.2.8 swipe a tab card off the strip to close it

    /** A card thrown this far (part of its height) away from the row closes its tab. */
    public static final float STRIP_DISMISS_FRACTION = 0.33f;
    /** ...or flung at least this fast (dp/s) up or down. */
    public static final float STRIP_DISMISS_FLING_DP_S = 650f;
    /** A vertical move this long (dp) on a card turns the touch into a dismiss drag. */
    public static final float STRIP_DRAG_START_DP = 8f;
    /** Thrown card / closing gap / spring-back durations. */
    public static final long STRIP_FLY_MS = 200L;
    public static final long STRIP_COLLAPSE_MS = 220L;

    /**
     * Release of a card dragged {@code dy} px (either sign) at {@code vy} px/s: closes when it travelled
     * {@link #STRIP_DISMISS_FRACTION} of {@code cardH}, or was flung fast in the direction it moved
     * (a fling back toward the row never closes).
     */
    public static boolean stripDismissOnRelease(float dy, float vy, float cardH, float flingPxPerS) {
        if (cardH <= 0f) {
            return false;
        }
        if (Math.abs(dy) >= cardH * STRIP_DISMISS_FRACTION) {
            return vy == 0f || Math.signum(vy) == Math.signum(dy) || Math.abs(vy) < flingPxPerS;
        }
        return Math.abs(dy) > cardH * 0.12f && Math.abs(vy) >= flingPxPerS && Math.signum(vy) == Math.signum(dy);
    }

    /** Opacity of a card dragged {@code dy} px off the row: 1 at rest, 0.35 at one card height. */
    public static float stripDragAlpha(float dy, float cardH) {
        if (cardH <= 0f) {
            return 1f;
        }
        float f = Math.min(1f, Math.abs(dy) / cardH);
        return 1f - 0.65f * f;
    }

    /**
     * While the pull that opened the strip goes on past the row: how far (px, >= 0) the picked card is
     * lifted. {@code fingerY} and {@code rowTop} are in the strip's coordinates; {@code direction} is -1
     * when the row sits above the bar (the finger pushes up), +1 when below it. Lifting starts once the
     * finger passes {@code startFrac} of the card height into the row from the bar side.
     */
    /**
     * 1.2.8: the picked card starts to lift only once the finger has passed the far edge of the row,
     * so sliding sideways across the cards never lifts (and locks) the card under the finger.
     */
    public static final float STRIP_SCRUB_LIFT_START = 1.0f;

    /** Time since the last frame in 60 Hz frames, clamped to 0.25..2 (a stall does not leap). */
    public static float frameSteps(long dtMs) {
        return Math.max(0.25f, Math.min(2f, dtMs / 16.667f));
    }

    /** A per-60Hz-frame approach fraction {@code k} scaled to {@code frames} frames. */
    public static float perFrame(float k, float frames) {
        return 1f - (float) Math.pow(1f - k, frames);
    }

    public static float stripScrubLift(float fingerY, float rowTop, float cardH, int direction, float startFrac) {
        float start = direction < 0 ? rowTop + cardH * (1f - startFrac) : rowTop + cardH * startFrac;
        float d = direction < 0 ? start - fingerY : fingerY - start;
        return Math.max(0f, d);
    }

    /** Index the active tab ends up at after closing tab {@code closed} (mirrors {@link #activeAfterClose}). */
    public static int stripSelectionAfterClose(int selected, int closed, int countAfter) {
        if (countAfter <= 0) {
            return -1;
        }
        int s = selected > closed ? selected - 1 : selected;
        return Math.max(0, Math.min(countAfter - 1, s));
    }

    /**
     * Letter for a site badge: the first letter or digit of the host without "www.", "m." or "mobile.",
     * upper-cased; "?" when there is none.
     */
    public static String badgeLetter(String host) {
        if (host == null) {
            return "?";
        }
        String h = host.toLowerCase(java.util.Locale.ROOT);
        for (String p : new String[]{"www.", "m.", "mobile."}) {
            if (h.startsWith(p) && h.length() > p.length()) {
                h = h.substring(p.length());
            }
        }
        for (int i = 0; i < h.length(); i++) {
            char c = h.charAt(i);
            if (Character.isLetterOrDigit(c)) {
                return String.valueOf(c).toUpperCase(java.util.Locale.ROOT);
            }
        }
        return "?";
    }

    /** Stable colour for a host without a page colour (one of 8 calm hues). */
    public static int badgeColor(String host) {
        int[] hues = {0xFF5B7CFA, 0xFF2AA876, 0xFFE0614F, 0xFF8E63E8, 0xFFE59A2F, 0xFF2E9BC8, 0xFFD2558B, 0xFF5F8F3A};
        if (host == null || host.isEmpty()) {
            return hues[0];
        }
        int h = 0;
        for (int i = 0; i < host.length(); i++) {
            h = h * 31 + host.charAt(i);
        }
        return hues[(h & 0x7fffffff) % hues.length];
    }
}
