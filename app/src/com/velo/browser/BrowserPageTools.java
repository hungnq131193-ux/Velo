package com.velo.browser;

import android.text.TextUtils;
import android.webkit.ValueCallback;
import android.webkit.WebView;
import android.widget.Toast;

/** Page tools: Gemini, read aloud, reader mode and the element zapper. */
final class BrowserPageTools {

    private final VeloBrowserActivity ui;

    BrowserPageTools(VeloBrowserActivity ui) {
        this.ui = ui;
    }

    // ------------------------------------------------------------------ 1.1.8 Gemini

    /** Reads the page (article text, or the visible text when there is no article) and opens Gemini. */
    void openGemini() {
        final BrowserTab cur = ui.activeTab();
        if (cur == null || cur.isNtp() || cur.webView == null) {
            Toast.makeText(ui, "Mở một trang web trước", Toast.LENGTH_SHORT).show();
            return;
        }
        if (ui.isIncognitoMode()) {
            Toast.makeText(ui, "Gemini không dùng trong tab ẩn danh", Toast.LENGTH_SHORT).show();
            return;
        }
        final String url = cur.url;
        if (VeloGemini.isSensitive(url)) {
            Toast.makeText(ui, "Velo không gửi trang ngân hàng, thanh toán hay đăng nhập tới Gemini",
                    Toast.LENGTH_LONG).show();
            return;
        }
        final String vid = VeloYoutubeExtractor.extractVideoId(url);
        final String ytUrl = vid != null ? "https://www.youtube.com/watch?v=" + vid : null;
        final WebView wv = cur.webView;
        wv.evaluateJavascript(VeloReader.EXTRACT_JS, new ValueCallback<String>() {
            @Override
            public void onReceiveValue(String value) {
                if (ui.isFinishing()) {
                    return;
                }
                VeloReader.Article a = VeloReader.parse(value);
                if (a != null && a.textChars() >= VeloReader.MIN_CHARS) {
                    showGeminiSheet(cur, ytUrl, articleText(a));
                    return;
                }
                wv.evaluateJavascript(VeloBrowserActivity.GEMINI_TEXT_JS, new ValueCallback<String>() {
                    @Override
                    public void onReceiveValue(String raw) {
                        if (!ui.isFinishing()) {
                            Object o = MiniJson.parse(raw);
                            showGeminiSheet(cur, ytUrl, o instanceof String ? (String) o : "");
                        }
                    }
                });
            }
        });
    }

    /** 1.1.8: reads the page in the tab aloud with a small floating player (no reader screen). */
    void readPageAloud() {
        final BrowserTab cur = ui.activeTab();
        if (cur == null || cur.isNtp() || cur.webView == null || ui.rootStack == null) {
            Toast.makeText(ui, "Mở một trang web trước", Toast.LENGTH_SHORT).show();
            return;
        }
        if (ui.pageReader == null) {
            ui.pageReader = new VeloPageReader(ui, ui.rootStack, new VeloPageReader.Host() {
                @Override
                public String currentUrlOf(Object tabKey) {
                    if (!(tabKey instanceof BrowserTab) || !ui.tabs.contains(tabKey)) {
                        return null;
                    }
                    BrowserTab t = (BrowserTab) tabKey;
                    String u = t.webView != null ? t.webView.getUrl() : null;
                    return u != null ? u : t.url;
                }

                @Override
                public boolean isFrontTab(Object tabKey) {
                    return ui.activeTab() == tabKey;
                }

                @Override
                public WebView webViewOf(Object tabKey) {
                    return tabKey instanceof BrowserTab ? ((BrowserTab) tabKey).webView : null;
                }

                @Override
                public void onReaderStateChanged() {
                    if (ui.rootStack != null) {
                        ui.rootStack.post(ui.islandSyncRunnable);
                    }
                }

                @Override
                public int bottomClearancePx() {
                    return ui.island.activeBottomUiClearancePx();
                }
            });
        }
        final String url = cur.webView.getUrl() != null ? cur.webView.getUrl() : cur.url;
        final boolean inc = ui.isIncognitoMode();
        final boolean sensitive = VeloGemini.isSensitive(url);
        final WebView wv = cur.webView;
        wv.evaluateJavascript(VeloPageReader.EXTRACT_PAGE_JS, new ValueCallback<String>() {
            @Override
            public void onReceiveValue(String value) {
                if (ui.isFinishing() || ui.activeTab() != cur) {
                    return;
                }
                VeloPageReader.ExtractedPage ep = VeloPageReader.parseExtractedPage(value);
                if (ep != null && !ep.items.isEmpty()) {
                    ui.pageReader.start(cur, url, ep.items, ep.lang, inc, sensitive);
                    return;
                }
                wv.evaluateJavascript(VeloBrowserActivity.GEMINI_TEXT_JS, new ValueCallback<String>() {
                    @Override
                    public void onReceiveValue(String raw) {
                        if (ui.isFinishing() || ui.activeTab() != cur) {
                            return;
                        }
                        Object o = MiniJson.parse(raw);
                        String text = o instanceof String ? (String) o : "";
                        ui.pageReader.start(cur, url, VeloPageReader.paragraphs(text, 60000),
                                "", inc, sensitive);
                    }
                });
            }
        });
    }

    void checkPageReaderSoon() {
        if (ui.pageReader != null && ui.pageReader.isActive() && ui.rootStack != null) {
            ui.rootStack.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (ui.pageReader != null) {
                        ui.pageReader.checkStillOnPage();
                    }
                }
            }, 350L);
        }
    }

    static String articleText(VeloReader.Article a) {
        StringBuilder b = new StringBuilder(a.textChars() + 64);
        if (!TextUtils.isEmpty(a.lead)) {
            b.append(a.lead).append("\n\n");
        }
        for (VeloReader.Block bl : a.blocks) {
            if (!bl.isText()) {
                continue;
            }
            if (bl.type == 'h') {
                b.append("\n## ");
            } else if (bl.type == 'l') {
                b.append("- ");
            }
            b.append(bl.text).append('\n');
        }
        return b.toString();
    }

    private void showGeminiSheet(final BrowserTab tab, String ytUrl, String text) {
        VeloGeminiSheet.show(ui, new VeloGeminiSheet.Page(tab.title, tab.url, text, ytUrl),
                new VeloGeminiSheet.Host() {
                    @Override
                    public void seekVideoTo(int seconds) {
                        if (tab.webView != null) {
                            tab.webView.evaluateJavascript("(function(){var v=document.querySelector('video');"
                                    + "if(v){v.currentTime=" + Math.max(0, seconds) + ";v.play&&v.play();}})()", null);
                        }
                    }

                    @Override
                    public void openInNewTab(String u) {
                        ui.createNewTab(u, true);
                    }
                });
    }

    void openReaderMode() {
        final BrowserTab cur = ui.activeTab();
        if (cur == null || cur.isNtp() || cur.webView == null) {
            Toast.makeText(ui, "Mở một bài viết trước", Toast.LENGTH_SHORT).show();
            return;
        }
        final WebView wv = cur.webView;
        wv.evaluateJavascript(VeloReader.EXTRACT_JS, new ValueCallback<String>() {
            @Override
            public void onReceiveValue(String value) {
                if (ui.isFinishing()) {
                    return;
                }
                VeloReader.Article a = VeloReader.parse(value);
                if (a == null || a.textChars() < VeloReader.MIN_CHARS) {
                    Toast.makeText(ui, "Không tìm thấy nội dung bài viết trên trang này",
                            Toast.LENGTH_SHORT).show();
                    return;
                }
                if (TextUtils.isEmpty(a.url)) {
                    a.url = cur.url;
                }
                if (TextUtils.isEmpty(a.title)) {
                    a.title = cur.title;
                }
                a.userAgent = wv.getSettings().getUserAgentString();
                VeloReader.open(ui, a, ui.isIncognitoMode());
            }
        });
    }

    void startZapper() {
        BrowserTab cur = ui.activeTab();
        if (cur == null || cur.isNtp() || cur.webView == null) {
            return;
        }
        if (ui.zapper != null) {
            ui.zapper.stop();
        }
        ui.zapper = VeloZapper.start(ui, ui.rootStack, cur.webView, cur.url, ui.isIncognitoMode(), new VeloZapper.Listener() {
            @Override
            public void onRuleSaved(String rule, final Runnable undo) {
                ui.showUndoBar("Đã ẩn, lần sau cũng tự ẩn", new Runnable() {
                    @Override
                    public void run() {
                        undo.run();
                        BrowserTab t = ui.activeTab();
                        if (t != null && t.webView != null && !t.isNtp()) {
                            t.webView.reload();
                        }
                    }
                });
            }

            @Override
            public void onZapperClosed() {
                ui.zapper = null;
            }
        });
    }
}
