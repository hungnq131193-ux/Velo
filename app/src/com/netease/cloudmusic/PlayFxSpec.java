package com.netease.cloudmusic;

/**
 * (1.1.7) Pure maths for the creative effects in {@link VeloPlayFx}: no Android types, JVM-tested
 * (Velo117FxTest). Times are in ms, distances in px unless the name says dp.
 */
final class PlayFxSpec {

    private PlayFxSpec() {
    }

    // ------------------------------------------------------------------ gate

    /** Effects run only with "Hiệu ứng sáng tạo" on and motion at Đầy đủ. */
    static boolean allowed(int motionMode, boolean setting) {
        return setting && motionMode == VeloMotionSpec.MODE_FULL;
    }

    // ------------------------------------------------------------------ 1. deck of cards (tab switcher)

    /** Each card's flight from the hand to its place. */
    static final long DEAL_MS = 520L;
    /** Gap between two cards leaving the hand. */
    static final long DEAL_STAGGER_MS = 70L;
    /** The fanned hand is held this long before the first card is dealt, so the fan is seen. */
    static final long FAN_HOLD_MS = 260L;
    /** The hand opens (cards spread into the fan) during this time. */
    static final long FAN_OPEN_MS = 220L;
    /** Only the first cards on screen are dealt; the rest simply appear (no long cascades). */
    static final int DEAL_MAX = 8;
    /** Angle between two neighbouring cards of the fan, and the widest card angle. */
    static final float FAN_STEP_DEG = 9f;
    static final float FAN_MAX_DEG = 32f;
    /** Cards are a little smaller while held in the hand. */
    static final float HAND_SCALE = 0.78f;
    static final float SWIPE_TILT_MAX = 14f;

    static boolean dealt(int order) {
        return order >= 0 && order < DEAL_MAX;
    }

    /** Start delay of card {@code order}: the hand is held, then cards leave one by one. */
    static long dealDelay(int order) {
        return FAN_HOLD_MS + Math.min(Math.max(0, order), DEAL_MAX - 1) * DEAL_STAGGER_MS;
    }

    /** Whole deal of {@code n} cards (ms). */
    static long dealTotal(int n) {
        return n <= 0 ? 0L : dealDelay(n - 1) + DEAL_MS;
    }

    /**
     * Angle of card {@code order} of {@code n} in the fanned hand: symmetric around 0, first card on the
     * left (negative), {@link #FAN_STEP_DEG} apart, never wider than {@link #FAN_MAX_DEG}.
     */
    static float fanAngle(int order, int n) {
        if (n <= 1) {
            return 0f;
        }
        float step = Math.min(FAN_STEP_DEG, 2f * FAN_MAX_DEG / (n - 1));
        return (order - (n - 1) / 2f) * step;
    }

    /** A card being swiped turns with the finger (pivot below the card), at most 14°. */
    static float swipeTilt(float dx, float width) {
        if (width <= 0f) {
            return 0f;
        }
        return clamp(dx / width * SWIPE_TILT_MAX * 1.4f, -SWIPE_TILT_MAX, SWIPE_TILT_MAX);
    }

    // ------------------------------------------------------------------ 10. shatter / ghost / confetti particles

    static final int SHARD_COLS = 6;
    static final int SHARD_ROWS = 7;
    static final long SHATTER_MS = 560L;
    static final long GHOST_MS = 720L;
    static final long CONFETTI_MS = 1500L;
    static final int CONFETTI_COUNT = 46;
    /** dp per ms². */
    static final float SHARD_GRAVITY_DP = 0.0016f;
    static final float CONFETTI_GRAVITY_DP = 0.0009f;

    /**
     * State of one particle {@code t} ms after launch: {@code out} = x, y, rotation (deg), scale, alpha.
     * Position follows v·t + ½·g·t²; alpha falls as 1 − p² so pieces stay visible, then vanish quickly.
     */
    static void particleAt(float x0, float y0, float vx, float vy, float spin, float gravity, float t, long life,
                           boolean shrink, float[] out) {
        float p = clamp01(t / (float) Math.max(1L, life));
        out[0] = x0 + vx * t;
        out[1] = y0 + vy * t + 0.5f * gravity * t * t;
        out[2] = spin * t;
        out[3] = shrink ? 1f - 0.45f * p : 1f;
        out[4] = 1f - p * p;
    }

    /**
     * Launch of shard (col, row) of a card w×h: {@code out} = centre x, y (card coordinates), vx, vy (px/ms),
     * spin (deg/ms). Pieces fly outward from the card centre, pushed along the swipe ({@code dirX} −1/0/1).
     * {@code ghost}: incognito "vệt ma": pieces drift up slowly instead.
     */
    static void shardLaunch(int col, int row, float w, float h, float dirX, boolean ghost, float density,
                            java.util.Random r, float[] out) {
        float cw = w / SHARD_COLS;
        float ch = h / SHARD_ROWS;
        float cx = (col + 0.5f) * cw;
        float cy = (row + 0.5f) * ch;
        out[0] = cx;
        out[1] = cy;
        float dx = cx - w / 2f;
        float dy = cy - h / 2f;
        float len = (float) Math.sqrt(dx * dx + dy * dy);
        float ux = len > 0.001f ? dx / len : 0f;
        float uy = len > 0.001f ? dy / len : -1f;
        if (ghost) {
            out[2] = ((r.nextFloat() - 0.5f) * 0.06f + ux * 0.02f + dirX * 0.05f) * density;
            out[3] = -(0.04f + r.nextFloat() * 0.07f) * density;
            out[4] = (r.nextFloat() - 0.5f) * 0.24f;
            return;
        }
        float speed = (0.12f + r.nextFloat() * 0.30f) * density;
        out[2] = ux * speed + dirX * 0.28f * density;
        out[3] = uy * speed - 0.14f * density;
        out[4] = (r.nextFloat() - 0.5f) * 1.0f;
    }

    /** Confetti from a point: a fountain up and out, each piece with its own flutter phase. */
    static void confettiLaunch(float density, java.util.Random r, float[] out) {
        double a = Math.toRadians(-90.0 + (r.nextFloat() - 0.5f) * 110.0);
        float speed = (0.35f + r.nextFloat() * 0.45f) * density;
        out[0] = (float) Math.cos(a) * speed;
        out[1] = (float) Math.sin(a) * speed;
        out[2] = (r.nextFloat() - 0.5f) * 0.9f;
        out[3] = r.nextFloat() * 6.2832f;
    }

    /** Sideways flutter of a confetti piece (px) and its paper flip (−1..1, used as x scale). */
    static float flutter(float t, float phase, float ampPx) {
        return (float) Math.sin(t * 0.011f + phase) * ampPx;
    }

    static float flip(float t, float phase) {
        return (float) Math.cos(t * 0.018f + phase);
    }

    /** Rotates ({@code x}, {@code y}) by {@code deg} around ({@code px}, {@code py}) into {@code out}[0..1]. */
    static void rotateAround(float px, float py, float deg, float x, float y, float[] out) {
        double a = Math.toRadians(deg);
        float c = (float) Math.cos(a);
        float s = (float) Math.sin(a);
        float dx = x - px;
        float dy = y - py;
        out[0] = px + dx * c - dy * s;
        out[1] = py + dx * s + dy * c;
    }

    // ------------------------------------------------------------------ 2. omnibox morph

    static final long MORPH_MS = 320L;

    // ------------------------------------------------------------------ 3. shield satellites (pull to refresh)

    static final int SAT_MAX = 12;
    static final long ABSORB_MS = 460L;
    static final long COUNTER_MS = 1400L;

    /** One satellite per ad / tracker blocked on this site, at most 12. */
    static int satellites(int blocked) {
        return Math.max(0, Math.min(SAT_MAX, blocked));
    }

    static float satAngle(int i, int n, long tMs) {
        return (i * 360f / Math.max(1, n) + tMs * 0.15f) % 360f;
    }

    /** Orbit radius: wide while the pull starts, tighter as it charges. */
    static float satRadius(float base, float progress) {
        return base * (2.4f - 1.0f * clamp01(progress));
    }

    /** 0 → 1 over 460 ms after release: the satellites spiral into the core (ease-in). */
    static float absorb(long sinceRefreshMs) {
        float p = clamp01(sinceRefreshMs / (float) ABSORB_MS);
        return p * p;
    }

    // ------------------------------------------------------------------ 4. ink progress

    static final int INK_HOT = 0xFF8B5CF6;

    /** How "hot" the page is with blocked ads: 0 (none) → 1 (40 or more). */
    static float shieldHeat(int blocked) {
        return blocked <= 0 ? 0f : Math.min(1f, blocked / 40f);
    }

    /** Ring colour drifts toward violet as more ads are blocked (at most 60 %). */
    static int inkColor(int base, float heat) {
        return mix(base, INK_HOT, clamp01(heat) * 0.6f);
    }

    /** Distances (px) behind the head of the ink droplets that trail the ring's head. */
    static float dropBehind(int i, float density) {
        return (5f + 5.5f * i) * density;
    }

    // ------------------------------------------------------------------ 8. tilt parallax

    static final float TILT_MAX_DP = 9f;
    /** Gravity change (m/s²) that moves the layers the whole way (~ 24° of tilt). */
    static final float TILT_FULL_G = 4f;

    static float lowPass(float prev, float target, float k) {
        return prev + (target - prev) * clamp01(k);
    }

    /** Offset (px) for a gravity reading relative to how the phone is usually held ({@code baseline}). */
    static float tiltOffset(float g, float baseline, float maxPx) {
        return clamp((g - baseline) / TILT_FULL_G, -1f, 1f) * maxPx;
    }

    /** Analog clock hands: {hour°, minute°} clockwise from 12. */
    static float[] handAngles(int hour, int minute) {
        int h = ((hour % 12) + 12) % 12;
        int m = Math.max(0, Math.min(59, minute));
        return new float[]{h * 30f + m * 0.5f, m * 6f};
    }

    /** Wait until the next minute starts (the clock redraws once a minute). */
    static long msToNextMinute(long nowMs) {
        long r = 60_000L - (nowMs % 60_000L);
        return r <= 0L ? 60_000L : r;
    }

    // ------------------------------------------------------------------ 5. eclipse, 9. dye

    static final long ECLIPSE_CLOSE_MS = 320L;
    static final long ECLIPSE_OPEN_MS = 560L;
    static final long DYE_MS = 600L;

    /** Distance from (x, y) to the farthest corner of a w×h screen. */
    static float maxRadius(float w, float h, float x, float y) {
        float dx = Math.max(x, w - x);
        float dy = Math.max(y, h - y);
        return (float) Math.sqrt(dx * dx + dy * dy);
    }

    /** Clear hole while the night closes in from the edges: full → 0 (ease-in). */
    static float eclipseCloseHole(long t, float maxR) {
        float p = clamp01(t / (float) ECLIPSE_CLOSE_MS);
        return maxR * (1f - p * p);
    }

    /** Clear hole on the incognito side: 0 → full (ease-out cubic). */
    static float eclipseOpenHole(long t, float maxR) {
        float p = clamp01(t / (float) ECLIPSE_OPEN_MS);
        float e = 1f - (1f - p) * (1f - p) * (1f - p);
        return maxR * e;
    }

    /** Radius of the new theme's colour spreading like ink in water (ease-out cubic, 5 % past the corner). */
    static float dyeRadius(long t, float maxR) {
        float p = clamp01(t / (float) DYE_MS);
        float e = 1f - (1f - p) * (1f - p) * (1f - p);
        return maxR * 1.05f * e;
    }

    /** Watercolour edge: radius factor at angle {@code theta} (two slow ripples, ±7 %). */
    static float dyeWobble(double theta, long t) {
        return 1f + 0.045f * (float) Math.sin(5.0 * theta + t * 0.006)
                + 0.03f * (float) Math.sin(9.0 * theta - t * 0.004);
    }

    // ------------------------------------------------------------------ 7. download energy ring

    static float ringSweep(int percent) {
        return Math.max(0, Math.min(100, percent)) * 3.6f;
    }

    /** Redraw the notification's ring only when it moved visibly (2 % steps) or finished. */
    static boolean ringChanged(int lastPct, int pct) {
        return pct != lastPct && (pct >= 100 || lastPct < 0 || Math.abs(pct - lastPct) >= 2);
    }

    // ------------------------------------------------------------------ helpers

    static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    static float clamp01(float v) {
        return clamp(v, 0f, 1f);
    }

    static int mix(int a, int b, float f) {
        f = clamp01(f);
        int aa = (a >>> 24) & 0xFF;
        int ar = (a >> 16) & 0xFF;
        int ag = (a >> 8) & 0xFF;
        int ab = a & 0xFF;
        int ba = (b >>> 24) & 0xFF;
        int br = (b >> 16) & 0xFF;
        int bg = (b >> 8) & 0xFF;
        int bb = b & 0xFF;
        return (Math.round(aa + (ba - aa) * f) << 24) | (Math.round(ar + (br - ar) * f) << 16)
                | (Math.round(ag + (bg - ag) * f) << 8) | Math.round(ab + (bb - ab) * f);
    }
}
