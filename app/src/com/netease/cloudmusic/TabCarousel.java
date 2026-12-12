package com.netease.cloudmusic;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Matrix;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.view.ViewOutlineProvider;

/**
 * 1.1.4 tab carousel: a horizontal swipe on a bar carries the page 1:1 under the finger while the
 * neighbour tab's last preview slides in beside it. On release a spring (started with the finger's
 * speed) either brings the neighbour into place or puts the page back. Only then does the real tab
 * switch happen, under a cover made from the same preview, so there is a single motion and no flash.
 *
 * <p>Nothing is added to the layout: the page area moves by translation/scale and the neighbour is a
 * {@link Drawable} in the page area's parent overlay. Frames are requested only while the spring runs.
 */
final class TabCarousel {

    interface Host {
        /** The page area (moves with the finger). */
        View viewport();

        int activeIndex();

        int tabCount();

        /** Last preview of a tab, or null. Never recycled by the screen (1.1.2 contract). */
        Bitmap thumbnail(int index);

        /** Colour under a preview (theme page background). */
        int pageBackground();

        /** The carousel starts / ends: the screen may darken the stage behind the pages. */
        void onCarouselActive(boolean active);

        /** Wake the neighbour's WebView before it is needed. */
        void prewarm(int index);

        /** The swipe was cancelled: the neighbour may sleep again. */
        void unprewarm(int index);

        /** Switch to {@code index} now, covered by its preview, with no switch animation of its own. */
        void commit(int index);

        /** Every frame: neighbour index (-1 none) and how far it has come in, 0..1. */
        void onProgress(int target, float fraction);
    }

    private final Context ctx;
    private final Host host;
    private final float density;
    private final Peek peek = new Peek();
    private final float[] spring = new float[2];
    private final Runnable frame = new Runnable() {
        @Override
        public void run() {
            step();
        }
    };

    private boolean dragging = false;
    private boolean animating = false;
    private boolean visual = false;
    private boolean commitOnRest = false;
    private int target = -1;
    private int prewarmed = -1;
    /** Side the neighbour comes from during the spring: -1 from the left, +1 from the right. */
    private int side = 0;
    private float offset = 0f;
    private float travel = 1f;
    private float springTo = 0f;
    private boolean springFromAbove = false;
    private long lastFrameNanos = 0L;
    private View overlayHost;
    private View movedView;
    private ViewOutlineProvider savedOutline;
    private boolean savedClip;
    private float outlineRadius = 0f;
    /** The drag is past the commit point (a tick is felt when crossing it outward). */
    private boolean pastCommit = false;

    TabCarousel(Context ctx, Host host) {
        this.ctx = ctx;
        this.host = host;
        this.density = ctx.getResources().getDisplayMetrics().density;
    }

    boolean isBusy() {
        return dragging || animating;
    }

    // ------------------------------------------------------------------ gesture

    /** A swipe begins. A spring still running from the last swipe is finished at once (rapid swipes). */
    void begin() {
        if (animating) {
            finishNow();
        }
        View vp = host.viewport();
        dragging = true;
        target = -1;
        offset = 0f;
        side = 0;
        pastCommit = false;
        visual = VeloMotion.enabled(ctx) && vp != null && vp.getWidth() > 0;
        travel = vp != null && vp.getWidth() > 0
                ? vp.getWidth() + VeloMotionSpec.CAROUSEL_GAP_DP * density : 1f;
        if (visual) {
            vp.animate().cancel();
            movedView = vp;
            savedOutline = vp.getOutlineProvider();
            savedClip = vp.getClipToOutline();
            outlineRadius = 0f;
            vp.setOutlineProvider(rounded);
            vp.setClipToOutline(true);
            if (vp.getParent() instanceof View) {
                overlayHost = (View) vp.getParent();
                overlayHost.getOverlay().add(peek);
            }
            host.onCarouselActive(true);
        }
    }

    /** The finger is {@code dx} px from where the swipe started. */
    void drag(float dx) {
        if (!dragging) {
            return;
        }
        int t = ToolbarSwipeController.swipeTargetIndex(host.activeIndex(), host.tabCount(), dx);
        if (t != target) {
            if (prewarmed >= 0 && prewarmed != t) {
                host.unprewarm(prewarmed);
                prewarmed = -1;
            }
            target = t;
            peek.setBitmap(t >= 0 ? host.thumbnail(t) : null, host.pageBackground());
        }
        side = dx < 0f ? 1 : -1;
        float x;
        if (t < 0) {
            View vp = host.viewport();
            float w = vp != null ? vp.getWidth() : 0f;
            x = VeloMotionSpec.rubberBand(dx, w * VeloMotionSpec.CAROUSEL_RUBBER_LIMIT);
        } else {
            x = Math.max(-travel, Math.min(travel, dx));
        }
        offset = x;
        boolean past = t >= 0 && Math.abs(x) >= VeloMotionSpec.CAROUSEL_COMMIT * travel;
        if (past != pastCommit) {
            pastCommit = past;
            View vp = host.viewport();
            if (past && vp != null) {
                vp.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK);
            }
        }
        apply();
    }

    /**
     * The finger lifted ({@code cancelled} = the gesture was taken away). {@code vx} in px/s.
     * Returns true when the swipe goes on to the neighbour tab.
     */
    boolean release(float vx, boolean cancelled) {
        if (!dragging) {
            return false;
        }
        dragging = false;
        boolean commit = !cancelled && VeloMotionSpec.carouselCommits(offset, vx, travel,
                VeloMotionSpec.CAROUSEL_FLING_DP_S * density, target >= 0);
        if (!visual) {
            int t = target;
            reset();
            if (commit) {
                host.commit(t);
            }
            return commit;
        }
        commitOnRest = commit;
        springTo = commit ? -side * travel : 0f;
        float maxV = 8000f * density;
        spring[0] = offset;
        spring[1] = Math.max(-maxV, Math.min(maxV, vx));
        springFromAbove = offset > springTo;
        if (offset == springTo) {
            // already there (e.g. a tap-like release at rest)
            animating = true;
            finishNow();
            return commit;
        }
        if (commit && prewarmed != target && target >= 0) {
            host.prewarm(target);
            prewarmed = target;
        }
        animating = true;
        lastFrameNanos = System.nanoTime();
        View vp = host.viewport();
        if (vp != null) {
            vp.postOnAnimation(frame);
        } else {
            finishNow();
        }
        return commit;
    }

    /** Ends a running spring at its destination right now. */
    void finishNow() {
        if (!animating) {
            return;
        }
        animating = false;
        View vp = host.viewport();
        if (vp != null) {
            vp.removeCallbacks(frame);
        }
        if (commitOnRest && target >= 0) {
            int t = target;
            prewarmed = -1; // it becomes the active tab
            host.commit(t); // the cover shows the same preview the carousel ended on
            reset();
        } else {
            reset();
        }
    }

    /** Drops any carousel state without switching (another switch, fullscreen video, pause...). */
    void abort() {
        if (!dragging && !animating) {
            return;
        }
        dragging = false;
        animating = false;
        View vp = host.viewport();
        if (vp != null) {
            vp.removeCallbacks(frame);
        }
        reset();
    }

    // ------------------------------------------------------------------ frames

    private void step() {
        if (!animating) {
            return;
        }
        long now = System.nanoTime();
        float dt = (now - lastFrameNanos) / 1e9f;
        lastFrameNanos = now;
        VeloMotionSpec.springStep(spring, springTo, VeloMotionSpec.SPRING_STIFFNESS,
                VeloMotionSpec.SPRING_DAMPING_RATIO, dt);
        // never cross to the other side (that neighbour has no preview here) nor past the full travel:
        // reaching either bound ends the motion there instead of bouncing back
        boolean hitBound = VeloMotionSpec.carouselClamp(spring, springTo, springFromAbove, travel);
        offset = spring[0];
        apply();
        if (hitBound || VeloMotionSpec.springSettled(spring[0], spring[1], springTo)) {
            finishNow();
            return;
        }
        View vp = host.viewport();
        if (vp != null && vp.isAttachedToWindow()) {
            vp.postOnAnimation(frame);
        } else {
            finishNow();
        }
    }

    private void apply() {
        float p = Math.min(1f, Math.abs(offset) / travel);
        if (visual) {
            View vp = host.viewport();
            if (vp != null) {
                float s = VeloMotionSpec.carouselScale(p);
                vp.setTranslationX(offset);
                vp.setScaleX(s);
                vp.setScaleY(s);
                float r = 18f * density * Math.min(1f, (1f - s) / VeloMotionSpec.CAROUSEL_SCALE_DROP);
                if (Math.abs(r - outlineRadius) > 0.5f) {
                    outlineRadius = r;
                    vp.invalidateOutline();
                }
                if (target >= 0) {
                    float left = vp.getLeft() + offset + side * travel;
                    peek.setFrame(left, vp.getTop() + vp.getTranslationY(), vp.getWidth(), vp.getHeight(), s,
                            outlineRadius);
                } else {
                    peek.hide();
                }
            }
        }
        if (target >= 0 && p >= VeloMotionSpec.CAROUSEL_PREWARM && prewarmed != target) {
            host.prewarm(target);
            prewarmed = target;
        }
        // without motion the capsule stays still too (the switch happens on release)
        host.onProgress(visual ? target : -1, visual && target >= 0 ? p : 0f);
    }

    private void reset() {
        View vp = movedView;
        if (vp != null) {
            vp.setTranslationX(0f);
            vp.setScaleX(1f);
            vp.setScaleY(1f);
            vp.setOutlineProvider(savedOutline);
            vp.setClipToOutline(savedClip);
            vp.invalidateOutline();
        }
        movedView = null;
        savedOutline = null;
        if (overlayHost != null) {
            overlayHost.getOverlay().remove(peek);
            overlayHost = null;
        }
        peek.setBitmap(null, 0);
        if (prewarmed >= 0 && prewarmed != host.activeIndex()) {
            host.unprewarm(prewarmed);
        }
        prewarmed = -1;
        if (visual) {
            host.onCarouselActive(false);
        }
        visual = false;
        target = -1;
        offset = 0f;
        side = 0;
        host.onProgress(-1, 0f);
    }

    private final ViewOutlineProvider rounded = new ViewOutlineProvider() {
        @Override
        public void getOutline(View view, Outline outline) {
            outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), outlineRadius);
        }
    };

    // ------------------------------------------------------------------ the neighbour's preview

    /** The neighbour tab: its preview at the page's width (top aligned) on the page colour, rounded. */
    static final class Peek extends Drawable {
        private final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint img = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final Matrix matrix = new Matrix();
        private final Path clip = new Path();
        private Bitmap bitmap;
        private boolean shown = false;
        private float left;
        private float top;
        private float w;
        private float h;
        private float scale = 1f;
        private float radius = -1f;

        void setBitmap(Bitmap b, int background) {
            bitmap = b != null && !b.isRecycled() ? b : null;
            bg.setColor(background);
            radius = -1f;
            invalidateSelf();
        }

        void hide() {
            if (shown) {
                shown = false;
                invalidateSelf();
            }
        }

        void setFrame(float left, float top, float w, float h, float scale, float radius) {
            boolean sizeChanged = w != this.w || h != this.h;
            this.left = left;
            this.top = top;
            this.w = w;
            this.h = h;
            this.scale = scale;
            shown = true;
            if (sizeChanged || Math.abs(radius - this.radius) > 0.5f) {
                this.radius = radius;
                clip.reset();
                clip.addRoundRect(0f, 0f, w, h, radius, radius, Path.Direction.CW);
            }
            if (bitmap != null && bitmap.getWidth() > 0) {
                float s = w / bitmap.getWidth();
                matrix.setScale(s, s);
            }
            // the overlay host may be large: invalidating our bounds is enough
            setBounds(Math.round(left - w), Math.round(top), Math.round(left + 2 * w), Math.round(top + h));
            invalidateSelf();
        }

        @Override
        public void draw(Canvas canvas) {
            if (!shown || w <= 0f || h <= 0f) {
                return;
            }
            int save = canvas.save();
            canvas.translate(left, top);
            canvas.scale(scale, scale, w / 2f, h / 2f);
            canvas.clipPath(clip);
            canvas.drawRect(0f, 0f, w, h, bg);
            if (bitmap != null && !bitmap.isRecycled()) {
                canvas.drawBitmap(bitmap, matrix, img);
            }
            canvas.restoreToCount(save);
        }

        @Override
        public void setAlpha(int alpha) {
            bg.setAlpha(alpha);
            img.setAlpha(alpha);
        }

        @Override
        public void setColorFilter(ColorFilter cf) {
            img.setColorFilter(cf);
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }
}
