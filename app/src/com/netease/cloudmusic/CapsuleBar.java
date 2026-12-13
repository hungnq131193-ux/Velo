package com.netease.cloudmusic;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PathMeasure;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.view.View;

/**
 * 1.1.4 "Capsule Bar" pieces that draw themselves (no extra layout passes, nothing allocated per frame):
 * <ul>
 *   <li>{@link TabDots}: where the current tab sits among the open tabs, morphing during a swipe.</li>
 *   <li>{@link Ring}: page-load progress running around the address capsule's border.</li>
 *   <li>{@link Badge}: the site's favicon, or its first letter on a calm colour.</li>
 *   <li>{@link Island}: the small "● host · 2/3" pill left when the bars hide while reading.</li>
 * </ul>
 */
final class CapsuleBar {

    private CapsuleBar() {
    }

    static int alpha(int color, int a) {
        return (color & 0x00FFFFFF) | (Math.max(0, Math.min(255, a)) << 24);
    }

    static int mix(int a, int b, float t) {
        float u = Math.max(0f, Math.min(1f, t));
        int ar = (a >> 16) & 0xFF, ag = (a >> 8) & 0xFF, ab = a & 0xFF, aa = (a >>> 24);
        int br = (b >> 16) & 0xFF, bg = (b >> 8) & 0xFF, bb = b & 0xFF, ba = (b >>> 24);
        return (Math.round(aa + (ba - aa) * u) << 24) | (Math.round(ar + (br - ar) * u) << 16)
                | (Math.round(ag + (bg - ag) * u) << 8) | Math.round(ab + (bb - ab) * u);
    }

    // ------------------------------------------------------------------ tab position dots

    /** Dots under the address: one per tab (at most {@link VeloMotionSpec#TAB_DOTS_MAX}), the current one long. */
    static final class TabDots extends View {
        private final float dot;
        private final float longDot;
        private final float gap;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private int count = 1;
        private int active = 0;
        private int target = -1;
        private float frac = 0f;
        private int onColor = 0xFF6C8CFF;
        private int offColor = 0x55808080;

        TabDots(Context ctx) {
            super(ctx);
            float d = ctx.getResources().getDisplayMetrics().density;
            dot = 5f * d;
            longDot = 14f * d;
            gap = 3f * d;
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        void setColors(int on, int off) {
            if (on != onColor || off != offColor) {
                onColor = on;
                offColor = off;
                invalidate();
            }
        }

        /** Number of tabs and the current one; ends any swipe morph. */
        void set(int count, int active) {
            int c = Math.max(1, count);
            int a = Math.max(0, Math.min(c - 1, active));
            boolean resize = visibleCount(c) != visibleCount(this.count);
            boolean changed = c != this.count || a != this.active || target != -1 || frac != 0f;
            this.count = c;
            this.active = a;
            this.target = -1;
            this.frac = 0f;
            if (resize) {
                requestLayout();
            }
            if (changed) {
                invalidate();
            }
        }

        /** During a tab swipe: the long dot flows toward {@code target} by {@code frac} 0..1. */
        void setSwipe(int target, float frac) {
            float f = Math.max(0f, Math.min(1f, frac));
            int t = target >= 0 && target < count ? target : -1;
            if (t != this.target || f != this.frac) {
                this.target = t;
                this.frac = t < 0 ? 0f : f;
                invalidate();
            }
        }

        private static int visibleCount(int c) {
            return Math.min(c, VeloMotionSpec.TAB_DOTS_MAX);
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int n = visibleCount(count);
            int w = Math.round(longDot + (n - 1) * dot + (n - 1) * gap) + getPaddingLeft() + getPaddingRight();
            int h = Math.round(dot) + getPaddingTop() + getPaddingBottom();
            setMeasuredDimension(resolveSize(w, widthMeasureSpec), resolveSize(h, heightMeasureSpec));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int n = visibleCount(count);
            int start = VeloMotionSpec.tabDotsWindowStart(count, active, VeloMotionSpec.TAB_DOTS_MAX);
            float x = getPaddingLeft();
            float top = getPaddingTop();
            float extra = longDot - dot;
            for (int k = 0; k < n; k++) {
                int i = start + k;
                float grow;
                if (i == active) {
                    grow = 1f - frac;
                } else if (i == target) {
                    grow = frac;
                } else {
                    grow = 0f;
                }
                float w = dot + extra * grow;
                // first / last dot of a window that does not reach the list end: smaller, "more this way"
                boolean edge = count > n && ((k == 0 && start > 0) || (k == n - 1 && start + n < count));
                float inset = edge && grow == 0f ? dot * 0.2f : 0f;
                rect.set(x + inset, top + inset, x + w - inset, top + dot - inset);
                paint.setColor(mix(offColor, onColor, grow));
                canvas.drawRoundRect(rect, dot / 2f, dot / 2f, paint);
                x += w + gap;
            }
        }
    }

    // ------------------------------------------------------------------ progress around the capsule

    /**
     * Progress drawable for the page-load ProgressBar laid over the capsule: the border fills clockwise
     * from the left middle with a bright head. The ProgressBar drives it through {@code setLevel}.
     */
    static final class Ring extends Drawable {
        private final float density;
        private final Paint body = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint halo = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint core = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path outline = new Path();
        private final Path shown = new Path();
        private final PathMeasure measure = new PathMeasure();
        private final RectF arc = new RectF();
        private final float[] head = new float[2];
        /** (1.1.7) Ink droplets trailing the head: positions of two drops behind it. */
        private final float[] drop1 = new float[2];
        private final float[] drop2 = new float[2];
        private final Paint dropPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private boolean drops = false;
        private float length = 0f;
        private float fraction = 0f;
        private int alpha = 255;
        private int baseColor;
        private float heat = 0f;

        Ring(Context ctx, int color) {
            density = ctx.getResources().getDisplayMetrics().density;
            body.setStyle(Paint.Style.STROKE);
            body.setStrokeCap(Paint.Cap.ROUND);
            body.setStrokeWidth(2f * density);
            setColor(color);
        }

        void setColor(int color) {
            baseColor = color;
            applyInk();
        }

        /**
         * (1.1.7) Ink progress: 0 = the page colour as before; toward 1 the ink turns violet (many ads blocked)
         * and two droplets trail the head. Small changes are ignored so loading never re-tints every frame.
         */
        void setHeat(float h) {
            h = Math.max(0f, Math.min(1f, h));
            boolean on = h > 0f;
            if (Math.abs(h - heat) < 0.05f && on == drops) {
                return;
            }
            heat = h;
            drops = on;
            applyInk();
            rebuild();
        }

        private void applyInk() {
            int color = PlayFxSpec.inkColor(baseColor, heat);
            body.setColor(alpha(color, 0xE6));
            halo.setColor(alpha(color, 0x59));
            core.setColor(mix(color, Color.WHITE, 0.7f));
            dropPaint.setColor(color);
            body.setAlpha(Math.round(0xE6 * alpha / 255f));
            invalidateSelf();
        }

        @Override
        protected void onBoundsChange(Rect b) {
            super.onBoundsChange(b);
            float inset = body.getStrokeWidth() / 2f;
            float l = b.left + inset;
            float t = b.top + inset;
            float r = b.right - inset;
            float bt = b.bottom - inset;
            outline.reset();
            shown.reset();
            length = 0f;
            if (r - l < 4f || bt - t < 4f) {
                return;
            }
            float rad = Math.min((bt - t) / 2f, (r - l) / 2f);
            float cy = (t + bt) / 2f;
            outline.moveTo(l, cy);
            outline.lineTo(l, t + rad);
            arc.set(l, t, l + 2 * rad, t + 2 * rad);
            outline.arcTo(arc, 180f, 90f, false);
            outline.lineTo(r - rad, t);
            arc.set(r - 2 * rad, t, r, t + 2 * rad);
            outline.arcTo(arc, 270f, 90f, false);
            outline.lineTo(r, bt - rad);
            arc.set(r - 2 * rad, bt - 2 * rad, r, bt);
            outline.arcTo(arc, 0f, 90f, false);
            outline.lineTo(l + rad, bt);
            arc.set(l, bt - 2 * rad, l + 2 * rad, bt);
            outline.arcTo(arc, 90f, 90f, false);
            outline.lineTo(l, cy);
            measure.setPath(outline, false);
            length = measure.getLength();
            rebuild();
        }

        @Override
        protected boolean onLevelChange(int level) {
            float f = Math.max(0f, Math.min(1f, level / 10000f));
            if (f == fraction) {
                return false;
            }
            fraction = f;
            rebuild();
            return true;
        }

        private void rebuild() {
            shown.reset();
            if (length <= 0f || fraction <= 0f) {
                return;
            }
            float end = length * fraction;
            measure.getSegment(0f, end, shown, true);
            shown.rLineTo(0f, 0f);
            measure.getPosTan(Math.min(end, length), head, null);
            if (drops) {
                measure.getPosTan(Math.max(0f, end - PlayFxSpec.dropBehind(0, density)), drop1, null);
                measure.getPosTan(Math.max(0f, end - PlayFxSpec.dropBehind(1, density)), drop2, null);
            }
        }

        @Override
        public void draw(Canvas canvas) {
            if (length <= 0f || fraction <= 0f || alpha == 0) {
                return;
            }
            canvas.drawPath(shown, body);
            if (fraction < 1f) {
                if (drops && length * fraction > PlayFxSpec.dropBehind(1, density)) {
                    // ink droplets: a soft swell just behind the glowing head
                    dropPaint.setAlpha(Math.round(0x70 * alpha / 255f));
                    canvas.drawCircle(drop1[0], drop1[1], 2.3f * density, dropPaint);
                    dropPaint.setAlpha(Math.round(0x40 * alpha / 255f));
                    canvas.drawCircle(drop2[0], drop2[1], 1.8f * density, dropPaint);
                }
                canvas.drawCircle(head[0], head[1], 3.6f * density, halo);
                canvas.drawCircle(head[0], head[1], 1.7f * density, core);
            }
        }

        @Override
        public void setAlpha(int a) {
            alpha = a;
            body.setAlpha(Math.round(0xE6 * a / 255f));
            invalidateSelf();
        }

        @Override
        public void setColorFilter(ColorFilter cf) {
            body.setColorFilter(cf);
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    // ------------------------------------------------------------------ site badge

    /** Round site badge: the favicon when there is one, else the host's first letter on a colour. */
    static final class Badge extends Drawable {
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint image = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Matrix matrix = new Matrix();
        private final Rect textBounds = new Rect();
        private final Bitmap icon;
        private final String letter;
        private final BitmapShader shader;

        Badge(Context ctx, Bitmap icon, String letter, int color, boolean dark) {
            this.icon = icon != null && !icon.isRecycled() ? icon : null;
            this.letter = letter != null && !letter.isEmpty() ? letter : "?";
            fill.setColor(this.icon != null ? (dark ? 0xFF2A2F3B : 0xFFFFFFFF) : color);
            text.setColor(Color.WHITE);
            text.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
            text.setTextAlign(Paint.Align.CENTER);
            ring.setStyle(Paint.Style.STROKE);
            ring.setStrokeWidth(Math.max(1f, ctx.getResources().getDisplayMetrics().density * 0.8f));
            ring.setColor(dark ? 0x33FFFFFF : 0x1F000000);
            shader = this.icon != null ? new BitmapShader(this.icon, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) : null;
            image.setShader(shader);
        }

        boolean hasIcon() {
            return icon != null;
        }

        @Override
        protected void onBoundsChange(Rect b) {
            super.onBoundsChange(b);
            float d = Math.min(b.width(), b.height());
            text.setTextSize(d * 0.46f);
            if (shader != null && d > 0) {
                // the favicon fills 70 % of the badge, centred
                float side = d * 0.70f;
                float s = side / Math.max(icon.getWidth(), icon.getHeight());
                matrix.setScale(s, s);
                matrix.postTranslate(b.exactCenterX() - icon.getWidth() * s / 2f,
                        b.exactCenterY() - icon.getHeight() * s / 2f);
                shader.setLocalMatrix(matrix);
            }
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            float r = Math.min(b.width(), b.height()) / 2f;
            if (r <= 0f) {
                return;
            }
            float cx = b.exactCenterX();
            float cy = b.exactCenterY();
            canvas.drawCircle(cx, cy, r, fill);
            if (icon != null) {
                canvas.drawCircle(cx, cy, r * 0.70f, image);
                canvas.drawCircle(cx, cy, r - ring.getStrokeWidth() / 2f, ring);
            } else {
                text.getTextBounds(letter, 0, letter.length(), textBounds);
                canvas.drawText(letter, cx, cy - textBounds.exactCenterY(), text);
            }
        }

        @Override
        public void setAlpha(int a) {
            fill.setAlpha(a);
            text.setAlpha(a);
            image.setAlpha(a);
        }

        @Override
        public void setColorFilter(ColorFilter cf) {
            // colours are the site's own: the bar tint must not recolour them
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    // ------------------------------------------------------------------ reading island

    /** "● host · 2/3" pill floating over the page while the bars are hidden; tap brings them back. */
    static final class Island extends View {
        private final float density;
        private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dim = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final GradientDrawable bg = new GradientDrawable();
        private String host = "";
        private String position = "";
        /** (1.1.6) Reading progress 0..1 drawn as a light running round the rim; < 0 = unknown. */
        private float progress = -1f;
        private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rimTrack = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Path rimPath = new android.graphics.Path();
        private final android.graphics.Path rimPart = new android.graphics.Path();
        private final android.graphics.PathMeasure rimMeasure = new android.graphics.PathMeasure();
        private float rimLen;

        Island(Context ctx) {
            super(ctx);
            density = ctx.getResources().getDisplayMetrics().density;
            text.setTextSize(12.5f * density);
            text.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
            dim.setTextSize(12f * density);
            bg.setCornerRadius(14f * density);
            setBackground(bg);
            setElevation(3f * density);
            setClickable(true);
            setFocusable(true);
            rimPaint.setStyle(Paint.Style.STROKE);
            rimPaint.setStrokeWidth(2f * density);
            rimPaint.setStrokeCap(Paint.Cap.ROUND);
            rimTrack.setStyle(Paint.Style.STROKE);
            rimTrack.setStrokeWidth(2f * density);
        }

        /** Reading progress of the page (0..1), or a negative value to hide the rim light. */
        void setProgress(float p) {
            float v = p < 0f ? -1f : Math.min(1f, p);
            if (Math.abs(v - progress) >= 0.004f || (v < 0f) != (progress < 0f)) {
                progress = v;
                invalidate();
            }
        }

        float progress() {
            return progress;
        }

        @Override
        protected void onSizeChanged(int w, int h, int ow, int oh) {
            super.onSizeChanged(w, h, ow, oh);
            float in = 1f * density;
            float r = Math.min(14f * density, h / 2f) - in;
            // starts at the top centre and runs clockwise round the pill
            rimPath.reset();
            float cx = w / 2f;
            rimPath.moveTo(cx, in);
            rimPath.lineTo(w - in - r, in);
            rimPath.arcTo(new android.graphics.RectF(w - in - 2 * r, in, w - in, in + 2 * r), -90f, 90f);
            rimPath.lineTo(w - in, h - in - r);
            rimPath.arcTo(new android.graphics.RectF(w - in - 2 * r, h - in - 2 * r, w - in, h - in), 0f, 90f);
            rimPath.lineTo(in + r, h - in);
            rimPath.arcTo(new android.graphics.RectF(in, h - in - 2 * r, in + 2 * r, h - in), 90f, 90f);
            rimPath.lineTo(in, in + r);
            rimPath.arcTo(new android.graphics.RectF(in, in, in + 2 * r, in + 2 * r), 180f, 90f);
            rimPath.lineTo(cx, in);
            rimMeasure.setPath(rimPath, false);
            rimLen = rimMeasure.getLength();
        }

        void setColors(int fillColor, int textColor) {
            bg.setColor(fillColor);
            rimTrack.setColor(alpha(textColor, 0x22));
            text.setColor(textColor);
            dim.setColor(alpha(textColor, 0xA6));
            invalidate();
        }

        void setContent(String host, int index, int count, int dotColor) {
            String h = host != null ? host : "";
            String p = count > 1 ? " · " + (index + 1) + "/" + count : "";
            dotPaint.setColor(dotColor);
            rimPaint.setColor(dotColor);
            setContentDescription(h.isEmpty() ? "Hiện thanh địa chỉ" : h + ", hiện thanh địa chỉ");
            if (!h.equals(this.host) || !p.equals(this.position)) {
                this.host = h;
                this.position = p;
                requestLayout();
            }
            invalidate();
        }

        private float maxHostWidth() {
            return 200f * density;
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            float pad = 12f * density;
            float w = pad + 8f * density + 7f * density + Math.min(maxHostWidth(), text.measureText(host));
            if (!position.isEmpty()) {
                w += dim.measureText(position);
            }
            w += pad;
            setMeasuredDimension(resolveSize(Math.round(w), widthMeasureSpec),
                    resolveSize(Math.round(28f * density), heightMeasureSpec));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float pad = 12f * density;
            float cy = getHeight() / 2f;
            float r = 4f * density;
            canvas.drawCircle(pad + r, cy, r, dotPaint);
            float x = pad + 2 * r + 7f * density;
            float base = cy - (text.descent() + text.ascent()) / 2f;
            float hw = text.measureText(host);
            if (hw > maxHostWidth()) {
                // very long host: cut at the start ("…example.com" reads better than "verylong…")
                canvas.save();
                canvas.clipRect(x, 0, x + maxHostWidth(), getHeight());
                canvas.drawText(host, x + maxHostWidth() - hw, base, text);
                canvas.restore();
                hw = maxHostWidth();
            } else {
                canvas.drawText(host, x, base, text);
            }
            if (!position.isEmpty()) {
                canvas.drawText(position, x + hw, base, dim);
            }
            if (progress >= 0f && rimLen > 0f) {
                canvas.drawPath(rimPath, rimTrack);
                rimPart.rewind();
                float end = Math.max(rimPaint.getStrokeWidth(), rimLen * progress);
                rimMeasure.getSegment(0f, end, rimPart, true);
                canvas.drawPath(rimPart, rimPaint);
            }
        }
    }
}
