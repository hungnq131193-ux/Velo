package com.velo.browser;

import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebView;
import android.widget.FrameLayout;
import android.widget.ImageView;

/** Page motion while switching tabs: slipstream, gleam and the cover shown until the next page draws. */
final class BrowserTabMotion {

    private final VeloBrowserActivity ui;

    BrowserTabMotion(VeloBrowserActivity ui) {
        this.ui = ui;
    }

    // ------------------------------------------------------------------ Velo Warp: slipstream + gleam

    private ImageView slipGhost;
    private long slipEndsAt = 0L;

    /** The old tab recedes: scale 1 → 0.94, alpha → 0.7, drifts 15 % away from the incoming side. */
    void slipOut(BrowserTab leaving, int dir) {
        clearSlipGhost();
        long d = VeloMotion.duration(ui, VeloMotion.SLIPSTREAM_MS, false);
        if (d <= 0 || !VeloMotion.spatial(ui) || ui.viewportContainer == null || ui.viewportContainer.getWidth() == 0
                || leaving == null || leaving.thumbnail == null || leaving.thumbnail.isRecycled()) {
            return;
        }
        final ImageView g = new ImageView(ui);
        g.setScaleType(ImageView.ScaleType.MATRIX);
        g.setClickable(false);
        float scale = (float) ui.viewportContainer.getWidth() / (float) leaving.thumbnail.getWidth();
        android.graphics.Matrix m = new android.graphics.Matrix();
        m.setScale(scale, scale);
        g.setImageBitmap(leaving.thumbnail);
        g.setImageMatrix(m);
        g.setBackgroundColor(VeloTheme.bg(ui, ui.isIncognitoMode()));
        slipGhost = g;
        ui.slipGhostBitmap = leaving.thumbnail;
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        boolean coverUp = ui.switchCover != null && ui.switchCover.getVisibility() == View.VISIBLE
                && ui.switchCover.getParent() == ui.viewportContainer;
        // under the incoming preview if there is one, otherwise under every page view
        ui.viewportContainer.addView(g, coverUp ? ui.viewportContainer.indexOfChild(ui.switchCover) : 0, lp);
        slipEndsAt = android.os.SystemClock.uptimeMillis() + d;
        VeloMotion.animate(g, d, VeloMotion.EMPHASIZED, true)
                .scaleX(VeloMotionSpec.SLIP_OUT_SCALE).scaleY(VeloMotionSpec.SLIP_OUT_SCALE)
                .alpha(VeloMotionSpec.SLIP_OUT_ALPHA)
                .translationX(-dir * VeloMotionSpec.SLIP_OUT_SHIFT * ui.viewportContainer.getWidth())
                .withEndAction(new Runnable() {
                    @Override
                    public void run() {
                        if (slipGhost == g) {
                            clearSlipGhost();
                        }
                    }
                }).start();
    }

    void settlePageViews() {
        for (int i = 0; i < ui.viewportContainer.getChildCount(); i++) {
            View c = ui.viewportContainer.getChildAt(i);
            if (c instanceof WebView || c == ui.ntpView) {
                if (c.getTranslationX() != 0f || c.getScaleX() != 1f || c.getAlpha() != 1f) {
                    c.animate().cancel();
                    c.setTranslationX(0f);
                    c.setScaleX(1f);
                    c.setAlpha(1f);
                }
            }
        }
    }

    private void clearSlipGhost() {
        ImageView g = slipGhost;
        slipGhost = null;
        ui.slipGhostBitmap = null;
        if (g != null) {
            g.animate().cancel();
            if (g.getParent() instanceof ViewGroup) {
                ((ViewGroup) g.getParent()).removeView(g);
            }
            g.setImageDrawable(null);
        }
    }

    /** The new tab glides in from the travel side, stretched 4 % horizontally, settling in ~200 ms. */
    void slipIn(BrowserTab cur, int dir) {
        long d = VeloMotion.duration(ui, VeloMotion.SLIPSTREAM_MS, false);
        if (d <= 0 || !VeloMotion.spatial(ui) || ui.viewportContainer == null || ui.viewportContainer.getWidth() == 0) {
            return;
        }
        View target;
        boolean fade = true;
        if (ui.switchCover != null && ui.switchCover.getVisibility() == View.VISIBLE
                && ui.switchCover.getParent() == ui.viewportContainer) {
            target = ui.switchCover;
        } else if (cur.isNtp()) {
            target = ui.ntpView;
        } else {
            target = cur.webView;
            fade = false; // no per-frame offscreen pass for a live WebView: slide + stretch only
        }
        if (target == null) {
            return;
        }
        slipEndsAt = android.os.SystemClock.uptimeMillis() + d;
        target.animate().cancel();
        target.setTranslationX(dir * VeloMotionSpec.SLIP_IN_SHIFT * ui.viewportContainer.getWidth());
        target.setScaleX(VeloMotionSpec.SLIP_IN_SCALE_X);
        if (fade) {
            target.setAlpha(0f);
        }
        final View t = target;
        VeloMotion.animate(t, d, VeloMotion.EMPHASIZED, t != cur.webView)
                .translationX(0f).scaleX(1f).alpha(1f)
                .withEndAction(new Runnable() {
                    @Override
                    public void run() {
                        t.setTranslationX(0f);
                        t.setScaleX(1f);
                        t.setAlpha(1f);
                    }
                }).start();
    }

    private View gleamView;

    /** "Velo Gleam": a 2 dp light streak sweeps across the page edge in 280 ms (tab switch / new load). */
    void playGleam() {
        if (!VeloMotion.spatial(ui) || ui.viewportContainer == null || ui.viewportContainer.getWidth() == 0
                || ui.pip.isInPipCompat()) {
            return;
        }
        final int w = ui.viewportContainer.getWidth();
        int gw = Math.max(ui.dp(80), Math.round(w * 0.38f));
        boolean barsAbove = ui.mainBarsColumn != null && ui.topToolbar != null
                && ui.topToolbar.getParent() == ui.mainBarsColumn
                && ui.mainBarsColumn.indexOfChild(ui.topToolbar) < ui.mainBarsColumn.indexOfChild(ui.viewportContainer);
        if (gleamView == null) {
            gleamView = new View(ui);
            gleamView.setClickable(false);
            gleamView.setFocusable(false);
            gleamView.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        }
        boolean gleamDark = VeloTheme.isDark(ui, ui.isIncognitoMode());
        int accent = VeloTheme.accent(ui, ui.isIncognitoMode());
        BrowserTab gleamTab = ui.activeTab();
        if (VeloActionLight.enabled(ui) && gleamTab != null && !gleamTab.isNtp() && gleamTab.pageTint != 0) {
            // the streak takes the page's own colour (red, green, orange brand pages...)
            accent = VeloMotionSpec.photonTone(gleamTab.pageTint, accent, gleamDark);
        }
        int glow = gleamDark ? 0xFFFFFFFF : accent;
        gleamView.setBackground(new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{accent & 0x00FFFFFF, (accent & 0x00FFFFFF) | 0x99000000, glow,
                        (accent & 0x00FFFFFF) | 0x99000000, accent & 0x00FFFFFF}));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(gw, ui.dp(2),
                (barsAbove ? Gravity.TOP : Gravity.BOTTOM) | Gravity.START);
        if (gleamView.getParent() != ui.viewportContainer) {
            if (gleamView.getParent() instanceof ViewGroup) {
                ((ViewGroup) gleamView.getParent()).removeView(gleamView);
            }
            ui.viewportContainer.addView(gleamView, lp);
        } else {
            gleamView.setLayoutParams(lp);
            gleamView.bringToFront();
        }
        gleamView.setVisibility(View.VISIBLE);
        gleamView.setAlpha(1f);
        gleamView.setTranslationX(-gw);
        final View gv = gleamView;
        VeloMotion.animate(gv, VeloMotion.GLEAM_MS, new android.view.animation.AccelerateDecelerateInterpolator(), false)
                .translationX(w)
                .withEndAction(new Runnable() {
                    @Override
                    public void run() {
                        gv.setVisibility(View.GONE);
                        gv.setTranslationX(0f);
                    }
                }).start();
    }

    private long switchCoverSeq = 0;
    private static final long BARE_COVER_MS = 4000L;

    /** True while the preview of a tab lies over its page. */
    boolean covering() {
        return ui.switchCover != null && ui.switchCover.getVisibility() == View.VISIBLE;
    }

    /** Takes the preview away at once: another page is coming. */
    void dropCover() {
        if (covering()) {
            switchCoverSeq++;
            ui.switchCover.animate().cancel();
            ui.switchCover.setVisibility(View.GONE);
            ui.switchCover.setImageDrawable(null);
        }
    }

    /** Covers the viewport with the target tab's last preview until its WebView has drawn a frame. */
    void coverViewportWith(BrowserTab next) {
        dropCover();
        if (!VeloMotion.enabled(ui) || next == null || next.thumbnail == null || next.thumbnail.isRecycled()
                || ui.viewportContainer == null || ui.viewportContainer.getWidth() == 0) {
            return;
        }
        if (ui.switchCover == null) {
            ui.switchCover = new ImageView(ui);
            ui.switchCover.setScaleType(ImageView.ScaleType.MATRIX);
            ui.switchCover.setClickable(false);
        }
        ui.switchCover.animate().cancel();
        ui.switchCover.setImageBitmap(next.thumbnail);
        // the preview shows the top of the page at the viewport's width
        float scale = (float) ui.viewportContainer.getWidth() / (float) next.thumbnail.getWidth();
        android.graphics.Matrix m = new android.graphics.Matrix();
        m.setScale(scale, scale);
        ui.switchCover.setImageMatrix(m);
        ui.switchCover.setBackgroundColor(VeloTheme.bg(ui, ui.isIncognitoMode()));
        ui.switchCover.setAlpha(1f);
        if (ui.switchCover.getParent() != ui.viewportContainer) {
            if (ui.switchCover.getParent() instanceof ViewGroup) {
                ((ViewGroup) ui.switchCover.getParent()).removeView(ui.switchCover);
            }
            ui.viewportContainer.addView(ui.switchCover, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        } else {
            ui.switchCover.bringToFront();
        }
        ui.switchCover.setVisibility(View.VISIBLE);
    }

    /** Fades the cover away (120 ms) once the WebView reports its first visual state (Android 6+). */
    void uncoverViewportAfterFrame(WebView wv) {
        if (ui.switchCover == null || ui.switchCover.getVisibility() != View.VISIBLE) {
            return;
        }
        ui.switchCover.bringToFront();
        final long seq = ++switchCoverSeq;
        final boolean[] started = {false};
        final Runnable fade = new Runnable() {
            @Override
            public void run() {
                if (seq != switchCoverSeq || ui.switchCover == null || started[0]) {
                    return;
                }
                long wait = slipEndsAt - android.os.SystemClock.uptimeMillis();
                if (wait > 0) {
                    ui.switchCover.removeCallbacks(this);
                    ui.switchCover.postDelayed(this, wait + 16);
                    return;
                }
                // 1.3.0: the frame callback and the 600 ms fallback both land here; fade once
                started[0] = true;
                ui.viewportContainer.removeCallbacks(this);
                ui.switchCover.removeCallbacks(this);
                ui.switchCover.animate().alpha(0f).setDuration(VeloMotion.TAB_CROSSFADE_MS)
                        .setInterpolator(VeloMotion.DECELERATE).withLayer()
                        .withEndAction(new Runnable() {
                            @Override
                            public void run() {
                                if (seq == switchCoverSeq && ui.switchCover != null) {
                                    ui.switchCover.setVisibility(View.GONE);
                                    ui.switchCover.setImageDrawable(null);
                                }
                            }
                        }).start();
            }
        };
        BrowserTab cur = ui.activeTab();
        if (wv != null && cur != null && cur.webView == wv && cur.bare) {
            // 1.4.2: a tab woken from sleep has nothing to show yet, its "first frame" is an empty one. The preview
            // stays until the page is there (BrowserPageClient.pageShown), at most this long
            ui.viewportContainer.postDelayed(fade, BARE_COVER_MS);
            return;
        }
        if (wv != null && Build.VERSION.SDK_INT >= 23) {
            try {
                wv.postVisualStateCallback(seq, new WebView.VisualStateCallback() {
                    @Override
                    public void onComplete(long requestId) {
                        fade.run();
                    }
                });
            } catch (RuntimeException e) {
                ui.viewportContainer.post(fade);
            }
            // never leave a stale cover if the renderer is slow or the page is blank
            ui.viewportContainer.postDelayed(fade, 600);
        } else {
            ui.viewportContainer.postOnAnimation(fade);
        }
    }
}
