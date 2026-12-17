package com.velo.browser;

import android.content.Context;
import android.graphics.Color;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * The dark bar at the bottom of the browser with one action ("Đã đóng tab · Hoàn tác", blocked jumps,
 * "Nhà mạng đang chặn … · Mở bằng DNS bảo mật"). One at a time: a new one replaces the old.
 * (Moved out of VeloBrowserActivity in 1.2.8.)
 */
final class UndoBar {

    /** How long a bar stays when the caller does not say. */
    static final long DEFAULT_MS = 5000L;

    interface Host {
        /** Distance (px) from the bottom of {@code parent} the bar keeps (above the bottom bar / tab strip). */
        int bottomMargin();
    }

    private final Context ctx;
    private final FrameLayout parent;
    private final Host host;
    private View bar;
    private Runnable timeout;

    UndoBar(Context ctx, FrameLayout parent, Host host) {
        this.ctx = ctx;
        this.parent = parent;
        this.host = host;
    }

    private int dp(float v) {
        return VeloTheme.dp(ctx, v);
    }

    void show(String message, String actionLabel, final Runnable action, long showMs) {
        hide(false);
        final LinearLayout b = new LinearLayout(ctx);
        b.setOrientation(LinearLayout.HORIZONTAL);
        b.setGravity(Gravity.CENTER_VERTICAL);
        b.setClickable(true);
        b.setPadding(dp(16), dp(4), dp(6), dp(4));
        b.setMinimumHeight(dp(48));
        b.setElevation(dp(8));
        b.setBackground(VeloTheme.rounded(ctx, 0xF0303134, 14f, 0, 0));
        TextView msg = VeloTheme.text(ctx, message, 14f, 0xFFF1F3F4, false);
        b.addView(msg, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView act = VeloTheme.text(ctx, actionLabel, 14f, 0xFF8AB4F8, true);
        act.setGravity(Gravity.CENTER);
        act.setPadding(dp(14), 0, dp(14), 0);
        act.setBackground(VeloTheme.ripple(ctx, Color.TRANSPARENT, 12f, true));
        act.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hide(false);
                action.run();
            }
        });
        b.addView(act, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        lp.leftMargin = dp(12);
        lp.rightMargin = dp(12);
        lp.bottomMargin = host.bottomMargin();
        parent.addView(b, lp);
        bar = b;
        VeloMotion.show(b, VeloMotion.SMALL_MS, 0.96f, 12f, null);
        timeout = new Runnable() {
            @Override
            public void run() {
                hide(true);
            }
        };
        parent.postDelayed(timeout, showMs);
    }

    void hide(boolean animate) {
        if (timeout != null) {
            parent.removeCallbacks(timeout);
            timeout = null;
        }
        final View b = bar;
        bar = null;
        if (b == null) {
            return;
        }
        if (animate && VeloMotion.enabled(ctx)) {
            VeloMotion.hide(b, VeloMotion.SMALL_MS, 0.96f, 12f, new Runnable() {
                @Override
                public void run() {
                    parent.removeView(b);
                }
            });
        } else {
            parent.removeView(b);
        }
    }
}
