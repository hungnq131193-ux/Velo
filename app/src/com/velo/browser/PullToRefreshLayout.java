package com.velo.browser;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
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

    // Photon core spinner (1.1.3): halo, two converging arcs, armed flash, release shockwave.
    private final Paint haloPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint corePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint armPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF arcBounds2 = new RectF();
    private boolean photon = false;
    private int photonColor = 0;
    private boolean armed = false;
    private long armedAt = -1L;
    private VeloActionLight.Shockwave shock;

    private Callback callback;

    /** (1.1.7) Ads / trackers blocked on the page's site, for the shield satellites. */
    public interface ShieldCounter {
        int blockedHere();
    }

    private ShieldCounter shieldCounter;
    private final Paint satPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF labelBox = new RectF();
    private int sats = 0;
    private long pullStartMs = 0L;
    private String counterLabel;
    private float counterWidth = 0f;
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
        labelPaint.setTextSize(11.5f * density);
        labelPaint.setTextAlign(Paint.Align.CENTER);
        labelPaint.setFakeBoldText(true);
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

    public void setShieldCounter(ShieldCounter counter) {
        this.shieldCounter = counter;
    }

    /** (1.1.7) A pull starts: one satellite per blocked ad of this site orbits the core (Hiệu ứng sáng tạo). */
    private void armSatellites() {
        int n = 0;
        if (shieldCounter != null && VeloPlayFx.on(getContext())) {
            n = Math.max(0, shieldCounter.blockedHere());
        }
        sats = PlayFxSpec.satellites(n);
        pullStartMs = SystemClock.uptimeMillis();
        if (n > 0) {
            counterLabel = "Đã chặn " + n + " quảng cáo & theo dõi";
            counterWidth = labelPaint.measureText(counterLabel);
        } else {
            counterLabel = null;
        }
    }

    public void applyTheme(boolean incognito) {
        Context ctx = getContext();
        discFillPaint.setColor(VeloTheme.surfaceElevated(ctx, incognito));
        discBorderPaint.setColor(VeloTheme.divider(ctx, incognito));
        int acc = VeloTheme.accent(ctx, incognito);
        arcPaint.setColor(acc);
        arrowPaint.setColor(acc);
        satPaint.setColor(acc);
        labelPaint.setColor(acc);
        photon = VeloActionLight.enabled(ctx);
        if (photon && photonColor != acc) {
            photonColor = acc;
            haloPaint.setShader(new RadialGradient(0f, 0f, 1f,
                    new int[]{VeloActionLight.withAlpha(acc, 0x90), VeloActionLight.withAlpha(acc, 0x30),
                            VeloActionLight.withAlpha(acc, 0)},
                    new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
            corePaint.setShader(new RadialGradient(0f, 0f, 1f,
                    new int[]{0xFFFFFFFF, VeloActionLight.withAlpha(acc, 0xC0), VeloActionLight.withAlpha(acc, 0)},
                    new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
            armPaint.setStyle(Paint.Style.STROKE);
            armPaint.setStrokeWidth(1.6f * density);
            armPaint.setColor(acc);
        }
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
                    armSatellites();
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
                    fireShockwave(finalOffset);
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
        sats = 0;
        counterLabel = null;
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
            boolean nowArmed = shouldTriggerRefresh(next, triggerOffsetPx);
            if (nowArmed && !armed) {
                armedAt = SystemClock.uptimeMillis(); // charged: a short flash on the core
            }
            armed = nowArmed;
            invalidate();
        }
    }

    /** Released past the threshold: a thin ring of light opens across the page from the core. */
    private void fireShockwave(float offset) {
        if (!photon || getWidth() == 0) {
            return;
        }
        if (shock == null) {
            shock = VeloActionLight.attach(this, new VeloActionLight.Shockwave(getContext()));
        }
        VeloActionLight.fit(this, shock);
        float cy = -circleRadiusPx + offset;
        shock.fire(getWidth() * 0.5f, cy, photonColor, getWidth() * 0.62f);
        shock.fire(getWidth() * 0.5f, cy, photonColor, getWidth() * 0.4f, 90L, false);
    }

    private void resetTouchTracking() {
        activePointerId = MotionEvent.INVALID_POINTER_ID;
        fingerDown = false;
        overscrollArmed = false;
        abandoned = false;
        lastMoveDownward = false;
        multiTouchAborted = false;
        dragging = false;
        armed = false;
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
        if (photon && photonColor != 0) {
            drawPhotonCore(canvas, cx, cy, progress, alpha);
            drawSatellites(canvas, cx, cy, progress, alpha);
            return;
        }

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
        drawSatellites(canvas, cx, cy, progress, alpha);
    }

    /**
     * (1.1.7) "Vệ tinh hút tracker": shield dots orbit the core while pulling; on release they spiral in
     * (460 ms) and a small "Đã chặn N quảng cáo & theo dõi" label (count of the page now shown, 1.2.1) shows under the core for 1.4 s.
     */
    private void drawSatellites(Canvas canvas, float cx, float cy, float progress, int alpha) {
        if (sats <= 0 && counterLabel == null) {
            return;
        }
        long now = SystemClock.uptimeMillis();
        boolean again = false;
        float k = refreshing ? PlayFxSpec.absorb(now - spinStartUptimeMs) : 0f;
        if (sats > 0 && k < 1f) {
            float r = PlayFxSpec.satRadius(arcRadiusPx * 1.9f, refreshing ? 1f : progress) * (1f - k);
            float dot = 2.2f * density * (1f - 0.5f * k);
            satPaint.setAlpha(Math.round(alpha * (1f - 0.6f * k)));
            long t = now - pullStartMs;
            for (int i = 0; i < sats; i++) {
                double a = Math.toRadians(PlayFxSpec.satAngle(i, sats, t) + 220f * k);
                canvas.drawCircle(cx + (float) Math.cos(a) * r, cy + (float) Math.sin(a) * r, dot, satPaint);
            }
            again = true;
        }
        if (refreshing && counterLabel != null) {
            long tc = now - spinStartUptimeMs;
            if (tc < PlayFxSpec.COUNTER_MS) {
                float a = tc < 200L ? tc / 200f
                        : (tc > PlayFxSpec.COUNTER_MS - 300L ? (PlayFxSpec.COUNTER_MS - tc) / 300f : 1f);
                float ty = cy + circleRadiusPx + 18f * density;
                float pad = 8f * density;
                labelBox.set(cx - counterWidth / 2f - pad, ty - 13f * density, cx + counterWidth / 2f + pad,
                        ty + 5f * density);
                int fillAlpha = discFillPaint.getAlpha();
                discFillPaint.setAlpha(Math.round(235f * a));
                canvas.drawRoundRect(labelBox, 9f * density, 9f * density, discFillPaint);
                discFillPaint.setAlpha(fillAlpha);
                labelPaint.setAlpha(Math.round(255f * a));
                canvas.drawText(counterLabel, cx, ty, labelPaint);
                again = true;
            } else {
                counterLabel = null;
            }
        }
        if (again && isShown()) {
            postInvalidateOnAnimation();
        }
    }

    /**
     * Photon core: a halo that brightens with the pull, two light arcs that spiral in toward the core as the
     * pull charges, a flash when the threshold is reached, and counter-rotating arcs while refreshing.
     */
    private void drawPhotonCore(Canvas canvas, float cx, float cy, float progress, int alpha) {
        long now = SystemClock.uptimeMillis();
        float level = refreshing ? 1f : progress;
        boolean again = refreshing;
        // halo
        int hs = canvas.save();
        float hr = circleRadiusPx * (1.1f + 0.9f * level);
        if (refreshing) {
            hr *= 1f + 0.08f * (float) Math.sin((now - spinStartUptimeMs) / 160.0);
        }
        canvas.translate(cx, cy);
        canvas.scale(hr, hr);
        haloPaint.setAlpha(Math.round(alpha * (0.35f + 0.65f * level)));
        canvas.drawCircle(0f, 0f, 1f, haloPaint);
        canvas.restoreToCount(hs);
        // glass disc
        discFillPaint.setAlpha(Math.round(230f * Math.min(1f, alpha / 255f)));
        canvas.drawCircle(cx, cy, circleRadiusPx * 0.86f, discFillPaint);
        discBorderPaint.setAlpha(alpha);
        canvas.drawCircle(cx, cy, circleRadiusPx * 0.86f, discBorderPaint);
        // two symmetric arcs: wide and faint far out, converging to the core as the pull charges
        arcPaint.setAlpha(refreshing ? 255 : alpha);
        float r1;
        float start;
        float sweep;
        if (refreshing) {
            long el = now - spinStartUptimeMs;
            r1 = arcRadiusPx;
            start = (el * 0.42f) % 360f;
            sweep = 70f + 40f * (float) Math.sin(el / 210.0);
        } else {
            r1 = arcRadiusPx * (1.75f - 0.75f * progress);
            start = -90f + progress * 270f;
            sweep = 30f + progress * 95f;
        }
        arcBounds.set(cx - r1, cy - r1, cx + r1, cy + r1);
        canvas.drawArc(arcBounds, start, sweep, false, arcPaint);
        canvas.drawArc(arcBounds, start + 180f, sweep, false, arcPaint);
        if (refreshing) {
            float r2 = arcRadiusPx * 0.55f;
            arcBounds2.set(cx - r2, cy - r2, cx + r2, cy + r2);
            armPaint.setAlpha(200);
            float s2 = 360f - ((now - spinStartUptimeMs) * 0.6f) % 360f;
            canvas.drawArc(arcBounds2, s2, 90f, false, armPaint);
            canvas.drawArc(arcBounds2, s2 + 180f, 90f, false, armPaint);
        }
        // core
        int cs = canvas.save();
        float cr = arcRadiusPx * (0.25f + 0.35f * level);
        canvas.translate(cx, cy);
        canvas.scale(cr, cr);
        corePaint.setAlpha(Math.round(alpha * (0.4f + 0.6f * level)));
        canvas.drawCircle(0f, 0f, 1f, corePaint);
        canvas.restoreToCount(cs);
        // armed flash: one bright ring when the pull is charged
        if (armedAt >= 0) {
            long t = now - armedAt;
            if (t > VeloMotionSpec.TOGGLE_PULSE_MS) {
                armedAt = -1L;
            } else {
                float f = VeloMotionSpec.attackDecay(t, 50L, VeloMotionSpec.TOGGLE_PULSE_MS - 50L);
                armPaint.setAlpha(Math.round(255f * f));
                canvas.drawCircle(cx, cy, circleRadiusPx * (0.9f + 0.35f * (t / (float) VeloMotionSpec.TOGGLE_PULSE_MS)),
                        armPaint);
                again = true;
            }
        }
        if (again && isShown()) {
            postInvalidateOnAnimation();
        }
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
