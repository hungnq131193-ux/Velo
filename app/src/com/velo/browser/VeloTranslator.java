package com.velo.browser;

import android.os.Handler;
import android.os.Looper;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.ref.WeakReference;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * In-page translation: the page script collects visible text nodes in batches, the app sends each batch
 * to the public Google Translate endpoint from native code (so page CSP never blocks it) and the script
 * swaps the text in place. Layout, links, scripts and logins stay untouched; "Bản gốc" restores every node.
 */
public final class VeloTranslator {

    public static final String BRIDGE_NAME = "__veloTrB";
    private static final char QUOTE = 34;
    private static final String ENDPOINT = "https://translate.googleapis.com/translate_a/t?client=gtx&dj=0&sl=auto&tl=";
    /** Second Google endpoint (separate quota): used when the first one rate-limits (HTTP 429/302). */
    private static final String ENDPOINT_FALLBACK = "https://clients5.google.com/translate_a/t?client=dict-chrome-ex&sl=auto&tl=";
    private static volatile long primaryBlockedUntil = 0L;
    private static final int MAX_BATCH_CHARS = 4800;
    private static final int MAX_REQUESTS_PER_PAGE = 1500;

    public static final String[] TARGET_CODES = {"vi", "en", "zh-CN", "zh-TW", "ja", "ko", "fr", "de", "es", "ru", "th", "id"};
    public static final String[] TARGET_LABELS = {
            "Tiếng Việt", "Tiếng Anh", "Tiếng Trung (Giản thể)", "Tiếng Trung (Phồn thể)", "Tiếng Nhật",
            "Tiếng Hàn", "Tiếng Pháp", "Tiếng Đức", "Tiếng Tây Ban Nha", "Tiếng Nga", "Tiếng Thái", "Tiếng Indonesia"
    };

    private static final java.util.concurrent.Executor POOL = VeloExecutors.net();

    public interface Listener {
        /** Source language detected for the first translated batch (e.g. "en"). */
        void onSourceLanguage(WebView view, String lang);

        void onTranslateFailed(WebView view);
    }

    private VeloTranslator() {
    }

    public static boolean isSupportedTarget(String code) {
        if (code == null) {
            return false;
        }
        for (String c : TARGET_CODES) {
            if (c.equals(code)) {
                return true;
            }
        }
        return false;
    }

    public static String labelFor(String code) {
        if (code == null) {
            return "";
        }
        for (int i = 0; i < TARGET_CODES.length; i++) {
            if (TARGET_CODES[i].equalsIgnoreCase(code)) {
                return TARGET_LABELS[i];
            }
        }
        String base = code.toLowerCase(Locale.ROOT);
        int dash = base.indexOf('-');
        if (dash > 0) {
            base = base.substring(0, dash);
        }
        for (int i = 0; i < TARGET_CODES.length; i++) {
            if (TARGET_CODES[i].toLowerCase(Locale.ROOT).startsWith(base)) {
                return TARGET_LABELS[i];
            }
        }
        return code;
    }

    /** True when the detected source language already is the target (no need to translate). */
    public static boolean sameLanguage(String detected, String target) {
        if (detected == null || target == null || detected.isEmpty()) {
            return false;
        }
        String a = detected.toLowerCase(Locale.ROOT);
        String b = target.toLowerCase(Locale.ROOT);
        if (a.equals(b)) {
            return true;
        }
        if (a.startsWith("zh") || b.startsWith("zh")) {
            return false;
        }
        int da = a.indexOf('-');
        int db = b.indexOf('-');
        return (da > 0 ? a.substring(0, da) : a).equals(db > 0 ? b.substring(0, db) : b);
    }

    /** Installs the native bridge once per WebView. */
    public static Bridge attach(WebView wv, Listener listener) {
        Bridge b = new Bridge(wv, listener);
        wv.addJavascriptInterface(b, BRIDGE_NAME);
        return b;
    }

    /**
     * Parses a translate_a/t response. Items are either "text" (fixed source) or ["text","lang"] (auto).
     * Returns translated strings; {@code langOut[0]} receives the first detected language.
     */
    public static List<String> parseResponse(String body, int expected, String[] langOut) {
        Object root = new MiniJson(body).parse();
        List<String> out = new ArrayList<String>();
        if (!(root instanceof List)) {
            throw new IllegalArgumentException("Not a JSON array");
        }
        List<?> arr = (List<?>) root;
        if (expected == 1 && arr.size() == 2 && arr.get(0) instanceof String && arr.get(1) instanceof String) {
            String maybeLang = (String) arr.get(1);
            if (maybeLang.length() <= 6 && maybeLang.matches("[a-zA-Z-]+")) {
                // Single-item auto-detect answers can come back flat: ["text","lang"].
                if (langOut != null && langOut.length > 0) {
                    langOut[0] = maybeLang;
                }
                out.add((String) arr.get(0));
                return out;
            }
        }
        for (Object o : arr) {
            if (o instanceof List) {
                List<?> pair = (List<?>) o;
                out.add(pair.isEmpty() || pair.get(0) == null ? "" : String.valueOf(pair.get(0)));
                if (langOut != null && langOut.length > 0 && langOut[0] == null && pair.size() > 1
                        && pair.get(1) instanceof String) {
                    langOut[0] = (String) pair.get(1);
                }
            } else {
                out.add(o == null ? "" : String.valueOf(o));
            }
        }
        return out;
    }

    /** Strings of a JSON array of strings (page → app batch). */
    public static List<String> parseStringArray(String json) {
        Object root = new MiniJson(json).parse();
        List<String> out = new ArrayList<String>();
        if (root instanceof List) {
            for (Object o : (List<?>) root) {
                out.add(o == null ? "" : String.valueOf(o));
            }
        }
        return out;
    }

    /** JSON array literal of strings, safe to embed in JavaScript (escapes </script> and line separators). */
    public static String toJsonArray(List<String> items) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            String v = items.get(i);
            sb.append(QUOTE);
            for (int k = 0; k < v.length(); k++) {
                char c = v.charAt(k);
                switch (c) {
                    case QUOTE: sb.append("\\\""); break;
                    case '\\': sb.append("\\\\"); break;
                    case '\n': sb.append("\\n"); break;
                    case '\r': sb.append("\\r"); break;
                    case '\t': sb.append("\\t"); break;
                    case '<': sb.append("\\u003c"); break;
                    case '\u2028': sb.append("\\u2028"); break;
                    case '\u2029': sb.append("\\u2029"); break;
                    default:
                        if (c < 0x20) {
                            sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                        } else {
                            sb.append(c);
                        }
                }
            }
            sb.append(QUOTE);
        }
        return sb.append(']').toString();
    }

    /** Minimal JSON reader (arrays, objects as null, strings, numbers, literals) — org.json is not needed. */
    static final class MiniJson {
        private final String s;
        private int i;

        MiniJson(String s) {
            this.s = s == null ? "" : s.trim();
        }

        Object parse() {
            Object v = value();
            return v;
        }

        private void ws() {
            while (i < s.length() && Character.isWhitespace(s.charAt(i))) {
                i++;
            }
        }

        private Object value() {
            ws();
            if (i >= s.length()) {
                throw new IllegalArgumentException("Unexpected end");
            }
            char c = s.charAt(i);
            if (c == '[') {
                i++;
                List<Object> list = new ArrayList<Object>();
                ws();
                if (i < s.length() && s.charAt(i) == ']') {
                    i++;
                    return list;
                }
                while (true) {
                    list.add(value());
                    ws();
                    if (i >= s.length()) {
                        throw new IllegalArgumentException("Unclosed array");
                    }
                    char d = s.charAt(i++);
                    if (d == ']') {
                        return list;
                    }
                    if (d != ',') {
                        throw new IllegalArgumentException("Bad array");
                    }
                }
            }
            if (c == '{') {
                int depth = 0;
                boolean inStr = false;
                for (; i < s.length(); i++) {
                    char d = s.charAt(i);
                    if (inStr) {
                        if (d == '\\') {
                            i++;
                        } else if (d == QUOTE) {
                            inStr = false;
                        }
                    } else if (d == QUOTE) {
                        inStr = true;
                    } else if (d == '{') {
                        depth++;
                    } else if (d == '}' && --depth == 0) {
                        i++;
                        return null;
                    }
                }
                throw new IllegalArgumentException("Unclosed object");
            }
            if (c == QUOTE) {
                i++;
                StringBuilder sb = new StringBuilder();
                while (i < s.length()) {
                    char d = s.charAt(i++);
                    if (d == QUOTE) {
                        return sb.toString();
                    }
                    if (d == '\\' && i < s.length()) {
                        char e = s.charAt(i++);
                        switch (e) {
                            case 'n': sb.append('\n'); break;
                            case 'r': sb.append('\r'); break;
                            case 't': sb.append('\t'); break;
                            case 'b': sb.append('\b'); break;
                            case 'f': sb.append('\f'); break;
                            case 'u':
                                if (i + 4 > s.length()) {
                                    throw new IllegalArgumentException("Bad escape");
                                }
                                sb.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                                i += 4;
                                break;
                            default: sb.append(e);
                        }
                    } else {
                        sb.append(d);
                    }
                }
                throw new IllegalArgumentException("Unclosed string");
            }
            int start = i;
            while (i < s.length() && ",]} \n\r\t".indexOf(s.charAt(i)) < 0) {
                i++;
            }
            String lit = s.substring(start, i);
            if ("null".equals(lit)) {
                return null;
            }
            if (lit.isEmpty()) {
                throw new IllegalArgumentException("Bad literal");
            }
            return lit;
        }
    }

    static String buildRequestBody(List<String> texts) {
        StringBuilder sb = new StringBuilder();
        try {
            for (String t : texts) {
                if (sb.length() > 0) {
                    sb.append('&');
                }
                sb.append("q=").append(URLEncoder.encode(t, "UTF-8"));
            }
        } catch (java.io.UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
        return sb.toString();
    }

    public static final class Bridge {
        private final WeakReference<WebView> viewRef;
        private final Listener listener;
        private final Handler main = new Handler(Looper.getMainLooper());
        private final String token = JsBridgeGuard.newSessionToken();
        private final AtomicInteger requestCount = new AtomicInteger();
        private volatile int generation = 0;
        private final AtomicInteger failures = new AtomicInteger();
        private volatile boolean reportedLang = false;
        private volatile boolean reportedFailure = false;
        /** Browser UA for the HTTP calls: the default Android "Dalvik" UA gets rate-limited by Google. */
        private volatile String userAgent = DEFAULT_UA;

        Bridge(WebView wv, Listener listener) {
            this.viewRef = new WeakReference<WebView>(wv);
            this.listener = listener;
        }

        /** Starts (or re-targets) translation of the current document. Main thread. */
        public void start(String targetLang) {
            WebView wv = viewRef.get();
            if (wv == null) {
                return;
            }
            generation++;
            String ua = wv.getSettings().getUserAgentString();
            if (ua != null && ua.startsWith("Mozilla/")) {
                userAgent = ua;
            }
            requestCount.set(0);
            failures.set(0);
            reportedLang = false;
            reportedFailure = false;
            String tl = isSupportedTarget(targetLang) ? targetLang : "vi";
            wv.evaluateJavascript(buildPageScript(token) + ";window.__veloTr&&window.__veloTr.start('" + tl + "');", null);
        }

        public void restore() {
            WebView wv = viewRef.get();
            if (wv == null) {
                return;
            }
            generation++;
            wv.evaluateJavascript("window.__veloTr&&window.__veloTr.restore();", null);
        }

        /** Drops any in-flight batches when leaving the current document without touching the next document. */
        public void cancel() {
            generation++;
            requestCount.set(0);
            failures.set(0);
            reportedLang = false;
            reportedFailure = false;
        }

        @JavascriptInterface
        public void request(String givenToken, final int batchId, final String jsonTexts, final String tl) {
            if (!token.equals(givenToken) || jsonTexts == null || jsonTexts.length() > 60000
                    || !isSupportedTarget(tl)) {
                return;
            }
            if (requestCount.incrementAndGet() > MAX_REQUESTS_PER_PAGE) {
                deliver(generation, batchId, null, null);
                return;
            }
            final int gen = generation;
            POOL.execute(new Runnable() {
                @Override
                public void run() {
                    String result = null;
                    String[] lang = new String[1];
                    try {
                        List<String> texts = parseStringArray(jsonTexts);
                        if (!texts.isEmpty()) {
                            String form = buildRequestBody(texts);
                            String tlq = URLEncoder.encode(tl, "UTF-8");
                            String body = null;
                            if (System.currentTimeMillis() >= primaryBlockedUntil) {
                                try {
                                    body = post(ENDPOINT + tlq, form, userAgent);
                                } catch (java.io.IOException e) {
                                    primaryBlockedUntil = System.currentTimeMillis() + 60_000L;
                                    VeloLog.w("VeloTranslator", "Primary endpoint: " + e.getMessage(), null);
                                }
                            }
                            if (body == null) {
                                body = post(ENDPOINT_FALLBACK + tlq, form, userAgent);
                            }
                            List<String> outList = parseResponse(body, texts.size(), lang);
                            if (outList.size() == texts.size()) {
                                result = toJsonArray(outList);
                            } else {
                                VeloLog.w("VeloTranslator", "Batch " + batchId + " size mismatch " + outList.size()
                                        + "/" + texts.size(), null);
                            }
                        }
                    } catch (Exception e) {
                        VeloLog.w("VeloTranslator", "Batch " + batchId + " failed: " + e.getClass().getSimpleName()
                                + " " + e.getMessage(), null);
                    }
                    deliver(gen, batchId, result, lang[0]);
                }
            });
        }

        private void deliver(final int gen, final int batchId, final String json, final String lang) {
            main.post(new Runnable() {
                @Override
                public void run() {
                    WebView wv = viewRef.get();
                    if (wv == null || gen != generation) {
                        return;
                    }
                    if (json == null) {
                        wv.evaluateJavascript("window.__veloTr&&window.__veloTr.fail(" + batchId + ");", null);
                        if (failures.incrementAndGet() >= 6 && !reportedFailure && !reportedLang && listener != null) {
                            reportedFailure = true;
                            listener.onTranslateFailed(wv);
                        }
                        return;
                    }
                    wv.evaluateJavascript("window.__veloTr&&window.__veloTr.apply(" + batchId + "," + json + ");", null);
                    if (!reportedLang && lang != null && listener != null) {
                        reportedLang = true;
                        listener.onSourceLanguage(wv, lang);
                    }
                }
            });
        }
    }

    static final String DEFAULT_UA = "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36";

    private static String post(String url, String form, String userAgent) throws java.io.IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("User-Agent", userAgent != null ? userAgent : DEFAULT_UA);
            c.setConnectTimeout(10000);
            c.setReadTimeout(15000);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded;charset=UTF-8");
            byte[] payload = form.getBytes(StandardCharsets.UTF_8);
            c.setFixedLengthStreamingMode(payload.length);
            OutputStream os = c.getOutputStream();
            os.write(payload);
            os.close();
            int code = c.getResponseCode();
            if (code != 200) {
                throw new java.io.IOException("HTTP " + code);
            }
            InputStream is = c.getInputStream();
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) > 0) {
                bos.write(buf, 0, n);
                if (bos.size() > 4 * 1024 * 1024) {
                    throw new java.io.IOException("Response too large");
                }
            }
            is.close();
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            c.disconnect();
        }
    }

    /**
     * Page-side translator (idempotent). Only text nodes and a few text attributes are changed; no innerHTML.
     * Walks open shadow roots and same-origin iframes, retries failed batches with back-off (splitting them),
     * and keeps translating content the page adds later.
     */
    public static String buildPageScript(String token) {
        return "(function(){if(window.__veloTr)return;"
                + "var TOKEN='" + token + "',B=window." + BRIDGE_NAME + ";if(!B)return;"
                + "var MAXC=" + MAX_BATCH_CHARS + ",MAXN=50,active=false,tl='vi',seq=0,pend={},q=[],inflight=0,touched=[],"
                + "roots=[],timer=0,cool=0,coolT=0;"
                + "var SKIP={SCRIPT:1,STYLE:1,NOSCRIPT:1,CODE:1,PRE:1,TEXTAREA:1,SELECT:1,OPTION:1,SVG:1,MATH:1,KBD:1,SAMP:1,TEMPLATE:1,CANVAS:1,VIDEO:1,AUDIO:1};"
                + "var LET=/[A-Za-z\\u00C0-\\u024F\\u0370-\\u03FF\\u0400-\\u04FF\\u0590-\\u06FF\\u0E00-\\u0E7F\\u3040-\\u30FF\\u3400-\\u9FFF\\uAC00-\\uD7AF]/;"
                + "function rej(e){if(SKIP[e.tagName])return true;if(e.isContentEditable)return true;"
                + "var t=e.getAttribute('translate');if(t==='no')return true;var c=e.className;"
                + "if(typeof c==='string'&&c.indexOf('notranslate')>=0)return true;return false;}"
                // attribute wrapper behaves like a text node (nodeValue get/set)
                + "function attr(el,a){var k='__veloA_'+a;if(el[k])return el[k];"
                + "var w={get nodeValue(){return el.getAttribute(a)||'';},set nodeValue(v){el.setAttribute(a,v);}};el[k]=w;return w;}"
                + "function want(n){var v=n.nodeValue;if(!v||!LET.test(v))return false;"
                + "if(n.__veloTrV!==undefined&&v===n.__veloTrV)return false;if(n.__veloTrQ===v)return false;return true;}"
                + "var batch,chars;function add(n){var v=n.nodeValue,tr=v.trim();if(!tr)return;"
                + "if(n.__veloTrV!==undefined&&v!==n.__veloTrV){n.__veloOrig=v;}"
                + "n.__veloTrQ=v;batch.push(n);chars+=tr.length;"
                + "if(batch.length>=MAXN||chars>=MAXC){q.push(batch);batch=[];chars=0;}}"
                + "function walk(root){if(!root)return;var w=document.createTreeWalker(root,5,{acceptNode:function(n){"
                + "if(n.nodeType===1)return rej(n)?2:3;return want(n)?1:2;}});var n;"
                + "while((n=w.nextNode())){if(n.nodeType===3){add(n);continue;}"
                + "if(n.shadowRoot){watch(n.shadowRoot);walk(n.shadowRoot);}"
                + "if(n.tagName==='IFRAME'){try{var d=n.contentDocument;if(d&&d.body){watch(d.documentElement);walk(d.body);}}catch(e){}continue;}"
                + "if(n.hasAttribute('placeholder')){var p=attr(n,'placeholder');if(want(p))add(p);}"
                + "if(n.tagName==='INPUT'&&/^(button|submit|reset)$/i.test(n.type)&&n.value){var b=attr(n,'value');if(want(b))add(b);}"
                + "if(n.hasAttribute('title')){var ti=attr(n,'title');if(want(ti))add(ti);}}}"
                + "function collect(){batch=[];chars=0;walk(document.body);if(batch.length)q.push(batch);batch=[];pump();}"
                + "function pump(){var now=Date.now();if(now<cool){if(!coolT)coolT=setTimeout(function(){coolT=0;pump();},cool-now+20);return;}"
                + "while(active&&inflight<3&&q.length){var b=q.shift(),id=++seq,texts=[];"
                + "for(var i=0;i<b.length;i++)texts.push(b[i].nodeValue.trim().slice(0,MAXC));"
                + "pend[id]=b;inflight++;try{B.request(TOKEN,id,JSON.stringify(texts),tl);}catch(e){inflight--;delete pend[id];}}}"
                + "function apply(id,arr){var b=pend[id];delete pend[id];inflight=Math.max(0,inflight-1);"
                + "if(b&&active&&arr){for(var i=0;i<b.length&&i<arr.length;i++){var n=b[i],v=n.nodeValue;"
                + "if(v!==n.__veloTrQ||typeof arr[i]!=='string')continue;"
                + "var lead=v.match(/^\\s*/)[0],trail=v.match(/\\s*$/)[0];"
                + "if(n.__veloOrig===undefined){n.__veloOrig=v;touched.push(n);}"
                + "var out=lead+arr[i]+trail;n.__veloTrV=out;n.nodeValue=out;}}pump();}"
                // failed batch: back off, retry up to 4 times, split big batches in two
                + "function fail(id){var b=pend[id];delete pend[id];inflight=Math.max(0,inflight-1);"
                + "if(b&&active){var t=(b.__tries||0)+1;if(t<=4){var parts=(t>=2&&b.length>1)?[b.slice(0,b.length>>1),b.slice(b.length>>1)]:[b];"
                + "for(var k=parts.length-1;k>=0;k--){parts[k].__tries=t;q.unshift(parts[k]);}"
                + "cool=Math.max(cool,Date.now()+800*t*t);}"
                + "}pump();}"
                + "var obs=null;function watch(r){if(!obs||!r||r.__veloObs)return;r.__veloObs=1;roots.push(r);"
                + "obs.observe(r,{childList:true,subtree:true,characterData:true});}"
                + "function observe(){if(obs||!window.MutationObserver)return;obs=new MutationObserver(function(){"
                + "if(!active||timer)return;timer=setTimeout(function(){timer=0;if(active)collect();},600);});"
                + "watch(document.documentElement);}"
                + "function start(lang){tl=lang||'vi';if(active){restore(true);}active=true;"
                + "observe();collect();}"
                + "function restore(keep){active=false;q=[];pend={};inflight=0;cool=0;"
                + "if(obs&&!keep){obs.disconnect();obs=null;for(var j=0;j<roots.length;j++)roots[j].__veloObs=0;roots=[];}"
                + "for(var i=0;i<touched.length;i++){var n=touched[i];if(n.__veloOrig!==undefined&&n.nodeValue===n.__veloTrV)n.nodeValue=n.__veloOrig;"
                + "n.__veloOrig=undefined;n.__veloTrV=undefined;n.__veloTrQ=undefined;}touched=[];}"
                + "window.__veloTr={start:start,restore:function(){restore(false);},apply:apply,fail:fail};})()";
    }
}
