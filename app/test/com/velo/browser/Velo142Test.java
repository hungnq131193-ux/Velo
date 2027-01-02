package com.velo.browser;

/** 1.4.2: certificate question, files deleted with their rows, shortcuts, one bright Liquid, no flashes. */
public final class Velo142Test {

    private static String body(String src, String head) {
        int at = src.indexOf(head);
        assert at >= 0 : head;
        return Velo113FeaturesTest.body(src, at);
    }

    public static void main(String[] args) throws Exception {
        // a counter on another host of the same site never asks; the page itself does
        String page = "https://news.example/";
        assert !BrowserPageClient.isPageItself("https://tracking.news.example/hit?x=1", "news.example", page);
        assert BrowserPageClient.isPageItself("https://news.example/a", "news.example", page);
        assert BrowserPageClient.isPageItself("https://bad.example/", "bad.example", page) : "a link to a site with a bad certificate";
        assert BrowserPageClient.isPageItself(page, null, page) && !BrowserPageClient.isPageItself("", "news.example", page);
        String ssl = body(Velo113FeaturesTest.src("BrowserPageClient.java"), "public void onReceivedSslError(");
        assert ssl.indexOf("isPageItself(") > 0 && ssl.indexOf("isPageItself(") < ssl.indexOf("shouldFallbackToHttpsNotice(")
                : "a bad counter may not move the page to http either";

        String down = Velo113FeaturesTest.src("VeloDownloadsActivity.java");
        String del = body(down, "private static boolean deleteFile(");
        assert del.contains("dm.remove(") && del.contains(".delete(uri, null, null)") && del.contains("f.delete()");
        assert !down.contains("storage.clearDownloads(") : "clearing the list deletes the files";
        String poll = body(down, "private boolean refreshRunningRows(");
        assert poll.contains("updateRow(") && !poll.contains("removeViewAt(") : "rows are updated in place";

        String ntp = Velo113FeaturesTest.src("NewTabPageView.java");
        assert ntp.contains("int maxShortcuts = items.size();") && ntp.contains("ntp_edit_shortcuts");

        String sky = Velo113FeaturesTest.src("VeloWarpBackdrop.java").toLowerCase(java.util.Locale.ROOT);
        assert !sky.contains("meteor") && !ntp.toLowerCase(java.util.Locale.ROOT).contains("meteor") : "no falling stars";
        // Liquid: one bright look in both themes; web pages still follow the theme
        VeloTheme.setThemeMode(2);
        assert VeloTheme.isDark(null, false) : "default look follows the theme";
        VeloGlass.setOn(true);
        assert !VeloTheme.isDark(null, false) && VeloTheme.isDark(null, true) && VeloTheme.isThemeDark(null, false);
        assert VeloTheme.dialogTheme(null) != 0 : "bright dialogs on the bright look";
        for (String f : new String[]{"BrowserWebViews", "NewTabPageView", "VeloGeminiSheet", "VeloShieldsActivity", "VeloVoiceSearchActivity"}) {
            assert !Velo113FeaturesTest.src(f + ".java").contains("new EditText(") : f + ": a dialog's field has the dialog's theme";
        }
        VeloGlass.setOn(false);
        assert VeloTheme.dialogTheme(null) == 0;
        VeloTheme.setThemeMode(0);
        assert !Velo113FeaturesTest.src("BrowserPageScripts.java").contains("VeloTheme.isDark(") : "pages follow the theme";
        System.out.println("Velo142Test OK");
    }
}
