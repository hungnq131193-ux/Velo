package com.netease.cloudmusic;

import android.content.Context;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;

/**
 * Horizontal swipe on the address bar or the bottom bar switches to the neighbour tab (left = next,
 * right = previous). The page follows the finger a little; past a distance or with a fling the switch
 * happens with a slide-in, otherwise the page settles back.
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

        void switchTo(int index);

        /** Light colour for a tab (its page tint softened, or the theme accent). */
        int lightColor(int index);

        /** Sends ACTION_CANCEL down the normal view tree so buttons under the finger do not click. */
        void cancelChildren(MotionEvent ev);
    }

    private final Context ctx;
    private final Host host;

    private boolean candidate = false;
    private boolean active = false;
    private float downX;
    private float downY;
    private VelocityTracker velocity;
    /** Swipe light ribbon on the page area's parent (does not move with the dragged page). */
    private VeloActionLight.EdgeGlow glow;
    private View glowHost;
    private boolean fromTopBar = true;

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

    private static boolean isInsideShown(View v, float x, float y) {
        if (v == null || !v.isShown() || v.getWidth() == 0) {
            return false;
        }
        int[] loc = new int[2];
        v.getLocationInWindow(loc);
        return x >= loc[0] && x < loc[0] + v.getWidth() && y >= loc[1] && y < loc[1] + v.getHeight();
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
        // the streak runs along the edge of the bar being dragged: page top for the top bar, else page bottom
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

    /** Returns true when the event was consumed by the swipe. */
    boolean onTouch(MotionEvent ev) {
        int a = ev.getActionMasked();
        if (a == MotionEvent.ACTION_DOWN) {
            active = false;
            releaseVelocity();
            candidate = host.swipeAllowed()
                    && (isInsideShown(host.topBar(), ev.getX(), ev.getY())
                    || isInsideShown(host.bottomBar(), ev.getX(), ev.getY()));
            if (candidate) {
                fromTopBar = isInsideShown(host.topBar(), ev.getX(), ev.getY());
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
        View viewport = host.viewport();
        if (a == MotionEvent.ACTION_POINTER_DOWN) {
            boolean was = active;
            candidate = false;
            active = false;
            releaseVelocity();
            if (was) {
                settle();
                releaseGlow();
            }
            return was;
        }
        if (a == MotionEvent.ACTION_MOVE) {
            if (!active) {
                if (Math.abs(dy) > dp(20) && Math.abs(dy) > Math.abs(dx)) {
                    candidate = false;
                    releaseVelocity();
                    return false;
                }
                if (Math.abs(dx) > dp(24) && Math.abs(dx) > Math.abs(dy) * 1.6f) {
                    active = true;
                    host.cancelChildren(ev);
                    viewport.animate().cancel();
                } else {
                    return false;
                }
            }
            int tgt = swipeTargetIndex(host.activeIndex(), host.tabCount(), dx);
            boolean hasTarget = tgt >= 0;
            if (VeloMotion.enabled(ctx)) {
                viewport.setTranslationX(dx * (hasTarget ? 0.3f : 0.08f));
            }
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
            boolean was = active;
            candidate = false;
            active = false;
            float vx = 0f;
            if (velocity != null) {
                velocity.computeCurrentVelocity(1000);
                vx = velocity.getXVelocity();
            }
            releaseVelocity();
            if (!was) {
                return false;
            }
            boolean fling = Math.abs(dx) > dp(32) && Math.abs(vx) > dp(500) && Math.signum(vx) == Math.signum(dx);
            int target = swipeTargetIndex(host.activeIndex(), host.tabCount(), dx);
            if (a == MotionEvent.ACTION_UP && target >= 0 && (Math.abs(dx) > dp(84) || fling)) {
                VeloActionLight.EdgeGlow g = glow();
                if (g != null) {
                    g.burst(VeloMotionSpec.swipeGlowSide(dx), host.lightColor(target));
                }
                swipeTo(target, dx < 0);
            } else {
                settle();
                releaseGlow();
            }
            return true;
        }
        return active;
    }

    void settle() {
        View viewport = host.viewport();
        if (viewport == null) {
            return;
        }
        viewport.animate().cancel();
        if (viewport.getTranslationX() == 0f) {
            return;
        }
        viewport.animate().translationX(0f)
                .setDuration(VeloMotion.duration(ctx, VeloMotion.SMALL_MS, true))
                .setInterpolator(VeloMotion.DECELERATE).start();
    }

    private void swipeTo(int target, boolean fromRight) {
        final View viewport = host.viewport();
        viewport.animate().cancel();
        viewport.setTranslationX(0f);
        host.switchTo(target);
        viewport.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
        if (VeloMotion.enabled(ctx)) {
            viewport.setTranslationX((fromRight ? 1 : -1) * dp(56));
            viewport.setAlpha(0.55f);
            viewport.animate().translationX(0f).alpha(1f)
                    .setDuration(VeloMotion.duration(ctx, VeloMotion.LARGE_MS, false))
                    .setInterpolator(VeloMotion.EMPHASIZED)
                    .withEndAction(new Runnable() {
                        @Override
                        public void run() {
                            viewport.setTranslationX(0f);
                            viewport.setAlpha(1f);
                        }
                    }).start();
        }
    }
}
