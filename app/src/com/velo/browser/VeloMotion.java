package com.velo.browser;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.Build;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.Interpolator;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.ProgressBar;

/**
 * One place for every duration and curve in Velo, so all motion shares the same rhythm.
 *
 * <p>Rules: only alpha / translation / scale are animated (never size or margins, which would re-layout
 * every frame); large layers use {@code withLayer()}; a running animation is cancelled before the
 * opposite one starts; the system "remove animations" setting and the in-app "Hiệu ứng" option
 * (Đầy đủ / Giảm / Tắt) are honoured. "Giảm" keeps short fades only.</p>
 */
public final class VeloMotion {

    public static final int MODE_FULL = VeloMotionSpec.MODE_FULL;
    public static final int MODE_REDUCED = VeloMotionSpec.MODE_REDUCED;
    public static final int MODE_OFF = VeloMotionSpec.MODE_OFF;
    public static final long PRESS_MS = VeloMotionSpec.PRESS_MS;
    public static final long SMALL_MS = VeloMotionSpec.SMALL_MS;
    public static final long LARGE_MS = VeloMotionSpec.LARGE_MS;
    public static final long SCREEN_MS = VeloMotionSpec.SCREEN_MS;
    public static final float HIDE_FACTOR = VeloMotionSpec.HIDE_FACTOR;
    public static final long TAB_CROSSFADE_MS = VeloMotionSpec.TAB_CROSSFADE_MS;
    public static final long PROGRESS_MS = VeloMotionSpec.PROGRESS_MS;
    public static final long PROGRESS_FADE_MS = VeloMotionSpec.PROGRESS_FADE_MS;
    public static final long THEME_FADE_MS = VeloMotionSpec.THEME_FADE_MS;
    public static final long STAGGER_MS = VeloMotionSpec.STAGGER_MS;
    public static final int STAGGER_MAX = VeloMotionSpec.STAGGER_MAX;
    public static final float PRESS_SCALE = VeloMotionSpec.PRESS_SCALE;

    public static final long WARP_MS = VeloMotionSpec.WARP_MS;
    public static final long SLIPSTREAM_MS = VeloMotionSpec.SLIPSTREAM_MS;
    public static final long GLEAM_MS = VeloMotionSpec.GLEAM_MS;

    /** Velo Warp curve (0.05, 0.9, 0.1, 1): bursts through ~70 % of the way, brakes softly. */
    public static final Interpolator EMPHASIZED = new PathInterpolator(VeloMotionSpec.WARP_CURVE[0],
            VeloMotionSpec.WARP_CURVE[1], VeloMotionSpec.WARP_CURVE[2], VeloMotionSpec.WARP_CURVE[3]);
    public static final Interpolator DECELERATE = new DecelerateInterpolator();
    public static final Interpolator ACCELERATE = new AccelerateInterpolator();

    private VeloMotion() {
    }

    public static long durationFor(int mode, long base, boolean hiding) {
        return VeloMotionSpec.durationFor(mode, base, hiding);
    }

    public static int mode(Context ctx) {
        if (ctx == null) {
            return MODE_FULL;
        }
        if (Build.VERSION.SDK_INT >= 26 && !ValueAnimator.areAnimatorsEnabled()) {
            return MODE_OFF;
        }
        return VeloConfig.getMotionMode(ctx);
    }

    public static boolean enabled(Context ctx) {
        return mode(ctx) != MODE_OFF;
    }

    public static long duration(Context ctx, long base, boolean hiding) {
        return durationFor(mode(ctx), base, hiding);
    }

    /** True when translation/scale may be used (full mode); reduced mode only fades. */
    public static boolean spatial(Context ctx) {
        return mode(ctx) == MODE_FULL;
    }

    // ------------------------------------------------------------------ overlays

    /**
     * Shows {@code v}: fades in while moving from {@code fromTyDp} and scaling from {@code fromScale}.
     * Pivot defaults to the view centre; set it before calling for corner-anchored menus.
     */
    public static void show(final View v, long baseMs, float fromScale, float fromTyDp, final Runnable end) {
        if (v == null) {
            return;
        }
        Context ctx = v.getContext();
        v.animate().cancel();
        v.setVisibility(View.VISIBLE);
        long d = duration(ctx, baseMs, false);
        if (d <= 0) {
            resetTransforms(v);
            if (end != null) {
                end.run();
            }
            return;
        }
        boolean sp = spatial(ctx);
        v.setAlpha(0f);
        v.setScaleX(sp ? fromScale : 1f);
        v.setScaleY(sp ? fromScale : 1f);
        v.setTranslationY(sp ? VeloTheme.dp(ctx, fromTyDp) : 0f);
        android.view.ViewPropertyAnimator a = v.animate().alpha(1f).scaleX(1f).scaleY(1f).translationY(0f)
                .setDuration(d).setInterpolator(EMPHASIZED).setStartDelay(0);
        if (baseMs >= LARGE_MS) {
            a.withLayer();
        }
        a.withEndAction(new Runnable() {
            @Override
            public void run() {
                if (end != null) {
                    end.run();
                }
            }
        });
        a.start();
    }

    /** Hides {@code v} (70 % of the show duration, accelerating) and sets it GONE at the end. */
    public static void hide(final View v, long baseMs, float toScale, float toTyDp, final Runnable end) {
        if (v == null) {
            return;
        }
        Context ctx = v.getContext();
        v.animate().cancel();
        long d = duration(ctx, baseMs, true);
        if (d <= 0 || v.getVisibility() != View.VISIBLE || !v.isAttachedToWindow()) {
            v.setVisibility(View.GONE);
            resetTransforms(v);
            if (end != null) {
                end.run();
            }
            return;
        }
        boolean sp = spatial(ctx);
        android.view.ViewPropertyAnimator a = v.animate().alpha(0f)
                .scaleX(sp ? toScale : 1f).scaleY(sp ? toScale : 1f)
                .translationY(sp ? VeloTheme.dp(ctx, toTyDp) : 0f)
                .setDuration(d).setInterpolator(ACCELERATE).setStartDelay(0);
        if (baseMs >= LARGE_MS) {
            a.withLayer();
        }
        a.withEndAction(new Runnable() {
            @Override
            public void run() {
                if (v.getAlpha() <= 0.05f) {
                    v.setVisibility(View.GONE);
                    resetTransforms(v);
                }
                if (end != null) {
                    end.run();
                }
            }
        });
        a.start();
    }

    /**
     * Interruptible start: cancels whatever {@code v} was animating, clears a stale start delay and returns
     * a fresh animator. {@code layer} wraps the run in a temporary GPU layer (released at the end).
     */
    public static android.view.ViewPropertyAnimator animate(View v, long durationMs, Interpolator curve, boolean layer) {
        v.animate().cancel();
        android.view.ViewPropertyAnimator a = v.animate().withEndAction(null).setStartDelay(0)
                .setDuration(Math.max(0L, durationMs))
                .setInterpolator(curve != null ? curve : EMPHASIZED);
        if (layer) {
            a.withLayer();
        }
        return a;
    }

    /** Ends with every transform back at rest (scale 1, alpha 1, translation 0), then runs {@code then}. */
    public static Runnable resetThen(final View v, final Runnable then) {
        return new Runnable() {
            @Override
            public void run() {
                resetTransforms(v);
                if (then != null) {
                    then.run();
                }
            }
        };
    }

    public static void resetTransforms(View v) {
        v.setAlpha(1f);
        v.setScaleX(1f);
        v.setScaleY(1f);
        v.setTranslationX(0f);
        v.setTranslationY(0f);
    }

    /** Rows appear one after another (15 ms apart, at most 6 staggered rows). */
    public static void staggerChildren(ViewGroup box, int fromIndex) {
        if (box == null) {
            return;
        }
        Context ctx = box.getContext();
        long d = duration(ctx, SMALL_MS, false);
        if (d <= 0) {
            return;
        }
        boolean sp = spatial(ctx);
        int n = 0;
        for (int i = Math.max(0, fromIndex); i < box.getChildCount() && n < STAGGER_MAX; i++, n++) {
            View c = box.getChildAt(i);
            c.animate().cancel();
            c.setAlpha(0f);
            c.setTranslationY(sp ? VeloTheme.dp(ctx, 6) : 0f);
            c.animate().withEndAction(null).alpha(1f).translationY(0f).setDuration(d).setStartDelay(n * STAGGER_MS)
                    .setInterpolator(EMPHASIZED).start();
        }
    }

    // ------------------------------------------------------------------ touch feedback

    /** Scale to 0.96 while pressed (90 ms); clicks and ripples keep working. */
    public static void pressFeedback(final View v) {
        if (v == null) {
            return;
        }
        v.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View view, MotionEvent e) {
                if (!spatial(view.getContext())) {
                    return false;
                }
                int a = e.getActionMasked();
                if (a == MotionEvent.ACTION_DOWN) {
                    view.animate().withEndAction(null).scaleX(PRESS_SCALE).scaleY(PRESS_SCALE).setDuration(PRESS_MS)
                            .setInterpolator(DECELERATE).setStartDelay(0).start();
                } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                    view.animate().withEndAction(null).scaleX(1f).scaleY(1f).setDuration(PRESS_MS)
                            .setInterpolator(DECELERATE).setStartDelay(0).start();
                }
                return false;
            }
        });
    }

    // ------------------------------------------------------------------ progress bar

    /** Glides the bar to {@code target}; at 100 % it fades out (250 ms) and only then hides. */
    public static void progressTo(final ProgressBar bar, int target) {
        if (bar == null) {
            return;
        }
        Context ctx = bar.getContext();
        Object running = bar.getTag(R_TAG_PROGRESS);
        if (running instanceof ObjectAnimator) {
            ((ObjectAnimator) running).cancel();
        }
        long d = duration(ctx, PROGRESS_MS, false);
        if (target < 100) {
            if (bar.getVisibility() != View.VISIBLE || bar.getAlpha() < 1f) {
                bar.animate().withEndAction(null).cancel();
                bar.setAlpha(1f);
                if (bar.getVisibility() != View.VISIBLE) {
                    bar.setProgress(0);
                    bar.setVisibility(View.VISIBLE);
                }
            }
            if (d <= 0 || target <= bar.getProgress()) {
                bar.setProgress(target);
                return;
            }
            ObjectAnimator oa = ObjectAnimator.ofInt(bar, "progress", bar.getProgress(), target);
            oa.setDuration(d);
            oa.setInterpolator(DECELERATE);
            bar.setTag(R_TAG_PROGRESS, oa);
            oa.start();
            return;
        }
        if (bar.getVisibility() != View.VISIBLE) {
            return;
        }
        if (d <= 0) {
            bar.setProgress(100);
            bar.setVisibility(View.GONE);
            return;
        }
        ObjectAnimator oa = ObjectAnimator.ofInt(bar, "progress", bar.getProgress(), 100);
        oa.setDuration(Math.max(60L, d / 2));
        bar.setTag(R_TAG_PROGRESS, oa);
        oa.start();
        bar.animate().cancel();
        bar.animate().alpha(0f).setStartDelay(Math.max(60L, d / 2))
                .setDuration(duration(ctx, PROGRESS_FADE_MS, false)).setInterpolator(ACCELERATE)
                .withEndAction(new Runnable() {
                    @Override
                    public void run() {
                        if (bar.getAlpha() <= 0.05f) {
                            bar.setVisibility(View.GONE);
                            bar.setAlpha(1f);
                            bar.setProgress(0);
                        }
                    }
                }).start();
    }

    /** Immediately hides the bar (page stopped / fullscreen video). */
    public static void progressHideNow(ProgressBar bar) {
        if (bar == null) {
            return;
        }
        Object running = bar.getTag(R_TAG_PROGRESS);
        if (running instanceof ObjectAnimator) {
            ((ObjectAnimator) running).cancel();
        }
        bar.animate().withEndAction(null).cancel();
        bar.setAlpha(1f);
        bar.setVisibility(View.GONE);
    }

    private static final int R_TAG_PROGRESS = 0x7f0b1001;

    // ------------------------------------------------------------------ activity transitions

    /** Starts an in-app screen with the shared slide-in (8 % from the right + fade, 250 ms). */
    public static void startActivity(Context from, Intent i) {
        from.startActivity(i);
        if (from instanceof Activity) {
            applyOpen((Activity) from);
        }
    }

    @SuppressWarnings("deprecation")
    public static void applyOpen(Activity a) {
        if (Build.VERSION.SDK_INT >= 34) {
            return; // the opened screen registers overrideActivityTransition in onCreate
        }
        if (!enabled(a)) {
            a.overridePendingTransition(0, 0);
        } else {
            a.overridePendingTransition(animId(a, "velo_screen_enter"), animId(a, "velo_screen_exit"));
        }
    }

    /** Call in onCreate of every secondary screen; Android 14+ then also animates predictive back. */
    public static void onScreenCreated(Activity a) {
        if (Build.VERSION.SDK_INT >= 34) {
            if (!enabled(a)) {
                a.overrideActivityTransition(Activity.OVERRIDE_TRANSITION_OPEN, 0, 0);
                a.overrideActivityTransition(Activity.OVERRIDE_TRANSITION_CLOSE, 0, 0);
            } else {
                a.overrideActivityTransition(Activity.OVERRIDE_TRANSITION_OPEN,
                        animId(a, "velo_screen_enter"), animId(a, "velo_screen_exit"));
                a.overrideActivityTransition(Activity.OVERRIDE_TRANSITION_CLOSE,
                        animId(a, "velo_screen_pop_enter"), animId(a, "velo_screen_pop_exit"));
            }
        }
    }

    /** Call right after {@code super.finish()} of a secondary screen. */
    @SuppressWarnings("deprecation")
    public static void onScreenFinished(Activity a) {
        if (Build.VERSION.SDK_INT >= 34) {
            return;
        }
        if (!enabled(a)) {
            a.overridePendingTransition(0, 0);
        } else {
            a.overridePendingTransition(animId(a, "velo_screen_pop_enter"), animId(a, "velo_screen_pop_exit"));
        }
    }

    private static int animId(Context ctx, String name) {
        return ctx.getResources().getIdentifier(name, "anim", ctx.getPackageName());
    }

    // ------------------------------------------------------------------ theme cross-fade

    private static Bitmap pendingThemeSnapshot;
    /** (1.1.7) Where the new theme's ink drops (fractions of the screen). */
    private static float dyeX = 0.5f;
    private static float dyeY = 0.35f;

    /** Like {@link #recreateWithFade(Activity)}; the new colours spread from {@code origin} ("Nước nhuộm"). */
    public static void recreateWithFade(final Activity a, View origin) {
        dyeX = 0.5f;
        dyeY = 0.35f;
        View root = a.getWindow() != null ? a.getWindow().getDecorView() : null;
        if (origin != null && root != null && origin.isAttachedToWindow() && root.getWidth() > 0
                && root.getHeight() > 0) {
            int[] p = new int[2];
            origin.getLocationInWindow(p);
            dyeX = Math.max(0f, Math.min(1f, (p[0] + origin.getWidth() / 2f) / root.getWidth()));
            dyeY = Math.max(0f, Math.min(1f, (p[1] + origin.getHeight() / 2f) / root.getHeight()));
        }
        recreateWithFade(a);
    }

    /** Snapshots the current screen, then recreates the activity; the new one fades the snapshot away. */
    public static void recreateWithFade(final Activity a) {
        pendingThemeSnapshot = null;
        View root = a.getWindow() != null ? a.getWindow().getDecorView() : null;
        if (!enabled(a) || android.os.Build.VERSION.SDK_INT < 26 || root == null
                || root.getWidth() <= 0 || root.getHeight() <= 0) {
            a.recreate();
            return;
        }
        // PixelCopy reads what is really on screen (a software draw paints WebView/hardware layers black).
        final Bitmap bmp;
        try {
            bmp = Bitmap.createBitmap(root.getWidth(), root.getHeight(), Bitmap.Config.ARGB_8888);
        } catch (RuntimeException | OutOfMemoryError e) {
            a.recreate();
            return;
        }
        final boolean[] done = new boolean[1];
        final android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
        final Runnable go = new Runnable() {
            @Override
            public void run() {
                if (done[0]) {
                    return;
                }
                done[0] = true;
                if (!a.isFinishing() && !a.isDestroyed()) {
                    a.recreate();
                }
            }
        };
        try {
            android.view.PixelCopy.request(a.getWindow(), bmp, new android.view.PixelCopy.OnPixelCopyFinishedListener() {
                @Override
                public void onPixelCopyFinished(int result) {
                    if (!done[0] && result == android.view.PixelCopy.SUCCESS) {
                        pendingThemeSnapshot = bmp;
                    } else {
                        bmp.recycle();
                    }
                    go.run();
                }
            }, h);
            h.postDelayed(go, 150);
        } catch (RuntimeException e) {
            VeloLog.w("VeloMotion", "theme snapshot failed", e);
            bmp.recycle();
            go.run();
        }
    }

    /** Call after setContentView; cross-fades from the old theme's snapshot (200 ms). */
    public static void consumeThemeFade(Activity a) {
        final Bitmap bmp = pendingThemeSnapshot;
        pendingThemeSnapshot = null;
        if (bmp == null || a.getWindow() == null) {
            return;
        }
        final ViewGroup decor = (ViewGroup) a.getWindow().getDecorView();
        if (VeloPlayFx.on(a)) {
            // 1.1.7 "Nước nhuộm": the new theme spreads like ink in water from where it was picked
            final View[] self = new View[1];
            self[0] = new VeloPlayFx.Dye(a, bmp, dyeX, dyeY, VeloTheme.accent(a, false), new Runnable() {
                @Override
                public void run() {
                    decor.removeView(self[0]);
                    bmp.recycle();
                }
            });
            decor.addView(self[0], new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            return;
        }
        final ImageView iv = new ImageView(a);
        iv.setImageBitmap(bmp);
        iv.setScaleType(ImageView.ScaleType.FIT_XY);
        decor.addView(iv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        iv.animate().alpha(0f).setStartDelay(16).setDuration(THEME_FADE_MS).setInterpolator(DECELERATE)
                .withLayer().withEndAction(new Runnable() {
                    @Override
                    public void run() {
                        decor.removeView(iv);
                        bmp.recycle();
                    }
                }).start();
    }
}
