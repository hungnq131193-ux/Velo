package com.velo.browser;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/**
 * 1.2.4: site compatibility (pop-up windows keep their opener, desktop UA version, lighter XHR relay,
 * camera / location / HTTP sign-in), safer assistant (calls, SMS result, exact chat names, no lock screen)
 * and bookmark export / import.
 */
public class Velo124FeaturesTest {

    public static void main(String[] args) throws Exception {
        popupKeepsOpener();
        desktopUaFollowsEngine();
        xhrRelayOnlyWithoutPageHeader();
        trackingParams();
        sitePermissions();
        httpSignIn();
        assistantCalls();
        assistantSmsResult();
        assistantExactChatNames();
        assistantNotOnLockScreen();
        bookmarkFile();
        bookmarkImportIsSafe();
        bookmarkMerge();
        System.out.println("Velo124FeaturesTest OK");
    }

    static String read(String path) throws Exception {
        File f = new File(path);
        if (!f.exists()) {
            f = new File(path.replaceFirst("^app/", ""));
        }
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    static String src(String name) throws Exception {
        return read("app/src/com/velo/browser/" + name);
    }

    static String between(String s, String from, String to) {
        int a = s.indexOf(from);
        assert a >= 0 : from;
        int b = s.indexOf(to, a);
        assert b > a : to;
        return s.substring(a, b);
    }

    static void popupKeepsOpener() throws Exception {
        String act = src("VeloBrowserActivity.java");
        String win = between(act, "public boolean onCreateWindow(", "public void onShowCustomView(");
        assert win.contains("ensureWebView(pop)") && win.contains("transport.setWebView(popWv)")
                : "the pop-up is a real tab WebView, so window.opener survives";
        assert !win.contains("new WebView(") : "no throw-away transport WebView";
        assert win.contains("public void onCloseWindow(WebView window)") : "window.close() closes the pop-up tab";
        String res = between(act, "private boolean resolvePendingPopup(", "public static boolean isTrustedOAuthPopupUrl(");
        assert res.contains("shouldAllowPopupWindow(pop.popupBlockOn, pop.popupGesture, pop.popupTouch, sameSite, adPopup, u)")
                : "same pop-up policy as before";
        assert res.contains("ShieldsEngine.shouldBlockPopup(u, pop.popupOpenerUrl)") && res.contains("dropPendingPopup(pop)");
        assert act.contains("POPUP_PENDING_TIMEOUT_MS") : "a window that never navigates is freed";
        assert act.contains("if (!freshPopup && TextUtils.isEmpty(wv.getUrl()))") : "no second load of a fresh pop-up";
        // policy unchanged
        assert !VeloBrowserActivity.shouldAllowPopupWindow(true, false, false, false, false, "https://ads.example/x");
        assert VeloBrowserActivity.shouldAllowPopupWindow(true, true, true, false, false, "https://accounts.google.com/o/oauth2");
        assert !VeloBrowserActivity.shouldAllowPopupWindow(false, true, true, false, true, "https://ads.example/x");
    }

    static void desktopUaFollowsEngine() throws Exception {
        String mobile = "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/151.0.0.0 Mobile Safari/537.36";
        String d = VeloDesktopMode.desktopUaFor(mobile);
        assert d.contains("Chrome/151.0.0.0") && d.contains("X11; Linux x86_64") && !d.contains("Mobile") : d;
        assert UrlClassifier.chromeMajor(d).equals(UrlClassifier.chromeMajor(mobile)) : "UA and client hints agree";
        assert VeloDesktopMode.desktopUaFor(null).contains("Chrome/134.0.0.0") : "fallback when the engine is unknown";
        assert src("VeloDesktopMode.java").contains("s.setUserAgentString(desktop ? desktopUaFor(mobileUa) : mobileUa)");
        assert src("VeloBrowserActivity.java").contains("VeloDesktopMode.desktopUaFor(tab.defaultMobileUa)");
    }

    static void xhrRelayOnlyWithoutPageHeader() {
        String js = VeloXhrRelay.SHIM_JS;
        assert js.contains("if(ok&&st.x===null&&(body===null||body.length<=") : "an XHR with its own header is not relayed";
        assert js.contains("if(st&&String(n).toLowerCase()==='x-requested-with')st.x=String(v)") : "the value is still noted";
    }

    static void trackingParams() {
        String lazada = "https://www.lazada.vn/products/a.html?spm=a2o4n.home.1&scm=1007.x";
        assert lazada.equals(ShieldsMatcher.cleanTrackingUrl(lazada)) : "spm / scm belong to the shop's own pages";
        assert "https://a.vn/x?id=1".equals(ShieldsMatcher.cleanTrackingUrl("https://a.vn/x?id=1&utm_source=fb&fbclid=abc"));
        assert "https://a.vn/x".equals(ShieldsMatcher.cleanTrackingUrl("https://a.vn/x?gclid=1&yclid=2&ttclid=3"));
    }

    static void sitePermissions() throws Exception {
        String mf = read("app/AndroidManifest.xml");
        assert mf.contains("android.permission.CAMERA") && mf.contains("android.permission.ACCESS_FINE_LOCATION")
                && mf.contains("android.permission.ACCESS_COARSE_LOCATION");
        assert mf.contains("android.hardware.camera\" android:required=\"false\"")
                && mf.contains("android.hardware.location.gps\" android:required=\"false\"") : "still installs everywhere";
        String act = src("VeloBrowserActivity.java");
        String perm = between(act, "public void onPermissionRequest(final PermissionRequest request)", "return wv;");
        assert perm.contains("RESOURCE_VIDEO_CAPTURE") && perm.contains("\"android.permission.CAMERA\"");
        assert perm.contains("withAndroidPermissions(") && perm.contains("grantedMediaSites.contains(originKey)");
        assert perm.contains(".setNegativeButton(\"Từ chối\"") : "the user is asked for the site";
        String geo = between(act, "public void onGeolocationPermissionsShowPrompt(", "public void onPermissionRequest(");
        assert geo.contains("\"android.permission.ACCESS_FINE_LOCATION\"") && geo.contains("withAndroidPermissions(");
        assert act.contains("public void onRequestPermissionsResult(int requestCode");

        assert VeloBrowserActivity.sitePermissionKey("https://Meet.Example.com/", true, true).equals("https://meet.example.com|mc");
        assert !VeloBrowserActivity.sitePermissionKey("https://a.vn", true, false)
                .equals(VeloBrowserActivity.sitePermissionKey("https://a.vn", true, true)) : "camera is asked separately";
        assert !VeloBrowserActivity.sitePermissionKey("https://a.vn", false, true)
                .equals(VeloBrowserActivity.sitePermissionKey("https://b.vn", false, true));
        assert "camera và micro".equals(VeloBrowserActivity.sitePermissionLabel(true, true));
        assert "camera".equals(VeloBrowserActivity.sitePermissionLabel(false, true));
        assert "micro".equals(VeloBrowserActivity.sitePermissionLabel(true, false));
        assert VeloBrowserActivity.permissionsSatisfied(new boolean[]{true, true}, false);
        assert !VeloBrowserActivity.permissionsSatisfied(new boolean[]{true, false}, false) : "camera + mic need both";
        assert VeloBrowserActivity.permissionsSatisfied(new boolean[]{false, true}, true) : "approximate location is enough";
        assert !VeloBrowserActivity.permissionsSatisfied(new boolean[]{false, false}, true);
    }

    static void httpSignIn() throws Exception {
        String act = src("VeloBrowserActivity.java");
        assert act.contains("public void onReceivedHttpAuthRequest(") && act.contains("handler.proceed(user.getText().toString(), pass.getText().toString())");
        assert act.contains("TYPE_TEXT_VARIATION_PASSWORD");
        String dlg = between(act, "private void showHttpAuthDialog(", "// ------------------------------------------------------------------ site permissions");
        assert dlg.contains("handler.cancel()") && dlg.contains("setOnDismissListener") : "every way out answers the request";
        assert !dlg.contains("SharedPreferences") && !dlg.contains("VeloVault") : "the account is not stored";
        String m = VeloBrowserActivity.httpAuthMessage("192.168.1.1", "Router", true);
        assert m.contains("192.168.1.1") && m.contains("Router") && m.contains("không mã hóa") : m;
        assert !VeloBrowserActivity.httpAuthMessage("a.vn", null, false).contains("không mã hóa");
        StringBuilder longRealm = new StringBuilder();
        for (int i = 0; i < 400; i++) {
            longRealm.append('x');
        }
        assert VeloBrowserActivity.httpAuthMessage("a.vn", longRealm.toString(), false).length() < 200 : "a page cannot flood the dialog";
    }

    static void assistantCalls() throws Exception {
        String as = src("VeloAssistantActivity.java");
        String gem = between(as, "private void runGeminiAction(String[] a)", "} else if (\"sms\".equals(type))");
        assert gem.contains("confirmCall(arg, num, false)") && gem.contains("resolveContact(arg, false, null, false)")
                : "a call asked by Gemini never dials by itself";
        String cc = between(as, "private void confirmCall(final String name, final String number, final boolean auto)",
                "private void smsDraft(");
        int stop = cc.indexOf("if (!auto) {");
        int timer = cc.indexOf("main.postDelayed(doCall, CALL_COUNTDOWN_MS)");
        assert stop > 0 && timer > stop && cc.substring(stop, timer).contains("return;") : "no countdown without auto";
        assert as.contains("confirmCall(c.name, c.number, autoDial && VeloAssistantPhone.isSureMatch(c.score))");
        assert VeloAssistantPhone.isSureMatch(VeloAssistantCommands.nameScore("mẹ", "Mẹ"));
        assert VeloAssistantPhone.isSureMatch(VeloAssistantCommands.nameScore("anh tuấn", "Anh Tuấn"));
        assert !VeloAssistantPhone.isSureMatch(VeloAssistantCommands.nameScore("minh", "Minh Anh kế toán"))
                : "a name that only resembles a contact needs a tap";
        assert !VeloAssistantPhone.isSureMatch(VeloAssistantCommands.nameScore("tuấn", "anh Tuấn cty"));
    }

    static void assistantSmsResult() throws Exception {
        String ph = src("VeloAssistantPhone.java");
        assert ph.contains("sm.sendMultipartTextMessage(number, null, parts, sent, null)") : "every part reports back";
        assert ph.contains("FLAG_IMMUTABLE") && ph.contains(".setPackage(ctx.getPackageName())");
        String as = src("VeloAssistantActivity.java");
        assert as.contains("registerReceiver(smsSentReceiver, f, Context.RECEIVER_NOT_EXPORTED)");
        assert as.contains("unregisterReceiver(smsSentReceiver)");
        String send = between(as, "int parts = VeloAssistantPhone.sendSms(VeloAssistantActivity.this, number, msgText, token);",
                "VeloAssistantPhone.composeSms(VeloAssistantActivity.this, number, msgText)");
        assert send.indexOf("Đang gửi tin nhắn cho") < send.indexOf("Đã gửi tin nhắn cho") : "sent only after the result";
        assert send.contains("VeloAssistantPhone.SMS_FAILED") && send.contains("VeloAssistantPhone.SMS_UNKNOWN");
        assert VeloAssistantPhone.smsErrorLabel(android.telephony.SmsManager.RESULT_ERROR_NO_SERVICE).contains("không có sóng");
        assert VeloAssistantPhone.smsErrorLabel(android.telephony.SmsManager.RESULT_ERROR_RADIO_OFF).contains("máy bay");
        assert !VeloAssistantPhone.smsErrorLabel(12345).isEmpty();
    }

    static void assistantExactChatNames() {
        assert VeloAssistantPhone.matchesRecipient("Lan", "Lan");
        assert VeloAssistantPhone.matchesRecipient("lan", "LAN");
        assert !VeloAssistantPhone.matchesRecipient("Lan", "Lan Anh") : "never send to a longer name";
        assert !VeloAssistantPhone.matchesRecipient("Lan", "Lan Anh Nguyễn");
        assert !VeloAssistantPhone.matchesRecipient("Lan", "Lan (sếp)");
        assert VeloAssistantPhone.matchesRecipient("nhóm Honor Việt Nam", "Honor Việt Nam");
        assert VeloAssistantPhone.matchesRecipient("Honor Việt Nam", "Honor Việt Nam, 12 tin nhắn mới") : "row description";
        assert !VeloAssistantPhone.matchesRecipient("Honor", "Honor Việt Nam, 12 tin nhắn mới");
        assert !VeloAssistantPhone.matchesRecipient("Honor", "Honorable club");
        assert !VeloAssistantPhone.matchesRecipient("a", "a") : "too short to act on";
    }

    static void assistantNotOnLockScreen() throws Exception {
        String x = read("app/res/xml/velo_voice_interaction.xml");
        assert x.contains("android:supportsLaunchVoiceAssistFromKeyguard=\"false\"");
        assert x.trim().startsWith("<?xml") && x.trim().endsWith("/>");
    }

    static void bookmarkFile() {
        List<BrowserStorage.BookmarkItem> list = new ArrayList<BrowserStorage.BookmarkItem>();
        list.add(new BrowserStorage.BookmarkItem("Báo \"A\" & <B>", "https://a.vn/x?a=1&b=2", 1_700_000_000_000L));
        list.add(new BrowserStorage.BookmarkItem("", "https://b.vn/", 0L));
        list.add(new BrowserStorage.BookmarkItem("local", "file:///sdcard/x.html", 0L));
        String html = VeloBookmarkBackup.toHtml(list);
        assert html.startsWith("<!DOCTYPE NETSCAPE-Bookmark-file-1>") : "the format other browsers import";
        assert html.contains("HREF=\"https://a.vn/x?a=1&amp;b=2\" ADD_DATE=\"1700000000\"");
        assert html.contains("Báo &quot;A&quot; &amp; &lt;B&gt;") && !html.contains("<B>");
        assert !html.contains("file:///") : "only web addresses leave the app";
        List<BrowserStorage.BookmarkItem> back = VeloBookmarkBackup.parseHtml(html);
        assert back.size() == 2 : back.size();
        assert back.get(0).title.equals("Báo \"A\" & <B>") && back.get(0).url.equals("https://a.vn/x?a=1&b=2");
        assert back.get(0).addedAtMs == 1_700_000_000_000L;
        assert back.get(1).title.equals("https://b.vn/") : "no title -> the address";
        assert VeloBookmarkBackup.fileName(0L).matches("velo-bookmarks-\\d{8}\\.html");
        assert VeloBookmarkBackup.toHtml(null).contains("<DL><p>");
    }

    static void bookmarkImportIsSafe() {
        String chrome = "<!DOCTYPE NETSCAPE-Bookmark-file-1>\n<DL><p>\n"
                + "<DT><H3 ADD_DATE=\"1\">Thư mục</H3>\n<DL><p>\n"
                + "<DT><A HREF=\"https://vnexpress.net/\" ADD_DATE=\"1700000001\" ICON=\"data:image/png;base64,AAAA\">VnExpress</A>\n"
                + "<DT><a href='http://old.example/p'>Cũ</a>\n"
                + "<DT><A HREF=\"javascript:alert(1)\">xấu</A>\n"
                + "<DT><A HREF=\"file:///data/data/com.velo.browser/files/x\">xấu 2</A>\n"
                + "<DT><A HREF=\"content://com.android.contacts/x\">xấu 3</A>\n"
                + "<DT><A HREF=\"https://vnexpress.net/\">trùng</A>\n"
                + "<DT><A HREF=\"https://x.vn/a b\">khoảng trắng</A>\n"
                + "<DT><A HREF=\"https://t.vn/\"><b>Đậm</b>   tiêu  đề</A>\n"
                + "</DL><p>\n</DL><p>";
        List<BrowserStorage.BookmarkItem> got = VeloBookmarkBackup.parseHtml(chrome);
        assert got.size() == 3 : got.size();
        assert got.get(0).url.equals("https://vnexpress.net/") && got.get(0).title.equals("VnExpress");
        assert got.get(1).url.equals("http://old.example/p");
        assert got.get(2).title.equals("Đậm tiêu đề") : got.get(2).title;
        for (BrowserStorage.BookmarkItem b : got) {
            assert b.url.startsWith("http://") || b.url.startsWith("https://");
        }
        assert VeloBookmarkBackup.parseHtml(null).isEmpty() && VeloBookmarkBackup.parseHtml("no links here").isEmpty();
        assert !VeloBookmarkBackup.isWebUrl("https://a.vn/\"onmouseover=x") && !VeloBookmarkBackup.isWebUrl("HTTPS://") ;
        assert VeloBookmarkBackup.isWebUrl("HTTPS://A.VN/x");
        StringBuilder many = new StringBuilder();
        for (int i = 0; i < VeloBookmarkBackup.MAX_IMPORT_ITEMS + 50; i++) {
            many.append("<A HREF=\"https://s").append(i).append(".example/\">t</A>\n");
        }
        assert VeloBookmarkBackup.parseHtml(many.toString()).size() == VeloBookmarkBackup.MAX_IMPORT_ITEMS : "capped";
        assert VeloBookmarkBackup.unescape("&amp;lt;").equals("&lt;") : "no double decoding";
    }

    static void bookmarkMerge() throws Exception {
        List<BrowserStorage.BookmarkItem> have = new ArrayList<BrowserStorage.BookmarkItem>();
        have.add(new BrowserStorage.BookmarkItem("Của tôi", "https://a.vn/", 5L));
        List<BrowserStorage.BookmarkItem> in = new ArrayList<BrowserStorage.BookmarkItem>();
        in.add(new BrowserStorage.BookmarkItem("Khác tên", "https://a.vn", 9L));
        in.add(new BrowserStorage.BookmarkItem("Mới", "https://b.vn/x", 9L));
        in.add(new BrowserStorage.BookmarkItem("Mới lặp", "https://b.vn/x#top", 9L));
        int[] added = new int[1];
        List<BrowserStorage.BookmarkItem> out = VeloBookmarkBackup.merge(have, in, 1000L, added);
        assert added[0] == 1 && out.size() == 2 : added[0];
        assert out.get(0).title.equals("Của tôi") && out.get(0).addedAtMs == 5L : "existing bookmarks are untouched";
        assert out.get(1).url.equals("https://b.vn/x") && out.get(1).addedAtMs == 1000L;
        assert VeloBookmarkBackup.merge(null, null, 1L, null).isEmpty();
        String st = src("VeloSettingsActivity.java");
        assert st.contains("Intent.ACTION_CREATE_DOCUMENT : Intent.ACTION_OPEN_DOCUMENT") : "the user picks the file";
        assert st.contains("\"Xuất dấu trang\"") && st.contains("\"Nhập dấu trang\"");
        String imp = between(st, "private void importBookmarksFrom(", "private TextView link(");
        assert imp.contains("VeloExecutors.io(") && imp.contains("VeloBookmarkBackup.MAX_IMPORT_BYTES") : "off the UI thread, bounded";
    }
}
