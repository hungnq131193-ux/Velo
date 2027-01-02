package com.velo.browser;

import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.net.Uri;
import android.os.Message;
import android.text.TextUtils;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import java.util.Map;

/** Decides which popups, redirects and app links may leave the current page. */
final class BrowserJumpGuard {

    private static final String TAG = "VeloBrowser";

    private final VeloBrowserActivity ui;

    BrowserJumpGuard(VeloBrowserActivity ui) {
        this.ui = ui;
    }

    /** 1.2.4: a script-opened window that was refused or never navigated: free its WebView. */
    void dropPendingPopup(BrowserTab pop) {
        if (pop == null || !pop.popupPending) {
            return;
        }
        pop.popupPending = false;
        WebView wv = pop.webView;
        pop.webView = null;
        if (wv != null) {
            VeloMediaService.clearFor(wv);
            try {
                wv.stopLoading();
                wv.destroy();
            } catch (RuntimeException e) {
                VeloLog.w(TAG, "drop popup", e);
            }
        }
    }

    /**
     * 1.2.4: first real address of a script-opened window. Runs the same pop-up checks as before (ad
     * pop-ups, "Chặn cửa sổ bật lên", open-in-app); when allowed the window becomes a normal tab in front.
     * Returns true when the window was refused and destroyed (the navigation must be cancelled).
     */
    boolean resolvePendingPopup(BrowserTab pop, String u) {
        if (pop == null || !pop.popupPending || TextUtils.isEmpty(u) || u.startsWith("about:")) {
            return false;
        }
        if (ui.isFinishing()) {
            dropPendingPopup(pop);
            return true;
        }
        String pageHost = UrlClassifier.extractHost(pop.popupOpenerUrl);
        String destHost = UrlClassifier.extractHost(u);
        boolean sameSite = !pageHost.isEmpty() && !destHost.isEmpty() && ShieldsMatcher.isSameSite(pageHost, destHost);
        // 1.2.9: filter rules may name a site's own pop-up path ("/pop?url="), so same-site windows are asked too
        boolean adPopup = ShieldsEngine.shouldBlockPopup(u, pop.popupOpenerUrl);
        BrowserTab opener = null;
        for (BrowserTab t : ui.tabs) {
            if (t.id.equals(pop.popupOpenerId)) {
                opener = t;
                break;
            }
        }
        if (!shouldAllowPopupWindow(pop.popupBlockOn, pop.popupGesture, pop.popupTouch, sameSite, adPopup, u)) {
            ShieldsEngine.recordExternalBlock(pop.popupOpenerUrl);
            if (opener != null) {
                opener.blockedThisPage.incrementAndGet();
            }
            dropPendingPopup(pop);
            return true;
        }
        if (pop.popupVideoTap) {
            VeloJumpLog.add("popup", "địa chỉ cửa sổ", u);
        }
        if (pop.popupBlockOn && (isTapHijack(pop.popupTapOnPage, pop.popupHitType, pop.popupTappedLink,
                pop.popupOpenerUrl, u) || isVideoTapPopup(pop.popupVideoTap,
                pop.popupOnPlayer ? null : pop.popupTappedLink, pop.popupOpenerUrl, u))) {
            // 1.2.7: the tap was not on a link to this site: an ad script opened its own window (and no app)
            ShieldsEngine.recordExternalBlock(pop.popupOpenerUrl);
            dropPendingPopup(pop);
            if (opener != null) {
                opener.blockedThisPage.incrementAndGet();
                final String blockedUrl = u;
                offerBlockedJump(opener, "Đã chặn cửa sổ tới " + UrlClassifier.formatDisplayHost(u), "Mở",
                        new Runnable() {
                            @Override
                            public void run() {
                                ui.createNewTab(blockedUrl, true);
                            }
                        });
            }
            return true;
        }
        if (opener != null && (pop.popupGesture || pop.popupTouch) && maybeOpenInApp(opener, u, true, false)) {
            dropPendingPopup(pop);
            return true;
        }
        pop.popupPending = false;
        pop.popupFresh = true;
        pop.url = u;
        ui.tabs.add(pop);
        ui.persistNormalTabs();
        ui.switchToTab(ui.tabs.size() - 1);
        return false;
    }

    /**
     * 1.2.7: click-hijacking ads catch any tap on the page and use it to open a window or jump to an ad /
     * shopping page (or its app). Such a move started by a tap on this page is refused when it leaves the site
     * and the tap was not on a link to the destination's site. Never refused: same-site moves, Google / Apple /
     * Microsoft / Facebook / GitHub sign-in, typing in a field, a tap on a link to that site, and anything not
     * started by a tap on the current page (redirect chains are judged by shouldBlockAutoRedirectOrJump).
     * For app links (intent:, shopeevn:...) the tapped link must be an app link of the same kind.
     */
    public static boolean isTapHijack(boolean tapOnThisPage, int hitType, String tappedLinkUrl,
                                      String pageUrl, String targetUrl) {
        if (!tapOnThisPage || targetUrl == null || hitType == WebView.HitTestResult.EDIT_TEXT_TYPE) {
            return false;
        }
        String target = targetUrl.trim();
        String link = tappedLinkUrl != null ? tappedLinkUrl.trim() : "";
        String pageHost = UrlClassifier.extractHost(pageUrl);
        if (target.isEmpty() || pageHost.isEmpty()) {
            return false;
        }
        boolean web = target.regionMatches(true, 0, "https://", 0, 8) || target.regionMatches(true, 0, "http://", 0, 7);
        if (!web) {
            int colon = target.indexOf(':');
            return colon <= 0 || !link.regionMatches(true, 0, target, 0, colon + 1);
        }
        if (isTrustedOAuthPopupUrl(target) || isTrustedOAuthOriginUrl(pageUrl)) {
            return false;
        }
        String destHost = UrlClassifier.extractHost(target);
        if (destHost.isEmpty() || ShieldsMatcher.isSameSite(pageHost, destHost)) {
            return false;
        }
        boolean webLink = link.regionMatches(true, 0, "https://", 0, 8) || link.regionMatches(true, 0, "http://", 0, 7);
        String linkHost = webLink ? UrlClassifier.extractHost(link) : "";
        return linkHost.isEmpty() || !ShieldsMatcher.isSameSite(linkHost, destHost);
    }

    /** 1.2.7: the last tap on {@code view} was made on the tab's current document, a moment ago. */
    static boolean tapOnCurrentPage(BrowserTab tab, WebView view) {
        return VeloVideoBridge.hasRecentRealTouch(view, 2200L)
                && VeloVideoBridge.lastTouchUptime(view) >= tab.docStartUptime;
    }

    static int hitType(WebView view) {
        WebView.HitTestResult hit = view != null ? view.getHitTestResult() : null;
        return hit != null ? hit.getType() : WebView.HitTestResult.UNKNOWN_TYPE;
    }

    /**
     * 1.2.7: address of the link under the last tap, or null when the tap was not on a link. For an image
     * link WebView's hit test gives the image, so the link itself is read with requestFocusNodeHref (it fills
     * the message right away from the same hit test).
     */
    static String tappedLinkUrl(WebView view) {
        WebView.HitTestResult hit = view != null ? view.getHitTestResult() : null;
        int type = hit != null ? hit.getType() : WebView.HitTestResult.UNKNOWN_TYPE;
        if (type != WebView.HitTestResult.SRC_ANCHOR_TYPE && type != WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE) {
            return null;
        }
        String href = null;
        try {
            Message msg = Message.obtain(new android.os.Handler(android.os.Looper.getMainLooper()));
            view.requestFocusNodeHref(msg);
            href = msg.getData().getString("url");
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "tapped link", e);
        }
        if (TextUtils.isEmpty(href) && type == WebView.HitTestResult.SRC_ANCHOR_TYPE) {
            href = hit.getExtra();
        }
        return TextUtils.isEmpty(href) ? null : href;
    }

    /** 1.2.7: tells about a refused jump / window in the front tab, with a button to go there anyway. */
    // ------------------------------------------------------------------ 1.2.8 sites blocked by the network

    /** Host last checked for a DNS block, so one failing page is looked up once, not on every retry. */
    private String blockCheckedHost;

    /** An iframe document (Sec-Fetch-Dest: iframe/frame). */
    static boolean isFrameRequest(WebResourceRequest request) {
        java.util.Map<String, String> h = request.getRequestHeaders();
        if (h == null) {
            return false;
        }
        for (java.util.Map.Entry<String, String> e : h.entrySet()) {
            if ("Sec-Fetch-Dest".equalsIgnoreCase(e.getKey())) {
                String v = e.getValue();
                return "iframe".equalsIgnoreCase(v) || "frame".equalsIgnoreCase(v);
            }
        }
        return false;
    }

    void maybeOfferSecureDnsFor(final BrowserTab tab, final String failingUrl) {
        final String host = UrlClassifier.extractHost(failingUrl).toLowerCase(java.util.Locale.ROOT);
        if (host.isEmpty() || host.equals(blockCheckedHost)) {
            return;
        }
        blockCheckedHost = host;
        // 1.2.8: the page's own connection failed: route it through Velo's proxy (no VPN, no question)
        VeloUnblock.routeAfterFailure(host, new Runnable() {
            @Override
            public void run() {
                blockCheckedHost = null;
                if (!ui.isFinishing() && ui.tabs.contains(tab) && tab.webView != null) {
                    tab.webView.loadUrl(failingUrl);
                }
            }
        }, new Runnable() {
            @Override
            public void run() {
                offerSecureDnsIfBlocked(tab, host, failingUrl);
            }
        });
    }

    /** The proxy could not take the site (off, or WebView too old): offer Secure DNS when it is a DNS block. */
    private void offerSecureDnsIfBlocked(final BrowserTab tab, String host, final String failingUrl) {
        if (VeloDnsVpnService.isRunning() || ui.isFinishing()) {
            return;
        }
        VeloBlockCheck.check(host, new VeloBlockCheck.Callback() {
            @Override
            public void onVerdict(String h, int verdict) {
                if (verdict == VeloBlockCheck.UNKNOWN && h.equals(blockCheckedHost)) {
                    blockCheckedHost = null; // DNS-over-HTTPS did not answer: try again on the next failure
                }
                if (verdict != VeloBlockCheck.DNS_BLOCKED || ui.isFinishing() || !ui.tabs.contains(tab)) {
                    return;
                }
                if (ui.isIncognitoMode() || tab != ui.activeTab() || !h.equals(UrlClassifier.extractHost(tab.url))) {
                    return;
                }
                ui.showUndoBar("Nhà mạng đang chặn " + UrlClassifier.formatDisplayHost(failingUrl),
                        "Mở bằng DNS bảo mật", new Runnable() {
                            @Override
                            public void run() {
                                openThroughSecureDns(tab, failingUrl);
                            }
                        }, 12000L);
            }
        });
    }

    /** Turns Velo's Secure DNS on (asks for the VPN permission once) and reloads the page when it runs. */
    private void openThroughSecureDns(final BrowserTab tab, final String url) {
        VeloConfig.setDnsEnabled(ui, true);
        VeloDnsVpnService.syncFromSettings(ui, true);
        final long until = android.os.SystemClock.uptimeMillis() + 15000L;
        ui.rootStack.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (ui.isFinishing() || !ui.tabs.contains(tab) || tab.webView == null) {
                    return;
                }
                if (VeloDnsVpnService.isRunning()) {
                    blockCheckedHost = null;
                    tab.webView.loadUrl(url);
                } else if (android.os.SystemClock.uptimeMillis() < until && VeloConfig.isDnsEnabled(ui)) {
                    ui.rootStack.postDelayed(this, 400L);
                }
            }
        }, 400L);
    }

    void offerBlockedJump(BrowserTab tab, String message, String actionLabel, Runnable action) {
        if (ui.isFinishing() || tab != ui.activeTab() || ui.rootStack == null) {
            return;
        }
        ui.showUndoBar(message, actionLabel, action);
    }

    public static boolean isTrustedOAuthPopupUrl(String url) {
        if (url == null || url.isEmpty()) {
            return false;
        }
        String host = UrlClassifier.extractHost(url);
        if ("accounts.google.com".equals(host) || "accounts.youtube.com".equals(host)
                || "appleid.apple.com".equals(host) || "login.microsoftonline.com".equals(host)
                || "login.live.com".equals(host) || "id.zalo.me".equals(host)) {
            return true;
        }
        String lower = url.toLowerCase(java.util.Locale.ROOT);
        return ("github.com".equals(host) && lower.contains("/login"))
                || ((host.equals("facebook.com") || host.endsWith(".facebook.com"))
                && (lower.contains("/dialog/oauth") || lower.contains("/login.php")));
    }

    public static boolean isTrustedOAuthOriginUrl(String url) {
        if (isTrustedOAuthPopupUrl(url)) {
            return true;
        }
        String host = UrlClassifier.extractHost(url);
        return "auth0.com".equals(host) || host.endsWith(".auth0.com");
    }

    public static boolean shouldAllowPopupWindow(boolean blockPopupsSetting, boolean isUserGesture,
                                                 boolean hasRecentTouch, boolean sameSite,
                                                 boolean adblockFlaggedPopup, String targetUrl) {
        if (targetUrl == null) {
            return false;
        }
        String u = targetUrl.trim();
        if (u.isEmpty() || "about:blank".equalsIgnoreCase(u) || u.regionMatches(true, 0, "javascript:", 0, 11)) {
            return false;
        }
        if (isTrustedOAuthPopupUrl(u) && (isUserGesture || hasRecentTouch)) {
            return true;
        }
        if (adblockFlaggedPopup) {
            return false;
        }
        if (!blockPopupsSetting) {
            return true;
        }
        return isUserGesture && hasRecentTouch;
    }

    /** 1.2.9: the user just tapped (on this document) a link whose site is the target's site. */
    static boolean tappedLinkLeadsTo(BrowserTab tab, WebView view, String target) {
        if (!tapOnCurrentPage(tab, view)) {
            return false;
        }
        String link = tappedLinkUrl(view);
        if (link == null || !(link.regionMatches(true, 0, "https://", 0, 8)
                || link.regionMatches(true, 0, "http://", 0, 7))) {
            return false;
        }
        String a = UrlClassifier.extractHost(link);
        String b = UrlClassifier.extractHost(target);
        return !a.isEmpty() && !b.isEmpty() && ShieldsMatcher.isSameSite(a, b);
    }

    /**
     * 1.2.9: within the guard after a tap on the video / play, a main-frame move to another site is a jump
     * unless the user tapped a real link to that site afterwards. When the latest tap was the one on the player,
     * a "link" under it is an ad lying over the video, and server redirects belong to the ad too.
     */
    public static boolean isVideoTapJump(boolean isRedirect, boolean lastTapOnPlayer, boolean tappedLinkToDest) {
        if (lastTapOnPlayer) {
            return true;
        }
        return !isRedirect && !tappedLinkToDest;
    }

    /** 1.2.9: a POST into this tab to another site right after a touch on the player. */
    boolean isPostJumpAfterPlay(WebView view, String pageUrl, WebResourceRequest request) {
        if (!"POST".equalsIgnoreCase(request.getMethod())
                || !VeloConfig.isBlockAutoRedirectsEnabled(ui)
                || !VeloVideoBridge.recentVideoTap(view, VeloBrowserActivity.VIDEO_TAP_GUARD_MS)
                || !VeloVideoBridge.lastTapWasOnPlayer(view)) {
            return false;
        }
        String target = request.getUrl().toString();
        String a = UrlClassifier.extractHost(pageUrl);
        String b = UrlClassifier.extractHost(target);
        return !a.isEmpty() && !b.isEmpty() && !ShieldsMatcher.isSameSite(a, b) && !isTrustedOAuthPopupUrl(target);
    }

    /** 1.2.9: a window to another site opened after a tap on the video / play, not by a link to that site. */
    public static boolean isVideoTapPopup(boolean videoTap, String tappedLink, String openerUrl, String targetUrl) {
        if (!videoTap || targetUrl == null || isTrustedOAuthPopupUrl(targetUrl)) {
            return false;
        }
        String pageHost = UrlClassifier.extractHost(openerUrl);
        String destHost = UrlClassifier.extractHost(targetUrl);
        if (pageHost.isEmpty() || destHost.isEmpty() || ShieldsMatcher.isSameSite(pageHost, destHost)) {
            return false;
        }
        String link = tappedLink != null ? tappedLink.trim() : "";
        boolean webLink = link.regionMatches(true, 0, "https://", 0, 8) || link.regionMatches(true, 0, "http://", 0, 7);
        String linkHost = webLink ? UrlClassifier.extractHost(link) : "";
        return linkHost.isEmpty() || !ShieldsMatcher.isSameSite(linkHost, destHost);
    }

    public static boolean shouldBlockAutoRedirectOrJump(boolean blockAutoRedirectsSetting,
                                                        boolean isExternalScheme,
                                                        boolean hasGesture,
                                                        boolean isServerRedirect,
                                                        boolean tabCurrentlyLoading,
                                                        boolean hasRecentTouch,
                                                        boolean sameSite,
                                                        boolean adblockFlaggedPopup) {
        if (!blockAutoRedirectsSetting) {
            return false;
        }
        if (isExternalScheme) {
            return !hasGesture || !hasRecentTouch;
        }
        if (sameSite) {
            return false;
        }
        if (adblockFlaggedPopup && (!hasGesture || !hasRecentTouch)) {
            return true;
        }
        return !tabCurrentlyLoading && !isServerRedirect && !hasGesture && !hasRecentTouch;
    }

    /**
     * 1.2.1: a tapped link (or the redirects right after the tap) that leaves the site and that an installed app
     * owns opens in that app; returns true when the app was started and the navigation must be cancelled.
     */
    boolean maybeOpenInApp(BrowserTab tab, String target, boolean hasGesture, boolean isRedirect) {
        long now = android.os.SystemClock.uptimeMillis();
        String pageHost = tab.isNtp() ? "" : UrlClassifier.extractHost(tab.url);
        if (hasGesture && !isRedirect) {
            tab.appTapAt = now;
            tab.appTapHost = pageHost;
        }
        boolean inChain = !hasGesture && tab.appTapAt != 0L
                && now - tab.appTapAt <= VeloAppLinks.GESTURE_CHAIN_MS && (isRedirect || tab.loading);
        String origin = inChain && tab.appTapHost != null ? tab.appTapHost : pageHost;
        if (!VeloAppLinks.shouldTryApp(VeloConfig.isOpenAppLinksEnabled(ui), ui.isIncognitoMode(), true,
                target, origin, hasGesture && !isRedirect, inChain)) {
            return false;
        }
        if (!VeloAppLinks.launchIfAppHandles(ui, target)) {
            return false;
        }
        tab.appTapAt = 0L;
        return true;
    }

    void confirmExternalSchemeJump(final WebView view, final String uriStr) {
        if (ui.isFinishing()) {
            return;
        }
        new AlertDialog.Builder(ui, VeloTheme.dialogTheme(ui))
                .setTitle("Mở ứng dụng bên ngoài?")
                .setMessage("Trang web muốn chuyển sang một ứng dụng khác ngoài trình duyệt. Bạn có cho phép mở không?")
                .setPositiveButton("Mở ứng dụng", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        handleExternalScheme(view, uriStr);
                    }
                })
                .setNegativeButton("Ở lại trang", null)
                .show();
    }

    void handleExternalScheme(WebView view, String uriStr) {
        String fallbackUrl = UrlClassifier.extractIntentFallbackUrl(uriStr);
        try {
            Intent ext;
            if (uriStr.regionMatches(true, 0, "intent:", 0, 7)) {
                ext = Intent.parseUri(uriStr, Intent.URI_INTENT_SCHEME);
                ext.addCategory(Intent.CATEGORY_BROWSABLE);
                ext.setComponent(null);
                ext.setSelector(null);
                if (fallbackUrl == null) {
                    String extraFb = ext.getStringExtra("browser_fallback_url");
                    if (extraFb != null && (extraFb.startsWith("https://") || extraFb.startsWith("http://"))) {
                        fallbackUrl = extraFb;
                    }
                }
            } else {
                ext = new Intent(Intent.ACTION_VIEW, Uri.parse(uriStr));
            }
            ui.startActivity(ext);
        } catch (Exception e) {
            VeloLog.w(TAG, "External scheme unhandled, checking fallback: " + uriStr, e);
            if (!TextUtils.isEmpty(fallbackUrl) && view != null) {
                ui.openUrlInCurrentTab(fallbackUrl);
            }
        }
    }
}
