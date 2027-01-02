package com.velo.browser;

import android.app.AlertDialog;
import android.content.DialogInterface;
import android.view.View;
import android.webkit.ValueCallback;
import android.webkit.WebView;

/** Page translation: the bar, automatic translation and the language picker. */
final class BrowserTranslate {

    private final VeloBrowserActivity ui;

    BrowserTranslate(VeloBrowserActivity ui) {
        this.ui = ui;
    }

    // ---- Translation -------------------------------------------------------------------------

    void buildTranslateBar() {
        ui.translateBar = new TranslateBar(ui, new TranslateBar.Listener() {
            @Override
            public void onPickLanguage() {
                pickTranslateLanguage();
            }

            @Override
            public void onShowOriginal() {
                BrowserTab cur = ui.activeTab();
                if (cur != null) {
                    stopTranslation(cur);
                }
            }
        });
    }

    void styleTranslateBar() {
        if (ui.translateBar != null) {
            ui.translateBar.applyTheme(ui.isIncognitoMode());
        }
    }

    void updateTranslateBar() {
        if (ui.translateBar == null) {
            return;
        }
        BrowserTab cur = ui.activeTab();
        boolean show = cur != null && !cur.isNtp() && cur.translateTarget != null && ui.activeCustomVideoView == null;
        boolean wasShown = ui.translateBar.getVisibility() == View.VISIBLE;
        ui.translateBar.update(show ? cur.translateTarget : null, show ? cur.translateSource : null);
        if (show != wasShown) {
            // 1.3.0: the bar joins / leaves the column: the page box goes back to its normal size at once
            // (a stretched box keeps the old height and the page jumped under the bars)
            ui.showBars(false);
        }
    }

    private static final String AUTO_TRANSLATE_PROBE_JS = "(function(){try{"
            + "var lang=((document.documentElement&&document.documentElement.getAttribute('lang'))||'').trim().toLowerCase();"
            + "var root=document.querySelector('article')||document.querySelector('main')||document.body;"
            + "var txt=root?(root.innerText||root.textContent||''):'';"
            + "txt=txt.replace(/\\s+/g,' ').trim().substring(0,600);"
            + "return lang.replace(/[|]/g,'')+'|'+txt;}catch(e){return '';}})()";

    /**
     * True when active translation on {@code translatedDocUrl} should clear upon navigating to {@code nextUrl}.
     * Manual one-time translation applies only to the current document (same-document #hash jumps stay);
     * navigating to another page/site or Home resets it so translate mode never turns on unexpectedly.
     */
    static boolean shouldResetTranslationOnNavigation(String currentTarget, boolean autoMode,
                                                      String translatedDocUrl, String nextUrl) {
        if (currentTarget == null || currentTarget.isEmpty()) {
            return false;
        }
        if (nextUrl == null || nextUrl.isEmpty() || nextUrl.startsWith("velo://") || nextUrl.startsWith("about:")
                || nextUrl.startsWith("data:")) {
            return true;
        }
        String prevDoc = VeloXhrRelay.stripFragment(translatedDocUrl == null ? "" : translatedDocUrl);
        String nextDoc = VeloXhrRelay.stripFragment(nextUrl);
        return prevDoc.isEmpty() || !prevDoc.equals(nextDoc) || autoMode;
    }

    /**
     * Pure gate for explicit per-site "Luôn dịch": returns true only when the loaded document has enough real
     * readable text and its detected language genuinely differs from {@code targetLang}.
     */
    static boolean shouldAutoTranslateProbe(String probeRaw, String targetLang) {
        if (probeRaw == null || targetLang == null || targetLang.isEmpty()) {
            return false;
        }
        String unq = SiteCardMenu.unquote(probeRaw);
        int bar = unq.indexOf('|');
        if (bar < 0) {
            return false;
        }
        String htmlLang = unq.substring(0, bar).trim();
        String sample = unq.substring(bar + 1).trim();
        int letters = 0;
        for (int i = 0; i < sample.length(); i++) {
            if (Character.isLetter(sample.charAt(i))) {
                letters++;
            }
        }
        if (letters < 24) {
            return false;
        }
        String textDetected = VeloLang.detectLang(sample, "");
        if (VeloTranslator.sameLanguage(textDetected, targetLang)) {
            return false;
        }
        String detected = VeloLang.detectLang(sample, htmlLang);
        if (VeloTranslator.sameLanguage(detected, targetLang)) {
            return false;
        }
        if (!htmlLang.isEmpty() && VeloTranslator.sameLanguage(htmlLang, targetLang)) {
            return false;
        }
        if (htmlLang.isEmpty() && "en".equals(detected) && !VeloLang.hasConfidentEnglishWords(sample)) {
            return false;
        }
        return true;
    }

    void maybeAutoTranslate(final BrowserTab tab, final WebView view, final String url) {
        if (tab == null || view == null || url == null || tab.webView != view || tab.isNtp()
                || tab.translateTarget != null || tab.translator == null
                || VeloPageGuard.isCheckUrl(url)
                || !VeloSiteRules.isAutoTranslateSite(ui, url)
                || VeloSiteRules.siteKey(url).equals(tab.autoTranslateSuppressed)) {
            return;
        }
        final String expectedDoc = VeloXhrRelay.stripFragment(url);
        final String targetLang = VeloConfig.getTranslateTarget(ui);
        view.evaluateJavascript(AUTO_TRANSLATE_PROBE_JS, new ValueCallback<String>() {
            @Override
            public void onReceiveValue(String probeRaw) {
                if (ui.isFinishing() || tab.webView != view || tab.isNtp() || tab.translateTarget != null) {
                    return;
                }
                if (!expectedDoc.equals(VeloXhrRelay.stripFragment(tab.url == null ? "" : tab.url))) {
                    return;
                }
                if (shouldAutoTranslateProbe(probeRaw, targetLang)) {
                    startTranslation(tab, targetLang, true);
                }
            }
        });
    }

    void resetTabTranslation(BrowserTab tab, boolean restoreDom) {
        if (tab == null) {
            return;
        }
        boolean hadTarget = tab.translateTarget != null;
        tab.translateTarget = null;
        tab.translateSource = null;
        tab.translateDocUrl = null;
        tab.translateAuto = false;
        tab.translateDocUptime = 0L;
        if (tab.translator != null) {
            if (restoreDom && hadTarget) {
                tab.translator.restore();
            } else {
                tab.translator.cancel();
            }
        }
        if (hadTarget && tab == ui.activeTab()) {
            updateTranslateBar();
        }
    }

    private void startTranslation(BrowserTab tab, String lang) {
        startTranslation(tab, lang, tab != null && tab.translateAuto);
    }

    void startTranslation(BrowserTab tab, String lang, boolean auto) {
        if (tab == null || tab.isNtp() || tab.webView == null || tab.translator == null) {
            return;
        }
        tab.translateTarget = lang;
        tab.translateSource = null;
        tab.translateDocUrl = tab.url;
        tab.translateAuto = auto;
        tab.translateDocUptime = tab.docStartUptime;
        tab.translator.start(lang);
        updateTranslateBar();
    }

    void stopTranslation(BrowserTab tab) {
        if (tab == null) {
            return;
        }
        if (tab.translateTarget != null && VeloSiteRules.isAutoTranslateSite(ui, tab.url)) {
            tab.autoTranslateSuppressed = VeloSiteRules.siteKey(tab.url);
        }
        tab.translateTarget = null;
        tab.translateSource = null;
        tab.translateDocUrl = null;
        tab.translateAuto = false;
        tab.translateDocUptime = 0L;
        if (tab.translator != null) {
            tab.translator.restore();
        }
        updateTranslateBar();
    }

    private void pickTranslateLanguage() {
        final BrowserTab cur = ui.activeTab();
        String current = cur != null && cur.translateTarget != null ? cur.translateTarget : VeloConfig.getTranslateTarget(ui);
        int checked = 0;
        for (int i = 0; i < VeloTranslator.TARGET_CODES.length; i++) {
            if (VeloTranslator.TARGET_CODES[i].equals(current)) {
                checked = i;
            }
        }
        new AlertDialog.Builder(ui, VeloTheme.dialogTheme(ui))
                .setTitle("Dịch trang sang")
                .setSingleChoiceItems(VeloTranslator.TARGET_LABELS, checked, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        d.dismiss();
                        String code = VeloTranslator.TARGET_CODES[which];
                        VeloConfig.setTranslateTarget(ui, code);
                        if (cur != null) {
                            startTranslation(cur, code);
                        }
                    }
                })
                .setNegativeButton("Hủy", null)
                .show();
    }
}
