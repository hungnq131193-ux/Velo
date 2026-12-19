package com.velo.browser;

import android.graphics.Bitmap;
import android.text.TextUtils;
import android.view.MotionEvent;
import android.view.View;
import android.webkit.WebView;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.List;

/** Gestures that start on the bars: tab carousel, tab strip, "+" menu and the tab's history list. */
final class BrowserTabGestures {

    private final VeloBrowserActivity ui;

    BrowserTabGestures(VeloBrowserActivity ui) {
        this.ui = ui;
    }

    /** Something takes the screen (pause, PiP, fullscreen video): drop swipes, the strip and the + menu. */
    void endBarGestures() {
        if (ui.toolbarSwipe != null) {
            ui.toolbarSwipe.abort();
        }
        if (ui.tabCarousel != null) {
            ui.tabCarousel.abort();
        }
        if (ui.tabStrip != null) {
            ui.tabStrip.dismissNow();
        }
        if (ui.plusMenu != null) {
            ui.plusMenu.dismiss();
        }
    }

    ToolbarSwipeController toolbarSwipe() {
        if (ui.toolbarSwipe == null) {
            ui.toolbarSwipe = new ToolbarSwipeController(ui, new ToolbarSwipeController.Host() {
                @Override
                public boolean swipeAllowed() {
                    return !ui.tabs.isEmpty() && ui.activeCustomVideoView == null && !ui.pip.isInPipCompat()
                            && ui.viewportContainer != null
                            && (ui.omniboxOverlay == null || ui.omniboxOverlay.getVisibility() != View.VISIBLE)
                            && (ui.tabSwitcherOverlay == null || ui.tabSwitcherOverlay.getVisibility() != View.VISIBLE)
                            && (ui.findBar == null || ui.findBar.getVisibility() != View.VISIBLE)
                            && (ui.zapper == null || !ui.zapper.isActive())
                            && (ui.tabStrip == null || !ui.tabStrip.isOpen()) // 1.2.8: no wait while it fades out
                            && (ui.plusMenu == null || !ui.plusMenu.isShowing());
                }

                @Override
                public View topBar() {
                    return ui.topToolbar;
                }

                @Override
                public View bottomBar() {
                    return ui.bottomNavToolbar;
                }

                @Override
                public View viewport() {
                    return ui.viewportContainer;
                }

                @Override
                public int activeIndex() {
                    return ui.activeTabIndex;
                }

                @Override
                public int tabCount() {
                    return ui.tabs.size();
                }

                @Override
                public TabCarousel carousel() {
                    return tabCarousel();
                }

                @Override
                public void openStrip(View bar, int direction, float x) {
                    openTabStrip(bar, direction, x);
                }

                @Override
                public void stripScrub(float x, float y) {
                    if (ui.tabStrip != null) {
                        ui.tabStrip.scrubTo(x, y);
                    }
                }

                @Override
                public void stripEnd(boolean cancelled) {
                    if (ui.tabStrip != null) {
                        ui.tabStrip.endScrub(cancelled);
                    }
                }

                @Override
                public int lightColor(int index) {
                    boolean d = VeloTheme.isDark(ui, ui.isIncognitoMode());
                    int acc = VeloTheme.accent(ui, ui.isIncognitoMode());
                    if (index < 0 || index >= ui.tabs.size()) {
                        return acc;
                    }
                    BrowserTab t = ui.tabs.get(index);
                    return VeloMotionSpec.photonTone(t.isNtp() ? 0 : t.pageTint, acc, d);
                }

                @Override
                public void cancelChildren(MotionEvent ev) {
                    MotionEvent cancel = MotionEvent.obtain(ev);
                    cancel.setAction(MotionEvent.ACTION_CANCEL);
                    ui.dispatchToViews(cancel);
                    cancel.recycle();
                }
            });
        }
        return ui.toolbarSwipe;
    }

    private TabCarousel tabCarousel() {
        if (ui.tabCarousel == null) {
            ui.tabCarousel = new TabCarousel(ui, new TabCarousel.Host() {
                @Override
                public View viewport() {
                    return ui.viewportContainer;
                }

                @Override
                public int activeIndex() {
                    return ui.activeTabIndex;
                }

                @Override
                public int tabCount() {
                    return ui.tabs.size();
                }

                @Override
                public Bitmap thumbnail(int index) {
                    if (index < 0 || index >= ui.tabs.size()) {
                        return null;
                    }
                    Bitmap b = ui.tabs.get(index).thumbnail;
                    return b != null && !b.isRecycled() ? b : null;
                }

                @Override
                public int pageBackground() {
                    return VeloTheme.bg(ui, ui.isIncognitoMode());
                }

                @Override
                public void onCarouselActive(boolean active) {
                    if (ui.rootStack == null) {
                        return;
                    }
                    boolean inc = ui.isIncognitoMode();
                    boolean dark = VeloTheme.isDark(ui, inc);
                    // a deeper stage behind the two pages gives them depth while they travel
                    ui.rootStack.setBackgroundColor(active ? (dark ? 0xFF000000 : 0xFFD4D8E0) : VeloTheme.bg(ui, inc));
                }

                @Override
                public void prewarm(int index) {
                    if (index < 0 || index >= ui.tabs.size()) {
                        return;
                    }
                    WebView wv = ui.tabs.get(index).webView;
                    if (wv != null) {
                        wv.onResume(); // its renderer wakes while the finger is still moving
                    }
                }

                @Override
                public void unprewarm(int index) {
                    if (index < 0 || index >= ui.tabs.size() || index == ui.activeTabIndex) {
                        return;
                    }
                    WebView wv = ui.tabs.get(index).webView;
                    if (wv != null && !VeloVideoBridge.shouldKeepWebViewAwake(ui, wv)) {
                        wv.onPause();
                    }
                }

                @Override
                public void commit(int index) {
                    if (index < 0 || index >= ui.tabs.size()) {
                        return;
                    }
                    ui.carouselCommitting = true;
                    try {
                        ui.switchToTab(index);
                    } finally {
                        ui.carouselCommitting = false;
                    }
                }

                @Override
                public void onProgress(int target, float fraction) {
                    onCarouselProgress(target, fraction);
                }
            });
        }
        return ui.tabCarousel;
    }

    private int ghostTarget = -1;

    /** The capsule follows the carousel: the neighbour's host slides in, the long dot flows to it. */
    private void onCarouselProgress(int target, float fraction) {
        if (ui.omniboxTextHolder == null) {
            return;
        }
        if (target < 0 || fraction <= 0f || target >= ui.tabs.size()) {
            if (ghostTarget != -1 || ui.omniboxText.getTranslationX() != 0f) {
                ghostTarget = -1;
                ui.omniboxText.setTranslationX(0f);
                ui.omniboxText.setAlpha(1f);
                ui.omniboxGhostText.setVisibility(View.INVISIBLE);
                ui.omniboxGhostText.setTranslationX(0f);
            }
            if (ui.tabDots != null) {
                ui.tabDots.setSwipe(-1, 0f);
            }
            return;
        }
        if (target != ghostTarget) {
            ghostTarget = target;
            BrowserTab t = ui.tabs.get(target);
            String host = t.isNtp() ? "Tab mới" : UrlClassifier.formatDisplayHost(t.url);
            ui.omniboxGhostText.setText(host.isEmpty() ? t.url : host);
            ui.omniboxGhostText.setVisibility(View.VISIBLE);
        }
        int w = Math.max(1, ui.omniboxTextHolder.getWidth());
        // next tab (to the right) comes in from the right, previous from the left
        float dir = target > ui.activeTabIndex ? 1f : -1f;
        float f = Math.max(0f, Math.min(1f, fraction));
        ui.omniboxText.setTranslationX(-dir * f * w * 0.6f);
        ui.omniboxText.setAlpha(1f - f);
        ui.omniboxGhostText.setTranslationX(dir * (1f - f) * w * 0.6f);
        ui.omniboxGhostText.setAlpha(f);
        if (ui.tabDots != null) {
            ui.tabDots.setSwipe(target, f);
        }
    }

    // ------------------------------------------------------------------ 1.1.4 tab strip

    private void openTabStrip(View bar, int direction, float x) {
        if (ui.tabs.isEmpty() || ui.rootStack == null) { // 1.3.0: one tab opens it too (swipe the card away = fresh tab)
            return;
        }
        if (ui.tabStrip == null) {
            ui.tabStrip = new TabStrip(ui, new TabStrip.Host() {
                @Override
                public int count() {
                    return ui.tabs.size();
                }

                @Override
                public int active() {
                    return ui.activeTabIndex;
                }

                @Override
                public Bitmap thumbnail(int index) {
                    if (index < 0 || index >= ui.tabs.size()) {
                        return null;
                    }
                    Bitmap b = ui.tabs.get(index).thumbnail;
                    return b != null && !b.isRecycled() ? b : null;
                }

                @Override
                public String label(int index) {
                    if (index < 0 || index >= ui.tabs.size()) {
                        return "";
                    }
                    BrowserTab t = ui.tabs.get(index);
                    if (t.isNtp()) {
                        return "Tab mới";
                    }
                    String h = UrlClassifier.formatDisplayHost(t.url);
                    return h.isEmpty() ? t.url : h;
                }

                @Override
                public int pageBackground() {
                    return VeloTheme.bg(ui, ui.isIncognitoMode());
                }

                @Override
                public void select(int index) {
                    if (index >= 0 && index < ui.tabs.size() && index != ui.activeTabIndex) {
                        ui.switchToTab(index);
                    }
                }

                @Override
                public void closeTab(int index) {
                    closeTabFromStrip(index);
                }

                @Override
                public void onStripClosed() {
                    // nothing to restore: the strip only ever drew over the page
                }
            });
        }
        // a fresh preview of the current tab (copied from the frame before the strip draws), so its card
        // shows what is on screen now; the card picks it up as soon as the copy lands
        BrowserTab cur = ui.activeTab();
        if (cur != null) {
            ui.thumbs.captureThumbnailAsync(cur, false, new Runnable() {
                @Override
                public void run() {
                    if (ui.tabStrip != null && ui.tabStrip.isOpen()) {
                        ui.tabStrip.refreshThumbs();
                    }
                }
            });
        }
        boolean inc = ui.isIncognitoMode();
        ui.tabStrip.setColors(VeloTheme.isDark(ui, inc), VeloTheme.accent(ui, inc));
        int[] loc = new int[2];
        bar.getLocationInWindow(loc);
        float anchor = direction < 0 ? loc[1] : loc[1] + bar.getHeight();
        ui.tabStrip.open(ui.rootStack, anchor, direction, x);
    }

    /** 1.2.8: a card thrown off the tab strip. The last tab leaves a fresh New Tab page (or ends incognito). */
    private void closeTabFromStrip(int index) {
        if (index < 0 || index >= ui.tabs.size()) {
            return;
        }
        ui.closeTabAt(index);
        if (ui.tabs.isEmpty()) {
            if (ui.tabStrip != null) {
                ui.tabStrip.dismissNow();
            }
            if (ui.isIncognitoMode()) {
                ui.wipeIncognitoAndFinish();
                return;
            }
            ui.createNewTab(UrlClassifier.NTP_URL, true);
        }
    }

    void showPlusMenu(View anchor) {
        if (ui.plusMenu != null && ui.plusMenu.isShowing()) {
            return;
        }
        if (ui.toolbarSwipe != null) {
            ui.toolbarSwipe.abort();
        }
        final boolean inc = ui.isIncognitoMode();
        java.util.List<PlusMenu.Item> items = new java.util.ArrayList<PlusMenu.Item>();
        items.add(new PlusMenu.Item(VeloIcons.PLUS, inc ? "Tab ẩn danh mới" : "Tab mới", null, new Runnable() {
            @Override
            public void run() {
                ui.openNewTab();
            }
        }));
        if (inc) {
            items.add(new PlusMenu.Item(VeloIcons.TABS, "Về tab thường", null, new Runnable() {
                @Override
                public void run() {
                    ui.switchToNormalTabs();
                }
            }));
        }
        if (!inc) {
            items.add(new PlusMenu.Item(VeloIcons.INCOGNITO, "Tab ẩn danh", null, new Runnable() {
                @Override
                public void run() {
                    ui.openIncognitoWithEclipse(null);
                }
            }));
        }
        if (ui.clipboardMayHoldLink()) {
            items.add(new PlusMenu.Item(VeloIcons.COPY, "Mở link vừa sao chép", null, new Runnable() {
                @Override
                public void run() {
                    String link = ui.copiedLink();
                    if (link != null) {
                        ui.createNewTab(link, true);
                    } else {
                        Toast.makeText(ui, "Bộ nhớ tạm không có liên kết",
                                Toast.LENGTH_SHORT).show();
                    }
                }
            }));
        }
        final BrowserTab cur = ui.activeTab();
        if (cur != null && !cur.isNtp()) {
            items.add(new PlusMenu.Item(VeloIcons.TABS, "Nhân bản tab này", null, new Runnable() {
                @Override
                public void run() {
                    if (ui.tabs.contains(cur) && !cur.isNtp()) {
                        ui.createNewTab(cur.url, true);
                    }
                }
            }));
        }
        boolean above = !barAbovePage(anchor);
        ui.plusMenu = PlusMenu.show(ui, ui.rootStack, anchor, above, items, VeloTheme.isDark(ui, inc),
                VeloTheme.surfaceElevated(ui, inc), VeloTheme.textPrimary(ui, inc),
                VeloTheme.textSecondary(ui, inc));
    }

    /** The view sits above the page area (top bar) rather than below it. */
    private boolean barAbovePage(View v) {
        if (v == null || ui.viewportContainer == null) {
            return true;
        }
        int[] a = new int[2];
        int[] p = new int[2];
        v.getLocationInWindow(a);
        ui.viewportContainer.getLocationInWindow(p);
        return a[1] < p[1];
    }

    // ------------------------------------------------------------------ 1.1.4 history on a held address

    /** This tab's back / forward list; picking an entry jumps there. False when there is nothing to show. */
    boolean showTabHistory() {
        final BrowserTab cur = ui.activeTab();
        if (cur == null || cur.isNtp() || cur.webView == null) {
            return false;
        }
        android.webkit.WebBackForwardList list;
        try {
            list = cur.webView.copyBackForwardList();
        } catch (RuntimeException e) {
            return false;
        }
        int size = list != null ? list.getSize() : 0;
        if (size <= 1) {
            Toast.makeText(ui, "Tab này chưa có trang trước", Toast.LENGTH_SHORT).show();
            return true;
        }
        if (ui.toolbarSwipe != null) {
            ui.toolbarSwipe.abort();
        }
        final int current = list.getCurrentIndex();
        VeloSheet sheet = new VeloSheet(ui, ui.isIncognitoMode());
        sheet.title("Lịch sử của tab", "Chạm để quay lại trang đó");
        // newest first, at most 15 entries around the current page
        int from = Math.min(size - 1, current + 7);
        int to = Math.max(0, from - 14);
        for (int i = from; i >= to; i--) {
            android.webkit.WebHistoryItem item = list.getItemAtIndex(i);
            if (item == null) {
                continue;
            }
            String title = item.getTitle();
            String host = UrlClassifier.formatDisplayHost(item.getUrl());
            String label = (TextUtils.isEmpty(title) ? host : title);
            if (label == null || label.isEmpty()) {
                label = item.getUrl();
            }
            if (label.length() > 60) {
                label = label.substring(0, 57) + "…";
            }
            final int steps = i - current;
            String icon = steps == 0 ? VeloIcons.CHECK : (steps < 0 ? VeloIcons.BACK : VeloIcons.FORWARD);
            String prefix = steps == 0 ? "Đang xem · " : "";
            sheet.row(icon, prefix + label, steps == 0 ? null : new Runnable() {
                @Override
                public void run() {
                    if (ui.tabs.contains(cur) && cur.webView != null && cur.webView.canGoBackOrForward(steps)) {
                        cur.webView.goBackOrForward(steps);
                        ui.bars.refreshToolbarForActiveTab();
                    }
                }
            });
        }
        sheet.show();
        return true;
    }
}
