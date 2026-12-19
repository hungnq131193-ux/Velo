package com.velo.browser;

import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.ValueCallback;
import android.webkit.WebView;
import android.widget.FrameLayout;

/** Picture-in-Picture: crop / scale of the page and the way back to the normal window. */
final class BrowserPip {

    private final VeloBrowserActivity ui;

    BrowserPip(VeloBrowserActivity ui) {
        this.ui = ui;
    }

    /** Video area in WebView-local px shown in crop mode (null = not known yet). */
    private android.graphics.Rect pipCropRect = null;

    boolean isInPipCompat() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && ui.isInPictureInPictureMode();
    }

    /** Pins the WebView at its current size and starts crop-mode PiP for the active inline video. */
    void beginPipCrop(final WebView wv) {
        if (wv == null || ui.activeCustomVideoView != null || ui.pipIsolationMode) {
            return;
        }
        if (!ui.pipCropMode) {
            int w = ui.pipLayoutWidthPx > 0 ? ui.pipLayoutWidthPx : wv.getWidth();
            int h = ui.pipLayoutHeightPx > 0 ? ui.pipLayoutHeightPx : wv.getHeight();
            if (!isInPipCompat() && wv.getWidth() > 0 && wv.getHeight() > 0) {
                w = wv.getWidth();
                h = wv.getHeight();
            }
            if (w <= 0 || h <= 0) {
                return;
            }
            ui.pipLayoutWidthPx = w;
            ui.pipLayoutHeightPx = h;
            ui.pipCropMode = true;
            pipCropRect = null;
            ViewGroup.LayoutParams lp = wv.getLayoutParams();
            if (lp == null || lp.width != w || lp.height != h) {
                wv.setLayoutParams(new FrameLayout.LayoutParams(w, h, Gravity.TOP | Gravity.START));
            }
        }
        wv.evaluateJavascript("window.__veloPipRect?window.__veloPipRect():''", new ValueCallback<String>() {
            @Override
            public void onReceiveValue(String value) {
                if (!ui.pipCropMode) {
                    return;
                }
                BrowserTab cur = ui.activeTab();
                if (cur == null || cur.webView != wv) {
                    return;
                }
                android.graphics.Rect r = VeloVideoBridge.parsePipRect(value);
                if (r != null) {
                    pipCropRect = r;
                    VeloVideoBridge.setPipCrop(ui, wv, r);
                    applyPipWebViewScaling();
                }
            }
        });
    }

    /** Leaves any PiP presentation (crop or isolation) and gives the WebView its normal layout back. */
    void endPipPresentation() {
        boolean had = ui.pipCropMode || ui.pipWebViewScaled;
        ui.pipCropMode = false;
        ui.pipIsolationMode = false;
        pipCropRect = null;
        ui.pipWebViewScaled = false;
        if (had) {
            for (BrowserTab t : ui.tabs) {
                if (t.webView != null) {
                    resetPipScaling(t.webView);
                    VeloVideoBridge.clearPipCrop(t.webView);
                }
            }
        }
    }

    /** 1.2.1 Bug 1: post-PiP auto-resume may fire ONLY while the browser screen is actively resumed. */
    static boolean shouldRunAfterPipResume(boolean activityResumed, boolean activityStopped,
                                           boolean inPip, boolean isActiveWebView,
                                           long lastTouchDownMs, long startedAtMs) {
        return activityResumed && !activityStopped && !inPip && isActiveWebView
                && lastTouchDownMs < startedAtMs;
    }

    void cancelKeepPlayingAfterPip() {
        if (ui.pipResumeTasks.isEmpty()) {
            return;
        }
        for (int i = 0; i < ui.tabs.size(); i++) {
            WebView wv = ui.tabs.get(i).webView;
            if (wv != null) {
                for (int j = 0; j < ui.pipResumeTasks.size(); j++) {
                    wv.removeCallbacks(ui.pipResumeTasks.get(j));
                }
            }
        }
        ui.pipResumeTasks.clear();
    }

    void keepPlayingAfterPip(final WebView wv) {
        if (wv == null) {
            return;
        }
        cancelKeepPlayingAfterPip();
        final long startedAt = android.os.SystemClock.uptimeMillis();
        // 1.2.1 Bug 2: only issue the play command here (never re-arm pipGuardUntil for another 4.5 s)
        final String js = FullscreenVideoLayer.commandJs("play", 0);
        final long[] at = {120L, 450L, 900L, 1600L, 2600L};
        for (long d : at) {
            Runnable r = new Runnable() {
                @Override
                public void run() {
                    boolean sameTab = ui.activeTab() != null && ui.activeTab().webView == wv;
                    if (shouldRunAfterPipResume(ui.activityResumed, ui.activityStopped, isInPipCompat(),
                            sameTab, ui.lastTouchDownMs, startedAt) && ui.lastTouchDownMs < startedAt) {
                        wv.evaluateJavascript(js, null);
                    }
                }
            };
            ui.pipResumeTasks.add(r);
            wv.postDelayed(r, d);
        }
    }

    /**
     * 1.2.0: back in the fullscreen player after PiP, a rotation or a trip to the background. The
     * system clears the immersive flags on those transitions (the navigation / status bar then sat on
     * top of the player); they were only set when fullscreen started.
     */
    void reapplyFullscreenVideoChrome() {
        if (ui.activeCustomVideoView == null || isInPipCompat()) {
            return;
        }
        ui.mainBarsColumn.setVisibility(View.GONE);
        ui.fullscreenVideoContainer.setVisibility(View.VISIBLE);
        ui.applyFullscreenVideoSystemBars();
        ui.fullscreenVideoContainer.requestApplyInsets();
        ui.rootStack.post(new Runnable() {
            @Override
            public void run() {
                if (ui.activeCustomVideoView != null && !isInPipCompat()) {
                    ui.applyFullscreenVideoSystemBars();
                    ui.fullscreenVideoContainer.requestApplyInsets();
                }
            }
        });
    }

    void capturePipLayoutWidth() {
        if (isInPipCompat()) {
            return;
        }
        BrowserTab cur = ui.activeTab();
        if (cur != null && cur.webView != null && cur.webView.getWidth() > 0 && !ui.pipWebViewScaled && !ui.pipCropMode) {
            ui.pipLayoutWidthPx = cur.webView.getWidth();
            ui.pipLayoutHeightPx = cur.webView.getHeight();
        }
    }

    /**
     * Inline-video PiP: instead of letting the page re-layout to the tiny PiP window (sites re-render
     * and many players re-initialise on such a resize, which caused stutter and player errors), keep
     * the WebView at its normal width with a height matching the video's aspect ratio and simply scale
     * it down to the PiP window. Resizing the PiP window then only changes the scale, never the page.
     */
    void applyPipWebViewScaling() {
        BrowserTab cur = ui.activeTab();
        WebView wv = cur != null ? cur.webView : null;
        boolean want = wv != null && isInPipCompat() && ui.activeCustomVideoView == null;
        if (!want) {
            if (ui.pipWebViewScaled && !ui.pipCropMode) {
                ui.pipWebViewScaled = false;
                for (BrowserTab t : ui.tabs) {
                    if (t.webView != null) {
                        resetPipScaling(t.webView);
                    }
                }
            }
            return;
        }
        int cw = ui.viewportContainer.getWidth() - ui.viewportContainer.getPaddingLeft() - ui.viewportContainer.getPaddingRight();
        int ch = ui.viewportContainer.getHeight() - ui.viewportContainer.getPaddingTop() - ui.viewportContainer.getPaddingBottom();
        if (cw <= 0 || ch <= 0) {
            return;
        }
        if (ui.pipCropMode) {
            int pw = ui.pipLayoutWidthPx > 0 ? ui.pipLayoutWidthPx : wv.getWidth();
            int ph = ui.pipLayoutHeightPx > 0 ? ui.pipLayoutHeightPx : wv.getHeight();
            android.graphics.Rect c = pipCropRect != null ? new android.graphics.Rect(pipCropRect)
                    : new android.graphics.Rect(0, 0, pw, ph);
            if (!c.intersect(0, 0, Math.max(1, pw), Math.max(1, ph))) {
                c.set(0, 0, Math.max(1, pw), Math.max(1, ph));
            }
            float[] t = computePipCrop(c.left, c.top, c.width(), c.height(), cw, ch);
            wv.setPivotX(0f);
            wv.setPivotY(0f);
            wv.setScaleX(t[0]);
            wv.setScaleY(t[0]);
            wv.setTranslationX(t[1]);
            wv.setTranslationY(t[2]);
            if (!c.equals(wv.getClipBounds())) {
                wv.setClipBounds(c);
            }
            ui.pipWebViewScaled = true;
            return;
        }
        int w = ui.pipLayoutWidthPx > 0 ? ui.pipLayoutWidthPx : ui.getResources().getDisplayMetrics().widthPixels;
        int[] ar = VeloVideoBridge.getPipAspect(wv);
        float[] t = computePipScaling(w, ar[0], ar[1], cw, ch);
        int h = Math.round(t[3]);
        ViewGroup.LayoutParams cur0 = wv.getLayoutParams();
        if (cur0 == null || cur0.width != w || cur0.height != h) {
            wv.setLayoutParams(new FrameLayout.LayoutParams(w, h, Gravity.TOP | Gravity.START));
        }
        wv.setPivotX(0f);
        wv.setPivotY(0f);
        wv.setScaleX(t[0]);
        wv.setScaleY(t[0]);
        wv.setTranslationX(t[1]);
        wv.setTranslationY(t[2]);
        ui.pipWebViewScaled = true;
    }

    private static void resetPipScaling(WebView wv) {
        ViewGroup.LayoutParams lp = wv.getLayoutParams();
        if (lp == null || lp.width != ViewGroup.LayoutParams.MATCH_PARENT
                || lp.height != ViewGroup.LayoutParams.MATCH_PARENT) {
            wv.setLayoutParams(new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        wv.setScaleX(1f);
        wv.setScaleY(1f);
        wv.setTranslationX(0f);
        wv.setTranslationY(0f);
        if (wv.getClipBounds() != null) {
            wv.setClipBounds(null);
        }
    }

    /**
     * @return {scale, translateX, translateY} that fits the WebView-local area (cropL, cropT, cropW, cropH)
     *         centred into a {@code containerW x containerH} window (pivot at the WebView's top-left).
     */
    public static float[] computePipCrop(int cropL, int cropT, int cropW, int cropH, int containerW, int containerH) {
        float w = Math.max(1, cropW);
        float h = Math.max(1, cropH);
        float scale = Math.min(containerW / w, containerH / h);
        float tx = (containerW - w * scale) / 2f - cropL * scale;
        float ty = (containerH - h * scale) / 2f - cropT * scale;
        return new float[]{scale, tx, ty};
    }

    /**
     * @return {scale, translateX, translateY, layoutHeight} for a page laid out at {@code layoutW} px wide
     *         with the video's aspect ratio, fitted and centred in a {@code containerW x containerH} window.
     */
    public static float[] computePipScaling(int layoutW, int aspectW, int aspectH, int containerW, int containerH) {
        float lw = Math.max(1, layoutW);
        float lh = Math.max(1f, Math.round(lw * Math.max(1, aspectH) / (float) Math.max(1, aspectW)));
        float scale = Math.min(containerW / lw, containerH / lh);
        float tx = (containerW - lw * scale) / 2f;
        float ty = (containerH - lh * scale) / 2f;
        return new float[]{scale, tx, ty, lh};
    }
}
