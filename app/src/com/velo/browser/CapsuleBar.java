package com.velo.browser;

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
import android.os.SystemClock;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.Locale;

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

    private static Typeface cachedBold;

    static Typeface boldTypeface() {
        Typeface tf = cachedBold;
        if (tf == null) {
            tf = Typeface.create(Typeface.DEFAULT, Typeface.BOLD);
            cachedBold = tf;
        }
        return tf;
    }

    private CapsuleBar() {
    }

    static int alpha(int color, int a) {
        return (color & 0x00FFFFFF) | (Math.max(0, Math.min(255, a)) << 24);
    }

    // ------------------------------------------------------------------ 1.2.1 F2 dynamic media island helpers

    /** Compact label shown on the background-media island ("\u25B6 03:12" or "\u2016 03:12"). */
    static String mediaPillLabel(boolean playing, int seconds) {
        int s = Math.max(0, seconds);
        int h = s / 3600;
        int m = (s % 3600) / 60;
        int r = s % 60;
        String t = h > 0 ? String.format(Locale.ROOT, "%d:%02d:%02d", h, m, r)
                : String.format(Locale.ROOT, "%02d:%02d", m, r);
        return (playing ? "\u25B6 " : "\u2016 ") + t;
    }

    /**
     * Normalized height (0.2..1.0) of soundwave bar {@code barIndex} (0..3): dances smoothly in full motion
     * while playing, stays at a calm static contour when motion is reduced/off, and flattens when paused.
     */
    static float waveBarFraction(int barIndex, long uptimeMs, boolean playing, int motionMode) {
        if (!playing) {
            return 0.24f;
        }
        int b = barIndex & 3;
        if (motionMode != VeloMotionSpec.MODE_FULL) {
            return b == 1 ? 0.88f : b == 2 ? 0.62f : b == 0 ? 0.48f : 0.72f;
        }
        double t = uptimeMs * 0.0085 + b * 1.35;
        double v = 0.52 + 0.30 * Math.sin(t) + 0.18 * Math.cos(t * 1.63 + b);
        return Math.max(0.24f, Math.min(1f, (float) v));
    }

    static boolean shouldDismissIslandSwipe(float dxPx, float thresholdPx) {
        return Math.abs(dxPx) >= Math.max(1f, thresholdPx);
    }

    /** Dynamic background-media island never overlaps fullscreen video, PiP, keyboard, or full overlays. */
    static boolean shouldShowMediaIsland(boolean hasBackgroundMedia, boolean fullscreenVideo,
                                         boolean inPip, boolean keyboardVisible, boolean overlayCoveringPage) {
        return hasBackgroundMedia && !fullscreenVideo && !inPip && !keyboardVisible && !overlayCoveringPage;
    }

    /** Stable screen-reader description for the media island (changes only on play/pause, not every second). */
    static String mediaAccessibilityDescription(boolean playing) {
        return (playing ? "\u0110ang ph\u00e1t n\u1ec1n" : "T\u1ea1m d\u1eebng ph\u00e1t n\u1ec1n")
                + ", ch\u1ea1m \u0111\u1ec3 \u0111i\u1ec1u khi\u1ec3n, vu\u1ed1t ngang \u0111\u1ec3 t\u1eaft";
    }

    /** Reserves the wider of the play/pause prefixes so toggling playback never jitters pill width. */
    static float stableMediaTextWidth(float playPrefixWidth, float pausePrefixWidth, float timeBodyWidth) {
        return Math.max(playPrefixWidth, pausePrefixWidth) + Math.max(0f, timeBodyWidth);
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
        private final int baseRingAlpha;

        Badge(Context ctx, Bitmap icon, String letter, int color, boolean dark) {
            this.icon = icon != null && !icon.isRecycled() ? icon : null;
            this.letter = letter != null && !letter.isEmpty() ? letter : "?";
            fill.setColor(this.icon != null ? (dark ? 0xFF2A2F3B : 0xFFFFFFFF) : color);
            text.setColor(Color.WHITE);
            text.setTypeface(boldTypeface());
            text.setTextAlign(Paint.Align.CENTER);
            ring.setStyle(Paint.Style.STROKE);
            ring.setStrokeWidth(Math.max(1f, ctx.getResources().getDisplayMetrics().density * 0.8f));
            baseRingAlpha = dark ? 0x33 : 0x1F;
            ring.setColor(dark ? 0x33FFFFFF : 0x1F000000);
            shader = this.icon != null ? new BitmapShader(this.icon, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) : null;
            image.setShader(shader);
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
            int clamped = Math.max(0, Math.min(255, a));
            if (fill.getAlpha() == clamped) {
                return;
            }
            fill.setAlpha(clamped);
            text.setAlpha(clamped);
            image.setAlpha(clamped);
            ring.setAlpha(Math.round(baseRingAlpha * clamped / 255f));
            invalidateSelf();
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
        interface DismissListener {
            void onSwipeDismiss();
        }

        private final float density;
        private final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dim = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF waveRect = new RectF();
        private final RectF arcRect = new RectF();
        /** A drop of glass floating over the page. */
        private final VeloGlass.Pane bg;
        private final BarWaves waves;
        private long movedMs;
        private String host = "";
        private String position = "";
        private String appliedDesc = "";
        private int fillColor = 0;
        private int textColor = 0;
        private float hostWidth = 0f;
        private float posWidth = 0f;
        private float mediaPlayPrefixW = 0f;
        private float mediaPausePrefixW = 0f;
        private float mediaPrefixOffset = 0f;
        private int motionMode = VeloMotionSpec.MODE_FULL;
        private boolean mediaMode = false;
        private boolean mediaPlaying = false;
        private float touchDownRawX = 0f;
        private boolean swiping = false;
        DismissListener dismissListener;
        /** (1.1.6) Reading progress 0..1 drawn as a light running round the rim; < 0 = unknown. */
        private float progress = -1f;
        private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rimTrack = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Path rimPath = new android.graphics.Path();
        private final android.graphics.Path rimPart = new android.graphics.Path();
        private final android.graphics.PathMeasure rimMeasure = new android.graphics.PathMeasure();
        private float rimLen;
        private boolean rimDirty = true;

        Island(Context ctx) {
            super(ctx);
            density = ctx.getResources().getDisplayMetrics().density;
            text.setTextSize(12.5f * density);
            text.setTypeface(boldTypeface());
            dim.setTextSize(12f * density);
            dim.setFontFeatureSettings("tnum");
            bg = VeloGlass.pane(ctx, 99f, 0);
            waves = new BarWaves(this, new BarWaves.Water[]{bg}, BarWaves.CALM_FRAME_MS, new BarWaves.Stage() {
                @Override
                public boolean inFront() {
                    return isShown() && hasWindowFocus();
                }

                @Override
                public boolean hold() {
                    return SystemClock.uptimeMillis() - movedMs <= 500L; // the page is scrolling: it gets every frame
                }
            });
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

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            motionMode = VeloMotion.mode(getContext());
            waves.wake();
        }

        /** Reading progress of the page (0..1), or a negative value to hide the rim light. */
        void setProgress(float p) {
            float v = p < 0f ? -1f : Math.min(1f, p);
            if (Math.abs(v - progress) >= 0.004f || (v < 0f) != (progress < 0f)) {
                progress = v;
                movedMs = SystemClock.uptimeMillis();
                waves.wake();
                rimDirty = true;
                invalidate();
            }
        }

        @Override
        protected void onSizeChanged(int w, int h, int ow, int oh) {
            super.onSizeChanged(w, h, ow, oh);
            float in = 1f * density;
            float r = Math.max(1f, h / 2f - in);
            // starts at the top centre and runs clockwise round the pill
            rimPath.reset();
            float cx = w / 2f;
            rimPath.moveTo(cx, in);
            rimPath.lineTo(w - in - r, in);
            arcRect.set(w - in - 2 * r, in, w - in, in + 2 * r);
            rimPath.arcTo(arcRect, -90f, 90f);
            rimPath.lineTo(w - in, h - in - r);
            arcRect.set(w - in - 2 * r, h - in - 2 * r, w - in, h - in);
            rimPath.arcTo(arcRect, 0f, 90f);
            rimPath.lineTo(in + r, h - in);
            arcRect.set(in, h - in - 2 * r, in + 2 * r, h - in);
            rimPath.arcTo(arcRect, 90f, 90f);
            rimPath.lineTo(in, in + r);
            arcRect.set(in, in, in + 2 * r, in + 2 * r);
            rimPath.arcTo(arcRect, 180f, 90f);
            rimPath.lineTo(cx, in);
            rimMeasure.setPath(rimPath, false);
            rimLen = rimMeasure.getLength();
            rimDirty = true;
        }

        void setColors(int fillColor, int textColor) {
            if (fillColor == this.fillColor && textColor == this.textColor) {
                return;
            }
            this.fillColor = fillColor;
            this.textColor = textColor;
            bg.floating(PageTint.luminance(textColor) > 0.4 ? VeloGlass.DARK : VeloGlass.LIGHT).setTint(
                    VeloGlass.pick(getContext(), (fillColor & 0x00FFFFFF) | 0x8C000000, fillColor));
            rimTrack.setColor(alpha(textColor, 0x22));
            text.setColor(textColor);
            dim.setColor(alpha(textColor, 0xA6));
            invalidate();
        }

        void setContent(String host, int index, int count, int dotColor) {
            motionMode = VeloMotion.mode(getContext());
            boolean modeChanged = mediaMode;
            mediaMode = false;
            mediaPlaying = false;
            text.setFontFeatureSettings(null);
            String raw = host != null ? host : "";
            String h = raw.isEmpty() ? ""
                    : TextUtils.ellipsize(raw, text, maxHostWidth(), TextUtils.TruncateAt.END).toString();
            String p = count > 1 ? " \u00b7 " + (index + 1) + "/" + count : "";
            boolean dotChanged = dotPaint.getColor() != dotColor;
            if (dotChanged) {
                dotPaint.setColor(dotColor);
                rimPaint.setColor(dotColor);
            }
            String desc = raw.isEmpty() ? "Hi\u1ec7n thanh \u0111\u1ecba ch\u1ec9" : raw + ", hi\u1ec7n thanh \u0111\u1ecba ch\u1ec9";
            if (!desc.equals(appliedDesc)) {
                appliedDesc = desc;
                setContentDescription(desc);
            }
            if (modeChanged || !h.equals(this.host) || !p.equals(this.position)) {
                this.host = h;
                this.position = p;
                this.mediaPrefixOffset = 0f;
                this.hostWidth = Math.min(maxHostWidth(), text.measureText(h));
                this.posWidth = p.isEmpty() ? 0f : dim.measureText(p);
                requestLayout();
                invalidate();
            } else if (dotChanged) {
                invalidate();
            }
        }

        /** 1.2.1 F2: switches the island into background-media mode with live soundwave + time pill. */
        void setMediaContent(boolean playing, int seconds, int accentColor, float progressFrac) {
            motionMode = VeloMotion.mode(getContext());
            boolean modeChanged = !mediaMode;
            boolean playChanged = mediaPlaying != playing;
            mediaMode = true;
            mediaPlaying = playing;
            text.setFontFeatureSettings("tnum");
            if (mediaPlayPrefixW <= 0f) {
                mediaPlayPrefixW = text.measureText("\u25B6 ");
                mediaPausePrefixW = text.measureText("\u2016 ");
            }
            String h = mediaPillLabel(playing, seconds);
            boolean dotChanged = dotPaint.getColor() != accentColor;
            if (dotChanged) {
                dotPaint.setColor(accentColor);
                rimPaint.setColor(accentColor);
            }
            String desc = mediaAccessibilityDescription(playing);
            if (!desc.equals(appliedDesc)) {
                appliedDesc = desc;
                setContentDescription(desc);
            }
            setProgress(progressFrac);
            if (modeChanged || !h.equals(this.host) || !this.position.isEmpty()) {
                String timePart = h.length() > 2 ? h.substring(2) : "";
                float newHostW = stableMediaTextWidth(mediaPlayPrefixW, mediaPausePrefixW, text.measureText(timePart));
                float curPrefixW = playing ? mediaPlayPrefixW : mediaPausePrefixW;
                float maxPrefixW = Math.max(mediaPlayPrefixW, mediaPausePrefixW);
                boolean widthChanged = modeChanged || Math.abs(newHostW - this.hostWidth) >= 0.5f || !this.position.isEmpty();
                this.host = h;
                this.position = "";
                this.hostWidth = newHostW;
                this.posWidth = 0f;
                this.mediaPrefixOffset = (maxPrefixW - curPrefixW) * 0.5f;
                if (widthChanged) {
                    requestLayout();
                }
                invalidate();
            } else if (playChanged || dotChanged) {
                invalidate();
            }
        }

        boolean isMediaMode() {
            return mediaMode;
        }

        private float maxHostWidth() {
            return 200f * density;
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            float pad = 12f * density;
            float lead = mediaMode ? 15f * density : 8f * density;
            float w = pad + lead + 7f * density + hostWidth + posWidth + pad;
            setMeasuredDimension(resolveSize(Math.round(w), widthMeasureSpec),
                    resolveSize(Math.round((mediaMode ? 30f : 28f) * density), heightMeasureSpec));
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            if (!mediaMode || ev == null) {
                return super.onTouchEvent(ev);
            }
            int a = ev.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) {
                touchDownRawX = ev.getRawX();
                swiping = false;
                animate().cancel();
                return super.onTouchEvent(ev);
            }
            if (a == MotionEvent.ACTION_MOVE) {
                float dx = ev.getRawX() - touchDownRawX;
                if (!swiping && Math.abs(dx) > 10f * density) {
                    swiping = true;
                    setPressed(false);
                    if (getParent() != null) {
                        getParent().requestDisallowInterceptTouchEvent(true);
                    }
                }
                if (swiping) {
                    setTranslationX(dx);
                    setAlpha(Math.max(0.2f, 1f - Math.abs(dx) / (110f * density)));
                    return true;
                }
                return super.onTouchEvent(ev);
            }
            if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                if (swiping) {
                    float dx = ev.getRawX() - touchDownRawX;
                    swiping = false;
                    if (a == MotionEvent.ACTION_UP && shouldDismissIslandSwipe(dx, 52f * density)) {
                        setTranslationX(0f);
                        setAlpha(1f);
                        if (dismissListener != null) {
                            dismissListener.onSwipeDismiss();
                        }
                    } else {
                        long d = VeloMotion.duration(getContext(), VeloMotion.SMALL_MS, false);
                        if (d <= 0) {
                            setTranslationX(0f);
                            setAlpha(1f);
                        } else {
                            VeloMotion.animate(this, d, VeloMotion.EMPHASIZED, false)
                                    .translationX(0f).alpha(1f).start();
                        }
                    }
                    return true;
                }
            }
            return super.onTouchEvent(ev);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float pad = 12f * density;
            float cy = getHeight() / 2f;
            float x;
            if (mediaMode) {
                int mm = motionMode;
                long now = SystemClock.uptimeMillis();
                float bw = 2.4f * density;
                float bgap = 1.8f * density;
                float maxH = 13f * density;
                float bx = pad;
                for (int b = 0; b < 4; b++) {
                    float bh = Math.max(bw, maxH * waveBarFraction(b, now, mediaPlaying, mm));
                    waveRect.set(bx, cy - bh / 2f, bx + bw, cy + bh / 2f);
                    canvas.drawRoundRect(waveRect, bw / 2f, bw / 2f, dotPaint);
                    bx += bw + bgap;
                }
                x = pad + 15f * density + 7f * density;
                if (mediaPlaying && mm == VeloMotionSpec.MODE_FULL && getWindowVisibility() == VISIBLE && isShown()) {
                    postInvalidateDelayed(48L);
                }
            } else {
                float r = 4f * density;
                canvas.drawCircle(pad + r, cy, r, dotPaint);
                x = pad + 2 * r + 7f * density;
            }
            float base = cy - (text.descent() + text.ascent()) / 2f;
            canvas.drawText(host, x + (mediaMode ? mediaPrefixOffset : 0f), base, text);
            if (!position.isEmpty()) {
                canvas.drawText(position, x + hostWidth, base, dim);
            }
            if (progress >= 0f && rimLen > 0f) {
                canvas.drawPath(rimPath, rimTrack);
                if (rimDirty) {
                    rimDirty = false;
                    rimPart.rewind();
                    float end = Math.max(rimPaint.getStrokeWidth(), rimLen * progress);
                    rimMeasure.getSegment(0f, end, rimPart, true);
                    rimPart.rLineTo(0f, 0f);
                }
                canvas.drawPath(rimPart, rimPaint);
            }
        }
    }

    /** 1.2.1 F2: compact expanded panel when tapping the background-media island (pause, seek, speed, jump). */
    static final class MediaDeck extends LinearLayout {
        interface Listener {
            void onJumpToTab();
            void onStep(int dir);
            void onTogglePlay();
            void onCycleSpeed();
            void onOpenDsp();
            void onStopMedia();
        }

        private final TextView titleView;
        private final ImageView playBtn;
        private final TextView speedChip;
        private final ImageView dspBtn;
        private boolean incognito;

        MediaDeck(final Context ctx, boolean incognito, final Listener listener) {
            super(ctx);
            this.incognito = incognito;
            setOrientation(VERTICAL);
            setClickable(true);
            int padH = VeloTheme.dp(ctx, 12);
            int padV = VeloTheme.dp(ctx, 8);
            setPadding(padH, padV, padH, padV);
            setElevation(VeloTheme.dp(ctx, 8));

            titleView = new TextView(ctx);
            titleView.setSingleLine(true);
            titleView.setEllipsize(TextUtils.TruncateAt.END);
            titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            titleView.setTypeface(VeloTheme.medium());
            titleView.setGravity(Gravity.CENTER);
            titleView.setPadding(VeloTheme.dp(ctx, 6), VeloTheme.dp(ctx, 2), VeloTheme.dp(ctx, 6), VeloTheme.dp(ctx, 6));
            titleView.setOnClickListener(new OnClickListener() {
                @Override
                public void onClick(View v) {
                    listener.onJumpToTab();
                }
            });
            addView(titleView, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.addView(deckIcon(ctx, VeloIcons.REWIND, "Lùi", new OnClickListener() {
                @Override
                public void onClick(View v) {
                    listener.onStep(-1);
                }
            }));
            playBtn = deckIcon(ctx, VeloIcons.PAUSE, "Phát / Tạm dừng", new OnClickListener() {
                @Override
                public void onClick(View v) {
                    listener.onTogglePlay();
                }
            });
            LayoutParams pp = new LayoutParams(VeloTheme.dp(ctx, 40), VeloTheme.dp(ctx, 40));
            pp.leftMargin = VeloTheme.dp(ctx, 6);
            pp.rightMargin = VeloTheme.dp(ctx, 6);
            row.addView(playBtn, pp);
            row.addView(deckIcon(ctx, VeloIcons.FORWARD_10, "Tới", new OnClickListener() {
                @Override
                public void onClick(View v) {
                    listener.onStep(1);
                }
            }));

            speedChip = new TextView(ctx);
            speedChip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            speedChip.setTypeface(VeloTheme.medium());
            speedChip.setFontFeatureSettings("tnum");
            speedChip.setGravity(Gravity.CENTER);
            speedChip.setPadding(VeloTheme.dp(ctx, 10), VeloTheme.dp(ctx, 6), VeloTheme.dp(ctx, 10), VeloTheme.dp(ctx, 6));
            speedChip.setContentDescription("Tốc độ phát");
            speedChip.setOnClickListener(new OnClickListener() {
                @Override
                public void onClick(View v) {
                    listener.onCycleSpeed();
                }
            });
            LayoutParams sp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            sp.leftMargin = VeloTheme.dp(ctx, 8);
            sp.rightMargin = VeloTheme.dp(ctx, 4);
            row.addView(speedChip, sp);

            dspBtn = deckIcon(ctx, VeloIcons.EQ, "Âm thanh Velo", new OnClickListener() {
                @Override
                public void onClick(View v) {
                    listener.onOpenDsp();
                }
            });
            row.addView(dspBtn);

            row.addView(deckIcon(ctx, VeloIcons.CLOSE, "Tắt phát nền", new OnClickListener() {
                @Override
                public void onClick(View v) {
                    listener.onStopMedia();
                }
            }));
            addView(row, new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            applyColors(incognito);
        }

        private ImageView deckIcon(Context ctx, String path, String desc, OnClickListener click) {
            ImageView iv = new ImageView(ctx);
            iv.setTag(path);
            iv.setScaleType(ImageView.ScaleType.CENTER);
            iv.setContentDescription(desc);
            iv.setOnClickListener(click);
            iv.setLayoutParams(new LayoutParams(VeloTheme.dp(ctx, 36), VeloTheme.dp(ctx, 36)));
            return iv;
        }

        void applyColors(boolean inc) {
            this.incognito = inc;
            Context ctx = getContext();
            boolean dark = VeloTheme.isDark(ctx, inc);
            int ink = VeloTheme.textPrimary(ctx, inc);
            int accent = VeloTheme.accent(ctx, inc);
            setBackground(VeloTheme.panel(ctx, VeloTheme.surfaceElevated(ctx, inc), 22f,
                    VeloTheme.dp(ctx, 1), VeloTheme.divider(ctx, inc)));
            titleView.setTextColor(VeloTheme.textSecondary(ctx, inc));
            playBtn.setBackground(VeloTheme.panel(ctx, accent, 20f, 0, 0));
            speedChip.setTextColor(accent);
            speedChip.setBackground(VeloTheme.panel(ctx, VeloTheme.accentSoft(ctx, inc), 99f, 0, 0));
            if (getChildCount() > 1 && getChildAt(1) instanceof LinearLayout) {
                LinearLayout row = (LinearLayout) getChildAt(1);
                for (int i = 0; i < row.getChildCount(); i++) {
                    View c = row.getChildAt(i);
                    if (c instanceof ImageView && c != playBtn && c.getTag() instanceof String) {
                        int icCol = (c == dspBtn && VeloAudioDsp.isEnabled(ctx)) ? 0xFF00D4C8 : ink;
                        ((ImageView) c).setImageDrawable(VeloIcons.stroke(ctx, (String) c.getTag(), 18, icCol));
                        c.setBackground(VeloTheme.ripple(ctx, Color.TRANSPARENT, 18f, dark));
                    }
                }
            }
        }

        void bind(String title, boolean playing, String speedLabel, boolean inc) {
            if (inc != this.incognito) {
                applyColors(inc);
            }
            titleView.setText(title);
            int playFg = VeloTheme.isDark(getContext(), this.incognito) ? BarChip.HERO_ICON_DARK : Color.WHITE;
            playBtn.setImageDrawable(VeloIcons.stroke(getContext(),
                    playing ? VeloIcons.PAUSE : VeloIcons.PLAY, 19, playFg));
            speedChip.setText(speedLabel);
            boolean dspOn = VeloAudioDsp.isEnabled(getContext());
            dspBtn.setImageDrawable(VeloIcons.stroke(getContext(), VeloIcons.EQ, 18,
                    dspOn ? 0xFF00D4C8 : VeloTheme.textPrimary(getContext(), this.incognito)));
        }
    }
}
