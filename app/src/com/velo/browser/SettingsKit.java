package com.velo.browser;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.CompoundButton;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * Building blocks of the Settings screen (1.1.5): pull-open drawers, rows, a sliding segmented
 * control, wrapping chips and the bar-layout picker. All colours come from {@link VeloTheme}, so
 * every block looks the same in light, dark and incognito.
 */
final class SettingsKit {

    private SettingsKit() {
    }

    static int dp(Context ctx, float v) {
        return VeloTheme.dp(ctx, v);
    }

    // ================================================================== rows

    /** One setting. Knows its search text; draws its own top divider, or lies on its own piece of glass. */
    static class Row extends LinearLayout {
        final String hay;
        boolean divider;
        private final Paint line = new Paint();
        private final int inset;

        Row(Context ctx, boolean incognito, String hay) {
            super(ctx);
            this.hay = SettingsSpec.fold(hay);
            line.setColor(VeloTheme.divider(ctx, incognito));
            inset = dp(ctx, 16);
            setBackground(VeloTheme.ripple(ctx, VeloTheme.lit(ctx, VeloTheme.surface(ctx, incognito)),
                    VeloGlass.pick(ctx, 20f, 0f), VeloTheme.isDark(ctx, incognito)));
        }

        @Override
        protected void dispatchDraw(Canvas canvas) {
            super.dispatchDraw(canvas);
            if (divider && !VeloGlass.on(getContext())) {
                canvas.drawRect(inset, 0, getWidth() - inset, Math.max(1, dp(getContext(), 0.6f)), line);
            }
        }
    }

    static TextView title(Context ctx, boolean incognito, String s) {
        return VeloTheme.text(ctx, s, 15f, VeloTheme.textPrimary(ctx, incognito), true);
    }

    static TextView sub(Context ctx, boolean incognito, String s) {
        TextView t = VeloTheme.text(ctx, s, 12.5f, VeloTheme.textSecondary(ctx, incognito), false);
        t.setPadding(0, dp(ctx, 3), 0, 0);
        t.setLineSpacing(dp(ctx, 1.5f), 1f);
        return t;
    }

    static LinearLayout textColumn(Context ctx, boolean incognito, String t, String s, TextView[] subOut) {
        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(title(ctx, incognito, t));
        if (!TextUtils.isEmpty(s) || subOut != null) {
            TextView st = sub(ctx, incognito, s == null ? "" : s);
            col.addView(st);
            if (subOut != null) {
                subOut[0] = st;
            }
        }
        return col;
    }

    /** Title + short explanation + switch; the whole row toggles. */
    static Row switchRow(Context ctx, boolean incognito, String group, String t, String s, boolean checked,
                         final CompoundButton.OnCheckedChangeListener l) {
        Row row = new Row(ctx, incognito, group + " " + t + " " + s);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(ctx, 16), dp(ctx, 13), dp(ctx, 12), dp(ctx, 13));
        LinearLayout col = textColumn(ctx, incognito, t, s, null);
        col.setPadding(0, 0, dp(ctx, 10), 0);
        row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        final Switch sw = themedSwitch(ctx, incognito);
        sw.setChecked(checked);
        sw.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton b, boolean on) {
                b.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                l.onCheckedChanged(b, on);
            }
        });
        row.addView(sw);
        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                sw.setChecked(!sw.isChecked());
            }
        });
        return row;
    }

    /** A switch that keeps the system's colours in the default look. */
    static Switch cardSwitch(Context ctx, boolean incognito) {
        return VeloGlass.on(ctx) ? themedSwitch(ctx, incognito) : new Switch(ctx);
    }

    static Switch themedSwitch(Context ctx, boolean incognito) {
        Switch sw = new Switch(ctx);
        boolean dark = VeloTheme.isDark(ctx, incognito);
        int acc = VeloTheme.accent(ctx, incognito);
        if (!VeloGlass.on(ctx)) {
            int[][] st = {{android.R.attr.state_checked}, {}};
            sw.setThumbTintList(new ColorStateList(st, new int[]{acc, dark ? 0xFFB9BDC7 : 0xFFFFFFFF}));
            sw.setTrackTintList(new ColorStateList(st,
                    new int[]{(acc & 0x00FFFFFF) | 0x66000000, dark ? 0xFF4A4D55 : 0xFFC9CDD6}));
            return sw;
        }
        // a glass tube that fills with colour, and a bright drop in it
        StateListDrawable tube = new StateListDrawable();
        tube.addState(new int[]{android.R.attr.state_checked}, VeloGlass.pane(ctx, 99f, (acc & 0x00FFFFFF) | 0xC2000000).clear()
                .outline(dp(ctx, 1), dark ? 0 : acc));
        tube.addState(new int[0], VeloGlass.pane(ctx, 99f, dark ? 0x26FFFFFF : 0x24324066).clear()
                .outline(dp(ctx, 1), dark ? 0 : 0x55465070));
        LayerDrawable track = new LayerDrawable(new Drawable[]{tube});
        track.setLayerSize(0, dp(ctx, 50), dp(ctx, 30));
        GradientDrawable drop = VeloTheme.gradient(0xFFFFFFFF, 0xFFE3E9F8, dp(ctx, 11));
        LayerDrawable thumb = new LayerDrawable(new Drawable[]{drop});
        thumb.setLayerSize(0, dp(ctx, 22), dp(ctx, 22));
        thumb.setLayerInset(0, dp(ctx, 4), dp(ctx, 4), dp(ctx, 4), dp(ctx, 4));
        sw.setThumbTintList(null);
        sw.setTrackTintList(null);
        sw.setTrackDrawable(track);
        sw.setThumbDrawable(thumb);
        sw.setSwitchMinWidth(dp(ctx, 50));
        return sw;
    }

    /** Title (+ optional explanation) with a picker under it. */
    static Row choiceRow(Context ctx, boolean incognito, String group, String t, String s, String extraHay, View picker) {
        Row row = new Row(ctx, incognito, group + " " + t + " " + (s == null ? "" : s) + " " + extraHay);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(dp(ctx, 16), dp(ctx, 13), dp(ctx, 16), dp(ctx, 14));
        row.addView(textColumn(ctx, incognito, t, s, null));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(ctx, 10);
        row.addView(picker, lp);
        return row;
    }

    /** Opens another screen: icon, title, live status line, chevron. {@code subOut[0]} receives the status view. */
    static Row linkRow(Context ctx, boolean incognito, String group, String icon, String t, String s,
                       TextView[] subOut, View.OnClickListener l) {
        Row row = new Row(ctx, incognito, group + " " + t + " " + s);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(ctx, 16), dp(ctx, 12), dp(ctx, 12), dp(ctx, 12));
        ImageView ic = new ImageView(ctx);
        ic.setImageDrawable(VeloIcons.stroke(ctx, icon, 20, VeloTheme.textSecondary(ctx, incognito)));
        ic.setScaleType(ImageView.ScaleType.CENTER);
        row.addView(ic, new LinearLayout.LayoutParams(dp(ctx, 24), dp(ctx, 24)));
        LinearLayout col = textColumn(ctx, incognito, t, s, subOut);
        col.setPadding(dp(ctx, 14), 0, dp(ctx, 8), 0);
        row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        ImageView chev = new ImageView(ctx);
        chev.setImageDrawable(VeloIcons.stroke(ctx, VeloIcons.CHEVRON_DOWN, 18, VeloTheme.textSecondary(ctx, incognito)));
        chev.setRotation(-90f);
        row.addView(chev, new LinearLayout.LayoutParams(dp(ctx, 20), dp(ctx, 20)));
        row.setOnClickListener(l);
        return row;
    }

    // ================================================================== pickers

    interface OnPick {
        void pick(int index);
    }

    /** Equal-width segments on a track; the selected pill slides to the tapped segment. */
    static final class Segmented extends FrameLayout {
        private final View pill;
        private final LinearLayout labels;
        private final int accentText;
        private final int plainText;
        private int selected;
        private OnPick onPick;

        Segmented(Context ctx, boolean incognito, String[] items, int sel, OnPick pick) {
            super(ctx);
            onPick = pick;
            setBackground(VeloTheme.panel(ctx, VeloTheme.omniboxBg(ctx, incognito), VeloGlass.pick(ctx, 20f, 14f), 0, 0));
            int pad = dp(ctx, 3);
            setPadding(pad, pad, pad, pad);
            accentText = VeloTheme.accent(ctx, incognito);
            plainText = VeloTheme.textSecondary(ctx, incognito);
            pill = new View(ctx);
            if (VeloGlass.on(ctx)) {
                pill.setBackground(VeloTheme.panel(ctx, VeloTheme.accentSoft(ctx, incognito), 17f, 0, 0));
            } else {
                boolean dark = VeloTheme.isDark(ctx, incognito);
                pill.setBackground(VeloTheme.rounded(ctx, dark ? VeloTheme.surfaceElevated(ctx, incognito) : 0xFFFFFFFF,
                        11f, dark ? 1 : 0, dark ? 0x22FFFFFF : 0));
                pill.setElevation(dark ? 0 : dp(ctx, 1.5f));
            }
            addView(pill, new LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT));
            labels = new LinearLayout(ctx);
            labels.setOrientation(LinearLayout.HORIZONTAL);
            for (int i = 0; i < items.length; i++) {
                final int idx = i;
                TextView tv = VeloTheme.text(ctx, items[i], 13f, plainText, true);
                tv.setGravity(Gravity.CENTER);
                tv.setSingleLine(true);
                tv.setEllipsize(TextUtils.TruncateAt.END);
                tv.setPadding(dp(ctx, 4), 0, dp(ctx, 4), 0);
                tv.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (idx == selected) {
                            return;
                        }
                        v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                        select(idx, true);
                        if (onPick != null) {
                            onPick.pick(idx);
                        }
                    }
                });
                labels.addView(tv, new LinearLayout.LayoutParams(0, dp(ctx, 36), 1f));
            }
            // Above the pill: its elevation shadow in light mode would otherwise be drawn over the selected label.
            labels.setElevation(dp(ctx, 4));
            addView(labels, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            selected = Math.max(0, Math.min(items.length - 1, sel));
            paintLabels();
        }

        private void paintLabels() {
            for (int i = 0; i < labels.getChildCount(); i++) {
                ((TextView) labels.getChildAt(i)).setTextColor(i == selected ? accentText : plainText);
            }
        }

        @Override
        protected void onMeasure(int wSpec, int hSpec) {
            int n = labels.getChildCount();
            if (n > 0) {
                int w = (MeasureSpec.getSize(wSpec) - getPaddingLeft() - getPaddingRight()) / n;
                ViewGroup.LayoutParams lp = pill.getLayoutParams();
                if (lp.width != w) {
                    lp.width = w;
                }
            }
            super.onMeasure(wSpec, hSpec);
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            super.onLayout(changed, l, t, r, b);
            int n = labels.getChildCount();
            if (n > 0 && !animating) {
                pill.setTranslationX(selected * (labels.getWidth() / (float) n));
            }
        }

        private boolean animating;

        void select(int idx, boolean animate) {
            selected = idx;
            paintLabels();
            int n = labels.getChildCount();
            if (n == 0 || labels.getWidth() == 0) {
                return;
            }
            float x = idx * (labels.getWidth() / (float) n);
            long d = animate ? VeloMotion.duration(getContext(), VeloMotion.LARGE_MS, false) : 0;
            pill.animate().cancel();
            if (d <= 0) {
                pill.setTranslationX(x);
                return;
            }
            animating = true;
            pill.animate().translationX(x).setDuration(d).setInterpolator(VeloMotion.EMPHASIZED)
                    .withEndAction(new Runnable() {
                        @Override
                        public void run() {
                            animating = false;
                        }
                    }).start();
        }
    }

    /** Chips that wrap onto new lines; one is selected. */
    static final class Chips extends ViewGroup {
        private final List<TextView> chips = new ArrayList<>();
        private final boolean incognito;
        private int selected;
        private final int gap;

        Chips(Context ctx, boolean incognito, String[] items, int sel, final OnPick pick) {
            super(ctx);
            this.incognito = incognito;
            gap = dp(ctx, 8);
            for (int i = 0; i < items.length; i++) {
                final int idx = i;
                TextView tv = VeloTheme.text(ctx, items[i], 13f, 0, true);
                tv.setGravity(Gravity.CENTER_VERTICAL);
                tv.setSingleLine(true);
                tv.setMinHeight(dp(ctx, 34));
                tv.setCompoundDrawablePadding(dp(ctx, 5));
                tv.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (idx == selected) {
                            return;
                        }
                        v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                        select(idx);
                        pick.pick(idx);
                    }
                });
                chips.add(tv);
                addView(tv);
            }
            select(Math.max(0, Math.min(items.length - 1, sel)));
        }

        void select(int idx) {
            selected = idx;
            Context ctx = getContext();
            int acc = VeloTheme.accent(ctx, incognito);
            for (int i = 0; i < chips.size(); i++) {
                TextView tv = chips.get(i);
                boolean on = i == idx;
                tv.setTextColor(on ? acc : VeloTheme.textPrimary(ctx, incognito));
                tv.setBackground(on
                        ? VeloTheme.panel(ctx, VeloTheme.accentSoft(ctx, incognito), 17f, dp(ctx, 1), acc)
                        : VeloGlass.on(ctx) ? VeloTheme.panel(ctx, VeloTheme.omniboxBg(ctx, incognito), 17f, 0, 0)
                        : VeloTheme.rounded(ctx, 0, 17f, dp(ctx, 1), VeloTheme.isDark(ctx, incognito) ? 0x33FFFFFF : 0x22000000));
                tv.setCompoundDrawablesWithIntrinsicBounds(on ? VeloIcons.stroke(ctx, VeloIcons.CHECK, 14, acc) : null,
                        null, null, null);
                tv.setPadding(dp(ctx, on ? 10 : 14), 0, dp(ctx, 14), 0);
            }
        }

        @Override
        protected void onMeasure(int wSpec, int hSpec) {
            int maxW = MeasureSpec.getSize(wSpec);
            int x = 0;
            int y = 0;
            int lineH = 0;
            for (TextView c : chips) {
                c.measure(MeasureSpec.makeMeasureSpec(maxW, MeasureSpec.AT_MOST), MeasureSpec.UNSPECIFIED);
                int cw = c.getMeasuredWidth();
                if (x > 0 && x + cw > maxW) {
                    x = 0;
                    y += lineH + gap;
                    lineH = 0;
                }
                x += cw + gap;
                lineH = Math.max(lineH, c.getMeasuredHeight());
            }
            setMeasuredDimension(maxW, y + lineH);
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            int maxW = r - l;
            int x = 0;
            int y = 0;
            int lineH = 0;
            for (TextView c : chips) {
                int cw = c.getMeasuredWidth();
                int ch = c.getMeasuredHeight();
                if (x > 0 && x + cw > maxW) {
                    x = 0;
                    y += lineH + gap;
                    lineH = 0;
                }
                c.layout(x, y, x + cw, y + ch);
                x += cw + gap;
                lineH = Math.max(lineH, ch);
            }
        }
    }

    /** Three tiles, each a tiny phone showing where the bars sit (0 top, 1 bottom, 2 split). */
    static LinearLayout barLayoutPicker(final Context ctx, final boolean incognito, String[] labels, int sel,
                                        final OnPick pick) {
        final LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.HORIZONTAL);
        final int[] cur = {sel};
        for (int i = 0; i < labels.length; i++) {
            final int idx = i;
            LinearLayout tile = new LinearLayout(ctx);
            tile.setOrientation(LinearLayout.VERTICAL);
            tile.setGravity(Gravity.CENTER_HORIZONTAL);
            tile.setPadding(dp(ctx, 6), dp(ctx, 10), dp(ctx, 6), dp(ctx, 8));
            ImageView phone = new ImageView(ctx);
            phone.setImageDrawable(new BarLayoutPreview(ctx, incognito, i));
            tile.addView(phone, new LinearLayout.LayoutParams(dp(ctx, 40), dp(ctx, 64)));
            TextView tv = VeloTheme.text(ctx, labels[i], 12.5f, VeloTheme.textPrimary(ctx, incognito), true);
            tv.setGravity(Gravity.CENTER);
            tv.setPadding(0, dp(ctx, 7), 0, 0);
            tile.addView(tv);
            tile.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (cur[0] == idx) {
                        return;
                    }
                    v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                    cur[0] = idx;
                    paintTiles(box, ctx, incognito, idx);
                    VeloMotion.pressFeedback(v);
                    pick.pick(idx);
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) {
                lp.leftMargin = dp(ctx, 8);
            }
            box.addView(tile, lp);
        }
        paintTiles(box, ctx, incognito, sel);
        return box;
    }

    private static void paintTiles(LinearLayout box, Context ctx, boolean incognito, int sel) {
        int acc = VeloTheme.accent(ctx, incognito);
        for (int i = 0; i < box.getChildCount(); i++) {
            View tile = box.getChildAt(i);
            boolean on = i == sel;
            tile.setBackground(on
                    ? VeloTheme.panel(ctx, VeloTheme.accentSoft(ctx, incognito), VeloGlass.pick(ctx, 18f, 14f), dp(ctx, 1.5f), acc)
                    : VeloTheme.panel(ctx, VeloTheme.omniboxBg(ctx, incognito), VeloGlass.pick(ctx, 18f, 14f), dp(ctx, 1),
                    VeloTheme.isDark(ctx, incognito) ? 0x14FFFFFF : 0x0F000000));
            ImageView phone = (ImageView) ((ViewGroup) tile).getChildAt(0);
            ((BarLayoutPreview) phone.getDrawable()).setActive(on);
            ((TextView) ((ViewGroup) tile).getChildAt(1)).setTextColor(on ? acc : VeloTheme.textPrimary(ctx, incognito));
        }
    }

    /** Phone outline, page lines and the bars of one toolbar layout. */
    static final class BarLayoutPreview extends Drawable {
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint page = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private final int layout;
        private final float density;
        private final int accent;
        private final int idle;

        BarLayoutPreview(Context ctx, boolean incognito, int layout) {
            this.layout = layout;
            density = ctx.getResources().getDisplayMetrics().density;
            accent = VeloTheme.accent(ctx, incognito);
            idle = VeloTheme.textSecondary(ctx, incognito);
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeWidth(1.5f * density);
            stroke.setColor(idle);
            fill.setColor(idle);
            page.setColor((idle & 0x00FFFFFF) | 0x40000000);
        }

        void setActive(boolean on) {
            stroke.setColor(on ? accent : idle);
            fill.setColor(on ? accent : idle);
            invalidateSelf();
        }

        @Override
        public void draw(Canvas c) {
            Rect b = getBounds();
            float d = density;
            float s = stroke.getStrokeWidth() / 2f;
            r.set(b.left + s, b.top + s, b.right - s, b.bottom - s);
            c.drawRoundRect(r, 7 * d, 7 * d, stroke);
            float l = b.left + 5 * d;
            float rr = b.right - 5 * d;
            float barH = 6 * d;
            float top = b.top + 6 * d;
            float bottom = b.bottom - 6 * d;
            boolean barTop = layout == 0 || layout == 2;
            boolean barBottom = layout == 1 || layout == 2;
            float y0 = barTop ? top + barH + 4 * d : top + 2 * d;
            float y1 = barBottom ? bottom - barH - 4 * d : bottom - 2 * d;
            for (float y = y0; y + 2 * d <= y1; y += 6 * d) {
                float w = ((int) ((y - y0) / (6 * d)) % 3 == 2) ? (rr - l) * 0.6f : (rr - l);
                r.set(l, y, l + w, y + 2.4f * d);
                c.drawRoundRect(r, d, d, page);
            }
            if (barTop) {
                r.set(l, top, rr, top + barH);
                c.drawRoundRect(r, barH / 2f, barH / 2f, fill);
            }
            if (barBottom) {
                if (layout == 2) {
                    float cx = (l + rr) / 2f;
                    float cy = bottom - barH / 2f;
                    for (int k = -2; k <= 2; k++) {
                        c.drawCircle(cx + k * 5.5f * d, cy, 1.6f * d, fill);
                    }
                } else {
                    r.set(l, bottom - barH, rr, bottom);
                    c.drawRoundRect(r, barH / 2f, barH / 2f, fill);
                }
            }
        }

        @Override
        public void setAlpha(int alpha) {
            stroke.setAlpha(alpha);
            fill.setAlpha(alpha);
        }

        @Override
        public void setColorFilter(ColorFilter cf) {
            stroke.setColorFilter(cf);
            fill.setColorFilter(cf);
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    // ================================================================== drawer

    /** Drawers report here so only one stays open and the screen can scroll to it. */
    interface DrawerHost {
        void onDrawerOpening(Drawer d);

        void onDrawerOpened(Drawer d);

        /** The drawer folds away (tap, drag or another drawer opening). */
        void onDrawerClosing(Drawer d);

        /** Opening with motion: the place for the burst from the drawer's icon. */
        void onDrawerBurst(Drawer d, View icon);
    }

    /**
     * A group card. Pull its header down (or tap it) and the rows unfold under the finger;
     * push up (or tap) to fold them away. Released past 35 % or flicked, it finishes the move.
     */
    static final class Drawer extends LinearLayout {
        final String key;
        final String groupTitle;
        final int hue;
        final Header header;
        final LinearLayout body;
        private final FrameLayout clip;
        private final TextView summaryTv;
        private final ImageView chevron;
        private final View grip;
        private final DrawerHost host;
        final List<Row> rows = new ArrayList<>();
        private float progress;
        private boolean open;
        private boolean locked;
        private int naturalH;
        private ValueAnimator anim;
        private final ImageView iconView;
        private VeloActionLight.OrbitBorder rim;

        /** Icon colour of a group hue: lighter on dark surfaces so it keeps contrast. */
        static int hueTone(int hue, boolean dark) {
            return dark ? PageTint.blend(hue, 0xFFFFFFFF, 0.30f) : PageTint.blend(hue, 0xFF000000, 0.08f);
        }

        Drawer(Context ctx, boolean incognito, String key, String icon, String title, int hue, DrawerHost host) {
            super(ctx);
            this.key = key;
            this.groupTitle = title;
            this.hue = hue;
            this.host = host;
            setOrientation(VERTICAL);
            boolean dark = VeloTheme.isDark(ctx, incognito);
            int surface = VeloTheme.surface(ctx, incognito);
            int tone = hueTone(hue, dark);

            header = new Header(ctx, this);
            header.setOrientation(VERTICAL);
            // Each group has its own hue: a little of it in the header's glass + the icon chip.
            // Default look: a faint wash on the whole card, slightly see-through for the room's aurora.
            View lit = header;
            if (VeloGlass.on(ctx)) {
                int milk = VeloGlass.bodyTint(VeloGlass.mode(ctx, incognito));
                header.setBackground(VeloTheme.ripple(ctx, VeloGlass.pane(ctx, 24f, (PageTint.blend(milk | 0xFF000000,
                        hue, dark ? 0.30f : 0.14f) & 0x00FFFFFF) | (milk & 0xFF000000)), 24f, dark));
            } else {
                lit = this;
                int clear = dark ? 0xC8000000 : 0xD6000000;
                GradientDrawable bg = VeloTheme.gradient(
                        (PageTint.blend(surface, hue, dark ? 0.12f : 0.07f) & 0x00FFFFFF) | clear,
                        (surface & 0x00FFFFFF) | clear, dp(ctx, 22));
                if (dark) {
                    bg.setStroke(1, 0x10FFFFFF);
                }
                setBackground(bg);
                setClipToOutline(true);
                header.setBackground(VeloTheme.ripple(ctx, 0, 22f, dark));
            }
            if (VeloActionLight.enabled(ctx)) {
                rim = new VeloActionLight.OrbitBorder(ctx, VeloGlass.pick(ctx, 24f, 22f), tone, dark, false);
                lit.setForeground(rim);
            }
            header.setContentDescription(title);
            LinearLayout line = new LinearLayout(ctx);
            line.setOrientation(HORIZONTAL);
            line.setGravity(Gravity.CENTER_VERTICAL);
            line.setPadding(dp(ctx, 14), dp(ctx, 14), dp(ctx, 14), dp(ctx, 6));
            ImageView ic = new ImageView(ctx);
            ic.setImageDrawable(VeloIcons.chipLayer(ctx, icon, 40, 9, tone,
                    PageTint.blend(surface, hue, dark ? 0.26f : 0.16f)));
            line.addView(ic, new LayoutParams(dp(ctx, 40), dp(ctx, 40)));
            iconView = ic;
            LinearLayout col = new LinearLayout(ctx);
            col.setOrientation(VERTICAL);
            col.setPadding(dp(ctx, 14), 0, dp(ctx, 8), 0);
            col.addView(VeloTheme.text(ctx, title, 16f, VeloTheme.textPrimary(ctx, incognito), true));
            summaryTv = sub(ctx, incognito, "");
            summaryTv.setSingleLine(true);
            summaryTv.setEllipsize(TextUtils.TruncateAt.END);
            col.addView(summaryTv);
            line.addView(col, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            chevron = new ImageView(ctx);
            chevron.setImageDrawable(VeloIcons.stroke(ctx, VeloIcons.CHEVRON_DOWN, 20, VeloTheme.textSecondary(ctx, incognito)));
            chevron.setScaleType(ImageView.ScaleType.CENTER);
            line.addView(chevron, new LayoutParams(dp(ctx, 28), dp(ctx, 28)));
            header.addView(line);
            // Grip: the small handle that says "pull me".
            grip = new View(ctx);
            grip.setBackground(VeloTheme.panel(ctx, (VeloTheme.textSecondary(ctx, incognito) & 0x00FFFFFF) | 0x55000000,
                    2f, 0, 0));
            LayoutParams glp = new LayoutParams(dp(ctx, 28), dp(ctx, 3.5f));
            glp.gravity = Gravity.CENTER_HORIZONTAL;
            glp.bottomMargin = dp(ctx, 6);
            header.addView(grip, glp);
            addView(header, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            clip = new FrameLayout(ctx);
            clip.setClipChildren(true);
            body = new LinearLayout(ctx);
            body.setOrientation(VERTICAL);
            body.setPadding(0, 0, 0, dp(ctx, VeloGlass.pick(ctx, 8f, 6f)));
            clip.addView(body, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));
            addView(clip, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            apply(0f, false);
        }

        void addRow(Row r) {
            r.divider = !rows.isEmpty();
            rows.add(r);
            LayoutParams lp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(getContext(), VeloGlass.pick(getContext(), 8f, 0f));
            body.addView(r, lp);
        }

        void setSummary(String s) {
            summaryTv.setText(s);
        }

        boolean isOpen() {
            return open;
        }

        /** Search mode: rows are filtered from outside and the drawer can't be folded. */
        void setLocked(boolean l) {
            locked = l;
            header.setClickable(!l);
        }

        /** Shows only the rows matching the query; returns how many matched. */
        int filter(String query) {
            int n = 0;
            for (Row r : rows) {
                boolean m = SettingsSpec.matches(r.hay, query);
                r.setVisibility(m ? VISIBLE : GONE);
                r.divider = m && n > 0;
                r.invalidate();
                if (m) {
                    n++;
                }
            }
            return n;
        }

        void toggle() {
            settle(!open, true);
        }

        void settle(boolean target, boolean animate) {
            boolean opening = target && !open;
            boolean closing = !target && open;
            open = target;
            if (opening && host != null) {
                host.onDrawerOpening(this);
            }
            if (closing && host != null) {
                host.onDrawerClosing(this);
            }
            if (opening && animate && !locked) {
                celebrate();
            }
            if (anim != null) {
                anim.cancel();
                anim = null;
            }
            float to = target ? 1f : 0f;
            long d = animate ? SettingsSpec.settleDuration(
                    VeloMotion.duration(getContext(), VeloMotion.LARGE_MS + 60, !target), progress, to) : 0;
            if (d <= 0 || !isLaidOut()) {
                apply(to, false);
                if (target && host != null && isLaidOut()) {
                    host.onDrawerOpened(this);
                }
                return;
            }
            measureNatural();
            ValueAnimator a = ValueAnimator.ofFloat(progress, to);
            a.setDuration(d);
            a.setInterpolator(VeloMotion.EMPHASIZED);
            a.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                @Override
                public void onAnimationUpdate(ValueAnimator va) {
                    apply((Float) va.getAnimatedValue(), true);
                }
            });
            final boolean endOpen = target;
            a.addListener(new AnimatorListenerAdapter() {
                private boolean cancelled;

                @Override
                public void onAnimationCancel(Animator animation) {
                    cancelled = true;
                }

                @Override
                public void onAnimationEnd(Animator animation) {
                    if (cancelled) {
                        return;
                    }
                    anim = null;
                    apply(endOpen ? 1f : 0f, false);
                    if (endOpen && host != null) {
                        host.onDrawerOpened(Drawer.this);
                    }
                }
            });
            anim = a;
            a.start();
        }

        /** Opening: the icon chip pops and the group's light runs once around the card. */
        private void celebrate() {
            if (rim != null) {
                rim.surge();
            }
            if (host != null) {
                host.onDrawerBurst(this, iconView);
            }
            cascade();
            if (VeloMotion.spatial(getContext())) {
                iconView.animate().cancel();
                iconView.setScaleX(0.82f);
                iconView.setScaleY(0.82f);
                iconView.setRotation(-12f);
                iconView.animate().scaleX(1f).scaleY(1f).rotation(0f)
                        .setDuration(VeloMotion.duration(getContext(), 360, false))
                        .setInterpolator(new android.view.animation.OvershootInterpolator(2.2f)).start();
            }
        }

        /** Rows deal in one after another, like cards from a hand. */
        private void cascade() {
            if (!VeloMotion.spatial(getContext())) {
                return;
            }
            int shown = 0;
            float dx = dp(getContext(), 28);
            long base = VeloMotion.duration(getContext(), 380, false);
            for (Row r : rows) {
                if (r.getVisibility() != VISIBLE) {
                    continue;
                }
                r.animate().cancel();
                r.setAlpha(0f);
                r.setTranslationX(shown % 2 == 0 ? dx : -dx);
                r.animate().alpha(1f).translationX(0f).setStartDelay(60L + shown * 38L).setDuration(base)
                        .setInterpolator(VeloMotion.EMPHASIZED).start();
                shown++;
            }
        }

        private void measureNatural() {
            int w = clip.getWidth() > 0 ? clip.getWidth() : getWidth();
            if (w <= 0) {
                naturalH = 0;
                return;
            }
            body.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
            naturalH = body.getMeasuredHeight();
        }

        /** {@code moving}: height follows progress; otherwise open = wrap content (rows may change). */
        private void apply(float p, boolean moving) {
            progress = p;
            ViewGroup.LayoutParams lp = clip.getLayoutParams();
            if (p <= 0f) {
                clip.setVisibility(GONE);
            } else {
                clip.setVisibility(VISIBLE);
                int h = (!moving && p >= 1f) ? ViewGroup.LayoutParams.WRAP_CONTENT : Math.round(naturalH * p);
                if (lp.height != h) {
                    lp.height = h;
                    clip.setLayoutParams(lp);
                }
            }
            float q = Math.min(1f, p);
            body.setAlpha(Math.min(1f, q * 1.6f));
            body.setTranslationY(VeloMotion.spatial(getContext()) ? (1f - q) * -dp(getContext(), 14) : 0f);
            chevron.setRotation(180f * q);
            grip.setAlpha(1f - q);
            header.setActivated(open);
        }

        // ---- drag (driven by Header)

        private float dragStart;

        void beginDrag() {
            if (anim != null) {
                anim.cancel();
                anim = null;
            }
            measureNatural();
            dragStart = progress;
        }

        void dragBy(float dy) {
            float before = progress;
            float p = SettingsSpec.dragProgress(dragStart, dy, naturalH);
            apply(p, true);
            if (SettingsSpec.crossedTick(before, p)) {
                header.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            }
        }

        void endDrag(float velocityDpPerS) {
            boolean target = SettingsSpec.settleOpen(open, progress, velocityDpPerS);
            if (target == open) {
                // Back to where it was: no host callback, just spring back.
                settleQuiet(open);
            } else {
                settle(target, true);
            }
        }

        private void settleQuiet(boolean target) {
            open = target;
            float to = target ? 1f : 0f;
            long d = SettingsSpec.settleDuration(VeloMotion.duration(getContext(), VeloMotion.LARGE_MS, false), progress, to);
            if (d <= 0) {
                apply(to, false);
                return;
            }
            ValueAnimator a = ValueAnimator.ofFloat(progress, to);
            a.setDuration(d);
            a.setInterpolator(VeloMotion.DECELERATE);
            a.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                @Override
                public void onAnimationUpdate(ValueAnimator va) {
                    apply((Float) va.getAnimatedValue(), true);
                }
            });
            final float end = to;
            a.addListener(new AnimatorListenerAdapter() {
                private boolean cancelled;

                @Override
                public void onAnimationCancel(Animator animation) {
                    cancelled = true;
                }

                @Override
                public void onAnimationEnd(Animator animation) {
                    if (!cancelled) {
                        anim = null;
                        apply(end, false);
                    }
                }
            });
            anim = a;
            a.start();
        }

        boolean canDrag(float dy) {
            return !locked && (open ? dy < 0 : dy > 0);
        }
    }

    /**
     * Drawer header: a tap toggles; a vertical pull in the drawer's direction drags it. A pull the
     * other way is handed back to the scroll view, so the page still scrolls from any header.
     */
    static final class Header extends LinearLayout {
        private final Drawer drawer;
        private final int slop;
        private float downX;
        private float downY;
        private float startY;
        private boolean decided;
        private boolean dragging;
        private VelocityTracker vt;

        Header(Context ctx, Drawer d) {
            super(ctx);
            drawer = d;
            slop = ViewConfiguration.get(ctx).getScaledTouchSlop();
            setClickable(true);
            setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    drawer.toggle();
                }
            });
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = e.getRawX();
                    downY = e.getRawY();
                    decided = false;
                    dragging = false;
                    if (vt != null) {
                        vt.recycle();
                    }
                    vt = VelocityTracker.obtain();
                    vt.addMovement(e);
                    if (getParent() != null) {
                        getParent().requestDisallowInterceptTouchEvent(true);
                    }
                    super.onTouchEvent(e);
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    if (vt != null) {
                        vt.addMovement(e);
                    }
                    float dx = e.getRawX() - downX;
                    float dy = e.getRawY() - downY;
                    if (!dragging) {
                        if (!decided && (Math.abs(dx) > slop || Math.abs(dy) > slop)) {
                            decided = true;
                            if (Math.abs(dy) > Math.abs(dx) && drawer.canDrag(dy)) {
                                dragging = true;
                                startY = e.getRawY();
                                MotionEvent c = MotionEvent.obtain(e);
                                c.setAction(MotionEvent.ACTION_CANCEL);
                                super.onTouchEvent(c);
                                c.recycle();
                                setPressed(false);
                                drawer.beginDrag();
                            } else if (getParent() != null) {
                                getParent().requestDisallowInterceptTouchEvent(false);
                            }
                        }
                        if (!dragging) {
                            return super.onTouchEvent(e);
                        }
                    }
                    drawer.dragBy(e.getRawY() - startY);
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    boolean wasDragging = dragging;
                    float vy = 0f;
                    if (vt != null) {
                        vt.addMovement(e);
                        vt.computeCurrentVelocity(1000);
                        vy = vt.getYVelocity() / getResources().getDisplayMetrics().density;
                        vt.recycle();
                        vt = null;
                    }
                    dragging = false;
                    if (wasDragging) {
                        drawer.endDrag(e.getActionMasked() == MotionEvent.ACTION_CANCEL ? 0f : vy);
                        return true;
                    }
                    return super.onTouchEvent(e);
                }
                default:
                    return super.onTouchEvent(e);
            }
        }
    }
}
