package com.velo.browser;

import android.content.Intent;
import android.text.TextUtils;
import android.webkit.ValueCallback;
import android.widget.Toast;

/** The tab quick menu, the ⋮ sheet and the actions behind it. */
final class BrowserMenus {

    private static final String TAG = "VeloBrowser";

    private final VeloBrowserActivity ui;

    BrowserMenus(VeloBrowserActivity ui) {
        this.ui = ui;
    }

    void showTabQuickMenu() {
        VeloSheet sheet = new VeloSheet(ui, ui.isIncognitoMode());
        if (ui.isIncognitoMode()) {
            sheet.row(VeloIcons.INCOGNITO, "Tab ẩn danh mới", new Runnable() {
                @Override
                public void run() {
                    ui.createNewTab(UrlClassifier.NTP_URL, true);
                }
            });
            sheet.row(VeloIcons.TABS, "Về tab thường", new Runnable() {
                @Override
                public void run() {
                    ui.switchToNormalTabs();
                }
            });
            sheet.row(VeloIcons.CLOSE, "Đóng tab hiện tại", new Runnable() {
                @Override
                public void run() {
                    ui.closeCurrentOrReset();
                }
            });
            sheet.row(VeloIcons.DELETE, "Đóng tất cả tab ẩn danh", new Runnable() {
                @Override
                public void run() {
                    ui.closeAllTabs();
                }
            });
        } else {
            sheet.row(VeloIcons.PLUS, "Tab mới", new Runnable() {
                @Override
                public void run() {
                    ui.createNewTab(UrlClassifier.NTP_URL, true);
                }
            });
            sheet.row(VeloIcons.INCOGNITO, "Tab ẩn danh mới", new Runnable() {
                @Override
                public void run() {
                    ui.openIncognitoWithEclipse(null);
                }
            });
            sheet.row(VeloIcons.CLOSE, "Đóng tab hiện tại", new Runnable() {
                @Override
                public void run() {
                    ui.closeCurrentOrReset();
                }
            });
        }
        if (ui.tabs.size() >= 2) {
            sheet.row(VeloIcons.SEARCH, "Tìm tab", new Runnable() {
                @Override
                public void run() {
                    ui.showTabSwitcher();
                    ui.tabSwitcherOverlay.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            ui.tabSwitcherOverlay.openSearch();
                        }
                    }, 260);
                }
            });
        }
        sheet.show();
    }

    private VeloSheet siteCardSheet;

    /** 1.1.2: the ⋮ menu is the "Thẻ trang web" sheet ({@link SiteCardMenu}). */
    void openOverflowMenu() {
        if (siteCardSheet != null && siteCardSheet.getDialog().isShowing()) {
            return;
        }
        final BrowserTab cur = ui.activeTab();
        final boolean incognito = ui.isIncognitoMode();
        SiteCardMenu.State st = new SiteCardMenu.State();
        st.incognito = incognito;
        st.onWebPage = cur != null && !cur.isNtp() && cur.webView != null
                && cur.url != null && (cur.url.startsWith("http://") || cur.url.startsWith("https://"));
        st.url = cur != null && cur.url != null ? cur.url : "";
        st.title = cur != null && cur.title != null ? cur.title : "";
        if (st.title.equals(st.url)) {
            st.title = "";
        }
        st.canGoForward = cur != null && !cur.isNtp() && cur.webView != null && cur.webView.canGoForward();
        st.loading = cur != null && cur.loading;
        st.bookmarked = cur != null && !cur.isNtp() && ui.storage.isBookmarked(cur.url);
        st.desktop = cur != null && cur.desktopMode;
        st.translated = cur != null && cur.translateTarget != null;
        st.webDark = cur != null ? ui.pageScripts.webDarkFor(cur.url) : VeloConfig.isWebDarkForced(ui);
        st.webDarkSite = cur != null && VeloSiteRules.darkOverride(ui, cur.url) != null;
        st.textZoom = cur != null ? VeloSiteRules.textZoom(ui, cur.url) : 100;
        st.blockedTotal = ShieldsEngine.getTotalBlockedCount();
        st.translateTarget = VeloConfig.getTranslateTarget(ui);
        VeloBrowserActivity.ClosedTab closed = ui.recentClosedTab();
        st.closedTitle = closed == null ? null
                : (!TextUtils.isEmpty(closed.title) ? closed.title : UrlClassifier.formatDisplayHost(closed.url));
        st.geminiReady = !st.incognito && VeloGemini.isConnected(ui);
        st.videoAvailable = cur != null && cur.webView != null && VeloVideoBridge.isVideoAvailable(cur.webView);
        st.appName = st.onWebPage && cur != null ? VeloAppLinks.appLabelFor(ui, cur.url) : null;
        if (st.onWebPage) {
            st.shieldsOn = ShieldsEngine.isSiteShieldsEnabled(st.url);
            st.blockedHere = ShieldsEngine.getSiteBlockedCount(st.url);
            st.desktopRemembered = VeloSiteRules.isDesktopSite(ui, st.url);
            st.autoTranslate = VeloSiteRules.isAutoTranslateSite(ui, st.url);
            st.certAccepted = VeloXhrRelay.hasAcceptedCertificate(st.url);
            int tint = cur.pageTint;
            if (tint == 0) {
                Integer remembered = PageTint.recall(UrlClassifier.extractHost(st.url));
                tint = remembered != null ? remembered.intValue() : 0;
            }
            st.tint = tint;
        }
        try {
            siteCardSheet = SiteCardMenu.show(ui, st, new SiteCardMenu.Host() {
                @Override
                public void onMenuAction(int actionId) {
                    if (!ui.isFinishing() && !ui.isDestroyed()) {
                        handleOverflowAction(actionId);
                    }
                }

                @Override
                public boolean toggleBookmark() {
                    BrowserTab t = sheetTab(cur);
                    if (t == null) {
                        return false;
                    }
                    boolean added = ui.storage.toggleBookmark(t.title, t.url);
                    if (!incognito) {
                        VeloGoogleSyncManager.syncCloudDriveAsync(ui, ui.storage);
                    }
                    return added;
                }

                @Override
                public boolean toggleSiteShields() {
                    BrowserTab t = sheetTab(cur);
                    if (t == null) {
                        return true;
                    }
                    boolean on = !ShieldsEngine.isSiteShieldsEnabled(t.url);
                    ShieldsEngine.setSiteShieldsEnabled(ui, t.url, on, incognito);
                    ui.reloadCurrentTab();
                    return on;
                }

                @Override
                public boolean toggleSiteDesktop() {
                    BrowserTab t = sheetTab(cur);
                    if (t == null) {
                        return cur != null && cur.desktopMode;
                    }
                    boolean on = !t.desktopMode;
                    VeloSiteRules.setDesktopSite(ui, t.url, on, incognito);
                    t.desktopMode = on;
                    if (t.webView != null) {
                        ui.pageScripts.applyDesktopUserAgent(t);
                        t.webView.loadUrl(t.url); // fresh navigation so the new initial zoom applies
                    }
                    return on;
                }

                @Override
                public boolean toggleSiteTranslate() {
                    BrowserTab t = sheetTab(cur);
                    if (t == null) {
                        return false;
                    }
                    boolean wasOn = t.translateTarget != null
                            || (VeloSiteRules.isAutoTranslateSite(ui, t.url)
                            && !VeloSiteRules.siteKey(t.url).equals(t.autoTranslateSuppressed));
                    boolean on = !wasOn;
                    VeloSiteRules.setAutoTranslateSite(ui, t.url, on, incognito);
                    if (on) {
                        t.autoTranslateSuppressed = null;
                        if (t.translateTarget == null) {
                            ui.translate.startTranslation(t, VeloConfig.getTranslateTarget(ui), true);
                        } else {
                            t.translateAuto = true;
                        }
                        return t.translateTarget != null;
                    }
                    if (t.translateTarget != null) {
                        ui.translate.stopTranslation(t);
                    }
                    t.autoTranslateSuppressed = null;
                    return false;
                }

                @Override
                public boolean toggleWebDark() {
                    BrowserTab t = sheetTab(cur);
                    if (t == null) {
                        return cur != null && ui.pageScripts.webDarkFor(cur.url);
                    }
                    // 1.1.6: the site card's "Tối trang" is this site's own choice
                    boolean on = !ui.pageScripts.webDarkFor(t.url);
                    VeloSiteRules.setDark(ui, t.url, on,
                            VeloConfig.isWebDarkForced(ui), incognito);
                    String site = VeloSiteRules.siteKey(t.url);
                    for (BrowserTab o : ui.tabs) {
                        if (o.webView != null && !o.isNtp() && site.equals(VeloSiteRules.siteKey(o.url))) {
                            ui.pageScripts.applyWebDarkSettings(o.webView, o.url);
                            ui.pageScripts.applyWebDarkCss(o.webView, o.url);
                        }
                    }
                    return on;
                }

                @Override
                public int changeTextZoom(int dir) {
                    BrowserTab t = sheetTab(cur);
                    if (t == null) {
                        return 100;
                    }
                    int now = VeloSiteRules.textZoom(ui, t.url);
                    int next = dir == 0 ? 100 : VeloSiteRules.stepZoom(now, dir);
                    VeloSiteRules.setTextZoom(ui, t.url, next, incognito);
                    String site = VeloSiteRules.siteKey(t.url);
                    for (BrowserTab o : ui.tabs) {
                        if (o.webView != null && !o.isNtp() && site.equals(VeloSiteRules.siteKey(o.url))) {
                            o.webView.getSettings().setTextZoom(next);
                        }
                    }
                    return next;
                }

                @Override
                public void probePage(final ValueCallback<String> cb) {
                    BrowserTab t = sheetTab(cur);
                    if (t == null || t.webView == null) {
                        cb.onReceiveValue(null);
                        return;
                    }
                    try {
                        t.webView.evaluateJavascript(SiteCardMenu.PROBE_JS, cb);
                    } catch (RuntimeException e) {
                        VeloLog.w(TAG, "menu probe failed", e);
                        cb.onReceiveValue(null);
                    }
                }

                @Override
                public void reopenClosedTab() {
                    VeloBrowserActivity.ClosedTab c = ui.recentClosedTab();
                    if (c != null) {
                        ui.hideUndoBar(false);
                        ui.restoreClosedTab(c);
                    }
                }
            });
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "site card menu failed", e);
        }
    }

    /** The tab the open menu was built for, only while it is still the active web page. */
    private BrowserTab sheetTab(BrowserTab built) {
        BrowserTab cur = ui.activeTab();
        if (built == null || cur != built || cur.isNtp() || ui.isFinishing()) {
            return null;
        }
        return cur;
    }

    /** Flips "Làm tối trang web" (all pages) and re-applies it to every open tab; returns the new state. */
    private boolean toggleWebDarkAll() {
        boolean on = !VeloConfig.isWebDarkForced(ui);
        VeloConfig.setWebDarkForced(ui, on);
        for (BrowserTab t : ui.tabs) {
            if (t.webView != null) {
                ui.pageScripts.applyWebDarkSettings(t.webView, t.url);
                if (!t.isNtp()) {
                    ui.pageScripts.applyWebDarkCss(t.webView, t.url);
                }
            }
        }
        return on;
    }

    private void handleOverflowAction(int actionId) {
        final BrowserTab cur = ui.activeTab();
        switch (actionId) {
            case OverflowMenu.ACTION_FORWARD:
                if (cur != null && cur.webView != null && cur.webView.canGoForward()) {
                    cur.webView.goForward();
                }
                break;
            case OverflowMenu.ACTION_TOGGLE_BOOKMARK:
                if (cur != null && !cur.isNtp()) {
                    boolean added = ui.storage.toggleBookmark(cur.title, cur.url);
                    if (!ui.isIncognitoMode()) {
                        VeloGoogleSyncManager.syncCloudDriveAsync(ui, ui.storage);
                    }
                    Toast.makeText(ui, added ? "Đã lưu vào dấu trang" : "Đã xóa khỏi dấu trang", Toast.LENGTH_SHORT).show();
                }
                break;
            case OverflowMenu.ACTION_DOWNLOADS:
                VeloSheets.showDownloadsSheet(ui, ui.isIncognitoMode(), ui.storage);
                break;
            case OverflowMenu.ACTION_SHARE:
                if (cur != null && !cur.isNtp() && cur.url != null) {
                    Intent send = new Intent(Intent.ACTION_SEND);
                    send.setType("text/plain");
                    send.putExtra(Intent.EXTRA_TEXT, cur.url);
                    if (!TextUtils.isEmpty(cur.title) && !cur.title.equals(cur.url)) {
                        send.putExtra(Intent.EXTRA_SUBJECT, cur.title);
                    }
                    try {
                        ui.startActivity(Intent.createChooser(send, "Chia sẻ trang"));
                    } catch (RuntimeException e) {
                        Toast.makeText(ui, "Không mở được bảng chia sẻ", Toast.LENGTH_SHORT).show();
                    }
                }
                break;
            case OverflowMenu.ACTION_SITE_INFO:
                VeloSheets.showSiteInfoSheet(ui, cur != null ? cur.url : "", ui.isIncognitoMode(), ui);
                break;
            case OverflowMenu.ACTION_RELOAD_OR_STOP:
                if (cur != null && cur.webView != null && !cur.isNtp()) {
                    if (cur.loading) cur.webView.stopLoading();
                    else {
                        ui.endCacheFirst(cur);
                        cur.webView.reload();
                    }
                } else if (cur != null && cur.isNtp()) {
                    ui.ntpView.rebuild();
                }
                break;
            case OverflowMenu.ACTION_NEW_TAB:
                if (ui.isIncognitoMode()) {
                    ui.switchToNormalTabs(); // 1.2.9: "Tab thường" goes back to the normal tabs as they were
                } else {
                    ui.createNewTab(UrlClassifier.NTP_URL, true);
                }
                break;
            case OverflowMenu.ACTION_NEW_INCOGNITO_TAB:
                if (ui.isIncognitoMode()) {
                    ui.createNewTab(UrlClassifier.NTP_URL, true);
                } else {
                    ui.openIncognitoWithEclipse(null);
                }
                break;
            case OverflowMenu.ACTION_HISTORY:
                VeloSheets.showHistorySheet(ui, ui.isIncognitoMode(), ui.storage, ui);
                break;
            case OverflowMenu.ACTION_CLEAR_DATA:
                VeloClearData.show(ui, ui.isIncognitoMode(), ui);
                break;
            case OverflowMenu.ACTION_BOOKMARKS:
                VeloSheets.showBookmarksSheet(ui, ui.isIncognitoMode(), ui.storage, ui);
                break;
            case OverflowMenu.ACTION_FIND_IN_PAGE:
                ui.findUi.openFindInPage();
                break;
            case OverflowMenu.ACTION_TOGGLE_DESKTOP:
                if (cur != null) {
                    cur.desktopMode = !cur.desktopMode;
                    if (cur.webView != null) {
                        ui.pageScripts.applyDesktopUserAgent(cur);
                        // A fresh navigation (not reload) so the new initial zoom applies instead of
                        // the previous page scale being restored.
                        if (!cur.isNtp()) cur.webView.loadUrl(cur.url);
                    }
                }
                break;
            case OverflowMenu.ACTION_SHIELDS:
                VeloShieldsActivity.launch(ui, !ui.isIncognitoMode() && cur != null && !cur.isNtp() ? cur.url : null);
                break;
            case OverflowMenu.ACTION_SECURE_DNS:
                VeloSecureDnsActivity.launch(ui);
                break;
            case OverflowMenu.ACTION_TRANSLATE:
                if (cur != null && cur.translateTarget != null) {
                    ui.translate.stopTranslation(cur);
                } else if (cur != null && !cur.isNtp()
                        && VeloSiteRules.isAutoTranslateSite(ui, cur.url)
                        && VeloSiteRules.siteKey(cur.url).equals(cur.autoTranslateSuppressed)) {
                    VeloSiteRules.setAutoTranslateSite(ui, cur.url, false, ui.isIncognitoMode());
                    cur.autoTranslateSuppressed = null;
                    Toast.makeText(ui, "Đã tắt dịch tự động", Toast.LENGTH_SHORT).show();
                } else if (cur != null) {
                    ui.translate.startTranslation(cur, VeloConfig.getTranslateTarget(ui), false);
                }
                break;
            case OverflowMenu.ACTION_TOGGLE_WEB_DARK: {
                boolean on = toggleWebDarkAll();
                Toast.makeText(ui, on ? "Đã bật làm tối trang web" : "Trang web hiển thị màu gốc",
                        Toast.LENGTH_SHORT).show();
                break;
            }
            case OverflowMenu.ACTION_SETTINGS:
                VeloSettingsActivity.launch(ui, ui.isIncognitoMode(),
                        cur != null && !cur.isNtp() ? cur.url : null);
                break;
            case OverflowMenu.ACTION_READER:
                ui.pageTools.openReaderMode();
                break;
            case OverflowMenu.ACTION_GEMINI:
                ui.pageTools.openGemini();
                break;
            case OverflowMenu.ACTION_ASSISTANT:
                if (ui.isIncognitoMode()) {
                    Toast.makeText(ui, "Trợ lý Velo không dùng trong tab ẩn danh", Toast.LENGTH_SHORT).show();
                } else {
                    VeloAssistantActivity.launch(ui, false);
                }
                break;
            case OverflowMenu.ACTION_READ_ALOUD:
                ui.pageTools.readPageAloud();
                break;
            case OverflowMenu.ACTION_OPEN_IN_APP:
                if (cur == null || cur.isNtp() || !VeloAppLinks.openInApp(ui, cur.url)) {
                    Toast.makeText(ui, "Không có ứng dụng mở được trang này", Toast.LENGTH_SHORT).show();
                }
                break;
            case OverflowMenu.ACTION_VIDEO_TOOLS:
                VeloVideoBridge.showVideoActionSheet(ui, cur != null ? cur.webView : null, ui.activeCustomVideoView);
                break;
            case OverflowMenu.ACTION_MEDIA:
                VeloMediaFx.showSheet(ui, ui.isIncognitoMode(), ui);
                break;
            case OverflowMenu.ACTION_ZAPPER:
                ui.pageTools.startZapper();
                break;
            case OverflowMenu.ACTION_SAVE_PAGE:
                VeloOfflinePages.showSaveSheet(ui, ui.isIncognitoMode(),
                        cur != null && !cur.isNtp() ? cur.webView : null,
                        cur != null ? cur.title : "", cur != null ? cur.url : "", ui);
                break;
            default:
                break;
        }
    }
}
