package com.velo.browser;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Velo bottom sheet: rounded card that slides up (220 ms, emphasised curve) over a fading scrim and can
 * be dragged down to close. The window itself has no animation; the content view animates, so the
 * motion follows the in-app "Hiệu ứng" setting.
 */
public final class VeloSheet {

    public interface OnDismiss {
        void onDismissed();
    }

    private final Dialog dialog;
    private final FrameLayout frame;
    private final LinearLayout card;
    private final boolean incognito;
    private boolean dismissing = false;
    private OnDismiss onDismiss;
    private final android.app.Activity host;
    private BarWaves waves;

    public VeloSheet(Context ctx, boolean incognito) {
        this.incognito = incognito;
        Context c = ctx;
        while (c instanceof android.content.ContextWrapper && !(c instanceof android.app.Activity)) {
            c = ((android.content.ContextWrapper) c).getBaseContext();
        }
        host = c instanceof android.app.Activity ? (android.app.Activity) c : null;
        dialog = new Dialog(ctx);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        frame = new FrameLayout(ctx) {
            @Override
            public boolean onInterceptTouchEvent(MotionEvent ev) {
                if (waves != null) {
                    waves.wake();
                }
                return dragHelper.intercept(ev) || super.onInterceptTouchEvent(ev);
            }

            @Override
            public boolean onTouchEvent(MotionEvent ev) {
                return dragHelper.touch(ev) || super.onTouchEvent(ev);
            }

            @Override
            protected void onConfigurationChanged(android.content.res.Configuration c) {
                super.onConfigurationChanged(c);
                VeloScreen.fitSheet(card); // 1.3.0: fold / unfold / rotate with the sheet open
            }
        };
        card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setClickable(true);
        VeloGlass.sheet(card, incognito);
        // top specular highlight: a 1 px glass edge, bright at the top and gone by the bottom (1.1.3)
        if (!VeloGlass.on(ctx) && VeloTheme.isDark(ctx, incognito)) {
            card.setForeground(VeloActionLight.rim(ctx, 24f, true));
        }
        final int p = VeloTheme.dp(ctx, 18);
        final int basePadBottom = VeloTheme.dp(ctx, 20);
        card.setPadding(p, VeloTheme.dp(ctx, 12), p, basePadBottom);
        // Edge-to-edge windows (targetSdk 35 on Android 15+) draw the sheet under the navigation bar:
        // keep the last row above it. Non edge-to-edge windows report 0 here, so nothing changes.
        frame.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public android.view.WindowInsets onApplyWindowInsets(View v, android.view.WindowInsets insets) {
                int nav = android.os.Build.VERSION.SDK_INT >= 30
                        ? insets.getInsets(android.view.WindowInsets.Type.navigationBars()).bottom : 0;
                card.setPadding(card.getPaddingLeft(), card.getPaddingTop(), card.getPaddingRight(),
                        basePadBottom + Math.max(0, nav));
                return insets;
            }
        });
        View handle = new View(ctx);
        handle.setBackground(VeloTheme.panel(ctx, VeloTheme.divider(ctx, incognito), 99f, 0, 0));
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(VeloTheme.dp(ctx, 36), VeloTheme.dp(ctx, 4));
        hlp.gravity = Gravity.CENTER_HORIZONTAL;
        hlp.bottomMargin = VeloTheme.dp(ctx, 14);
        card.addView(handle, hlp);
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        frame.addView(card, clp);
        VeloScreen.fitSheet(card); // 1.3.0: big screens: at most 560 dp wide, centred
        dialog.setCanceledOnTouchOutside(true);
        dialog.setOnDismissListener(new android.content.DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(android.content.DialogInterface d) {
                pushBack(false);
                if (onDismiss != null) {
                    onDismiss.onDismissed();
                }
            }
        });
    }

    public Context getContext() {
        return dialog.getContext();
    }

    public Dialog getDialog() {
        return dialog;
    }

    public LinearLayout body() {
        return card;
    }

    public VeloSheet setOnDismiss(OnDismiss d) {
        this.onDismiss = d;
        return this;
    }

    /** Liquid look: the sheet itself is flat like the toolbar; the picture lives and moves only inside its buttons. */
    VeloSheet flowing() {
        if (VeloGlass.on(getContext())) {
            VeloGlass.Backdrop b = VeloGlass.liquidSheet(card, incognito)
                    .plain(VeloTheme.surfaceElevated(getContext(), incognito));
            b.setTone(0);
            waves = new BarWaves(card, new VeloGlass.Backdrop[]{b}, new BarWaves.Stage() {
                @Override
                public boolean inFront() {
                    return dialog.isShowing() && card.getWindowVisibility() == View.VISIBLE;
                }

                @Override
                public boolean hold() {
                    return card.getTranslationY() != 0f; // sliding in or out, or under the finger
                }
            });
        }
        return this;
    }

    public VeloSheet title(String title, String subtitle) {
        Context ctx = getContext();
        TextView t = VeloTheme.text(ctx, title, 17f, VeloTheme.textPrimary(ctx, incognito), true);
        card.addView(t);
        if (!TextUtils.isEmpty(subtitle)) {
            TextView s = VeloTheme.text(ctx, subtitle, 13f, VeloTheme.textSecondary(ctx, incognito), false);
            s.setPadding(0, VeloTheme.dp(ctx, 4), 0, 0);
            card.addView(s);
        }
        View gap = new View(ctx);
        card.addView(gap, new LinearLayout.LayoutParams(1, VeloTheme.dp(ctx, 12)));
        return this;
    }

    /** List row (icon optional). The sheet closes before {@code action} runs. */
    public VeloSheet row(String icon, String label, final Runnable action) {
        Context ctx = getContext();
        boolean dark = VeloTheme.isDark(ctx, incognito);
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(VeloTheme.dp(ctx, 48));
        row.setPadding(VeloTheme.dp(ctx, 12), VeloTheme.dp(ctx, 10), VeloTheme.dp(ctx, 12), VeloTheme.dp(ctx, 10));
        row.setBackground(VeloTheme.ripple(ctx, VeloTheme.surfaceElevated(ctx, incognito), VeloGlass.pick(ctx, 17f, 12f), dark));
        if (icon != null) {
            android.widget.ImageView ic = new android.widget.ImageView(ctx);
            ic.setImageDrawable(VeloIcons.stroke(ctx, icon, 20, VeloTheme.textPrimary(ctx, incognito)));
            row.addView(ic, new LinearLayout.LayoutParams(VeloTheme.dp(ctx, 22), VeloTheme.dp(ctx, 22)));
        }
        TextView tv = VeloTheme.text(ctx, label, 15f, VeloTheme.textPrimary(ctx, incognito), false);
        tv.setPadding(icon != null ? VeloTheme.dp(ctx, 14) : 0, 0, 0, 0);
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissThen(action);
            }
        });
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = VeloTheme.dp(ctx, VeloGlass.pick(ctx, 7f, 0f));
        card.addView(row, rlp);
        return this;
    }

    /** Horizontal button bar; the first button is the primary (filled accent) one. */
    public VeloSheet buttons(String[] labels, final Runnable[] actions) {
        Context ctx = getContext();
        boolean dark = VeloTheme.isDark(ctx, incognito);
        LinearLayout bar = new LinearLayout(ctx);
        bar.setOrientation(LinearLayout.VERTICAL);
        for (int i = 0; i < labels.length; i++) {
            final Runnable act = i < actions.length ? actions[i] : null;
            boolean primary = i == 0;
            TextView b = VeloTheme.text(ctx, labels[i], 15f,
                    primary ? (dark ? BarChip.HERO_ICON_DARK : 0xFFFFFFFF) : VeloTheme.accent(ctx, incognito), true);
            b.setGravity(Gravity.CENTER);
            b.setMinHeight(VeloTheme.dp(ctx, 46));
            b.setBackground(primary
                    ? VeloTheme.ripple(ctx, VeloTheme.accent(ctx, incognito), 23f, dark)
                    : VeloTheme.ripple(ctx, VeloTheme.lit(ctx, VeloTheme.surfaceElevated(ctx, incognito)), 23f, dark));
            b.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    dismissThen(act);
                }
            });
            VeloMotion.pressFeedback(b);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = VeloTheme.dp(ctx, VeloGlass.on(ctx) || i == 0 ? 8 : 4);
            bar.addView(b, lp);
        }
        card.addView(bar);
        return this;
    }

    public void show() {
        Window w = dialog.getWindow();
        dialog.setContentView(frame, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.setWindowAnimations(0);
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setDimAmount(0.45f);
        }
        dialog.show();
        if (w != null) {
            w.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT);
            w.setGravity(Gravity.BOTTOM);
        }
        frame.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismiss();
            }
        });
        animateIn(card);
        pushBack(true);
        if (waves != null) {
            waves.wake();
        }
    }

    /**
     * Micro-parallax: the browser behind the sheet recedes to 96 % while the sheet is up, and comes back
     * when it closes (scale only: the dim already darkens it, and a lasting alpha would cost an offscreen pass).
     */
    private void pushBack(boolean back) {
        if (host == null || host.isFinishing()) {
            return;
        }
        View root = host.findViewById(android.R.id.content);
        if (root == null) {
            return;
        }
        float to = back ? VeloMotionSpec.SHEET_BACK_SCALE : 1f;
        if (root.getScaleX() == to && root.getScaleY() == to) {
            return;
        }
        long d = VeloMotion.duration(host, VeloMotion.LARGE_MS, !back);
        if (d <= 0 || !VeloMotion.spatial(host) || !root.isAttachedToWindow()) {
            root.animate().cancel();
            root.setScaleX(back && VeloMotion.spatial(host) ? to : 1f);
            root.setScaleY(back && VeloMotion.spatial(host) ? to : 1f);
            return;
        }
        root.setPivotX(root.getWidth() / 2f);
        root.setPivotY(root.getHeight() / 2f);
        VeloMotion.animate(root, d, back ? VeloMotion.EMPHASIZED : VeloMotion.DECELERATE, false)
                .scaleX(to).scaleY(to).start();
    }

    /** Slide-up entrance for any sheet content view (also used by the older VeloSheets dialogs). */
    public static void animateIn(final View content) {
        final Context ctx = content.getContext();
        if (VeloMotion.duration(ctx, VeloMotion.LARGE_MS, false) <= 0) {
            return;
        }
        content.setAlpha(VeloMotion.spatial(ctx) ? 1f : 0f);
        content.setVisibility(View.INVISIBLE);
        content.post(new Runnable() {
            @Override
            public void run() {
                content.setVisibility(View.VISIBLE);
                if (VeloMotion.spatial(ctx)) {
                    content.setTranslationY(Math.max(content.getHeight(), VeloTheme.dp(ctx, 120)));
                }
                content.animate().withEndAction(null).setStartDelay(0L).translationY(0f).alpha(1f)
                        .setDuration(VeloMotion.duration(ctx, VeloMotion.LARGE_MS, false))
                        .setInterpolator(VeloMotion.EMPHASIZED).withLayer().start();
            }
        });
    }

    public void dismiss() {
        dismissThen(null);
    }

    /** Closes the sheet (with its animation), then runs {@code after} (may be null). */
    public void dismissThen(final Runnable after) {
        if (dismissing) {
            return;
        }
        dismissing = true;
        Context ctx = getContext();
        long d = VeloMotion.duration(ctx, VeloMotion.LARGE_MS, true);
        if (d <= 0 || !card.isAttachedToWindow()) {
            safeDismiss();
            if (after != null) {
                after.run();
            }
            return;
        }
        pushBack(false);
        card.animate().cancel();
        card.animate().translationY(VeloMotion.spatial(ctx) ? card.getHeight() : 0f)
                .alpha(VeloMotion.spatial(ctx) ? 1f : 0f)
                .setDuration(d).setInterpolator(VeloMotion.ACCELERATE).withLayer()
                .withEndAction(new Runnable() {
                    @Override
                    public void run() {
                        safeDismiss();
                        if (after != null) {
                            after.run();
                        }
                    }
                }).start();
    }

    private void safeDismiss() {
        try {
            if (dialog.isShowing()) {
                dialog.dismiss();
            }
        } catch (RuntimeException e) {
            VeloLog.w("VeloSheet", "activity already gone", e);
        }
    }

    // ------------------------------------------------------------------ drag down to close

    private final DragHelper dragHelper = new DragHelper();

    private final class DragHelper {
        private float downY;
        private float downX;
        private boolean dragging;
        private VelocityTracker vt;
        private final int[] tmpLoc = new int[2];

        boolean intercept(MotionEvent ev) {
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downY = ev.getRawY();
                    downX = ev.getRawX();
                    dragging = false;
                    return false;
                case MotionEvent.ACTION_MOVE:
                    float dy = ev.getRawY() - downY;
                    int slop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
                    if (dy > slop && dy > Math.abs(ev.getRawX() - downX) && touchOnCard(ev) && !cardChildCanScrollUp()) {
                        downY = ev.getRawY();
                        dragging = true;
                        return true;
                    }
                    return false;
                default:
                    return false;
            }
        }

        boolean touch(MotionEvent ev) {
            if (!dragging) {
                return false;
            }
            if (vt == null) {
                vt = VelocityTracker.obtain();
            }
            vt.addMovement(ev);
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_MOVE:
                    card.setTranslationY(Math.max(0f, ev.getRawY() - downY));
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    vt.computeCurrentVelocity(1000);
                    float vy = vt.getYVelocity();
                    vt.recycle();
                    vt = null;
                    dragging = false;
                    if (card.getTranslationY() > card.getHeight() * 0.3f || vy > VeloTheme.dp(getContext(), 900)) {
                        dismiss();
                    } else {
                        card.animate().withEndAction(null).setStartDelay(0L).translationY(0f)
                                .setDuration(VeloMotion.duration(getContext(), VeloMotion.SMALL_MS, false))
                                .setInterpolator(VeloMotion.EMPHASIZED).start();
                    }
                    return true;
                default:
                    return true;
            }
        }

        private boolean touchOnCard(MotionEvent ev) {
            card.getLocationOnScreen(tmpLoc);
            return ev.getRawY() >= tmpLoc[1];
        }

        private boolean cardChildCanScrollUp() {
            for (int i = 0; i < card.getChildCount(); i++) {
                View c = card.getChildAt(i);
                if (c instanceof android.widget.ScrollView && c.canScrollVertically(-1)) {
                    return true;
                }
            }
            return false;
        }
    }
}
