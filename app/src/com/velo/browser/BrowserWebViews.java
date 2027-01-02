package com.velo.browser;

import android.annotation.SuppressLint;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.os.Build;
import android.os.Message;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.DownloadListener;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Toast;

/** Creates a tab's WebView with its settings, WebViewClient and WebChromeClient. */
final class BrowserWebViews {

    private static final String TAG = "VeloBrowser";

    private final VeloBrowserActivity ui;

    BrowserWebViews(VeloBrowserActivity ui) {
        this.ui = ui;
    }

    @SuppressLint("SetJavaScriptEnabled")
    WebView ensureWebView(final BrowserTab tab) {
        if (tab.webView != null) {
            return tab.webView;
        }
        final boolean inc = ui.isIncognitoMode();
        final WebView wv = new WebView(ui) {
            @Override
            protected void onWindowVisibilityChanged(int visibility) {
                if (visibility != View.VISIBLE && VeloVideoBridge.shouldKeepWebViewAwake(getContext(), this)) {
                    super.onWindowVisibilityChanged(View.VISIBLE);
                    return;
                }
                super.onWindowVisibilityChanged(visibility);
            }

            @Override
            protected void onOverScrolled(int scrollX, int scrollY, boolean clampedX, boolean clampedY) {
                super.onOverScrolled(scrollX, scrollY, clampedX, clampedY);
                // Chromium reports here only scroll the page left unused (pull-to-refresh source).
                if (clampedY && scrollY <= 0 && ui.swipeRefreshLayout != null && tab == ui.activeTab()) {
                    ui.swipeRefreshLayout.onContentOverscrolledTop();
                }
            }
        };
        tab.webView = wv;
        tab.bare = true;
        wv.setBackgroundColor(VeloTheme.bg(ui, inc)); // 1.4.2: no white flash before the first page in dark mode
        if (!ui.activityStopped) {
            ui.tabSleep.resumeWebViewTimersIfFrozen();
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            wv.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, true); // see syncRendererPriority
        }

        WebSettings s = wv.getSettings();
        tab.defaultMobileUa = UrlClassifier.buildCleanMobileUserAgent(s.getUserAgentString());
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(!inc || Build.VERSION.SDK_INT >= Build.VERSION_CODES.P);
        s.setDatabaseEnabled(!inc);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        s.setSupportZoom(true);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        s.setSupportMultipleWindows(true);
        s.setJavaScriptCanOpenWindowsAutomatically(true);
        // Only a tab opened on a saved offline page (inside the app's offline folder) may read file:// URLs.
        s.setAllowFileAccess(VeloOfflinePages.isOfflineUrl(ui, tab.url));
        s.setAllowContentAccess(true);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        if (inc) {
            s.setCacheMode(WebSettings.LOAD_NO_CACHE);
            s.setSaveFormData(false);
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
                CookieManager.getInstance().setAcceptCookie(false);
            }
            CookieManager.getInstance().setAcceptThirdPartyCookies(wv, false);
        } else {
            s.setCacheMode(WebSettings.LOAD_DEFAULT);
            CookieManager.getInstance().setAcceptCookie(true);
            CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true);
        }
        ui.pageScripts.applyWebDarkSettings(wv, tab.url);
        wv.getSettings().setTextZoom(VeloSiteRules.textZoom(ui, tab.url));
        ui.pageScripts.applyDesktopUserAgent(tab);
        // 1.2.8: first of all, so every later Velo script can stay out of bot-check pages (see VeloPageGuard)
        VeloWebViewCompat.addDocumentStartScript(wv, VeloPageGuard.PRELUDE_JS, new String[]{"*"});
        VeloWebViewCompat.addDocumentStartScript(wv, VeloGoogleSyncManager.buildUaDataShim(tab.defaultMobileUa),
                new String[]{"https://accounts.google.com"});

        VeloVideoBridge.attachToWebView(wv, ui);
        // 1.2.9: before any page script: ad catchers over the player, window.open / form / link traps after
        // a touch on the player (ad code copies window.open on load, so a later script is too late)
        wv.addJavascriptInterface(new VeloPlayerGuard.JumpBridge(wv), VeloPlayerGuard.JS_NAME);
        VeloWebViewCompat.addDocumentStartScript(wv, VeloPageGuard.guard(VeloPlayerGuard.DOC_START_JS), new String[]{"*"});
        // Embedded players live in (often cross-origin) iframes that evaluateJavascript never reaches.
        VeloWebViewCompat.addDocumentStartScript(wv, VeloPageGuard.guard(VeloVideoBridge.buildFrameScript(ui)),
                new String[]{"*"});
        // Pages often revoke a blob: URL right after clicking its download link, before Velo reads it.
        VeloWebViewCompat.addDocumentStartScript(wv, VeloPageGuard.guard(BLOB_KEEP_JS), new String[]{"*"});
        // WebView replaces the page's X-Requested-With on XHRs with the package name; relay those requests.
        wv.addJavascriptInterface(VeloXhrRelay.bridge(), VeloXhrRelay.JS_NAME);
        tab.xhrShimAtStart = VeloWebViewCompat.addDocumentStartScript(wv, VeloPageGuard.guard(VeloXhrRelay.SHIM_JS),
                new String[]{"*"});
        tab.translator = VeloTranslator.attach(wv, new VeloTranslator.Listener() {
            @Override
            public void onSourceLanguage(WebView view, String lang) {
                tab.translateSource = lang;
                if (tab.translateTarget != null && VeloTranslator.sameLanguage(lang, tab.translateTarget)) {
                    if (tab.translateAuto) {
                        ui.translate.resetTabTranslation(tab, true);
                        return;
                    }
                    if (tab == ui.activeTab()) {
                        Toast.makeText(ui, "Trang này đã ở "
                                + VeloTranslator.labelFor(tab.translateTarget), Toast.LENGTH_SHORT).show();
                    }
                }
                if (tab == ui.activeTab()) {
                    ui.translate.updateTranslateBar();
                }
            }

            @Override
            public void onTranslateFailed(WebView view) {
                if (tab == ui.activeTab()) {
                    Toast.makeText(ui,
                            "Không dịch được trang. Kiểm tra kết nối mạng rồi thử lại.", Toast.LENGTH_SHORT).show();
                }
            }
        });
        wv.addJavascriptInterface(ui.pageDownloads().bridge(), PageDownloads.BRIDGE_NAME);
        wv.addJavascriptInterface(ui.new BarsScrollBridge(tab), "__veloBars");
        if (Build.VERSION.SDK_INT >= 23) {
            final boolean[] settleArmed = {false};
            final long[] lastScrollUptime = {0L};
            final Runnable settled = new Runnable() {
                @Override
                public void run() {
                    settleArmed[0] = false;
                    long rem = lastScrollUptime[0] + 1500L - android.os.SystemClock.uptimeMillis();
                    if (rem > 0) {
                        settleArmed[0] = true;
                        wv.postDelayed(this, Math.max(200L, rem));
                        return;
                    }
                    // 1.1.2 / 1.3.2: no screen copy while a video plays or loading, and throttled to 20 s
                    // (tab switcher, tab strip, tab switch and onPause capture fresh previews on demand).
                    if (tab.loading || VeloVideoBridge.isVideoPlaying(tab.webView)) {
                        return;
                    }
                    if (tab.thumbnail == null || System.currentTimeMillis() - tab.thumbTimeMs > 20_000L) {
                        tab.thumbScrollDirty = false;
                        ui.thumbs.scheduleThumbnailCapture(tab);
                    }
                }
            };
            wv.setOnScrollChangeListener(new View.OnScrollChangeListener() {
                @Override
                public void onScrollChange(View v, int x, int y, int ox, int oy) {
                    VeloVideoBridge.onWebViewScrolled(wv, x - ox, y - oy);
                    if (tab == ui.activeTab() && ui.scrollIsFromUser()) {
                        ui.onPageScrolledForBars(y, oy);
                    }
                    tab.thumbScrollDirty = true;
                    lastScrollUptime[0] = android.os.SystemClock.uptimeMillis();
                    if (!settleArmed[0] && (tab.thumbnail == null
                            || System.currentTimeMillis() - tab.thumbTimeMs > 20_000L)) {
                        settleArmed[0] = true;
                        v.postDelayed(settled, 1500L);
                    }
                }
            });
        }
        VeloPasswordBridge.attach(ui, wv, inc);

        wv.setFindListener(new WebView.FindListener() {
            @Override
            public void onFindResultReceived(int activeMatchOrdinal, int numberOfMatches, boolean isDoneCounting) {
                if (numberOfMatches == 0) {
                    ui.findCountTv.setText("0/0");
                } else {
                    ui.findCountTv.setText((activeMatchOrdinal + 1) + "/" + numberOfMatches);
                }
            }
        });

        wv.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                WebView.HitTestResult hit = wv.getHitTestResult();
                if (hit != null && hit.getType() != WebView.HitTestResult.UNKNOWN_TYPE
                        && hit.getType() != WebView.HitTestResult.EDIT_TEXT_TYPE) {
                    VeloSheets.resolveLinkHrefThenShowMenu(
                            ui, wv, hit, inc, ui);
                    return true;
                }
                return false;
            }
        });

        wv.setDownloadListener(new DownloadListener() {
            @Override
            public void onDownloadStart(String url, String userAgent, String contentDisposition,
                                        String mimeType, long contentLength) {
                ui.confirmDownload(wv, url, userAgent, contentDisposition, mimeType, contentLength, tab.url);
            }
        });

        wv.setWebViewClient(new BrowserPageClient(ui, tab, wv));

        wv.setWebChromeClient(new BrowserChromeClient(ui, tab, wv));

        return wv;
    }

    // ------------------------------------------------------------------ HTTP sign-in (1.2.4)

    /** Message of the HTTP sign-in dialog; warns when the password would travel unencrypted. */
    static String httpAuthMessage(String host, String realm, boolean cleartext) {
        StringBuilder b = new StringBuilder();
        b.append(host == null || host.isEmpty() ? "Trang này" : host).append(" yêu cầu tên đăng nhập và mật khẩu.");
        if (realm != null && !realm.trim().isEmpty()) {
            String r = realm.trim();
            b.append("\nTrang cho biết: ").append(r.length() > 80 ? r.substring(0, 80) + "…" : r);
        }
        if (cleartext) {
            b.append("\n\nKết nối không mã hóa (HTTP): mật khẩu có thể bị xem trộm trên đường truyền.");
        }
        return b.toString();
    }

    /** The account is handed to the WebView only; Velo does not store it. */
    void showHttpAuthDialog(final android.webkit.HttpAuthHandler handler, String host, String realm,
                                    boolean cleartext) {
        LinearLayout box = new LinearLayout(ui);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = ui.dp(20);
        box.setPadding(pad, ui.dp(8), pad, 0);
        final EditText user = VeloTheme.dialogField(ui);
        user.setHint("Tên đăng nhập");
        user.setSingleLine(true);
        user.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        final EditText pass = VeloTheme.dialogField(ui);
        pass.setHint("Mật khẩu");
        pass.setSingleLine(true);
        pass.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        box.addView(user, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        box.addView(pass, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        final boolean[] answered = {false};
        AlertDialog dlg = new AlertDialog.Builder(ui, VeloTheme.dialogTheme(ui))
                .setTitle("Đăng nhập")
                .setMessage(httpAuthMessage(host, realm, cleartext))
                .setView(box)
                .setPositiveButton("Đăng nhập", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        answered[0] = true;
                        handler.proceed(user.getText().toString(), pass.getText().toString());
                    }
                })
                .setNegativeButton("Hủy", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        answered[0] = true;
                        handler.cancel();
                    }
                })
                .create();
        dlg.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(DialogInterface d) {
                if (!answered[0]) {
                    answered[0] = true;
                    handler.cancel();
                }
            }
        });
        dlg.show();
    }

    /** origin|kinds the user allowed camera / microphone for; kept only while this screen lives. */
    final java.util.Set<String> grantedMediaSites = new java.util.HashSet<String>();

    static final String BLOB_KEEP_JS = "(function(){try{if(window.__veloBlobKeep)return;window.__veloBlobKeep=1;"
            + "var R=URL.revokeObjectURL;URL.revokeObjectURL=function(u){var a=this;"
            + "setTimeout(function(){try{R.call(a,u);}catch(e){}},120000);};"
            // Remember <a download="name"> for blob:/data: links (WebView passes no file name for them).
            + "var N=window.__veloDlNames={};function rec(a){try{if(a&&a.href&&a.hasAttribute&&a.hasAttribute('download')"
            + "&&/^(blob|data):/i.test(a.href)){var n=a.getAttribute('download');if(n)N[a.href]=n;}}catch(e){}}"
            + "var C=HTMLAnchorElement.prototype.click;HTMLAnchorElement.prototype.click=function(){rec(this);return C.apply(this,arguments);};"
            + VeloPageGuard.onCheckPage("function(){URL.revokeObjectURL=R;HTMLAnchorElement.prototype.click=C;}")
            + "document.addEventListener('click',function(e){var t=e.target;while(t&&t.tagName!=='A')t=t.parentElement;rec(t);},true);"
            + "}catch(e){}})();";

    static final long POPUP_PENDING_TIMEOUT_MS = 20_000L;
}
