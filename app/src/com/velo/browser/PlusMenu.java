package com.velo.browser;

import android.content.Context;
import android.graphics.Color;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * 1.1.4: the menu of the address bar's "+" button when it is held. It opens right above (bottom bar) or
 * below (top bar) the finger; sliding onto an item and lifting picks it in one movement, or the menu
 * stays open for a tap. A tap outside closes it.
 */
final class PlusMenu {

    static final class Item {
        final String icon;
        final String label;
        final String detail;
        final Runnable action;

        Item(String icon, String label, String detail, Runnable action) {
            this.icon = icon;
            this.label = label;
            this.detail = detail;
            this.action = action;
        }
    }


    private final Context ctx;
    private final FrameLayout parent;
    private final FrameLayout scrim;
    private final LinearLayout card;
    private final List<View> rows = new ArrayList<View>();
    private final List<Item> items;
    private final boolean dark;
    private int hovered = -1;
    private boolean closed = false;
    private final int[] loc = new int[2];

    private PlusMenu(Context ctx, FrameLayout parent, List<Item> items, boolean dark, int surface, int text,
                     int secondary) {
        this.ctx = ctx;
        this.parent = parent;
        this.items = items;
        this.dark = dark;
        scrim = new FrameLayout(ctx);
        scrim.setClickable(true);
        scrim.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismiss();
            }
        });
        card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(6);
        card.setPadding(pad, pad, pad, pad);
        if (VeloGlass.on(ctx)) {
            VeloGlass.room(card, surface == VeloTheme.INCOGNITO_ELEVATED ? VeloGlass.INCOGNITO
                    : dark ? VeloGlass.DARK : VeloGlass.LIGHT, 22f).from(0f, 220f);
            card.setElevation(dp(8));
        } else {
            VeloTheme.card(card, surface, 18f, 8f, dark);
        }
        card.setClickable(true);
        for (int i = 0; i < items.size(); i++) {
            final int idx = i;
            Item it = items.get(i);
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(12), dp(10), dp(16), dp(10));
            row.setMinimumHeight(dp(46));
            row.setBackground(VeloTheme.ripple(ctx, VeloTheme.lit(ctx, surface), VeloGlass.pick(ctx, 16f, 12f), dark));
            ImageView ic = new ImageView(ctx);
            ic.setImageDrawable(VeloIcons.stroke(ctx, it.icon, 20, text));
            row.addView(ic, new LinearLayout.LayoutParams(dp(22), dp(22)));
            LinearLayout texts = new LinearLayout(ctx);
            texts.setOrientation(LinearLayout.VERTICAL);
            TextView tv = VeloTheme.text(ctx, it.label, 14.5f, text, true);
            tv.setSingleLine(true);
            texts.addView(tv);
            if (!TextUtils.isEmpty(it.detail)) {
                TextView dv = VeloTheme.text(ctx, it.detail, 12f, secondary, false);
                dv.setSingleLine(true);
                dv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                texts.addView(dv);
            }
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            tlp.leftMargin = dp(14);
            row.addView(texts, tlp);
            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    pick(idx);
                }
            });
            rows.add(row);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.topMargin = i > 0 ? dp(VeloGlass.pick(ctx, 6f, 0f)) : 0;
            card.addView(row, rlp);
        }
    }

    private int dp(float v) {
        return VeloTheme.dp(ctx, v);
    }

    /**
     * Shows the menu for {@code anchor} (the + button). {@code above}: the bar is at the bottom, so the
     * menu opens above the button.
     */
    static PlusMenu show(Context ctx, FrameLayout parent, View anchor, boolean above, List<Item> items,
                         boolean dark, int surface, int text, int secondary) {
        PlusMenu m = new PlusMenu(ctx, parent, items, dark, surface, text, secondary);
        m.attach(anchor, above);
        return m;
    }

    private void attach(View anchor, boolean above) {
        int[] a = new int[2];
        int[] p = new int[2];
        anchor.getLocationInWindow(a);
        parent.getLocationInWindow(p);
        int width = Math.min(dp(260), parent.getWidth() - dp(24));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.LEFT | (above ? Gravity.BOTTOM : Gravity.TOP));
        int anchorCenter = (a[0] - p[0]) + anchor.getWidth() / 2;
        int anchorRight = a[0] - p[0] + anchor.getWidth();
        boolean leftSide = anchorCenter < parent.getWidth() / 2;
        int wantLeft = leftSide ? (a[0] - p[0]) : (anchorRight - width);
        lp.leftMargin = Math.max(dp(12), Math.min(parent.getWidth() - width - dp(12), wantLeft));
        if (above) {
            lp.bottomMargin = Math.max(dp(8), parent.getHeight() - (a[1] - p[1]) + dp(8));
        } else {
            lp.topMargin = Math.max(dp(8), a[1] - p[1] + anchor.getHeight() + dp(8));
        }
        scrim.addView(card, lp);
        parent.addView(scrim, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        float pivotX = Math.max(0f, Math.min(width, anchorCenter - lp.leftMargin));
        card.setPivotX(pivotX);
        card.setPivotY(above ? 0f : 0f);
        long d = VeloMotion.duration(ctx, VeloMotion.SMALL_MS, false);
        if (d > 0) {
            card.setAlpha(0f);
            card.setScaleX(0.92f);
            card.setScaleY(0.92f);
            card.setTranslationY(above ? dp(10) : -dp(10));
            card.post(new Runnable() {
                @Override
                public void run() {
                    card.setPivotY(card.getHeight() > 0 && card.getLayoutParams() instanceof FrameLayout.LayoutParams
                            && (((FrameLayout.LayoutParams) card.getLayoutParams()).gravity & Gravity.BOTTOM) == Gravity.BOTTOM
                            ? card.getHeight() : 0f);
                }
            });
            VeloMotion.animate(card, d, VeloMotion.DECELERATE, false)
                    .alpha(1f).scaleX(1f).scaleY(1f).translationY(0f).start();
        }
        anchor.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
    }

    boolean isShowing() {
        return !closed;
    }

    /** Finger moving after the long press (screen coordinates). */
    void onDrag(MotionEvent ev) {
        if (closed) {
            return;
        }
        int i = rowAt(ev.getRawX(), ev.getRawY());
        if (i != hovered) {
            if (hovered >= 0) {
                rows.get(hovered).setPressed(false);
            }
            hovered = i;
            if (i >= 0) {
                rows.get(i).setPressed(true);
                rows.get(i).performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            }
        }
    }

    /** Finger lifted after the long press: picks the item under it; else the menu stays for a tap. */
    void onRelease(MotionEvent ev) {
        if (closed) {
            return;
        }
        int i = rowAt(ev.getRawX(), ev.getRawY());
        if (hovered >= 0) {
            rows.get(hovered).setPressed(false);
        }
        hovered = -1;
        if (i >= 0) {
            pick(i);
        }
    }

    private int rowAt(float rawX, float rawY) {
        for (int i = 0; i < rows.size(); i++) {
            View r = rows.get(i);
            r.getLocationOnScreen(loc);
            if (rawX >= loc[0] && rawX < loc[0] + r.getWidth() && rawY >= loc[1] && rawY < loc[1] + r.getHeight()) {
                return i;
            }
        }
        return -1;
    }

    private void pick(int i) {
        if (closed || i < 0 || i >= items.size()) {
            return;
        }
        final Runnable action = items.get(i).action;
        dismiss();
        if (action != null) {
            action.run();
        }
    }

    void dismiss() {
        if (closed) {
            return;
        }
        closed = true;
        final View s = scrim;
        long d = VeloMotion.duration(ctx, VeloMotion.SMALL_MS, true);
        if (d <= 0) {
            parent.removeView(s);
        } else {
            s.setClickable(false);
            VeloMotion.animate(card, d, VeloMotion.ACCELERATE, false).alpha(0f).scaleX(0.96f).scaleY(0.96f)
                    .withEndAction(new Runnable() {
                        @Override
                        public void run() {
                            parent.removeView(s);
                        }
                    }).start();
        }
    }
}
