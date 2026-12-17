package com.velo.browser;

import android.content.Context;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;

/**
 * Gestures that start on the address bar or the bottom bar:
 * <ul>
 *   <li>Sideways: the tab carousel ({@link TabCarousel}) carries the page 1:1 and brings in the neighbour
 *   tab (left = next, right = previous); release decides with distance or speed.</li>
 *   <li>Away from the bar's screen edge (up from a bottom bar, down from a top bar): the tab strip
 *   ({@link TabStrip}) opens and the same finger picks a tab; pushed on past the row it lifts the picked
 *   tab off to close it (1.2.8).</li>
 * </ul>
 * Touching a bar while the last swipe's spring is still running finishes it at once, so quick swipes
 * chain from tab to tab.
 */
final class ToolbarSwipeController {

    interface Host {
        /** More than one tab and nothing on top of the page (fullscreen video, PiP, overlays, zapper). */
        boolean swipeAllowed();

        View topBar();

        /** May be null. */
        View bottomBar();

        /** The page area that follows the finger. */
        View viewport();

        int activeIndex();

        int tabCount();

        TabCarousel carousel();

        /** Light colour for a tab (its page tint softened, or the theme accent). */
        int lightColor(int index);

        /** Sends ACTION_CANCEL down the normal view tree so buttons under the finger do not click. */
        void cancelChildren(MotionEvent ev);

        /** Opens the tab strip from {@code bar}, growing in {@code direction} (-1 up, +1 down). */
        void openStrip(View bar, int direction, float x);

        /** The opening finger moved (window coordinates): sideways picks, on past the row lifts the card to close. */
        void stripScrub(float x, float y);

        void stripEnd(boolean cancelled);
    }

    private static final int NONE = 0;
    private static final int CAROUSEL = 1;
    private static final int STRIP = 2;

    private final Context ctx;
    private final Host host;

    private boolean candidate = false;
    private int mode = NONE;
    private float downX;
    private float downY;
    private VelocityTracker velocity;
    /** Swipe light ribbon on the page area's parent (does not move with the dragged page). */
    private VeloActionLight.EdgeGlow glow;
    private View glowHost;
    private boolean fromTopBar = true;
    private View touchedBar;

    ToolbarSwipeController(Context ctx, Host host) {
        this.ctx = ctx;
        this.host = host;
    }

    /** Neighbour tab for a horizontal swipe: left = next tab, right = previous one (-1 at the ends). */
    static int swipeTargetIndex(int active, int count, float dx) {
        int t = dx < 0 ? active + 1 : active - 1;
        return t >= 0 && t < count ? t : -1;
    }

    private int dp(float v) {
        return VeloTheme.dp(ctx, v);
    }

    /** Main-thread scratch for window positions (no allocation per touch event). */
    private static final int[] LOC = new int[2];
    private final int[] barLoc = new int[2];
    private final int[] pageLoc = new int[2];

    private static boolean isInsideShown(View v, float x, float y) {
        if (v == null || !v.isShown() || v.getWidth() == 0) {
            return false;
        }
        int[] loc = LOC;
        v.getLocationInWindow(loc);
        return x >= loc[0] && x < loc[0] + v.getWidth() && y >= loc[1] && y < loc[1] + v.getHeight();
    }

    /** The bar sits above the page (strip opens downward) rather than below it. */
    private boolean barAbovePage(View bar) {
        View vp = host.viewport();
        if (bar == null || vp == null) {
            return true;
        }
        int[] b = barLoc;
        int[] p = pageLoc;
        bar.getLocationInWindow(b);
        vp.getLocationInWindow(p);
        return b[1] < p[1];
    }

    private VeloActionLight.EdgeGlow glow() {
        View vp = host.viewport();
        if (vp == null || !(vp.getParent() instanceof View) || !VeloActionLight.enabled(ctx)) {
            return null;
        }
        View parent = (View) vp.getParent();
        if (glow == null || glowHost != parent) {
            if (glow != null && glowHost != null) {
                glowHost.getOverlay().remove(glow);
            }
            glowHost = parent;
            glow = VeloActionLight.attach(parent, new VeloActionLight.EdgeGlow(ctx));
        }
        VeloActionLight.fit(parent, glow);
        // the streak runs along the edge of the bar being dragged: page top for a bar above, else page bottom
        glow.setBarEdge(fromTopBar ? vp.getTop() : vp.getBottom() - dp(2));
        return glow;
    }

    private void releaseGlow() {
        if (glow != null) {
            glow.release();
        }
    }

    private void releaseVelocity() {
        if (velocity != null) {
            velocity.recycle();
            velocity = null;
        }
    }

    /** Ends whatever this gesture started, without switching (the screen is changing under it). */
    void abort() {
        if (mode == CAROUSEL) {
            host.carousel().release(0f, true);
            releaseGlow();
        } else if (mode == STRIP) {
            host.stripEnd(true);
        }
        mode = NONE;
        candidate = false;
        releaseVelocity();
    }

    /** Returns true when the event was consumed by the swipe. */
    boolean onTouch(MotionEvent ev) {
        int a = ev.getActionMasked();
        if (a == MotionEvent.ACTION_DOWN) {
            mode = NONE;
            releaseVelocity();
            TabCarousel c = host.carousel();
            boolean onBar = isInsideShown(host.topBar(), ev.getX(), ev.getY())
                    || isInsideShown(host.bottomBar(), ev.getX(), ev.getY());
            if (onBar && c.isBusy()) {
                c.finishNow(); // rapid swipes: land the last one now, the new one starts from there
            }
            candidate = onBar && host.swipeAllowed();
            if (candidate) {
                fromTopBar = isInsideShown(host.topBar(), ev.getX(), ev.getY());
                touchedBar = fromTopBar ? host.topBar() : host.bottomBar();
                // a top bar placed under the page (never today) would still pull away from its edge
                fromTopBar = barAbovePage(touchedBar);
                downX = ev.getX();
                downY = ev.getY();
                velocity = VelocityTracker.obtain();
                velocity.addMovement(ev);
            }
            return false;
        }
        if (!candidate) {
            return false;
        }
        if (velocity != null) {
            velocity.addMovement(ev);
        }
        float dx = ev.getX() - downX;
        float dy = ev.getY() - downY;
        if (a == MotionEvent.ACTION_POINTER_DOWN) {
            boolean was = mode != NONE;
            abort();
            return was;
        }
        if (a == MotionEvent.ACTION_MOVE) {
            if (mode == NONE) {
                float slop = dp(VeloMotionSpec.SWIPE_START_DP);
                int away = VeloMotionSpec.stripPullDirection(fromTopBar);
                if (dy * away > dp(VeloMotionSpec.STRIP_START_DP)
                        && Math.abs(dy) > Math.abs(dx) * VeloMotionSpec.SWIPE_AXIS_RATIO) {
                    mode = STRIP;
                    host.cancelChildren(ev);
                    host.openStrip(touchedBar, away, ev.getX());
                    return true;
                }
                if (Math.abs(dy) > dp(20) && Math.abs(dy) > Math.abs(dx)) {
                    candidate = false; // vertical toward the edge, or a scroll: not ours
                    releaseVelocity();
                    return false;
                }
                if (Math.abs(dx) > slop && Math.abs(dx) > Math.abs(dy) * VeloMotionSpec.SWIPE_AXIS_RATIO
                        && host.tabCount() > 1) { // 1.2.8: one tab still opens the strip, but there is nothing to slide to
                    mode = CAROUSEL;
                    host.cancelChildren(ev);
                    // start from here so the page does not jump by the slop
                    downX += dx > 0 ? slop : -slop;
                    dx = ev.getX() - downX;
                    host.carousel().begin();
                } else {
                    return false;
                }
            }
            if (mode == STRIP) {
                host.stripScrub(ev.getX(), ev.getY());
                return true;
            }
            int tgt = swipeTargetIndex(host.activeIndex(), host.tabCount(), dx);
            boolean hasTarget = tgt >= 0;
            host.carousel().drag(dx);
            VeloActionLight.EdgeGlow g = glow();
            if (g != null) {
                // the edge the new tab will come from lights up as the pull tightens
                float k = VeloMotionSpec.swipeGlowIntensity(dx, dp(84));
                g.drag(VeloMotionSpec.swipeGlowSide(dx), hasTarget ? k : k * 0.25f,
                        host.lightColor(hasTarget ? tgt : host.activeIndex()));
            }
            return true;
        }
        if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
            int was = mode;
            candidate = false;
            mode = NONE;
            float vx = 0f;
            if (velocity != null) {
                velocity.computeCurrentVelocity(1000);
                vx = velocity.getXVelocity();
            }
            releaseVelocity();
            if (was == NONE) {
                return false;
            }
            if (was == STRIP) {
                host.stripEnd(a == MotionEvent.ACTION_CANCEL);
                return true;
            }
            int target = swipeTargetIndex(host.activeIndex(), host.tabCount(), dx);
            boolean commit = host.carousel().release(vx, a == MotionEvent.ACTION_CANCEL);
            VeloActionLight.EdgeGlow g = glow();
            if (commit && target >= 0) {
                if (g != null) {
                    g.burst(VeloMotionSpec.swipeGlowSide(dx), host.lightColor(target));
                }
                View vp = host.viewport();
                if (vp != null) {
                    vp.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                }
            } else {
                releaseGlow();
            }
            return true;
        }
        return mode != NONE;
    }
}
