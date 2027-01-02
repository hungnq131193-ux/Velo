package com.velo.browser;

import android.graphics.Bitmap;
import android.os.Bundle;
import android.webkit.WebView;
import java.util.UUID;

final class BrowserTab {
    final String id;
    volatile String url;
    volatile String title;
    boolean desktopMode;
    boolean loading;
    volatile String pendingHttpUpgradeHost;
    /** 1.4.2: host of the document being opened in this tab (not of what the page loads by itself). */
    volatile String mainHost;
    /** 1.4.2: the WebView has drawn nothing of its own yet: it shows Velo's background, not Android's white. */
    boolean bare;
    /** 1.2.1: requests / popups / jumps blocked for the page now shown in this tab (reset on each load). */
    final java.util.concurrent.atomic.AtomicInteger blockedThisPage = new java.util.concurrent.atomic.AtomicInteger();
    /** 1.2.1 app links: time and page host of the last tapped main-frame link (redirect chain). */
    long appTapAt;
    String appTapHost;
    WebView webView;
    String defaultMobileUa;
    boolean xhrShimAtStart;
    Bitmap thumbnail;
    /** Incremented when the (reused) thumbnail bitmap gets new pixels. */
    long thumbVersion;
    long thumbTimeMs;
    /** Last time the preview was written to disk (TabThumbStore), at most every 4 s per tab. */
    long thumbSavedMs;
    boolean thumbScrollDirty;
    /** (1.1.6) Reading progress of the page in ‰ (-1 = unknown), shown on the reading island. */
    int readPermille = -1;
    /** (1.1.7) The page {@link #readPermille} belongs to (tab.url may already point at the next page). */
    String readUrl;
    /** Page already continued at its saved place in this load ("Đọc tiếp" runs once). */
    String readResumedUrl;
    long lastUsedSeq;
    /** (1.1.6) Wall time this tab was last in front (0 = not yet), for smart tab sleep. */
    long lastUsedMs;
    String earlyCosmeticUrl;
    /** Target language while the page is shown translated (null = original). */
    String translateTarget;
    String translateSource;
    String translateDocUrl;
    boolean translateAuto;
    long translateDocUptime;
    VeloTranslator.Bridge translator;
    /** YouTube page theme reported by the page (true = dark). */
    boolean ytDark;
    /** Colour the page asks for (theme-color / header), 0 = none yet. Used by the bar tint. */
    int pageTint;
    boolean loadWatchdogArmed;
    /** Scroll position to restore once the page has loaded (undo of a closed tab). */
    int pendingScrollY;
    /** Back/forward history saved when the tab's WebView was released (hibernate, process death). */
    Bundle webState;
    /** The next load may come from the HTTP cache without revalidation (restore, not a fresh visit). */
    boolean cacheFirst;
    /** Site (registrable domain) whose "Tự dịch" the user overrode with "Xem bản gốc" in this tab. */
    String autoTranslateSuppressed;
    /** Site icon from the page (small, at most 64 px) and the host it belongs to. */
    Bitmap favicon;
    String faviconHost;
    /**
     * 1.2.4: this tab's WebView was handed to a page as its window.open() window and has not shown a
     * real address yet. It joins the tab list once the first address passed the pop-up checks.
     */
    boolean popupPending;
    /** 1.2.4: skip the "empty WebView → load tab.url" step once (the pop-up is already navigating). */
    boolean popupFresh;
    /** 1.2.4: opened by a page script: {@code window.close()} may close it and return to its opener. */
    boolean openedByScript;
    String popupOpenerId;
    String popupOpenerUrl;
    boolean popupGesture;
    boolean popupTouch;
    boolean popupBlockOn;
    /** 1.2.7: the link under the tap that opened this window (null: the tap was not on a link). */
    String popupTappedLink;
    /** 1.2.7: WebView hit-test type of that tap (EDIT_TEXT_TYPE: typing in a field). */
    int popupHitType;
    /** 1.2.7: that tap was made on the opener's current document (see isTapHijack). */
    boolean popupTapOnPage;
    /** 1.2.9: the opener's video / play was tapped just before this window opened. */
    boolean popupVideoTap;
    /** 1.2.9: that tap was the latest one (a link under it is an ad lying over the player). */
    boolean popupOnPlayer;
    /** 1.2.7: uptime when the current document started loading (taps before it were on another page). */
    long docStartUptime;
    /** 1.3.1: target page before entering accounts.google.com, reopened if sign-in hands over. */
    String preSignInUrl;

    BrowserTab(String id, String url, String title, boolean desktopMode) {
        this.id = id != null && !id.isEmpty() ? id : UUID.randomUUID().toString();
        this.url = url != null && !url.isEmpty() ? url : UrlClassifier.NTP_URL;
        this.title = title != null ? title : "";
        this.desktopMode = desktopMode;
        this.lastUsedMs = System.currentTimeMillis();
    }

    boolean isNtp() {
        return url == null || url.isEmpty() || url.startsWith("velo://newtab");
    }
}
