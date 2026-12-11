package com.netease.cloudmusic;

import android.animation.ValueAnimator;
import android.content.Context;

/**
 * Applies the page colour ({@link PageTint}) to the browser bars with a short cross-fade. Owns only the
 * colour state; the browser screen paints its views through {@link Host}.
 *
 * <p>Backgrounds are interpolated every frame (cheap: a few solid colours). Icons and text are re-drawn
 * once, half-way through, and only when the bar flips between light and dark.
 */
final class PageTintController {

    static final long FADE_MS = 180L;

    interface Host {
        /** Setting on and no mode with its own bar colours (incognito, YouTube app mode, forced dark pages). */
        boolean tintAllowed();

        int themeBar();

        int themePill();

        int themeForeground();

        int themeSecondary();

        int themeDivider();

        boolean themeDark();

        /**
         * Paints bar, pill and divider backgrounds, the icon / text colours ({@code fg}, {@code sec}) and the
         * system bar colours. Called every frame of a fade: must only set colours (no new drawables).
         */
        void paintBars(int bar, int pill, int divider, int fg, int sec);

        /** Status / navigation bar icons switch between light and dark (half-way through a fade). */
        void onSystemIconsChanged();

        /** The bar flipped light/dark: ripples and other light/dark-specific drawables (end of a fade). */
        void onForegroundChanged();
    }

    private final Context ctx;
    private final Host host;
    private int requested = 0;
    private int shownBar = 0;
    private boolean shownDark;
    private boolean painted = false;
    private ValueAnimator anim;

    PageTintController(Context ctx, Host host) {
        this.ctx = ctx;
        this.host = host;
    }

    /** The page colour in effect, or 0 for the app theme. */
    int effectiveTint() {
        return requested != 0 && host.tintAllowed() ? requested : 0;
    }

    int barColor() {
        int t = effectiveTint();
        return t != 0 ? t : host.themeBar();
    }

    int pillColor() {
        int t = effectiveTint();
        return t != 0 ? PageTint.pillFor(t) : host.themePill();
    }

    int dividerColor() {
        int t = effectiveTint();
        return t != 0 ? PageTint.dividerFor(t) : host.themeDivider();
    }

    int foreground() {
        int t = effectiveTint();
        return t != 0 ? PageTint.foregroundFor(t) : host.themeForeground();
    }

    int secondary() {
        int t = effectiveTint();
        return t != 0 ? PageTint.secondaryFor(t) : host.themeSecondary();
    }

    /** Icon / text colours currently on screen (mid-fade values while animating). */
    int shownForeground() {
        return painted ? shownFg : foreground();
    }

    int shownSecondary() {
        return painted ? shownSec : secondary();
    }

    /** True when the bars are dark (light icons). */
    boolean barDark() {
        int t = effectiveTint();
        return t != 0 ? !PageTint.isLight(t) : host.themeDark();
    }

    /** Sets the page colour (0 = app theme). Animated when the bars are visible and motion is on. */
    void set(int color, boolean animate) {
        requested = color;
        apply(animate);
    }

    /** Re-paints after a theme / setting / mode change (no animation). */
    void reapply() {
        apply(false);
    }

    private int shownFg;
    private int shownSec;
    /** Light/dark state the system bar icons and the light/dark drawables were last set for. */
    private boolean iconsDark;
    private boolean drawablesDark;

    private void apply(boolean animate) {
        final int toBar = barColor();
        final int toPill = pillColor();
        final int toDiv = dividerColor();
        final int toFg = foreground();
        final int toSec = secondary();
        final boolean toDark = barDark();
        if (anim != null) {
            anim.cancel();
            anim = null;
        }
        long d = animate && painted ? VeloMotion.duration(ctx, FADE_MS, false) : 0L;
        if (d <= 0 || (shownBar == toBar && shownFg == toFg)) {
            boolean firstPaint = !painted;
            shownBar = toBar;
            shownFg = toFg;
            shownSec = toSec;
            shownDark = toDark;
            painted = true;
            host.paintBars(toBar, toPill, toDiv, toFg, toSec);
            if (firstPaint || iconsDark != toDark) {
                iconsDark = toDark;
                host.onSystemIconsChanged();
            }
            if (firstPaint || drawablesDark != toDark) {
                drawablesDark = toDark;
                host.onForegroundChanged();
            }
            return;
        }
        final int fromBar = shownBar;
        final int fromPill = currentPillGuess(fromBar);
        final int fromDiv = currentDividerGuess(fromBar);
        final int fromFg = shownFg;
        final int fromSec = shownSec;
        ValueAnimator a = ValueAnimator.ofFloat(0f, 1f);
        a.setDuration(d);
        a.setInterpolator(VeloMotion.DECELERATE);
        a.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            boolean done = false;

            @Override
            public void onAnimationUpdate(ValueAnimator va) {
                if (done) {
                    return;
                }
                float t = (Float) va.getAnimatedValue();
                shownBar = PageTint.blend(fromBar, toBar, t);
                shownFg = PageTint.blend(fromFg, toFg, t);
                shownSec = PageTint.blend(fromSec, toSec, t);
                host.paintBars(shownBar, PageTint.blend(fromPill, toPill, t), PageTint.blend(fromDiv, toDiv, t),
                        shownFg, shownSec);
                if (t >= 0.5f && iconsDark != toDark) {
                    iconsDark = toDark;
                    shownDark = toDark;
                    host.onSystemIconsChanged();
                }
                if (t >= 1f) {
                    done = true;
                    shownBar = toBar;
                    shownFg = toFg;
                    shownSec = toSec;
                    shownDark = toDark;
                    if (drawablesDark != toDark) {
                        drawablesDark = toDark;
                        host.onForegroundChanged();
                    }
                }
            }
        });
        anim = a;
        a.start();
    }

    /** Pill / divider colours that belong to a bar colour shown before (theme or page). */
    private int currentPillGuess(int bar) {
        return bar == host.themeBar() ? host.themePill() : PageTint.pillFor(bar);
    }

    private int currentDividerGuess(int bar) {
        return bar == host.themeBar() ? host.themeDivider() : PageTint.dividerFor(bar);
    }
}
