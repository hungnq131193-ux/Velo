package com.velo.browser;

import android.os.Build;
import android.text.TextUtils;
import android.webkit.ValueCallback;
import android.webkit.WebView;

/** Scripts and styles put into pages: shields, media, dark pages, desktop layout. */
final class BrowserPageScripts {

    private static final String TAG = "VeloBrowser";

    private final VeloBrowserActivity ui;

    BrowserPageScripts(VeloBrowserActivity ui) {
        this.ui = ui;
    }

    // ------------------------------------------------------------------ desktop site (VeloDesktopMode)

    void applyDesktopUserAgent(BrowserTab tab) {
        if (tab.webView != null) {
            VeloDesktopMode.applyUserAgent(tab.webView, tab.defaultMobileUa, tab.desktopMode,
                    ui.getResources().getDisplayMetrics().widthPixels);
        }
    }

    void fitDesktopPageToWidth(final WebView view, final BrowserTab tab) {
        if (view == null || tab == null || !tab.desktopMode) {
            return;
        }
        VeloDesktopMode.fitPageToWidth(view, new VeloDesktopMode.Still() {
            @Override
            public boolean valid() {
                return tab.webView == view && tab.desktopMode;
            }
        });
    }

    void applyDesktopViewport(WebView view, BrowserTab tab) {
        if (view != null && tab != null && tab.desktopMode) {
            VeloDesktopMode.applyViewport(view);
        }
    }

    void injectShieldsAndMediaScripts(final WebView view, final String url) {
        if (VeloPageGuard.isCheckUrl(url)) {
            return;
        }
        // 1.2.8: a bot-check page (Cloudflare "Just a moment…") fails when built-ins are patched: ask first
        view.evaluateJavascript(VeloPageGuard.OFF_EXPR, new ValueCallback<String>() {
            @Override
            public void onReceiveValue(String off) {
                if (!"true".equals(off) && ui.tabForWebView(view) != null && !ui.isFinishing()) {
                    injectPageScriptsNow(view, url);
                }
            }
        });
    }

    private void injectPageScriptsNow(WebView view, String url) {
        BrowserTab owner = ui.tabForWebView(view);
        if (owner == null || !owner.xhrShimAtStart) {
            view.evaluateJavascript(VeloXhrRelay.SHIM_JS, null);
        }
        if (VeloInsecureField.applies(url)) {
            view.evaluateJavascript(VeloInsecureField.JS, null);
        }
        injectPageExtras(view, url);
        injectHeavyScriptsOnce(view, url);
        String fxJs = VeloMediaFx.pageScript(ui);
        if (!fxJs.isEmpty()) {
            view.evaluateJavascript(fxJs, null);
        }
        if (VeloYoutubeHd.isYoutubePage(url)) {
            String hdJs = VeloYoutubeHd.pageScript(ui);
            if (!hdJs.isEmpty()) {
                view.evaluateJavascript(hdJs, null);
            }
        }
        // 1.1.6: always on: it also measures reading progress ("Đọc tiếp", island rim); the bars only
        // react to it when "Tự ẩn thanh" is on (see BarsScrollBridge.s)
        view.evaluateJavascript(VeloBrowserActivity.BARS_SCROLL_JS, null);
    }

    /** Web dark mode, YouTube app-mode polish and translation continuation for a (new) document. */
    private void injectPageExtras(final WebView view, String url) {
        if (view == null || url == null) {
            return;
        }
        if ("accounts.google.com".equals(UrlClassifier.extractHost(url))) {
            view.evaluateJavascript(VeloGoogleSyncManager.buildUaDataShim(
                    view.getSettings().getUserAgentString()), null);
        }
        applyWebDarkCss(view, url);
        final BrowserTab tab = ui.tabForWebView(view);
        if (tab == null) {
            return;
        }
        if (BrowserBars.isYoutubeAppHost(url)) {
            view.evaluateJavascript(VeloBrowserActivity.YOUTUBE_APP_JS, new ValueCallback<String>() {
                @Override
                public void onReceiveValue(String value) {
                    boolean dark = value != null && value.contains("d");
                    if (dark != tab.ytDark) {
                        tab.ytDark = dark;
                        if (tab == ui.activeTab() && ui.ytModeApplied) {
                            ui.barColors.updateSystemBars();
                        }
                    }
                }
            });
        }
        if (tab.translateTarget != null && tab.translator != null
                && !BrowserTranslate.shouldResetTranslationOnNavigation(tab.translateTarget, tab.translateAuto, tab.translateDocUrl, url)) {
            view.evaluateJavascript("!!window.__veloTr", new ValueCallback<String>() {
                @Override
                public void onReceiveValue(String has) {
                    if (!"true".equals(has) && tab.translateTarget != null && tab.translator != null) {
                        tab.translator.start(tab.translateTarget);
                    }
                }
            });
        }
    }

    /**
     * Page colours: by default pages keep their own design and only follow the light/dark preference
     * through prefers-color-scheme (exactly like a normal mobile browser). Auto-darkening is an opt-in
     * ("Làm tối trang web") because it made text unreadable on some sites.
     */
    /** (1.1.6) "Tối trang" for this page: the site's own choice, else "Làm tối trang web". */
    boolean webDarkFor(String url) {
        return VeloSiteRules.effectiveDark(VeloSiteRules.darkOverride(ui, url), VeloConfig.isWebDarkForced(ui));
    }

    void applyWebDarkSettings(WebView wv, String url) {
        if (wv == null) {
            return;
        }
        boolean appDark = VeloTheme.isThemeDark(ui, ui.isIncognitoMode());
        boolean allowDark = appDark && webDarkFor(url)
                && !"accounts.google.com".equals(UrlClassifier.extractHost(url));
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            VeloWebViewCompat.setAlgorithmicDarkeningAllowed(wv, allowDark);
        } else {
            try {
                wv.getSettings().setAlgorithmicDarkeningAllowed(allowDark);
            } catch (RuntimeException e) {
                VeloLog.w(TAG, "Algorithmic darkening unavailable", e);
            }
        }
    }

    /**
     * The engine darkens pages itself while the app is dark (Android 13+; 1.3.6: Android 10-12 too with a
     * current WebView). Only the rest gets the CSS filter: it is redrawn on every frame of a scroll.
     */
    private boolean needsCssDarkFallback(String url) {
        if (!webDarkFor(url)) {
            return false;
        }
        boolean appDark = VeloTheme.isThemeDark(ui, ui.isIncognitoMode());
        return !appDark || !VeloWebViewCompat.canDarken();
    }

    static String buildWebDarkCssJs(boolean on) {
        if (!on) {
            return "(function(){var e=document.getElementById('__velo_dark');if(e)e.remove();})()";
        }
        return "(function(){try{if(document.getElementById('__velo_dark'))return;"
                + "function lum(c){var m=c&&c.match(/rgba?\\((\\d+),\\s*(\\d+),\\s*(\\d+)(?:,\\s*([\\d.]+))?/);"
                + "if(!m||(m[4]!==undefined&&parseFloat(m[4])<0.1))return -1;return (0.2126*m[1]+0.7152*m[2]+0.0722*m[3])/255;}"
                + "var b=document.body,l=lum(getComputedStyle(document.documentElement).backgroundColor);"
                + "if(l<0&&b)l=lum(getComputedStyle(b).backgroundColor);if(l>=0&&l<0.4)return;"
                + "var s=document.createElement('style');s.id='__velo_dark';"
                + "s.textContent='html{filter:invert(0.92) hue-rotate(180deg)!important;background:#fff!important}"
                + "img,video,picture,canvas,iframe,embed,object,[style*=\"background-image\"]"
                + "{filter:invert(1) hue-rotate(180deg)!important}';"
                + "(document.head||document.documentElement).appendChild(s);}catch(e){}})()";
    }

    void applyWebDarkCss(WebView view, String url) {
        if (view == null || url == null || !(url.startsWith("http://") || url.startsWith("https://"))) {
            return;
        }
        if (BrowserBars.isYoutubeAppHost(url)) {
            // YouTube has its own dark theme; inverting it would break the player.
            view.evaluateJavascript(buildWebDarkCssJs(false), null);
            return;
        }
        view.evaluateJavascript(buildWebDarkCssJs(needsCssDarkFallback(url)), null);
    }

    /**
     * The ad-hiding CSS (~300 KB) and the media script (~40 KB) are needed once per document, but this runs
     * 3-4 times per page load (and on every in-page navigation). A tiny probe asks the page what it already
     * has, so the big payloads cross the bridge only when missing.
     */
    private void injectHeavyScriptsOnce(final WebView view, final String url) {
        view.evaluateJavascript(PageInject.PROBE_JS, new ValueCallback<String>() {
            @Override
            public void onReceiveValue(String has) {
                if (ui.tabForWebView(view) == null || ui.isFinishing()) {
                    return;
                }
                if (!PageInject.has(has, PageInject.COSMETIC)) {
                    injectCosmeticCss(view, url);
                }
                if (!PageInject.has(has, PageInject.MEDIA)) {
                    String mediaJs = VeloVideoBridge.buildInjectedScriptForWebView(ui, view);
                    if (!TextUtils.isEmpty(mediaJs)) {
                        view.evaluateJavascript(mediaJs, null);
                    }
                }
            }
        });
    }

    void injectCosmeticCss(WebView view, String url) {
        String b64 = ShieldsEngine.getCosmeticCssBase64(url);
        if (!TextUtils.isEmpty(b64)) {
            String cssInjector = "(function(){"
                    + "var h=(location.hostname||'');"
                    + "if(window.__veloCosmHost===h&&(window.__veloCosmSheetOk||document.getElementById('__velo_cosmetic')))return;"
                    + "var css=atob('" + b64 + "');var ok=false;"
                    + "try{if(window.CSSStyleSheet&&document.adoptedStyleSheets!==undefined){"
                    + "var sh=new CSSStyleSheet();sh.replaceSync(css);"
                    + "document.adoptedStyleSheets=document.adoptedStyleSheets.concat([sh]);ok=true;window.__veloCosmSheetOk=true;window.__veloCosmHost=h;}}catch(e){}"
                    + "if(!ok){var root=document.head||document.documentElement;if(!root)return;"
                    + "var ex=document.getElementById('__velo_cosmetic');if(!ex){ex=document.createElement('style');ex.id='__velo_cosmetic';root.appendChild(ex);}"
                    + "ex.textContent=css;window.__veloCosmHost=h;}})();";
            view.evaluateJavascript(cssInjector, null);
        }
    }
}
