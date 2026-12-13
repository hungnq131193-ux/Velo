package com.netease.cloudmusic;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.View;

/**
 * (1.1.6) The storage gauge of Settings: a glass tank of coloured liquid. Its width is the page-cache
 * limit, the liquid is what is used now (green → amber → red). When the level changes the surface
 * sloshes and bubbles rise, then it settles flat and the view stops drawing; "Dọn ngay" drains it.
 * Allocates nothing per frame; still when motion is off.
 */
final class SettingsTank extends View {

    private static final long SETTLE_MS = 2400L;
    private static final int BUBBLES = 9;

    private final float density;
    private final boolean dark;
    private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint liquid = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint gloss = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bubble = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path wave = new Path();
    private final Path clip = new Path();
    private final RectF box = new RectF();
    private final float[] bx = new float[BUBBLES];
    private final float[] bSpeed = new float[BUBBLES];
    private final float[] bSize = new float[BUBBLES];

    private float level;
    private float from;
    private float target;
    private int color;
    private long changeAt;
    private boolean measured;
    private int shaderW = -1;
    private int shaderColor;

    SettingsTank(Context ctx, boolean incognito) {
        super(ctx);
        density = ctx.getResources().getDisplayMetrics().density;
        dark = VeloTheme.isDark(ctx, incognito);
        track.setColor(VeloTheme.omniboxBg(ctx, incognito));
        gloss.setColor(dark ? 0x22FFFFFF : 0x55FFFFFF);
        bubble.setStyle(Paint.Style.STROKE);
        bubble.setStrokeWidth(1.2f * density);
        bubble.setColor(0xB3FFFFFF);
        rim.setStyle(Paint.Style.STROKE);
        rim.setStrokeWidth(1f * density);
        rim.setColor(dark ? 0x26FFFFFF : 0x1A000000);
        color = VeloCacheJanitor.levelColor(0f);
        for (int i = 0; i < BUBBLES; i++) {
            bx[i] = (i * 0.618f) % 1f;
            bSpeed[i] = 0.6f + ((i * 37) % 10) / 10f;
            bSize[i] = (1.6f + (i % 3)) * density;
        }
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
    }

    /** Fill 0..1 of the limit (more than 1 shows full + red). */
    void setLevel(float fill, CharSequence description) {
        float f = Math.max(0f, Math.min(1f, fill));
        color = VeloCacheJanitor.levelColor(fill);
        setContentDescription(description);
        if (!VeloMotion.enabled(getContext())) {
            level = from = target = f;
            measured = true;
            changeAt = 0L;
            invalidate();
            return;
        }
        from = measured ? level : 0f; // first reading pours in from empty
        measured = true;
        target = f;
        changeAt = SystemClock.uptimeMillis();
        postInvalidateOnAnimation();
    }

    @Override
    protected void onMeasure(int wSpec, int hSpec) {
        setMeasuredDimension(getDefaultSize(getSuggestedMinimumWidth(), wSpec),
                resolveSize(Math.round(30f * density), hSpec));
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        float r = h / 2f;
        box.set(0, 0, w, h);
        clip.reset();
        clip.addRoundRect(box, r, r, Path.Direction.CW);
    }

    @Override
    protected void onDetachedFromWindow() {
        changeAt = 0L;
        level = target;
        super.onDetachedFromWindow();
    }

    @Override
    protected void onDraw(Canvas c) {
        int w = getWidth();
        int h = getHeight();
        if (w == 0 || h == 0) {
            return;
        }
        float r = h / 2f;
        c.drawRoundRect(box, r, r, track);
        long now = SystemClock.uptimeMillis();
        float t = changeAt == 0L ? 1f : Math.min(1f, (now - changeAt) / (float) SETTLE_MS);
        // the level glides in the first 40 % of the settle time, the slosh dies out over all of it
        float move = Math.min(1f, t / 0.4f);
        move = 1f - (1f - move) * (1f - move) * (1f - move);
        level = from + (target - from) * move;
        float amp = (1f - t) * (1f - t) * 7f * density * Math.min(1f, 0.25f + Math.abs(target - from) * 3f);
        float phase = (now % 100000L) / 1000f * 7f;

        if (shaderW != w || shaderColor != color) {
            shaderW = w;
            shaderColor = color;
            liquid.setShader(new LinearGradient(0, 0, 0, h, PageTint.blend(color, 0xFFFFFFFF, 0.28f),
                    PageTint.blend(color, 0xFF000000, 0.18f), Shader.TileMode.CLAMP));
        }
        c.save();
        c.clipPath(clip);
        float edge = level * w;
        if (edge > 0.5f) {
            wave.rewind();
            wave.moveTo(0, 0);
            int steps = 10;
            for (int i = 0; i <= steps; i++) {
                float y = h * i / (float) steps;
                float x = edge + amp * (float) Math.sin(y / h * 6.283f * 1.2f + phase);
                wave.lineTo(Math.max(0f, x), y);
            }
            wave.lineTo(0, h);
            wave.close();
            c.drawPath(wave, liquid);
            if (t < 1f && edge > 12f * density) {
                bubble.setAlpha(Math.round(180 * (1f - t)));
                for (int i = 0; i < BUBBLES; i++) {
                    float y = h - ((t * bSpeed[i] * 2.2f + bx[(i + 3) % BUBBLES]) % 1f) * h;
                    float x = bx[i] * (edge - 8f * density) + 4f * density;
                    c.drawCircle(x, y, bSize[i], bubble);
                }
            }
        }
        // glass highlight across the top third
        c.drawRect(r * 0.6f, h * 0.16f, w - r * 0.6f, h * 0.30f, gloss);
        c.restore();
        c.drawRoundRect(box, r, r, rim);
        if (t < 1f) {
            postInvalidateOnAnimation();
        } else {
            changeAt = 0L;
        }
    }
}
