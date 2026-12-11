package com.netease.cloudmusic;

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

    private VeloMotionSpec() {
    }

    /** Direction of the slipstream: +1 = the new tab comes from the right (higher index), -1 = from the left. */
    public static int slipDirection(int fromIndex, int toIndex) {
        return toIndex >= fromIndex ? 1 : -1;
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
}
