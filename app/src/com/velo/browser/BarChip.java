package com.velo.browser;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.RippleDrawable;

/**
 * 1.3.0: the toolbar button look. A round disc centred in the button, whatever the button's size:
 * a frosted tone of the bar's ink colour with a thin light rim (recoloured each frame while the bar fades
 * to a page colour, no allocation), or for the menu button a blue-to-violet gradient with a soft halo.
 */
final class BarChip extends Drawable {

    /** Light bars: brand blue to violet; dark bars and incognito: the lighter pair. */
    static final int[] HERO_LIGHT = {0xFF3557E8, 0xFF8B5CF6};
    static final int[] HERO_DARK = {0xFF93A9FF, 0xFFC4A5FF};
    static final int HERO_ICON_LIGHT = 0xFFFFFFFF;
    static final int HERO_ICON_DARK = 0xFF0D1330;

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint halo = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float diameter;
    private final float haloPx;
    private int[] gradient;
    private boolean reserveHalo;
    private int appliedAlpha = 255;

    private BarChip(Context ctx, float diameterDp) {
        float d = ctx.getResources().getDisplayMetrics().density;
        diameter = diameterDp * d;
        haloPx = 2.5f * d;
        fill.setStyle(Paint.Style.FILL);
        rim.setStyle(Paint.Style.STROKE);
        rim.setStrokeWidth(Math.max(1f, 0.9f * d));
        halo.setStyle(Paint.Style.FILL);
    }

    /** Frosted disc in the bar's ink colour {@code fg}. */
    static BarChip tone(Context ctx, int fg) {
        BarChip c = new BarChip(ctx, 40f);
        c.setInk(fg);
        return c;
    }

    /** Gradient disc for the main button. */
    static BarChip hero(Context ctx, boolean dark) {
        BarChip c = new BarChip(ctx, 38f);
        c.gradient = dark ? HERO_DARK : HERO_LIGHT;
        c.reserveHalo = true;
        c.halo.setColor((c.gradient[1] & 0x00FFFFFF) | 0x2E000000);
        c.rim.setColor(dark ? 0x33FFFFFF : 0x40FFFFFF);
        return c;
    }

    /** Pure rule (unit-tested): ink tones for the frosted disc — {fill, rim}. */
    static int[] toneColors(int fg) {
        int rgb = fg & 0x00FFFFFF;
        return new int[]{rgb | 0x17000000, rgb | 0x24000000};
    }

    /** Recolours the frosted disc; cheap enough for every frame of a bar colour fade. */
    void setInk(int fg) {
        if (gradient != null) {
            return;
        }
        int[] t = toneColors(fg);
        if (fill.getColor() != t[0] || rim.getColor() != t[1]) {
            fill.setColor(t[0]);
            rim.setColor(t[1]);
            invalidateSelf();
        }
    }

    /** Ripple clipped to the disc. */
    static Drawable pressable(Context ctx, BarChip content, boolean dark) {
        BarChip mask = new BarChip(ctx, content.diameter / ctx.getResources().getDisplayMetrics().density);
        mask.reserveHalo = content.reserveHalo;
        mask.fill.setColor(0xFFFFFFFF);
        mask.rim.setColor(0);
        return new RippleDrawable(ColorStateList.valueOf(dark ? 0x33FFFFFF : 0x221F1F1F), content, mask);
    }

    @Override
    protected void onBoundsChange(Rect b) {
        super.onBoundsChange(b);
        if (gradient != null && !b.isEmpty()) {
            float r = radius(b);
            float cx = b.exactCenterX();
            float cy = b.exactCenterY();
            fill.setShader(new LinearGradient(cx - r, cy - r, cx + r, cy + r, gradient[0], gradient[1],
                    Shader.TileMode.CLAMP));
        }
    }

    /** Pure radius rule: only hero discs reserve outer halo room; tone discs keep their full diameter. */
    static float discRadius(int width, int height, float diameter, float haloPx, boolean hasHalo) {
        float room = Math.min(width, height) - (hasHalo ? 2f * haloPx : 0f);
        return Math.max(1f, Math.min(diameter, room) / 2f);
    }

    private float radius(Rect b) {
        return discRadius(b.width(), b.height(), diameter, haloPx, reserveHalo);
    }

    @Override
    public void draw(Canvas canvas) {
        Rect b = getBounds();
        if (b.isEmpty()) {
            return;
        }
        float r = radius(b);
        float cx = b.exactCenterX();
        float cy = b.exactCenterY();
        if (gradient != null) {
            canvas.drawCircle(cx, cy, r + haloPx, halo);
        }
        canvas.drawCircle(cx, cy, r, fill);
        if (rim.getColor() != 0) {
            canvas.drawCircle(cx, cy, r - rim.getStrokeWidth() / 2f, rim);
        }
    }

    @Override
    public void setAlpha(int alpha) {
        // the disc's own tones carry its translucency; skip redundant invalidations when unchanged
        if (alpha != appliedAlpha) {
            appliedAlpha = alpha;
            invalidateSelf();
        }
    }

    @Override
    public void setColorFilter(ColorFilter cf) {
        fill.setColorFilter(cf);
        invalidateSelf();
    }

    @Override
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}
