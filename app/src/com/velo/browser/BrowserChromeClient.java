package com.velo.browser;

import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.os.Message;
import android.text.TextUtils;
import android.view.View;
import android.webkit.GeolocationPermissions;
import android.webkit.PermissionRequest;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebView;
import android.widget.Toast;
import java.io.File;
import java.util.ArrayList;
import java.util.List;

/** What a page asks of the browser: title, progress, popups, fullscreen video, file picker, permissions. */
final class BrowserChromeClient extends WebChromeClient {

    private static final String TAG = "VeloBrowser";

    private final VeloBrowserActivity ui;
    private final BrowserTab tab;
    private final WebView wv;

    BrowserChromeClient(VeloBrowserActivity ui, BrowserTab tab, WebView wv) {
        this.ui = ui;
        this.tab = tab;
        this.wv = wv;
    }

    /** 1.1.4: the page's icon becomes the capsule's site badge (kept small: at most 64 px). */
    @Override
    public void onReceivedIcon(WebView view, Bitmap icon) {
        if (icon == null || icon.isRecycled() || icon.getWidth() < 8 || icon.getHeight() < 8) {
            return;
        }
        String host = UrlClassifier.extractHost(view.getUrl() != null ? view.getUrl() : tab.url);
        if (host.isEmpty()) {
            return;
        }
        Bitmap small = icon;
        try {
            int side = Math.max(icon.getWidth(), icon.getHeight());
            if (side > 64) {
                float k = 64f / side;
                small = Bitmap.createScaledBitmap(icon, Math.max(1, Math.round(icon.getWidth() * k)),
                        Math.max(1, Math.round(icon.getHeight() * k)), true);
            } else {
                small = icon.copy(icon.getConfig() != null ? icon.getConfig() : Bitmap.Config.ARGB_8888, false);
            }
        } catch (RuntimeException | OutOfMemoryError e) {
            return;
        }
        if (small == null) {
            return;
        }
        tab.favicon = small;
        tab.faviconHost = host;
        if (!ui.isIncognitoMode()) {
            TabThumbStore.saveFavicon(ui, tab.id, host, small);
        }
        if (tab == ui.activeTab()) {
            ui.bars.refreshToolbarForActiveTab();
        }
    }

    /**
     * 1.1.2: Android WebView paints its own grey "play" poster (a large, blurry triangle) on every
     * video that has no poster / first frame yet; desktop and mobile browsers paint nothing. A
     * transparent poster lets the page's own player background show instead.
     */
    @Override
    public Bitmap getDefaultVideoPoster() {
        return VeloVideoBridge.transparentVideoPoster();
    }

    @Override
    public void onProgressChanged(WebView view, int newProgress) {
        // Hide ads as soon as the document exists instead of after the first paint.
        String pu = view.getUrl();
        if (newProgress >= 20 && pu != null && (pu.startsWith("http://") || pu.startsWith("https://"))
                && !pu.equals(tab.earlyCosmeticUrl) && !VeloPageGuard.isCheckUrl(pu)
                && ShieldsEngine.areRulesLoaded()) {
            tab.earlyCosmeticUrl = pu;
            ui.pageScripts.injectCosmeticCss(view, pu);
        }
        if (tab == ui.activeTab() && !tab.isNtp()) {
            if (ui.pillRing != null) {
                // 1.1.7 ink progress: the more ads blocked on this site, the more violet the ink
                ui.pillRing.setHeat(ui.playFxOn ? PlayFxSpec.shieldHeat(ShieldsEngine.getSiteBlockedCount(tab.url)) : 0f);
            }
            if (newProgress >= 100) {
                ui.barColors.armLoadWatchdog(tab, view);
                VeloMotion.progressTo(ui.loadProgressBar, 100);
                if (ui.swipeRefreshLayout != null && ui.swipeRefreshLayout.isRefreshing()) {
                    ui.swipeRefreshLayout.setRefreshing(false);
                }
            } else {
                int clamped = Math.max(10, newProgress);
                int curShown = ui.loadProgressBar.getProgress() / 100;
                if (ui.loadProgressBar.getVisibility() != View.VISIBLE || Math.abs(clamped - curShown) >= 3) {
                    VeloMotion.progressTo(ui.loadProgressBar, clamped);
                }
            }
        }
    }

    @Override
    public void onReceivedTitle(WebView view, String title) {
        if (!TextUtils.isEmpty(title) && !"about:blank".equals(title) && !title.equals(tab.title)) {
            tab.title = title;
            ui.persistNormalTabs();
        }
    }

    @Override
    public boolean onCreateWindow(WebView view, boolean isDialog, final boolean isUserGesture, Message resultMsg) {
        if (resultMsg == null || !(resultMsg.obj instanceof WebView.WebViewTransport)
                || (ui.zapper != null && ui.zapper.webView() == view)) {
            return false;
        }
        final boolean hasRecentTouch = VeloVideoBridge.hasRecentRealTouch(view, 2200L);
        final boolean blockPopupsOn = VeloConfig.isBlockPopupsEnabled(ui);
        if (VeloVideoBridge.recentVideoTap(view, VeloBrowserActivity.VIDEO_TAP_GUARD_MS)) {
            VeloJumpLog.add("popup", "mở cửa sổ g=" + isUserGesture + " player="
                    + VeloVideoBridge.lastTapWasOnPlayer(view), BrowserJumpGuard.tappedLinkUrl(view));
        }
        if (blockPopupsOn && VeloVideoBridge.recentVideoTap(view, VeloBrowserActivity.VIDEO_TAP_GUARD_MS)
                && VeloVideoBridge.lastTapWasOnPlayer(view)) {
            // 1.2.9: the tap was on the video: no window of any site (same-site "tab-under" copies too)
            VeloJumpLog.add("popup", "chặn", "");
            ShieldsEngine.recordExternalBlock(tab.url);
            tab.blockedThisPage.incrementAndGet();
            return false;
        }
        WebView.HitTestResult hit = view.getHitTestResult();
        int hitType = hit != null ? hit.getType() : WebView.HitTestResult.UNKNOWN_TYPE;
        String extra = (hitType == WebView.HitTestResult.SRC_ANCHOR_TYPE
                || hitType == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE) ? hit.getExtra() : null;
        // 1.2.7: with "Chặn cửa sổ bật lên" on, a tap on a link no longer opens that link here: an ad
        // script may have caught the tap and opened its own window. The window below shows its real
        // address first, and resolvePendingPopup checks it against the tapped link.
        if (!TextUtils.isEmpty(extra) && !blockPopupsOn) {
            String pageHost = UrlClassifier.extractHost(tab.url);
            String destHost = UrlClassifier.extractHost(extra);
            boolean sameSite = !pageHost.isEmpty() && !destHost.isEmpty()
                    && ShieldsMatcher.isSameSite(pageHost, destHost);
            boolean adPopup = !sameSite && ShieldsEngine.shouldBlockPopup(extra, tab.url);
            if (!BrowserJumpGuard.shouldAllowPopupWindow(blockPopupsOn, isUserGesture, hasRecentTouch, sameSite, adPopup, extra)) {
                ShieldsEngine.recordExternalBlock(tab.url);
                tab.blockedThisPage.incrementAndGet();
                return false;
            }
            if (!((isUserGesture || hasRecentTouch) && ui.jumps.maybeOpenInApp(tab, extra, true, false))) {
                ui.createNewTab(extra, true);
            }
            return false;
        }
        if (blockPopupsOn && !isUserGesture && !hasRecentTouch) {
            ShieldsEngine.recordExternalBlock(tab.url);
            tab.blockedThisPage.incrementAndGet();
            return false;
        }
        // 1.2.4: the new window is a real tab WebView, so the page keeps window.opener / postMessage
        // ("Đăng nhập bằng Google / Facebook", payment pop-ups). It joins the tab list only when
        // its first address passed the pop-up checks (see resolvePendingPopup).
        final BrowserTab pop = new BrowserTab(null, "about:blank", "", tab.desktopMode);
        pop.popupPending = true;
        pop.openedByScript = true;
        pop.popupOpenerId = tab.id;
        pop.popupOpenerUrl = tab.url;
        pop.preSignInUrl = tab.url;
        pop.popupGesture = isUserGesture;
        pop.popupTouch = hasRecentTouch;
        pop.popupBlockOn = blockPopupsOn;
        pop.popupTappedLink = BrowserJumpGuard.tappedLinkUrl(view);
        pop.popupVideoTap = VeloVideoBridge.recentVideoTap(view, VeloBrowserActivity.VIDEO_TAP_GUARD_MS);
        pop.popupOnPlayer = VeloVideoBridge.lastTapWasOnPlayer(view);
        pop.popupHitType = hitType;
        pop.popupTapOnPage = BrowserJumpGuard.tapOnCurrentPage(tab, view);
        final WebView popWv;
        try {
            popWv = ui.webViews.ensureWebView(pop);
        } catch (RuntimeException e) {
            VeloLog.w(TAG, "popup window unavailable", e);
            return false;
        }
        popWv.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (pop.popupPending) {
                    ui.jumps.dropPendingPopup(pop); // never navigated: do not keep a hidden page alive
                }
            }
        }, BrowserWebViews.POPUP_PENDING_TIMEOUT_MS);
        WebView.WebViewTransport transport = (WebView.WebViewTransport) resultMsg.obj;
        transport.setWebView(popWv);
        resultMsg.sendToTarget();
        VeloWebViewCompat.addDocumentStartScript(popWv,
                VeloGoogleSyncManager.buildUaDataShim(pop.defaultMobileUa),
                new String[]{"https://accounts.google.com"});
        return true;
    }

    /** 1.2.4: window.close() of a window the page opened itself (sign-in / payment pop-up). */
    @Override
    public void onCloseWindow(WebView window) {
        if (tab.popupPending) {
            ui.jumps.dropPendingPopup(tab);
            return;
        }
        if (!tab.openedByScript || tab.webView != window) {
            return;
        }
        int idx = ui.tabs.indexOf(tab);
        if (idx < 0 || ui.tabs.size() <= 1) {
            return;
        }
        boolean wasActive = tab == ui.activeTab();
        String openerId = tab.popupOpenerId;
        ui.closeTabAt(idx);
        if (wasActive && openerId != null) {
            for (int i = 0; i < ui.tabs.size(); i++) {
                if (openerId.equals(ui.tabs.get(i).id)) {
                    if (i != ui.activeTabIndex) {
                        ui.switchToTab(i);
                    }
                    break;
                }
            }
        }
    }

    @Override
    public void onShowCustomView(View view, CustomViewCallback callback) {
        if (ui.activeCustomVideoView != null) {
            if (callback != null) callback.onCustomViewHidden();
            return;
        }
        ui.tabGestures.endBarGestures();
        ui.island.dropReadingIslandNow();
        ui.activeCustomVideoView = view;
        ui.activeCustomVideoCallback = callback;
        // also picks portrait / landscape from the video's shape
        ui.fullscreenVideoContainer.showVideo(view);
        ui.mainBarsColumn.setVisibility(View.GONE);
        ui.applyFullscreenVideoSystemBars();
        VeloVideoBridge.syncBrowserPipState(ui, tab.webView, ui.activeCustomVideoView);
        ui.syncKeepScreenOn();
    }

    @Override
    public void onHideCustomView() {
        if (ui.activeCustomVideoView == null) {
            return;
        }
        boolean fsWasPlaying = ui.fullscreenVideoContainer.wasPlayingForPip();
        ui.fullscreenVideoContainer.clearVideo();
        ui.fullscreenVideoContainer.setVisibility(View.GONE);
        ui.activeCustomVideoView = null;
        ui.syncKeepScreenOn();
        if (ui.activeCustomVideoCallback != null) {
            ui.activeCustomVideoCallback.onCustomViewHidden();
            ui.activeCustomVideoCallback = null;
        }
        if (ui.pipSessionFromFullscreen || ui.pip.isInPipCompat() || !ui.activityResumed) {
            // Android 12-16 Gesture-Swipe-Home exits CustomView while entering PiP (often before onPictureInPictureModeChanged)
            ui.pipSessionFromFullscreen = true;
            ui.pipIsolationMode = true;
            ui.pipCropMode = false;
            // Keep the orientation lock while PiP is still opening: releasing it here rotated the
            // activity to portrait mid-transition (PiP showed the whole page, the page lost its
            // scroll). Once the window is in PiP it is released (see onPictureInPictureModeChanged).
            if (ui.pip.isInPipCompat()) {
                ui.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
            } else {
                ui.releaseOrientationInPip = true;
            }
            ui.mainBarsColumn.setVisibility(View.VISIBLE);
            ui.topToolbar.setVisibility(View.GONE);
            ui.toolbarBottomDivider.setVisibility(View.GONE);
            if (ui.bottomNavToolbar != null) ui.bottomNavToolbar.setVisibility(View.GONE);
            if (ui.bottomToolbarTopDivider != null) ui.bottomToolbarTopDivider.setVisibility(View.GONE);
            ui.loadProgressBar.setVisibility(View.GONE);
            ui.findBar.setVisibility(View.GONE);
            ui.rootStack.setBackgroundColor(Color.BLACK);
            ui.viewportContainer.setBackgroundColor(Color.BLACK);
            ui.viewportContainer.setPadding(0, 0, 0, 0);
            if (tab.webView != null) {
                ui.pipGuardsMayBeArmed = true;
                tab.webView.onResume();
                tab.webView.evaluateJavascript(
                        "if(window.__veloSetFsPipClean)window.__veloSetFsPipClean(true,true);", null);
                if (fsWasPlaying) {
                    VeloVideoBridge.armPipTransition(tab.webView, true);
                    VeloVideoBridge.ensurePipPlaybackResumed(tab.webView);
                    // 1.2.0: the site left fullscreen (and often paused) while PiP opened; the
                    // page script cannot reach a video in a site's iframe, Velo's frame relay can.
                    FullscreenVideoLayer.keepPlayingAfterExit(tab.webView);
                }
            }
        } else {
            VeloVideoBridge.syncBrowserPipState(ui, tab.webView, null);
            ui.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
            ui.pipSessionFromFullscreen = false;
            ui.restoreBrowserBars();
        }
    }

    @Override
    public boolean onShowFileChooser(WebView webView, ValueCallback<Uri[]> filePathCallback,
                                     FileChooserParams fileChooserParams) {
        if (ui.pendingFileCallback != null) {
            ui.pendingFileCallback.onReceiveValue(null);
        }
        ui.pendingFileCallback = filePathCallback;
        try {
            Intent chooser = fileChooserParams != null
                    ? fileChooserParams.createIntent()
                    : new Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
            // 1.1.6: createIntent() drops <input multiple>; ask the picker for several files.
            if (fileChooserParams != null
                    && fileChooserParams.getMode() == FileChooserParams.MODE_OPEN_MULTIPLE) {
                chooser.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            }
            ui.startActivityForResult(chooser, VeloBrowserActivity.REQ_FILE_CHOOSER);
            return true;
        } catch (ActivityNotFoundException e) {
            VeloLog.w(TAG, "File chooser unavailable", e);
            ui.pendingFileCallback = null;
            return false;
        }
    }

    /** 1.2.4: asks the user for this site, then Android for the location permission when missing. */
    @Override
    public void onGeolocationPermissionsShowPrompt(final String origin,
                                                   final GeolocationPermissions.Callback callback) {
        if (callback == null) {
            return;
        }
        if (ui.isFinishing() || tab != ui.activeTab()) {
            callback.invoke(origin, false, false);
            return;
        }
        new AlertDialog.Builder(ui, VeloTheme.dialogTheme(ui))
                .setTitle("Quyền truy cập vị trí")
                .setMessage("Cho phép " + UrlClassifier.formatDisplayHost(origin) + " truy cập vị trí của bạn?")
                .setPositiveButton("Cho phép", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        ui.sitePerms.withAndroidPermissions(new String[]{"android.permission.ACCESS_FINE_LOCATION",
                                "android.permission.ACCESS_COARSE_LOCATION"}, true, new Runnable() {
                            @Override
                            public void run() {
                                callback.invoke(origin, true, false);
                            }
                        }, new Runnable() {
                            @Override
                            public void run() {
                                callback.invoke(origin, false, false);
                                Toast.makeText(ui,
                                        "Velo chưa được cấp quyền Vị trí", Toast.LENGTH_SHORT).show();
                            }
                        });
                    }
                })
                .setNegativeButton("Từ chối", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        callback.invoke(origin, false, false);
                    }
                })
                .setOnCancelListener(new DialogInterface.OnCancelListener() {
                    @Override
                    public void onCancel(DialogInterface d) {
                        callback.invoke(origin, false, false);
                    }
                })
                .show();
    }

    /**
     * 1.2.4: camera and microphone for a site (video calls, QR / eKYC pages). The user is asked per
     * site (remembered until Velo is closed), then Android is asked for the permission when
     * missing. Protected-media ids (DRM) are granted as before; anything else is refused.
     */
    @Override
    public void onPermissionRequest(final PermissionRequest request) {
        if (request == null) {
            return;
        }
        String[] res = request.getResources();
        if (res == null || res.length == 0) {
            request.deny();
            return;
        }
        final List<String> drmOnly = new ArrayList<String>(1);
        final List<String> media = new ArrayList<String>(2);
        final List<String> androidPerms = new ArrayList<String>(2);
        boolean mic = false;
        boolean cam = false;
        for (String r : res) {
            if (PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID.equals(r)) {
                drmOnly.add(r);
            } else if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(r) && !mic) {
                mic = true;
                media.add(r);
                androidPerms.add("android.permission.RECORD_AUDIO");
            } else if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(r) && !cam) {
                cam = true;
                media.add(r);
                androidPerms.add("android.permission.CAMERA");
            }
        }
        final Runnable refuse = new Runnable() {
            @Override
            public void run() {
                try {
                    if (!drmOnly.isEmpty()) {
                        request.grant(drmOnly.toArray(new String[0]));
                    } else {
                        request.deny();
                    }
                } catch (RuntimeException e) {
                    VeloLog.w(TAG, "permission answer", e); // the page withdrew the request
                }
            }
        };
        if (media.isEmpty() || ui.isFinishing() || tab != ui.activeTab()) {
            refuse.run();
            return;
        }
        final String originKey = BrowserSitePermissions.sitePermissionKey(request.getOrigin() != null
                ? request.getOrigin().toString() : "", mic, cam);
        final Runnable allow = new Runnable() {
            @Override
            public void run() {
                ui.sitePerms.withAndroidPermissions(androidPerms.toArray(new String[0]), false, new Runnable() {
                    @Override
                    public void run() {
                        ui.webViews.grantedMediaSites.add(originKey);
                        List<String> granted = new ArrayList<String>(drmOnly);
                        granted.addAll(media);
                        try {
                            request.grant(granted.toArray(new String[0]));
                        } catch (RuntimeException e) {
                            VeloLog.w(TAG, "permission grant", e);
                        }
                    }
                }, new Runnable() {
                    @Override
                    public void run() {
                        refuse.run();
                        Toast.makeText(ui,
                                "Velo chưa được cấp quyền Camera / Micro", Toast.LENGTH_SHORT).show();
                    }
                });
            }
        };
        if (ui.webViews.grantedMediaSites.contains(originKey)) {
            allow.run();
            return;
        }
        String host = request.getOrigin() != null ? UrlClassifier.formatDisplayHost(request.getOrigin().toString()) : "";
        String what = BrowserSitePermissions.sitePermissionLabel(mic, cam);
        new AlertDialog.Builder(ui, VeloTheme.dialogTheme(ui))
                .setTitle("Quyền sử dụng " + what)
                .setMessage("Cho phép " + host + " sử dụng " + what + "?")
                .setPositiveButton("Cho phép", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        allow.run();
                    }
                })
                .setNegativeButton("Từ chối", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        refuse.run();
                    }
                })
                .setOnCancelListener(new DialogInterface.OnCancelListener() {
                    @Override
                    public void onCancel(DialogInterface d) {
                        refuse.run();
                    }
                })
                .show();
    }
}
