package com.velo.browser;

import android.app.Activity;
import android.os.SystemClock;
import android.text.TextUtils;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import android.widget.Toast;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Captures logins from web forms and fills saved ones.
 *
 * <p>Security rules: the page script is injected into the main frame only and talks to the app with a
 * per-WebView session token; every call is checked against the WebView's real URL (same origin, HTTPS);
 * suggestions need a recent real touch; filling needs the fingerprint and an exact origin match
 * (scheme + host + port); nothing is saved from incognito tabs; passwords are never logged.</p>
 */
public final class VeloPasswordBridge {

    public static final String JS_NAME = "__veloPwBridge";
    private static final String TAG = "VeloPw";

    private static final Map<WebView, VeloPasswordBridge> BRIDGES = new WeakHashMap<WebView, VeloPasswordBridge>();

    private final Activity act;
    private final WebView webView;
    private final boolean incognito;
    private final String token = JsBridgeGuard.newSessionToken();
    /** Pages where the account picker was dismissed: do not pop it again on every focus. */
    private String pickerDismissedForUrl = "";
    private boolean sheetOpen = false;
    private String lastOfferKey = "";

    private VeloPasswordBridge(Activity act, WebView wv, boolean incognito) {
        this.act = act;
        this.webView = wv;
        this.incognito = incognito;
    }

    public static void attach(Activity act, WebView wv, boolean incognito) {
        VeloPasswordBridge b = new VeloPasswordBridge(act, wv, incognito);
        synchronized (BRIDGES) {
            BRIDGES.put(wv, b);
        }
        wv.addJavascriptInterface(b.new Js(), JS_NAME);
    }

    /** Call from onPageFinished (main thread). */
    public static void onPageFinished(WebView wv, String url) {
        VeloPasswordBridge b;
        synchronized (BRIDGES) {
            b = BRIDGES.get(wv);
        }
        if (b == null || url == null || !url.startsWith("https://")) {
            return;
        }
        if (!url.equals(b.pickerDismissedForUrl)) {
            b.pickerDismissedForUrl = "";
        }
        wv.evaluateJavascript(VeloPageGuard.guard(pageScript(b.token)), null);
    }

    // ------------------------------------------------------------------ pure rules (unit-tested)

    /** Fill only into the main frame of an HTTPS page whose origin equals the saved origin exactly. */
    public static boolean canFill(String savedOrigin, String pageUrl, boolean mainFrame) {
        if (!mainFrame || pageUrl == null || !pageUrl.startsWith("https://")) {
            return false;
        }
        String o = VeloVaultStore.originOf(pageUrl);
        return !o.isEmpty() && o.equals(savedOrigin);
    }

    public static boolean canOfferSave(String pageUrl, boolean incognito) {
        return !incognito && pageUrl != null && pageUrl.startsWith("https://")
                && !VeloVaultStore.originOf(pageUrl).isEmpty();
    }

    /** JSON string literal safe to embed in a script ({@code </script>}, U+2028 and quotes escaped). */
    private static final char QUOTE = 34;

    public static String jsString(String s) {
        StringBuilder sb = new StringBuilder().append(QUOTE);
        String v = s == null ? "" : s;
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            switch (c) {
                case QUOTE: sb.append('\\').append(QUOTE); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                case '<': sb.append("\\u003c"); break;
                case '>': sb.append("\\u003e"); break;
                case ' ': sb.append("\\u2028"); break;
                case ' ': sb.append("\\u2029"); break;
                default:
                    if (c < 0x20) {
                        sb.append(String.format(java.util.Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        return sb.append(QUOTE).toString();
    }

    static String pageScript(String token) {
        return "(function(){var T=" + jsString(token) + ";var B=window." + JS_NAME + ";"
                + "if(!B||window.__veloPwOn===T)return;window.__veloPwOn=T;"
                + "function vis(e){if(!e||e.disabled||e.readOnly)return false;var r=e.getBoundingClientRect();"
                + "if(r.width<4||r.height<4)return false;var s=getComputedStyle(e);"
                + "return s.visibility!=='hidden'&&s.display!=='none'&&parseFloat(s.opacity||'1')>0.05;}"
                + "function scope(e){return (e&&(e.form||(e.closest&&e.closest('form'))))||document;}"
                + "function pwIn(sc){var a=sc.querySelectorAll('input[type=password]');"
                + "for(var i=0;i<a.length;i++){if(vis(a[i]))return a[i];}return null;}"
                + "function isUser(e){var t=(e.type||'text').toLowerCase();return (t==='text'||t==='email'||t==='tel')&&vis(e);}"
                + "function userFor(pw){var ins=scope(pw).querySelectorAll('input');var u=null,after=null,seen=false;"
                + "for(var i=0;i<ins.length;i++){var e=ins[i];if(e===pw){seen=true;continue;}"
                + "if(isUser(e)){if(!seen)u=e;else if(!after)after=e;}}return u||after;}"
                + "var last='';"
                + "function cap(sc){var pw=pwIn(sc);if(!pw||!pw.value)return;var u=userFor(pw);"
                + "var k=(u?u.value:'')+'\\u0000'+pw.value;if(k===last)return;last=k;"
                + "try{B.onSubmit(T,location.href,u?u.value:'',pw.value);}catch(x){}}"
                + "document.addEventListener('submit',function(e){cap(scope(e.target));},true);"
                + "document.addEventListener('click',function(e){var t=e.target;"
                + "var b=t&&t.closest&&t.closest('button,input[type=submit],input[type=button],[role=button]');"
                + "if(b)cap(scope(b));},true);"
                + "document.addEventListener('keydown',function(e){var t=e.target;"
                + "if(e.key==='Enter'&&t&&t.tagName==='INPUT')cap(scope(t));},true);"
                + "document.addEventListener('focusin',function(e){var t=e.target;if(!t||t.tagName!=='INPUT')return;"
                + "var ty=(t.type||'').toLowerCase();"
                + "if(ty==='password'&&vis(t)){try{B.onFocus(T,location.href);}catch(x){}}"
                + "else if(isUser(t)&&pwIn(scope(t))){try{B.onFocus(T,location.href);}catch(x){}}},true);"
                + "window.__veloPwFill=function(tok,u,p){if(tok!==T)return 0;var a=document.activeElement;"
                + "var pw=(a&&a.tagName==='INPUT'&&(a.type||'').toLowerCase()==='password'&&vis(a))?a:pwIn(a&&a.tagName==='INPUT'?scope(a):document);"
                + "if(!pw)pw=pwIn(document);if(!pw)return 0;var uf=userFor(pw);"
                + "function set(el,v){var d=Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value');"
                + "if(d&&d.set)d.set.call(el,v);else el.value=v;"
                + "el.dispatchEvent(new Event('input',{bubbles:true}));el.dispatchEvent(new Event('change',{bubbles:true}));}"
                + "if(uf&&u&&!uf.value)set(uf,u);else if(uf&&u&&uf.value!==u)set(uf,u);set(pw,p);"
                + "last=(uf?uf.value:'')+'\\u0000'+p;return 1;};"
                + "})();";
    }

    // ------------------------------------------------------------------ JS → app

    private final class Js {
        @JavascriptInterface
        public void onSubmit(final String tok, final String pageUrl, final String user, final String pass) {
            if (pass == null || pass.isEmpty() || pass.length() > 512 || (user != null && user.length() > 512)) {
                return;
            }
            webView.post(new Runnable() {
                @Override
                public void run() {
                    if (!JsBridgeGuard.canNotify(token, tok, webView.getUrl(), pageUrl)) {
                        return;
                    }
                    offerSave(webView.getUrl(), user != null ? user.trim() : "", pass);
                }
            });
        }

        @JavascriptInterface
        public void onFocus(final String tok, final String pageUrl) {
            final long callTime = SystemClock.uptimeMillis();
            webView.post(new Runnable() {
                @Override
                public void run() {
                    if (!JsBridgeGuard.canRunPrivilegedAction(token, tok, webView.getUrl(), pageUrl,
                            VeloVideoBridge.lastTouchUptime(webView), callTime)) {
                        VeloLog.i(TAG, "focus ignored: no recent touch or origin mismatch");
                        return;
                    }
                    offerFill(webView.getUrl());
                }
            });
        }
    }

    // ------------------------------------------------------------------ save

    private void offerSave(final String pageUrl, final String user, final String pass) {
        if (!canOfferSave(pageUrl, incognito) || act.isFinishing() || sheetOpen) {
            return;
        }
        final String origin = VeloVaultStore.originOf(pageUrl);
        if (VeloConfig.isPasswordSaveBlocked(act, origin)) {
            return;
        }
        String key = origin + "\u0000" + user + "\u0000" + pass.hashCode();
        if (key.equals(lastOfferKey)) {
            return;
        }
        boolean update = false;
        if (VeloVault.isUnlocked()) {
            for (VeloVaultStore.Entry e : VeloVault.getEntries()) {
                if (e.origin.equals(origin) && e.username.equals(user)) {
                    if (e.password.equals(pass)) {
                        return;
                    }
                    update = true;
                }
            }
        } else {
            for (String[] a : VeloVault.accountsFor(act, origin)) {
                if (a[1].equals(user)) {
                    update = true;
                }
            }
        }
        lastOfferKey = key;
        final String host = origin.substring(origin.indexOf("://") + 3);
        final char[] held = pass.toCharArray();
        sheetOpen = true;
        VeloSheet sheet = new VeloSheet(act, false);
        sheet.title(update ? "Cập nhật mật khẩu cho " + host + "?" : "Lưu mật khẩu cho " + host + "?",
                (TextUtils.isEmpty(user) ? "(không có tên đăng nhập)" : user)
                        + " • mã hoá trong Kho mật khẩu, mở bằng vân tay");
        sheet.setOnDismiss(new VeloSheet.OnDismiss() {
            @Override
            public void onDismissed() {
                sheetOpen = false;
            }
        });
        sheet.buttons(new String[]{update ? "Cập nhật" : "Lưu", "Không phải bây giờ", "Không bao giờ cho trang này"},
                new Runnable[]{
                        new Runnable() {
                            @Override
                            public void run() {
                                saveNow(origin, user, held);
                            }
                        },
                        new Runnable() {
                            @Override
                            public void run() {
                                VeloVaultCrypto.wipe(held);
                            }
                        },
                        new Runnable() {
                            @Override
                            public void run() {
                                VeloVaultCrypto.wipe(held);
                                VeloConfig.blockPasswordSave(act, origin);
                                Toast.makeText(act, "Sẽ không hỏi lưu mật khẩu cho " + host, Toast.LENGTH_SHORT).show();
                            }
                        }
                });
        sheet.show();
    }

    private void saveNow(final String origin, final String user, final char[] held) {
        if (!VeloVault.isSetUp(act)) {
            VeloVaultActivity.launchSetupWithPending(act, origin, user, held);
            return;
        }
        VeloVault.unlockInteractive(act, "Lưu mật khẩu cho " + origin.substring(origin.indexOf("://") + 3),
                new VeloVault.Result<Boolean>() {
                    @Override
                    public void onResult(Boolean ok, String error) {
                        if (ok == null || !ok) {
                            if (!VeloVaultKeystore.hasDeviceWrap(act)) {
                                // The vault screen opens for the master password; save right after it unlocks.
                                VeloVaultActivity.setPending(origin, user, held);
                            } else {
                                VeloVaultCrypto.wipe(held);
                            }
                            if (error != null && !error.contains("hủy") && !error.contains("Hủy")) {
                                Toast.makeText(act, error, Toast.LENGTH_SHORT).show();
                            }
                            return;
                        }
                        final String pw = new String(held);
                        VeloVaultCrypto.wipe(held);
                        VeloVault.runInBackground(new Runnable() {
                            @Override
                            public void run() {
                                String msg;
                                try {
                                    VeloVault.save(act, new VeloVaultStore.Entry(null, origin, user, pw, "", 0));
                                    msg = "Đã lưu mật khẩu";
                                } catch (IOException e) {
                                    VeloLog.w(TAG, "save failed", e);
                                    msg = "Không lưu được mật khẩu";
                                }
                                final String m = msg;
                                VeloVault.postMain(new Runnable() {
                                    @Override
                                    public void run() {
                                        Toast.makeText(act, m, Toast.LENGTH_SHORT).show();
                                    }
                                });
                            }
                        });
                    }
                });
    }

    // ------------------------------------------------------------------ fill

    private void offerFill(final String pageUrl) {
        if (sheetOpen || act.isFinishing() || pageUrl == null || !pageUrl.startsWith("https://")
                || pageUrl.equals(pickerDismissedForUrl)) {
            return;
        }
        final String origin = VeloVaultStore.originOf(pageUrl);
        List<String[]> accounts = VeloVault.accountsFor(act, origin);
        if (accounts.isEmpty()) {
            VeloLog.i(TAG, "no saved accounts for this site");
            return;
        }
        sheetOpen = true;
        final boolean[] chosen = {false};
        VeloSheet sheet = new VeloSheet(act, incognito);
        sheet.title("Đăng nhập vào " + origin.substring(origin.indexOf("://") + 3),
                "Chọn tài khoản đã lưu • cần xác thực vân tay");
        for (final String[] a : accounts) {
            sheet.row(VeloIcons.USER, TextUtils.isEmpty(a[1]) ? "(không có tên đăng nhập)" : a[1], new Runnable() {
                @Override
                public void run() {
                    chosen[0] = true;
                    fillAccount(origin, a[0]);
                }
            });
        }
        sheet.row(VeloIcons.CLOSE, "Không dùng", null);
        sheet.setOnDismiss(new VeloSheet.OnDismiss() {
            @Override
            public void onDismissed() {
                sheetOpen = false;
                if (!chosen[0]) {
                    pickerDismissedForUrl = pageUrl;
                }
            }
        });
        sheet.show();
    }

    private void fillAccount(final String origin, final String id) {
        VeloVault.unlockInteractive(act, "Điền mật khẩu", new VeloVault.Result<Boolean>() {
            @Override
            public void onResult(Boolean ok, String error) {
                if (ok == null || !ok) {
                    return;
                }
                VeloVaultStore.Entry e = VeloVault.getEntry(id);
                String now = webView.getUrl();
                if (e == null || !e.origin.equals(origin) || !canFill(e.origin, now, true)) {
                    Toast.makeText(act, "Trang đã đổi — không điền mật khẩu", Toast.LENGTH_SHORT).show();
                    return;
                }
                pickerDismissedForUrl = now;
                webView.evaluateJavascript("window.__veloPwFill&&window.__veloPwFill(" + jsString(token) + ","
                        + jsString(e.username) + "," + jsString(e.password) + ")", null);
            }
        });
    }
}
