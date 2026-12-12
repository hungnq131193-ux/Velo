package com.netease.cloudmusic;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The "VELO" letters of the logo, drawn as vectors from {@code assets/velo_wordmark.svg} (letters only,
 * no tile). Sharp at any size and coloured for the current theme.
 */
public final class VeloWordmark {

    static final String ASSET = "velo_wordmark.svg";

    private static volatile Shape cached;

    /** Path data + viewBox of the wordmark (pure data, parsed from the SVG text). */
    static final class Shape {
        final List<String> paths;
        final float vbX;
        final float vbY;
        final float vbW;
        final float vbH;

        Shape(List<String> paths, float x, float y, float w, float h) {
            this.paths = paths;
            this.vbX = x;
            this.vbY = y;
            this.vbW = w;
            this.vbH = h;
        }
    }

    private VeloWordmark() {
    }

    /** Reads {@code viewBox} and every {@code <path d="…">}; null when the text is not a usable SVG. */
    static Shape parseSvg(String svg) {
        if (svg == null) {
            return null;
        }
        Matcher vb = Pattern.compile("viewBox=\"([-\\d.\\s,]+)\"").matcher(svg);
        if (!vb.find()) {
            return null;
        }
        String[] v = vb.group(1).trim().split("[\\s,]+");
        if (v.length != 4) {
            return null;
        }
        List<String> paths = new ArrayList<String>();
        Matcher m = Pattern.compile("<path[^>]*\\sd=\"([^\"]+)\"").matcher(svg);
        while (m.find()) {
            paths.add(m.group(1));
        }
        try {
            float w = Float.parseFloat(v[2]);
            float h = Float.parseFloat(v[3]);
            if (paths.isEmpty() || w <= 0 || h <= 0) {
                return null;
            }
            return new Shape(paths, Float.parseFloat(v[0]), Float.parseFloat(v[1]), w, h);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    static Shape load(Context ctx) {
        Shape s = cached;
        if (s != null) {
            return s;
        }
        try (InputStream in = ctx.getAssets().open(ASSET)) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream(4096);
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) {
                bo.write(buf, 0, n);
            }
            s = parseSvg(new String(bo.toByteArray(), StandardCharsets.UTF_8));
        } catch (IOException e) {
            VeloLog.w("VeloWordmark", "wordmark asset missing", e);
            s = null;
        }
        cached = s;
        return s;
    }

    /** Width / height of the letters (for sizing the view). */
    public static float aspect(Context ctx) {
        Shape s = load(ctx);
        return s != null ? s.vbW / s.vbH : 780f / 221f;
    }

    /** Vector drawable of the letters: {@code top} colour fading slightly to {@code bottom}. */
    public static Drawable drawable(Context ctx, int top, int bottom) {
        return new WordmarkDrawable(load(ctx), top, bottom);
    }

    /** Runs the one-shot silver shimmer across the letters (no-op for other drawables). */
    static void shimmer(Drawable d) {
        if (d instanceof WordmarkDrawable) {
            ((WordmarkDrawable) d).shimmer();
        }
    }

    private static final class WordmarkDrawable extends Drawable {
        private final Path base = new Path();
        private final Path scaled = new Path();
        private final Matrix matrix = new Matrix();
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint shine = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Matrix shineMatrix = new Matrix();
        private final Shape shape;
        private final int top;
        private final int bottom;
        private float textLeft;
        private float textWidth;
        private float textHeight;
        private long shimmerAt = -1L;

        WordmarkDrawable(Shape shape, int top, int bottom) {
            this.shape = shape;
            this.top = top;
            this.bottom = bottom;
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(top);
            shine.setStyle(Paint.Style.FILL);
            // light letters (dark theme) take a white band; dark letters a softer silver one
            boolean lightLetters = (((top >> 16) & 0xFF) + ((top >> 8) & 0xFF) + (top & 0xFF)) > 384;
            int peak = lightLetters ? 0xFFFFFFFF : 0xB0FFFFFF;
            shine.setShader(new LinearGradient(-1f, 0f, 1f, 0f,
                    new int[]{0x00FFFFFF, peak & 0x55FFFFFF, peak, peak & 0x55FFFFFF, 0x00FFFFFF},
                    new float[]{0f, 0.3f, 0.5f, 0.7f, 1f}, Shader.TileMode.CLAMP));
            if (shape != null) {
                for (String d : shape.paths) {
                    base.addPath(VeloIcons.buildPath(d));
                }
                base.setFillType(Path.FillType.EVEN_ODD);
            }
        }

        @Override
        protected void onBoundsChange(Rect b) {
            super.onBoundsChange(b);
            if (shape == null || b.width() <= 0 || b.height() <= 0) {
                return;
            }
            float s = Math.min(b.width() / shape.vbW, b.height() / shape.vbH);
            float dx = b.left + (b.width() - shape.vbW * s) / 2f - shape.vbX * s;
            float dy = b.top + (b.height() - shape.vbH * s) / 2f - shape.vbY * s;
            matrix.reset();
            matrix.setScale(s, s);
            matrix.postTranslate(dx, dy);
            base.transform(matrix, scaled);
            float y0 = b.top + (b.height() - shape.vbH * s) / 2f;
            paint.setShader(new LinearGradient(0, y0, 0, y0 + shape.vbH * s, top, bottom, Shader.TileMode.CLAMP));
            textLeft = b.left + (b.width() - shape.vbW * s) / 2f;
            textWidth = shape.vbW * s;
            textHeight = shape.vbH * s;
        }

        void shimmer() {
            shimmerAt = android.os.SystemClock.uptimeMillis();
            invalidateSelf();
        }

        @Override
        public void draw(Canvas canvas) {
            if (shape == null) {
                return;
            }
            canvas.drawPath(scaled, paint);
            if (shimmerAt < 0 || textWidth <= 0f) {
                return;
            }
            float p = VeloMotionSpec.shimmerProgress(android.os.SystemClock.uptimeMillis() - shimmerAt,
                    VeloMotionSpec.SHIMMER_MS);
            if (p < 0f) {
                shimmerAt = -1L;
                return;
            }
            float band = textHeight * 0.55f;
            float cx = textLeft - band * 2f + (textWidth + band * 4f) * p;
            shineMatrix.setScale(band, 1f);
            shineMatrix.postRotate(VeloMotionSpec.SHIMMER_ANGLE_DEG);
            shineMatrix.postTranslate(cx, getBounds().exactCenterY());
            shine.getShader().setLocalMatrix(shineMatrix);
            shine.setAlpha(paint.getAlpha());
            canvas.drawPath(scaled, shine);
            invalidateSelf();
        }

        @Override
        public void setAlpha(int alpha) {
            paint.setAlpha(alpha);
            invalidateSelf();
        }

        @Override
        public void setColorFilter(ColorFilter cf) {
            paint.setColorFilter(cf);
            invalidateSelf();
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }
}
