package com.netease.cloudmusic;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.widget.FrameLayout;

/**
 * Pure Android SDK Material 3 Pull-to-Refresh container.
 * Draws the floating refresh spinner directly in {@link #dispatchDraw(Canvas)} (zero extra child views,
 * zero layout passes during drag, and zero idle CPU/timers when not refreshing).
 */
public final class PullToRefreshLayout extends FrameLayout {

    private static final long MAX_REFRESH_SPIN_MS = 8_000L;

    public interface Callback {
        boolean canStartRefresh();
        boolean canActiveContentScrollUp();
        void onRefreshTriggered();
    }

    private final float density;
    private final float maxOffsetPx;
    private final float triggerOffsetPx;
    private final float reverseCancelPx;
    private final float restedRefreshOffsetPx;
    private final float circleRadiusPx;
    private final float arcRadiusPx;

    private final Paint discFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint discBorderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint arcPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint arrowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF arcBounds = new RectF();
    private final Path arrowPath = new Path();

    private Callback callback;
    private float currentOffsetPx = 0f;
    private boolean refreshing = false;
    private long spinStartUptimeMs = 0L;
    private ValueAnimator settleAnimator;

    private int activePointerId = MotionEvent.INVALID_POINTER_ID;
    private float downX = 0f;
    private float downY = 0f;
    private float lastY = 0f;
    private float anchorY = 0f;
    private float peakY = 0f;
    private boolean fingerDown = false;
    private boolean overscrollArmed = false;
    private boolean abandoned = false;
    private boolean lastMoveDownward = false;
    private boolean multiTouchAborted = false;
    private boolean dragging = false;

    private final Runnable safetyStopRunnable = new Runnable() {
        @Override
        public void run() {
            if (refreshing) {
                setRefreshing(false);
            }
        }
    };

    public PullToRefreshLayout(Context context) {
        super(context);
        this.density = context.getResources().getDisplayMetrics().density;
        this.maxOffsetPx = 128f * density;
        this.triggerOffsetPx = 76f * density;
        this.reverseCancelPx = 14f * density;
        this.restedRefreshOffsetPx = 58f * density;
        this.circleRadiusPx = 19f * density;
        this.arcRadiusPx = 9.5f * density;

        discFillPaint.setStyle(Paint.Style.FILL);
        discBorderPaint.setStyle(Paint.Style.STROKE);
        discBorderPaint.setStrokeWidth(Math.max(1f, 1f * density));
        shadowPaint.setStyle(Paint.Style.FILL);
        shadowPaint.setColor(0x22000000);

        arcPaint.setStyle(Paint.Style.STROKE);
        arcPaint.setStrokeCap(Paint.Cap.ROUND);
        arcPaint.setStrokeWidth(2.4f * density);

        arrowPaint.setStyle(Paint.Style.FILL);
        applyTheme(false);
    }

    public static float computeDragOffsetPx(float dyPx, float touchSlopPx, float maxOffsetPx) {
        if (dyPx <= touchSlopPx || maxOffsetPx <= 0f) {
            return 0f;
        }
        float over = dyPx - touchSlopPx;
        return Math.min(maxOffsetPx, over * 0.48f);
    }

    public static boolean isEligibleVerticalPull(float dxPx, float dyPx, float touchSlopPx,
                                                 int pointerCount, boolean movedUpward,
                                                 boolean childCanScrollUp) {
        if (pointerCount != 1 || movedUpward || childCanScrollUp) {
            return false;
        }
        return dyPx > touchSlopPx * 1.25f && Math.abs(dyPx) > Math.abs(dxPx) * 1.45f;
    }

    public static boolean shouldTriggerRefresh(float dragOffsetPx, float triggerThresholdPx) {
        return triggerThresholdPx > 0f && dragOffsetPx >= triggerThresholdPx;
    }

    public void setCallback(Callback callback) {
        this.callback = callback;
    }

    public void applyTheme(boolean incognito) {
        Context ctx = getContext();
        discFillPaint.setColor(VeloTheme.surfaceElevated(ctx, incognito));
        discBorderPaint.setColor(VeloTheme.divider(ctx, incognito));
        int acc = VeloTheme.accent(ctx, incognito);
        arcPaint.setColor(acc);
        arrowPaint.setColor(acc);
        if (currentOffsetPx > 0f || refreshing) {
            invalidate();
        }
    }

    public boolean isRefreshing() {
        return refreshing;
    }

    public void setRefreshing(boolean nextRefreshing) {
        removeCallbacks(safetyStopRunnable);
        if (this.refreshing == nextRefreshing) {
            if (!nextRefreshing && currentOffsetPx > 0f) {
                animateOffsetTo(0f);
            }
            return;
        }
        this.refreshing = nextRefreshing;
        this.dragging = false;
        if (nextRefreshing) {
            spinStartUptimeMs = SystemClock.uptimeMillis();
            animateOffsetTo(restedRefreshOffsetPx);
            postDelayed(safetyStopRunnable, MAX_REFRESH_SPIN_MS);
            invalidate();
        } else {
            animateOffsetTo(0f);
        }
    }

    /**
     * Called by the page WebView from onOverScrolled: the page itself did not use the last scroll
     * delta at its top edge (inner scroll boxes, maps, chat lists and pages with
     * overscroll-behavior never report this). Only then may a downward finger move become a pull.
     */
    public void onContentOverscrolledTop() {
        if (fingerDown && !multiTouchAborted && !abandoned && !dragging && lastMoveDownward) {
            overscrollArmed = true;
        }
    }

    /**
     * Touches are only observed here, never stolen from the page: the WebView keeps receiving the
     * whole gesture, so swiping back up simply scrolls the page and cancels the pull.
     */
    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        observeTouch(ev);
        return super.dispatchTouchEvent(ev);
    }

    private void observeTouch(MotionEvent ev) {
        int action = ev.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            resetTouchTracking();
            fingerDown = true;
            activePointerId = ev.getPointerId(0);
            downX = ev.getX(0);
            downY = ev.getY(0);
            lastY = downY;
            // Like Chrome: a gesture that starts below the top only scrolls, even if it reaches the top.
            if (refreshing || callback == null || !callback.canStartRefresh()
                    || callback.canActiveContentScrollUp()) {
                abandoned = true;
            }
            return;
        }
        if (!fingerDown) {
            return;
        }
        switch (action) {
            case MotionEvent.ACTION_POINTER_DOWN:
                multiTouchAborted = true;
                abandonPull();
                return;
            case MotionEvent.ACTION_MOVE: {
                if (multiTouchAborted || abandoned) {
                    return;
                }
                int idx = ev.findPointerIndex(activePointerId);
                if (idx < 0) {
                    return;
                }
                float y = ev.getY(idx);
                float stepY = y - lastY;
                if (Math.abs(stepY) >= 0.5f) {
                    lastMoveDownward = stepY > 0f;
                }
                lastY = y;
                if (!dragging) {
                    if (!overscrollArmed) {
                        return;
                    }
                    if (refreshing || callback == null || !callback.canStartRefresh()
                            || callback.canActiveContentScrollUp()) {
                        abandoned = true;
                        return;
                    }
                    float dx = ev.getX(idx) - downX;
                    if (Math.abs(dx) > Math.abs(y - downY) * 1.2f) {
                        abandoned = true;
                        return;
                    }
                    dragging = true;
                    anchorY = y;
                    peakY = y;
                    return;
                }
                if (y > peakY) {
                    peakY = y;
                }
                if (isPullReversed(peakY - y, reverseCancelPx)) {
                    abandonPull();
                    return;
                }
                updateDragOffset(y - anchorY);
                return;
            }
            case MotionEvent.ACTION_UP: {
                boolean wasDragging = dragging && !multiTouchAborted && !abandoned;
                float finalOffset = currentOffsetPx;
                resetTouchTracking();
                if (wasDragging && !refreshing && callback != null
                        && shouldTriggerRefresh(finalOffset, triggerOffsetPx)) {
                    setRefreshing(true);
                    callback.onRefreshTriggered();
                } else if (currentOffsetPx > 0f && !refreshing) {
                    animateOffsetTo(0f);
                }
                return;
            }
            case MotionEvent.ACTION_CANCEL:
                resetTouchTracking();
                if (currentOffsetPx > 0f && !refreshing) {
                    animateOffsetTo(0f);
                }
                return;
            default:
        }
    }

    /** A pull is dropped as soon as the finger comes back up by more than {@code cancelPx}. */
    public static boolean isPullReversed(float backFromPeakPx, float cancelPx) {
        return cancelPx > 0f && backFromPeakPx > cancelPx;
    }

    private void abandonPull() {
        abandoned = true;
        overscrollArmed = false;
        if (dragging) {
            dragging = false;
            if (!refreshing && currentOffsetPx > 0f) {
                animateOffsetTo(0f);
            }
        }
    }

    private void updateDragOffset(float dy) {
        float next = computeDragOffsetPx(dy, 0f, maxOffsetPx);
        if (Math.abs(next - currentOffsetPx) >= 0.5f) {
            currentOffsetPx = next;
            invalidate();
        }
    }

    private void resetTouchTracking() {
        activePointerId = MotionEvent.INVALID_POINTER_ID;
        fingerDown = false;
        overscrollArmed = false;
        abandoned = false;
        lastMoveDownward = false;
        multiTouchAborted = false;
        dragging = false;
    }

    private void cancelSettleAnimator() {
        if (settleAnimator != null) {
            settleAnimator.cancel();
            settleAnimator = null;
        }
    }

    private void animateOffsetTo(final float targetPx) {
        cancelSettleAnimator();
        if (Math.abs(currentOffsetPx - targetPx) < 1f || !isAttachedToWindow()) {
            currentOffsetPx = targetPx;
            invalidate();
            return;
        }
        ValueAnimator anim = ValueAnimator.ofFloat(currentOffsetPx, targetPx);
        anim.setDuration(170L);
        anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator animation) {
                currentOffsetPx = ((Float) animation.getAnimatedValue()).floatValue();
                invalidate();
            }
        });
        settleAnimator = anim;
        anim.start();
    }

    @Override
    protected void dispatchDraw(Canvas canvas) {
        super.dispatchDraw(canvas);
        if (currentOffsetPx <= 0.5f && !refreshing) {
            return;
        }
        float cx = getWidth() * 0.5f;
        float cy = -circleRadiusPx + currentOffsetPx;
        float progress = Math.min(1f, currentOffsetPx / Math.max(1f, triggerOffsetPx));
        int alpha = Math.min(255, Math.max(90, Math.round(255f * Math.min(1f, currentOffsetPx / (28f * density)))));

        canvas.save();
        shadowPaint.setAlpha(Math.min(42, alpha / 5));
        canvas.drawCircle(cx, cy + 1.8f * density, circleRadiusPx + 0.8f * density, shadowPaint);
        discFillPaint.setAlpha(255);
        discBorderPaint.setAlpha(alpha);
        canvas.drawCircle(cx, cy, circleRadiusPx, discFillPaint);
        canvas.drawCircle(cx, cy, circleRadiusPx, discBorderPaint);

        arcPaint.setAlpha(refreshing ? 255 : alpha);
        arrowPaint.setAlpha(refreshing ? 255 : alpha);
        arcBounds.set(cx - arcRadiusPx, cy - arcRadiusPx, cx + arcRadiusPx, cy + arcRadiusPx);

        if (refreshing) {
            long elapsed = SystemClock.uptimeMillis() - spinStartUptimeMs;
            float startAngle = (elapsed * 0.36f) % 360f;
            float sweep = 250f;
            canvas.drawArc(arcBounds, startAngle, sweep, false, arcPaint);
            if (isShown()) {
                postInvalidateOnAnimation();
            }
        } else {
            float startAngle = -90f + progress * 190f;
            float sweep = Math.max(36f, progress * 275f);
            canvas.drawArc(arcBounds, startAngle, sweep, false, arcPaint);
            drawArrowHead(canvas, cx, cy, startAngle + sweep);
        }
        canvas.restore();
    }

    private void drawArrowHead(Canvas canvas, float cx, float cy, float endAngleDeg) {
        float tipSize = 4.2f * density;
        arrowPath.reset();
        arrowPath.moveTo(arcRadiusPx - tipSize * 0.85f, 0f);
        arrowPath.lineTo(arcRadiusPx + tipSize * 0.85f, 0f);
        arrowPath.lineTo(arcRadiusPx, tipSize * 1.15f);
        arrowPath.close();

        canvas.save();
        canvas.translate(cx, cy);
        canvas.rotate(endAngleDeg);
        canvas.drawPath(arrowPath, arrowPaint);
        canvas.restore();
    }

    @Override
    protected void onDetachedFromWindow() {
        removeCallbacks(safetyStopRunnable);
        cancelSettleAnimator();
        refreshing = false;
        currentOffsetPx = 0f;
        super.onDetachedFromWindow();
    }
}
