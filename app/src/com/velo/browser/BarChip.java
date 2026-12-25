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
 * The toolbar button look: a round disc centred in the button, whatever the button's size. Default look: a frosted
 * tone of the bar's ink colour with a thin light rim, or for the menu button a blue-to-violet gradient with a soft
 * halo. Liquid look (1.3.7): a lens that bends the bar's picture, the menu button a drop of blue glass. Both follow
 * the bar's ink while the bar fades to a page colour, without allocation.
 */
final class BarChip extends Drawable implements Drawable.Callback {

    /** Light bars: brand blue to violet; dark bars and incognito: the lighter pair. */
    static final int[] HERO_LIGHT = {0xFF3557E8, 0xFF8B5CF6};
    static final int[] HERO_DARK = {0xFF93A9FF, 0xFFC4A5FF};
    /** The same button as one drop of glass. */
    static final int HERO_GLASS_LIGHT = 0xFF3557E8;
    static final int HERO_GLASS_DARK = 0xFF9DB0FF;
    static final int HERO_ICON_LIGHT = 0xFFFFFFFF;
    static final int HERO_ICON_DARK = 0xFF0D1330;

    private final Paint halo = new Paint(Paint.ANTI_ALIAS_FLAG);
    /** Default look. */
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private int[] gradient;
    /** Liquid look; null in the default one and for the ripple's mask, a plain disc. */
    private final VeloGlass.Pane glass;
    private final float density;
    private final float diameter;
    private final float haloPx;
    private boolean hero;

    private BarChip(Context ctx, float diameterPx, boolean mask) {
        density = ctx.getResources().getDisplayMetrics().density;
        diameter = diameterPx;
        haloPx = 2.5f * density;
        halo.setStyle(Paint.Style.FILL);
        rim.setStyle(Paint.Style.STROKE);
        rim.setStrokeWidth(Math.max(1f, 0.9f * density));
        fill.setColor(0xFFFFFFFF);
        rim.setColor(0);
        glass = mask || !VeloGlass.on(ctx) ? null : VeloGlass.pane(ctx, 99f, 0).clear();
        if (glass != null) {
            glass.setCallback(this);
        }
    }

    /** Clear lens for a button drawn in the bar's ink colour {@code fg}. */
    static BarChip tone(Context ctx, int fg) {
        BarChip c = new BarChip(ctx, 40f * ctx.getResources().getDisplayMetrics().density, false);
        c.setInk(fg);
        return c;
    }

    /** Coloured lens for the main button. */
    static BarChip hero(Context ctx, boolean dark) {
        BarChip c = new BarChip(ctx, 38f * ctx.getResources().getDisplayMetrics().density, false);
        c.hero = true;
        if (c.glass == null) {
            c.gradient = dark ? HERO_DARK : HERO_LIGHT;
            c.halo.setColor((c.gradient[1] & 0x00FFFFFF) | 0x2E000000);
            c.rim.setColor(dark ? 0x33FFFFFF : 0x40FFFFFF);
            return c;
        }
        int color = dark ? HERO_GLASS_DARK : HERO_GLASS_LIGHT;
        c.glass.setTint(VeloGlass.strong(color));
        c.halo.setColor((color & 0x00FFFFFF) | 0x2E000000);
        return c;
    }

    /** Pure rule (unit-tested): milk in the glass, thin on dark bars (light ink), thicker on pale ones. */
    static int glassTint(int ink) {
        return PageTint.luminance(ink) > 0.4 ? 0x1CFFFFFF : 0x61FFFFFF;
    }

    /** Pure rules (unit-tested): ink tones for the frosted disc and its rim. */
    static int fillTone(int ink) {
        return (ink & 0x00FFFFFF) | 0x17000000;
    }

    static int rimTone(int ink) {
        return (ink & 0x00FFFFFF) | 0x24000000;
    }

    /** Follows the bar's ink; cheap enough for every frame of a bar colour fade. */
    void setInk(int fg) {
        if (hero) {
            return;
        }
        if (glass != null) {
            glass.setTint(glassTint(fg));
        } else if (fill.getColor() != fillTone(fg)) {
            fill.setColor(fillTone(fg));
            rim.setColor(rimTone(fg));
            invalidateSelf();
        }
    }

    /** Ripple clipped to the disc. */
    static Drawable pressable(Context ctx, BarChip content, boolean dark) {
        BarChip mask = new BarChip(ctx, content.diameter, true);
        mask.hero = content.hero;
        return new RippleDrawable(ColorStateList.valueOf(dark ? 0x33FFFFFF : 0x221F1F1F), content, mask);
    }

    /** Pure radius rule: only hero discs reserve outer halo room; tone discs keep their full diameter. */
    static float discRadius(int width, int height, float diameter, float haloPx, boolean hasHalo) {
        float room = Math.min(width, height) - (hasHalo ? 2f * haloPx : 0f);
        return Math.max(1f, Math.min(diameter, room) / 2f);
    }

    @Override
    protected void onBoundsChange(Rect b) {
        super.onBoundsChange(b);
        if (glass != null) {
            glass.disc(2f * discRadius(b.width(), b.height(), diameter, haloPx, hero) / density);
            glass.setBounds(b);
        } else if (gradient != null && !b.isEmpty()) {
            float r = discRadius(b.width(), b.height(), diameter, haloPx, hero);
            float cx = b.exactCenterX();
            float cy = b.exactCenterY();
            fill.setShader(new LinearGradient(cx - r, cy - r, cx + r, cy + r, gradient[0], gradient[1],
                    Shader.TileMode.CLAMP));
        }
    }

    @Override
    public void draw(Canvas canvas) {
        Rect b = getBounds();
        if (b.isEmpty()) {
            return;
        }
        float r = discRadius(b.width(), b.height(), diameter, haloPx, hero);
        float cx = b.exactCenterX();
        float cy = b.exactCenterY();
        if (hero && (glass != null || gradient != null)) {
            canvas.drawCircle(cx, cy, r + haloPx, halo);
        }
        if (glass != null) {
            glass.draw(canvas);
            return;
        }
        canvas.drawCircle(cx, cy, r, fill);
        if (rim.getColor() != 0) {
            canvas.drawCircle(cx, cy, r - rim.getStrokeWidth() / 2f, rim);
        }
    }

    @Override
    public void invalidateDrawable(Drawable who) {
        invalidateSelf();
    }

    @Override
    public void scheduleDrawable(Drawable who, Runnable what, long when) {
    }

    @Override
    public void unscheduleDrawable(Drawable who, Runnable what) {
    }

    @Override
    public void setAlpha(int alpha) {
        // the lens carries its own translucency
    }

    @Override
    public void setColorFilter(ColorFilter cf) {
    }

    @Override
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}
