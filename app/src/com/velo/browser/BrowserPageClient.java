package com.velo.browser;

import android.app.AlertDialog;
import android.content.DialogInterface;
import android.graphics.Bitmap;
import android.net.http.SslError;
import android.text.TextUtils;
import android.webkit.CookieManager;
import android.webkit.SslErrorHandler;
import android.webkit.ValueCallback;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;

/** Page loading of one tab: requests, navigation rules, load events and errors. */
final class BrowserPageClient extends WebViewClient {

    private static final String TAG = "VeloBrowser";

    private final VeloBrowserActivity ui;
    private final BrowserTab tab;
    private final WebView wv;

    BrowserPageClient(VeloBrowserActivity ui, BrowserTab tab, WebView wv) {
        this.ui = ui;
        this.tab = tab;
        this.wv = wv;
    }

    @Override
    public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
        if (request == null || request.getUrl() == null) {
            return null;
        }
        String pageUrl = tab.url;
        if (request.isForMainFrame() && ui.jumps.isPostJumpAfterPlay(view, pageUrl, request)) {
            // 1.2.9: a form posted into this tab right after a touch on the player (WebView never asks
            // shouldOverrideUrlLoading about POST): 204 keeps the page where it is
            VeloJumpLog.add("post", "chặn", request.getUrl().toString());
            tab.blockedThisPage.incrementAndGet();
            return new WebResourceResponse("text/plain", "UTF-8", 204, "No Content", null,
                    new java.io.ByteArrayInputStream(new byte[0]));
        }
        if (request.isForMainFrame()) {
            // a new document (link, reload, back/forward): its ad count starts from zero
            tab.blockedThisPage.set(0);
            tab.mainHost = UrlClassifier.extractHost(request.getUrl().toString());
        }
        if (ShieldsEngine.shouldBlockRequest(request, pageUrl)) {
            tab.blockedThisPage.incrementAndGet();
            return ShieldsEngine.createBlockedResponse(request);
        }
        if (request.isForMainFrame() || BrowserJumpGuard.isFrameRequest(request)) {
            final String docUrl = request.getUrl().toString();
            if (VeloUnblock.precheck(docUrl) && request.isForMainFrame()) {
                // 1.2.8: just found blocked by the network's DNS. This request was set up before the
                // proxy existed, so drop it and load again at once (through the proxy).
                view.post(new Runnable() {
                    @Override
                    public void run() {
                        if (!ui.isFinishing() && ui.tabs.contains(tab) && tab.webView == view) {
                            view.loadUrl(docUrl);
                        }
                    }
                });
                return new WebResourceResponse("text/html", "UTF-8",
                        new java.io.ByteArrayInputStream(new byte[0]));
            }
        } else {
            VeloUnblock.precheckAsync(request.getUrl().toString()); // the site's CDN may be blocked too
        }
        VeloVideoBridge.onResourceRequest(view, request, pageUrl);
        return VeloXhrRelay.maybeRelay(request, pageUrl,
                tab.desktopMode ? VeloDesktopMode.desktopUaFor(tab.defaultMobileUa) : tab.defaultMobileUa);
    }

    @Override
    public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
        if (request == null || request.getUrl() == null) {
            return false;
        }
        String target = request.getUrl().toString();
        if (request.isForMainFrame() && request.isRedirect()) {
            tab.mainHost = UrlClassifier.extractHost(target); // redirects never reach shouldInterceptRequest
        }
        if (tab.popupPending && request.isForMainFrame() && ui.jumps.resolvePendingPopup(tab, target)) {
            return true;
        }
        if (request.isForMainFrame() && !request.isRedirect()
                && ui.zapper != null && ui.zapper.webView() == view) {
            return true; // 1.4.1: picking an element to hide: an advert script may not take the page away
        }
        if (target.startsWith("velo://")) {
            ui.openUrlInCurrentTab(target);
            return true;
        }
        if (request.isForMainFrame()) {
            VeloBrowserActivity.notePreSignInUrl(tab, target);
        }
        if (request.isForMainFrame() && ui.maybeHandleGoogleSignInRefusal(view, tab, target)) {
            return true;
        }
        if (target.startsWith("http://") && !ui.isHostAllowedCleartext(target)) {
            if (UrlClassifier.shouldFallbackToHttpsNotice(tab.pendingHttpUpgradeHost, target)) {
                tab.pendingHttpUpgradeHost = null;
                ui.allowCleartextForHost(target);
                return false;
            }
            tab.pendingHttpUpgradeHost = UrlClassifier.extractHost(target);
            String upgraded = UrlClassifier.upgradeExternalHttpToHttps(target);
            view.loadUrl(upgraded);
            return true;
        }
        if (!target.startsWith("https://") && !target.startsWith("http://")
                && !target.startsWith("about:") && !target.startsWith("blob:")
                && !target.startsWith("data:")) {
            boolean hasTouch = VeloVideoBridge.hasRecentRealTouch(view, 2200L);
            boolean blockJumpOn = VeloConfig.isBlockAutoRedirectsEnabled(ui);
            if (BrowserJumpGuard.shouldBlockAutoRedirectOrJump(blockJumpOn, true, request.hasGesture(),
                    request.isRedirect(), tab.loading, hasTouch, false, false)) {
                ShieldsEngine.recordExternalBlock(tab.url);
                tab.blockedThisPage.incrementAndGet();
                return true;
            }
            if (blockJumpOn && !request.isRedirect()
                    && BrowserJumpGuard.isTapHijack(BrowserJumpGuard.tapOnCurrentPage(tab, view), BrowserJumpGuard.hitType(view), BrowserJumpGuard.tappedLinkUrl(view),
                    tab.url, target)) {
                // 1.2.7: a tap on the page was caught by a script that opens an app (shopee://...)
                ShieldsEngine.recordExternalBlock(tab.url);
                tab.blockedThisPage.incrementAndGet();
                ui.jumps.offerBlockedJump(tab, "Đã chặn trang tự mở ứng dụng", "Vẫn mở", new Runnable() {
                    @Override
                    public void run() {
                        ui.jumps.confirmExternalSchemeJump(view, target);
                    }
                });
                return true;
            }
            if (blockJumpOn) {
                ui.jumps.confirmExternalSchemeJump(view, target);
            } else {
                ui.jumps.handleExternalScheme(view, target);
            }
            return true;
        }
        if (request.isForMainFrame() && VeloVideoBridge.recentVideoTap(view, VeloBrowserActivity.VIDEO_TAP_GUARD_MS + 5000L)) {
            VeloJumpLog.add("nav", "g=" + request.hasGesture() + " r=" + request.isRedirect() + " player="
                    + VeloVideoBridge.lastTapWasOnPlayer(view), target);
        }
        if (request.isForMainFrame()) {
            String pageHost = UrlClassifier.extractHost(tab.url);
            String destHost = UrlClassifier.extractHost(target);
            boolean sameSite = pageHost.isEmpty() || destHost.isEmpty()
                    || ShieldsMatcher.isSameSite(pageHost, destHost);
            boolean blockOn = VeloConfig.isBlockAutoRedirectsEnabled(ui);
            if (!sameSite && !BrowserJumpGuard.isTrustedOAuthPopupUrl(target) && !BrowserJumpGuard.isTrustedOAuthOriginUrl(tab.url)) {
                boolean hasTouch = VeloVideoBridge.hasRecentRealTouch(view, 2200L);
                boolean adPopup = ShieldsEngine.shouldBlockPopup(target, tab.url);
                if (BrowserJumpGuard.shouldBlockAutoRedirectOrJump(blockOn,
                        false, request.hasGesture(), request.isRedirect(),
                        tab.loading, hasTouch, false, adPopup)) {
                    ShieldsEngine.recordExternalBlock(tab.url);
                    tab.blockedThisPage.incrementAndGet();
                    return true;
                }
                if (blockOn && VeloVideoBridge.recentVideoTap(view, VeloBrowserActivity.VIDEO_TAP_GUARD_MS)
                        && BrowserJumpGuard.isVideoTapJump(request.isRedirect(), VeloVideoBridge.lastTapWasOnPlayer(view),
                        BrowserJumpGuard.tappedLinkLeadsTo(tab, view, target))) {
                    // 1.2.9: after a tap on the video / play, the page does not move to another site:
                    // ad scripts fire seconds later, ad links lie over the player, "/go/" pages redirect
                    VeloJumpLog.add("nav", "chặn", target);
                    ShieldsEngine.recordExternalBlock(tab.url);
                    tab.blockedThisPage.incrementAndGet();
                    final String jumpTo = target;
                    ui.jumps.offerBlockedJump(tab, "Đã chặn chuyển sang " + UrlClassifier.formatDisplayHost(target),
                            "Vẫn mở", new Runnable() {
                                @Override
                                public void run() {
                                    if (tab.webView == view && ui.tabs.contains(tab)) {
                                        tab.appTapAt = 0L;
                                        VeloVideoBridge.clearVideoTap(view);
                                        view.loadUrl(jumpTo);
                                    }
                                }
                            });
                    return true;
                }
                if (!request.isRedirect()
                        && VeloConfig.isBlockAutoRedirectsEnabled(ui)
                        && BrowserJumpGuard.isTapHijack(BrowserJumpGuard.tapOnCurrentPage(tab, view), BrowserJumpGuard.hitType(view), BrowserJumpGuard.tappedLinkUrl(view),
                        tab.url, target)) {
                    // 1.2.7: the tap was not on a link to that site: an ad script turned it into a jump
                    ShieldsEngine.recordExternalBlock(tab.url);
                    tab.blockedThisPage.incrementAndGet();
                    final String jumpTo = target;
                    ui.jumps.offerBlockedJump(tab, "Đã chặn chuyển sang " + UrlClassifier.formatDisplayHost(target),
                            "Vẫn mở", new Runnable() {
                                @Override
                                public void run() {
                                    if (tab.webView == view && ui.tabs.contains(tab)) {
                                        tab.appTapAt = 0L;
                                        view.loadUrl(jumpTo);
                                    }
                                }
                            });
                    return true;
                }
            }
        }
        if (request.isForMainFrame() && ui.jumps.maybeOpenInApp(tab, target, request.hasGesture(),
                request.isRedirect())) {
            return true;
        }
        if (request.isForMainFrame() && !request.isRedirect() && !tab.desktopMode
                && VeloSiteRules.isDesktopSite(ui, target)) {
            // entering a site remembered as "Bản máy tính": switch the UA before the request
            tab.desktopMode = true;
            ui.pageScripts.applyDesktopUserAgent(tab);
            String next = VeloConfig.isCleanUrlsEnabled(ui)
                    ? ShieldsMatcher.cleanTrackingUrl(target) : target;
            view.loadUrl(next);
            return true;
        }
        if (VeloConfig.isCleanUrlsEnabled(ui) && request.isForMainFrame()) {
            String cleaned = ShieldsMatcher.cleanTrackingUrl(target);
            if (!cleaned.equals(target)) {
                view.loadUrl(cleaned);
                return true;
            }
        }
        return false;
    }

    @Override
    public void onPageStarted(WebView view, String url, Bitmap favicon) {
        if (VeloVideoBridge.recentVideoTap(view, VeloBrowserActivity.VIDEO_TAP_GUARD_MS + 5000L)) {
            VeloJumpLog.add("page", "bắt đầu tải", url); // 1.2.9: also moves that never asked us
        }
        if (tab.popupPending) {
            if (TextUtils.isEmpty(url) || url.startsWith("about:")) {
                return; // the empty document every new window starts with
            }
            if (ui.jumps.resolvePendingPopup(tab, url)) {
                return;
            }
        }
        if (tab.isNtp() && (TextUtils.isEmpty(url) || url.startsWith("about:"))) {
            // The NTP parks its WebView on about:blank; that must not turn the tab into "about:blank".
            return;
        }
        tab.loading = true;
        tab.docStartUptime = android.os.SystemClock.uptimeMillis();

        ui.pageTools.checkPageReaderSoon();
        if (tab.readPermille >= 0 && url != null && !url.equals(tab.readUrl)) {
            ui.tabSleep.rememberReadingPosition(tab); // leaving that page: keep how far it was read
        }
        tab.readPermille = -1; // a new page starts unread
        tab.readUrl = url;
        if (ui.zapper != null && ui.zapper.webView() == view) {
            ui.zapper.stop();
        }
        if (!TextUtils.isEmpty(url) && !url.startsWith("data:") && !url.startsWith("about:")) {
            VeloBrowserActivity.notePreSignInUrl(tab, url);
            tab.url = url;
            tab.mainHost = UrlClassifier.extractHost(url);
            ShieldsEngine.setLastActivePageUrl(url);
            VeloVideoBridge.onMainFrameNavigation(view, url);
        }
        ui.pageScripts.applyDesktopViewport(view, tab);
        if (url != null && (url.startsWith("http://") || url.startsWith("https://"))) {
            // 1.1.6: each site keeps its own text size and dark choice
            int z = VeloSiteRules.textZoom(ui, url);
            if (view.getSettings().getTextZoom() != z) {
                view.getSettings().setTextZoom(z);
            }
            ui.pageScripts.applyWebDarkSettings(view, url);
        }
        if (ui.maybeHandleGoogleSignInRefusal(view, tab, url)) {
            return;
        }
        if (url != null && "accounts.google.com".equals(UrlClassifier.extractHost(url))) {
            view.evaluateJavascript(VeloGoogleSyncManager.buildUaDataShim(
                    view.getSettings().getUserAgentString()), null);
        }
        if (tab.translateTarget != null) {
            ui.translate.resetTabTranslation(tab, false);
        } else {
            tab.translateSource = null;
        }
        if (tab.faviconHost != null && url != null && !tab.faviconHost.equals(UrlClassifier.extractHost(url))) {
            tab.favicon = null; // another site: its letter until its own icon arrives
            tab.faviconHost = null;
        }
        // Known site: paint its colour right away instead of waiting for the page to draw.
        if (!ui.isIncognitoMode() && url != null) {
            String newHost = UrlClassifier.extractHost(url);
            Integer known = PageTint.recall(newHost);
            if (known != null) {
                tab.pageTint = known;
            }
        }
        if (tab == ui.activeTab()) {
            if (!ui.barsHider().staysHidden()) {
                ui.showBars(true);
            }
            VeloMotion.progressTo(ui.loadProgressBar, 12);
            ui.tabMotion.playGleam();
            ui.bars.refreshToolbarForActiveTab();
        }
    }

    @Override
    public void onPageCommitVisible(WebView view, String url) {
        super.onPageCommitVisible(view, url);
        pageShown(view);
        if (!TextUtils.isEmpty(url) && !url.startsWith("about:") && !url.startsWith("data:")) {
            ui.pageScripts.applyDesktopViewport(view, tab);
            if ("accounts.google.com".equals(UrlClassifier.extractHost(url))) {
                view.evaluateJavascript(VeloGoogleSyncManager.buildUaDataShim(
                        view.getSettings().getUserAgentString()), null);
            }
            ui.pageScripts.injectShieldsAndMediaScripts(view, url);
            if (tab == ui.activeTab()) {
                ui.barsHider().pageArrived();
            }
            if (PageTint.recall(UrlClassifier.extractHost(url)) == null) {
                // 1.4.2: a known site already has its colour on the bars; asked before its header is there it
                // answers white, and the bars went colour, white, colour
                ui.barColors.probePageTint(tab, view, 0L);
            }
            ui.barColors.probePageTint(tab, view, 350L);
        }
    }

    /** (1.4.2) The page is there: white again behind pages that name no background, and the preview over it goes. */
    private void pageShown(WebView view) {
        if (tab.bare && !tab.isNtp()) {
            tab.bare = false;
            view.setBackgroundColor(android.graphics.Color.WHITE);
            if (tab == ui.activeTab()) {
                ui.tabMotion.uncoverViewportAfterFrame(view);
            }
        }
    }

    /**
     * Pure rule (unit-tested): is the address with the bad certificate the page itself? A counter, an advert or a
     * picture on another host must never stop a page that is fine (1.4.2).
     */
    static boolean isPageItself(String failingUrl, String mainHost, String pageUrl) {
        String host = UrlClassifier.extractHost(failingUrl);
        String page = mainHost == null || mainHost.isEmpty() ? UrlClassifier.extractHost(pageUrl) : mainHost;
        return !host.isEmpty() && host.equalsIgnoreCase(page);
    }

    @Override
    public void doUpdateVisitedHistory(WebView view, String url, boolean isReload) {
        super.doUpdateVisitedHistory(view, url, isReload);
        if (tab.isNtp()) {
            // Late callback from the page that was stopped when the user went Home.
            return;
        }
        if (!TextUtils.isEmpty(url) && !url.startsWith("about:") && !url.startsWith("data:")) {
            if (!isReload && tab.readUrl != null && !url.equals(tab.readUrl) && !tab.loading) {
                // 1.1.7: in-page navigation (single-page sites): the article read so far keeps its place
                ui.tabSleep.rememberReadingPosition(tab);
                tab.readPermille = -1;
                tab.readUrl = url;
            }
            if (!isReload && BrowserTranslate.shouldResetTranslationOnNavigation(
                    tab.translateTarget, tab.translateAuto, tab.translateDocUrl, url)) {
                ui.translate.resetTabTranslation(tab, true);
            }
            tab.url = url;
            VeloVideoBridge.onMainFrameNavigation(view, url);
            ui.pageScripts.injectShieldsAndMediaScripts(view, url);
            if (!isReload) {
                ui.translate.maybeAutoTranslate(tab, view, url);
            }
            ui.barColors.probePageTint(tab, view, 150L);
            ui.barColors.probePageTint(tab, view, 600L);
            if (tab == ui.activeTab()) {
                ui.bars.refreshToolbarForActiveTab();
            }
        }
    }

    @Override
    public boolean onRenderProcessGone(WebView view, android.webkit.RenderProcessGoneDetail detail) {
        VeloLog.w(TAG, "Renderer gone (crash=" + (detail != null && detail.didCrash()) + "), rebuilding tab", null);
        ui.onTabRendererGone(tab, view);
        return true;
    }

    @Override
    public void onPageFinished(WebView view, String url) {
        tab.loading = false;
        pageShown(view);
        ui.endCacheFirst(tab);
        if (tab == ui.activeTab()) {
            ui.barsHider().pageSettled(); // 1.2.5: page box sized while the page is still
        }
        if (tab.isNtp()) {
            if (tab == ui.activeTab()) {
                VeloMotion.progressHideNow(ui.loadProgressBar);
                ui.bars.refreshToolbarForActiveTab();
            }
            return;
        }
        if (!TextUtils.isEmpty(url) && !url.startsWith("about:") && !url.startsWith("data:")) {
            if (url.startsWith("https://")) {
                tab.pendingHttpUpgradeHost = null;
            }
            tab.url = url;
            if (!TextUtils.isEmpty(view.getTitle())) {
                tab.title = view.getTitle();
            }
            if (!url.startsWith("file:")) {
                ui.storage.recordHistoryAsync(tab.title, url, System.currentTimeMillis(), ui.isIncognitoMode());
            }
            ui.tabSleep.maybeResumeReading(tab, view, url);
            if (tab.pendingScrollY > 0) {
                final int y = tab.pendingScrollY;
                final WebView restoreWv = view;
                tab.pendingScrollY = 0;
                view.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        if (restoreWv.getScrollY() < y / 4) {
                            restoreWv.scrollTo(0, y);
                        }
                    }
                }, 350);
            }
            String searched = UrlClassifier.extractSearchQuery(url);
            if (!searched.isEmpty()) {
                ui.storage.recordSearchAsync(searched, System.currentTimeMillis(), ui.isIncognitoMode());
            }
            if ("accounts.google.com".equals(UrlClassifier.extractHost(url))) {
                CookieManager.getInstance().flush();
                if (!ui.isIncognitoMode()) {
                    final String finishedUrl = url;
                    view.evaluateJavascript(VeloGoogleSyncManager.REJECTED_PAGE_PROBE_JS,
                            new ValueCallback<String>() {
                                @Override
                                public void onReceiveValue(String v) {
                                    if (v != null && v.contains("1") && tab.webView == view) {
                                        ui.handOverRefusedGoogleSignIn(view, tab, finishedUrl);
                                    }
                                }
                            });
                }
            }
            VeloGoogleSyncManager.onPageLoadedCheckSync(ui, ui.storage, url, ui.isIncognitoMode());
            ui.persistNormalTabs();
            ui.pageScripts.applyDesktopViewport(view, tab);
            ui.pageScripts.fitDesktopPageToWidth(view, tab);
            ui.pageScripts.injectShieldsAndMediaScripts(view, url);
            ui.translate.maybeAutoTranslate(tab, view, url);
            VeloPasswordBridge.onPageFinished(view, url);
            ui.barColors.probePageTint(tab, view, 0L);
            ui.barColors.probePageTint(tab, view, 1200L, true);
        }
        ui.thumbs.scheduleThumbnailCapture(tab);
        ui.tabSleep.checkMemorySoon();
        if (tab == ui.activeTab()) {
            VeloMotion.progressTo(ui.loadProgressBar, 100);
            if (ui.swipeRefreshLayout != null) {
                ui.swipeRefreshLayout.setRefreshing(false);
            }
            ui.bars.refreshToolbarForActiveTab();
        }
    }

    @Override
    public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
        if (request != null && request.isForMainFrame()) {
            if (tab == ui.activeTab() && ui.swipeRefreshLayout != null) {
                ui.swipeRefreshLayout.setRefreshing(false);
            }
            String failing = request.getUrl() != null ? request.getUrl().toString() : "";
            int errCode = error != null ? error.getErrorCode() : 0;
            boolean dnsOrOffline = errCode == WebViewClient.ERROR_HOST_LOOKUP;
            if (VeloBlockCheck.worthChecking(errCode)) {
                ui.jumps.maybeOfferSecureDnsFor(tab, failing); // 1.2.8: the network may be blocking the site
            }
            if (!dnsOrOffline && failing.startsWith("https://")
                    && UrlClassifier.shouldFallbackToHttpsNotice(tab.pendingHttpUpgradeHost, failing)) {
                tab.pendingHttpUpgradeHost = null;
                ui.allowCleartextForHost(failing);
                String httpUrl = UrlClassifier.toHttpFallbackUrl(failing);
                tab.url = httpUrl;
                view.loadUrl(httpUrl);
            }
        }
    }

    /** 1.2.4: sites behind HTTP Basic / Digest sign-in (routers, intranet pages) ask for the account. */
    @Override
    public void onReceivedHttpAuthRequest(WebView view, final android.webkit.HttpAuthHandler handler,
                                          String host, String realm) {
        if (handler == null) {
            return;
        }
        if (ui.isFinishing() || tab != ui.activeTab()) {
            handler.cancel();
            return;
        }
        ui.webViews.showHttpAuthDialog(handler, host, realm, tab.url != null && tab.url.startsWith("http://"));
    }

    @Override
    public void onReceivedSslError(final WebView view, final SslErrorHandler handler, final SslError error) {
        String failing = (error != null && !TextUtils.isEmpty(error.getUrl())) ? error.getUrl() : tab.url;
        if (handler != null && !isPageItself(failing, tab.mainHost, tab.url)) {
            handler.cancel(); // only this request is refused, the page goes on
            return;
        }
        if (UrlClassifier.shouldFallbackToHttpsNotice(tab.pendingHttpUpgradeHost, failing)) {
            if (handler != null) {
                handler.cancel();
            }
            tab.pendingHttpUpgradeHost = null;
            ui.allowCleartextForHost(failing);
            String httpUrl = UrlClassifier.toHttpFallbackUrl(failing);
            tab.url = httpUrl;
            view.loadUrl(httpUrl);
            return;
        }
        if (handler == null) {
            return;
        }
        String sslHost = UrlClassifier.extractHost(failing);
        if (!sslHost.isEmpty()) {
            // a blocked site answered by the operator's warning server has the wrong certificate
            if (VeloUnblock.canRoute(sslHost)) {
                handler.cancel(); // no certificate question: try the real site through the proxy first
                ui.jumps.maybeOfferSecureDnsFor(tab, failing);
                return;
            }
            ui.jumps.maybeOfferSecureDnsFor(tab, failing);
        }
        if (ui.isFinishing()) {
            handler.cancel();
            return;
        }
        new AlertDialog.Builder(ui, VeloTheme.dialogTheme(ui))
                .setTitle("Chứng chỉ bảo mật chưa xác thực")
                .setMessage("Chứng chỉ HTTPS của " + UrlClassifier.formatDisplayHost(failing)
                        + " không hợp lệ hoặc tự ký. Bạn có muốn quay lại an toàn?")
                .setPositiveButton("Quay lại an toàn", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        handler.cancel();
                    }
                })
                .setNegativeButton("Vẫn tiếp tục", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        VeloXhrRelay.rememberAcceptedCertificate(failing,
                                error != null ? error.getCertificate() : null);
                        handler.proceed();
                    }
                })
                .setOnCancelListener(new DialogInterface.OnCancelListener() {
                    @Override
                    public void onCancel(DialogInterface d) {
                        handler.cancel();
                    }
                })
                .show();
    }
}
