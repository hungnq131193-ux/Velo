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
    /** "Giảm": fades only, 60 % of the time. */
    public static final float REDUCED_FACTOR = 0.6f;

    private VeloMotionSpec() {
    }

    public static long durationFor(int mode, long base, boolean hiding) {
        if (mode == MODE_OFF) {
            return 0L;
        }
        long d = hiding ? Math.round(base * HIDE_FACTOR) : base;
        return mode == MODE_REDUCED ? Math.round(d * REDUCED_FACTOR) : d;
    }
}
