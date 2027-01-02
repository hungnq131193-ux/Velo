package com.velo.browser;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.Build;
import android.view.View;
import android.webkit.WebView;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Tab previews: capture, disk copies and reuse of their bitmaps. */
final class BrowserThumbs {

    private static final String TAG = "VeloBrowser";

    private final VeloBrowserActivity ui;

    BrowserThumbs(VeloBrowserActivity ui) {
        this.ui = ui;
    }

    /** Deletes stored previews / icons of tabs no longer open (normal mode only). */
    void forgetStoredThumbs() {
        if (ui.isIncognitoMode()) {
            return;
        }
        List<String> ids = new ArrayList<String>(ui.tabs.size());
        for (BrowserTab t : ui.tabs) {
            ids.add(t.id);
        }
        TabThumbStore.forget(ui, ids);
    }

    /**
     * (1.1.5) Fills tabs that have no preview / icon in memory from TabThumbStore (restored tabs,
     * previews dropped on low memory). {@code all}: every tab, else only those missing a preview.
     */
    void reloadStoredThumbs(boolean all) {
        if (ui.isIncognitoMode()) {
            return;
        }
        java.util.Map<String, String> ids = new java.util.LinkedHashMap<String, String>();
        for (BrowserTab t : ui.tabs) {
            if (all || t.thumbnail == null || (t.favicon == null && !t.isNtp())) {
                ids.put(t.id, t.isNtp() ? "" : UrlClassifier.extractHost(t.url));
            }
        }
        if (ids.isEmpty()) {
            return;
        }
        TabThumbStore.load(ui, ids, new TabThumbStore.Loaded() {
            @Override
            public void onLoaded(String tabId, Bitmap thumb, Bitmap fav) {
                if (ui.isFinishing()) {
                    return;
                }
                for (BrowserTab t : ui.tabs) {
                    if (!t.id.equals(tabId)) {
                        continue;
                    }
                    boolean changed = false;
                    if (thumb != null && t.thumbnail == null) {
                        t.thumbnail = thumb;
                        t.thumbVersion++;
                        changed = true;
                    }
                    String host = UrlClassifier.extractHost(t.url);
                    if (fav != null && t.favicon == null && !host.isEmpty()) {
                        t.favicon = fav;
                        t.faviconHost = host;
                        changed = true;
                        if (t == ui.activeTab()) {
                            ui.bars.refreshToolbarForActiveTab();
                        }
                    }
                    if (changed && ui.tabSwitcherOverlay != null && ui.tabSwitcherOverlay.getVisibility() == View.VISIBLE) {
                        ui.refreshTabSwitcherCards();
                    }
                    return;
                }
            }
        });
    }

    /** A bitmap still painted by a transition must not be recycled under it. */
    boolean bitmapOnScreen(Bitmap b) {
        if (b == null) {
            return false;
        }
        if (b == ui.slipGhostBitmap) {
            return true;
        }
        if (ui.switchCover != null && ui.switchCover.getVisibility() == View.VISIBLE
                && ui.switchCover.getDrawable() instanceof android.graphics.drawable.BitmapDrawable) {
            return ((android.graphics.drawable.BitmapDrawable) ui.switchCover.getDrawable()).getBitmap() == b;
        }
        return false;
    }

    private static final int THUMB_W = 270;
    private static final int THUMB_H = 338;
    /** Destination config for PixelCopy; falls back to ARGB_8888 if a device rejects RGB_565. */
    private static Bitmap.Config thumbConfig = Bitmap.Config.RGB_565;

    /**
     * Captures after the page finished loading, once the UI thread is idle (never inside a tap handler).
     */
    void scheduleThumbnailCapture(final BrowserTab tab) {
        if (tab == null || tab != ui.activeTab()) {
            return;
        }
        ui.viewportContainer.postDelayed(new Runnable() {
            @Override
            public void run() {
                android.os.Looper.myQueue().addIdleHandler(new android.os.MessageQueue.IdleHandler() {
                    @Override
                    public boolean queueIdle() {
                        if (tab == ui.activeTab() && !ui.isFinishing()) {
                            captureThumbnailAsync(tab, true);
                        }
                        return false;
                    }
                });
            }
        }, 400);
    }

    /** Reuses one 270×338 bitmap per tab. */
    private Bitmap thumbTarget(BrowserTab tab) {
        Bitmap b = tab.thumbnail;
        // 1.1.6: previews read back from disk are immutable: PixelCopy / Canvas would reject them and
        // the tab's preview would never refresh again, so draw into a fresh bitmap instead.
        if (b == null || b.isRecycled() || !b.isMutable() || b.getConfig() != thumbConfig) {
            b = Bitmap.createBitmap(THUMB_W, THUMB_H, thumbConfig);
        }
        return b;
    }

    /**
     * Android 8+: PixelCopy copies the WebView's area from the window (no page redraw, result on a
     * callback). Android 7: the old software draw, only when {@code allowSoftware} (idle time).
     */
    void captureThumbnailAsync(final BrowserTab tab, boolean allowSoftware) {
        captureThumbnailAsync(tab, allowSoftware, null);
    }

    /** {@code done} (may be null) runs on the main thread once the copy finished or was skipped. */
    void captureThumbnailAsync(final BrowserTab tab, boolean allowSoftware, final Runnable done) {
        if (tab == null || ui.isFinishing() || tab != ui.activeTab() || ui.pip.isInPipCompat() || ui.activeCustomVideoView != null
                || overlayCoversPage() || ui.tabMotion.covering()) {
            if (done != null) done.run();
            return;
        }
        final View source = tab.isNtp() ? ui.ntpView : tab.webView;
        if (source == null || !source.isShown() || source.getWidth() < 32 || source.getHeight() < 32) {
            if (done != null) done.run();
            return;
        }
        if (tab.isNtp() || Build.VERSION.SDK_INT < 26) {
            if (allowSoftware || tab.isNtp()) {
                captureThumbnailSoftware(tab, source);
            }
            if (done != null) done.run();
            return;
        }
        int[] loc = new int[2];
        source.getLocationInWindow(loc);
        int srcH = Math.min(source.getHeight(), Math.round(source.getWidth() * (float) THUMB_H / THUMB_W));
        android.graphics.Rect src = new android.graphics.Rect(loc[0], loc[1], loc[0] + source.getWidth(), loc[1] + srcH);
        final Bitmap dest = thumbTarget(tab);
        try {
            android.view.PixelCopy.request(ui.getWindow(), src, dest, new android.view.PixelCopy.OnPixelCopyFinishedListener() {
                @Override
                public void onPixelCopyFinished(int result) {
                    if (result == android.view.PixelCopy.SUCCESS) {
                        storeThumbnail(tab, dest);
                    } else if (result == android.view.PixelCopy.ERROR_DESTINATION_INVALID
                            && thumbConfig == Bitmap.Config.RGB_565) {
                        thumbConfig = Bitmap.Config.ARGB_8888;
                    }
                    if (done != null) done.run();
                }
            }, new android.os.Handler(android.os.Looper.getMainLooper()));
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "PixelCopy unavailable", e);
            if (done != null) done.run();
        }
    }

    /** A Velo layer is on top of the page: a window copy would show that layer, not the page. */
    boolean overlayCoversPage() {
        return (ui.tabSwitcherOverlay != null && ui.tabSwitcherOverlay.getVisibility() == View.VISIBLE)
                || (ui.omniboxOverlay != null && ui.omniboxOverlay.getVisibility() == View.VISIBLE)
                || (ui.switchCover != null && ui.switchCover.getVisibility() == View.VISIBLE)
                || (ui.tabStrip != null && ui.tabStrip.isShowing());
    }

    private void captureThumbnailSoftware(BrowserTab tab, View source) {
        try {
            Bitmap bmp = thumbTarget(tab);
            Canvas canvas = new Canvas(bmp);
            canvas.drawColor(VeloTheme.bg(ui, ui.isIncognitoMode()));
            float scale = (float) THUMB_W / (float) source.getWidth();
            canvas.scale(scale, scale);
            canvas.translate(-source.getScrollX(), -source.getScrollY());
            source.draw(canvas);
            storeThumbnail(tab, bmp);
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "Thumbnail capture skipped", e);
        }
    }

    private void storeThumbnail(BrowserTab tab, Bitmap bmp) {
        if (!ui.tabs.contains(tab)) {
            return;
        }
        // the previous bitmap (if replaced) may still be bound to a card or a transition: no recycle()
        tab.thumbnail = bmp;
        tab.thumbVersion++;
        tab.thumbTimeMs = System.currentTimeMillis();
        if (!ui.isIncognitoMode() && tab.thumbTimeMs - tab.thumbSavedMs > 4000L) {
            tab.thumbSavedMs = tab.thumbTimeMs;
            TabThumbStore.saveThumb(ui, tab.id, bmp);
        }
        if (ui.tabSwitcherOverlay != null && ui.tabSwitcherOverlay.getVisibility() == View.VISIBLE) {
            ui.tabSwitcherOverlay.updateThumbnail(tab.id, bmp, tab.thumbVersion);
        }
    }
}
