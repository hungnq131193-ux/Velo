package com.netease.cloudmusic;

import java.text.Normalizer;
import java.util.Locale;

/**
 * Pure maths and text rules for the Settings screen (1.1.5): drawer drag, settle decision and
 * accent-free search. No Android types, so it runs in JVM tests.
 */
public final class SettingsSpec {

    /** Releasing past this share of the drawer height keeps the new state. */
    public static final float SETTLE_FRACTION = 0.35f;
    /** Finger speed (dp/s) that decides the state on its own, whatever the distance. */
    public static final float FLING_DP_PER_S = 650f;
    /** Haptic tick when the drag crosses this share (the "it will open" point). */
    public static final float TICK_FRACTION = SETTLE_FRACTION;
    /** Pulling past the full height moves the drawer only a quarter as far (rubber band). */
    public static final float OVERPULL_RESISTANCE = 0.25f;
    /** At most this much over-pull, as a share of the height. */
    public static final float OVERPULL_MAX = 0.08f;

    private SettingsSpec() {
    }

    /**
     * Progress (0 = closed, 1 = open, a little above 1 while over-pulled) for a drag of {@code dy}
     * pixels (positive = down) that started at {@code startProgress} on a drawer {@code heightPx} tall.
     */
    public static float dragProgress(float startProgress, float dy, float heightPx) {
        if (heightPx <= 0f) {
            return startProgress >= 0.5f ? 1f : 0f;
        }
        float p = startProgress + dy / heightPx;
        if (p <= 0f) {
            return 0f;
        }
        if (p > 1f) {
            float over = (p - 1f) * OVERPULL_RESISTANCE;
            return 1f + Math.min(OVERPULL_MAX, over);
        }
        return p;
    }

    /**
     * Where the drawer goes on release. {@code velocityDpPerS} is positive when the finger moves
     * down. A fast flick wins; otherwise the drawer keeps the new state once it travelled
     * {@link #SETTLE_FRACTION} from where it started.
     */
    public static boolean settleOpen(boolean wasOpen, float progress, float velocityDpPerS) {
        if (velocityDpPerS >= FLING_DP_PER_S) {
            return true;
        }
        if (velocityDpPerS <= -FLING_DP_PER_S) {
            return false;
        }
        return wasOpen ? progress > 1f - SETTLE_FRACTION : progress >= SETTLE_FRACTION;
    }

    /** True when the drag crossed the tick point between two frames (either direction). */
    public static boolean crossedTick(float before, float after) {
        return (before < TICK_FRACTION) != (after < TICK_FRACTION);
    }

    /** Animation length for the rest of the way: proportional, never shorter than a third. */
    public static long settleDuration(long fullMs, float from, float to) {
        if (fullMs <= 0) {
            return 0;
        }
        float d = Math.min(1f, Math.abs(to - from));
        return Math.max(fullMs / 3, (long) (fullMs * d));
    }

    /**
     * Auto-hide demo in the Settings mirror, one 0..1 loop: bars shown, fold into the island,
     * stay folded, come back. Returns how far the bars are folded (0..1).
     */
    public static float islandCycle(float t) {
        t = t - (float) Math.floor(t);
        float v;
        if (t < 0.35f) {
            v = 0f;
        } else if (t < 0.45f) {
            v = (t - 0.35f) / 0.10f;
        } else if (t < 0.80f) {
            v = 1f;
        } else if (t < 0.90f) {
            v = 1f - (t - 0.80f) / 0.10f;
        } else {
            v = 0f;
        }
        return v * v * (3f - 2f * v); // smoothstep
    }

    /** Mirror bar dropped at {@code y}: upper half → one bar on top (0), lower half → one bar at the bottom (1). */
    public static int dropLayout(float y, float height) {
        return y < height / 2f ? 0 : 1;
    }

    /** Tapping the mirror tries the next layout: top → bottom → split → top. */
    public static int nextLayout(int layout) {
        return layout == 0 ? 1 : layout == 1 ? 2 : 0;
    }

    // ------------------------------------------------------------------ search

    /** Lower case, no Vietnamese tone marks, đ → d, runs of spaces collapsed. */
    public static String fold(String s) {
        if (s == null) {
            return "";
        }
        String n = Normalizer.normalize(s, Normalizer.Form.NFD);
        StringBuilder b = new StringBuilder(n.length());
        boolean space = false;
        for (int i = 0; i < n.length(); i++) {
            char c = n.charAt(i);
            if (Character.getType(c) == Character.NON_SPACING_MARK) {
                continue;
            }
            if (c == 'đ' || c == 'Đ') {
                c = 'd';
            }
            if (Character.isWhitespace(c)) {
                if (!space && b.length() > 0) {
                    b.append(' ');
                }
                space = true;
                continue;
            }
            space = false;
            b.append(c);
        }
        int end = b.length();
        if (end > 0 && b.charAt(end - 1) == ' ') {
            b.setLength(end - 1);
        }
        return b.toString().toLowerCase(Locale.ROOT);
    }

    /** Every word of the query appears in the (already folded) haystack. Empty query matches all. */
    public static boolean matches(String foldedHaystack, String query) {
        String q = fold(query);
        if (q.isEmpty()) {
            return true;
        }
        if (foldedHaystack == null) {
            return false;
        }
        for (String w : q.split(" ")) {
            if (!w.isEmpty() && !foldedHaystack.contains(w)) {
                return false;
            }
        }
        return true;
    }

    /** "A • B • C" from the non-empty parts, at most {@code max} of them. */
    public static String summary(int max, String... parts) {
        StringBuilder b = new StringBuilder();
        int n = 0;
        if (parts != null) {
            for (String p : parts) {
                if (p == null || p.isEmpty() || n >= max) {
                    continue;
                }
                if (n > 0) {
                    b.append(" • ");
                }
                b.append(p);
                n++;
            }
        }
        return b.toString();
    }

    // ---- effects

    /** Shock-ring lifetime in seconds. */
    public static final float RING_S = 0.55f;

    /** Ring radius at fraction {@code f} of its life: rolls out fast then eases (or closes in). */
    public static float ringRadius(float f, float max, boolean inward) {
        f = Math.max(0f, Math.min(1f, f));
        float e = 1f - (1f - f) * (1f - f) * (1f - f);
        return inward ? max * (1f - e) : max * e;
    }

    /** Spark brightness over its life: full for the first fifth, then fades out smoothly. */
    public static float sparkAlpha(float f) {
        if (f <= 0.2f) {
            return 1f;
        }
        if (f >= 1f) {
            return 0f;
        }
        float k = (f - 0.2f) / 0.8f;
        return (1f - k) * (1f - k);
    }

    /** Aurora light {@code i} horizontal position (0..1 of width) at time {@code t} seconds. */
    public static float auroraX(float t, int i) {
        double sp = 0.071 + i * 0.023;
        double centre = i == 0 ? 0.5 : (i == 1 ? 0.12 : 0.88);
        double swing = i == 0 ? 0.22 : 0.18;
        return (float) (centre + swing * Math.sin(t * sp * Math.PI * 2 + i * 1.7));
    }

    /** Aurora side light {@code i} (1 or 2) vertical position (0..1 of height). */
    public static float auroraY(float t, int i) {
        double sp = 0.053 + i * 0.017;
        double centre = i == 1 ? 0.55 : 0.88;
        return (float) (centre + 0.12 * Math.cos(t * sp * Math.PI * 2 + i * 0.9));
    }
}
