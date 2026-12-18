package com.velo.browser;

import android.net.http.SslCertificate;
import android.os.Bundle;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSession;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;

/**
 * Keeps the page's own {@code X-Requested-With} value on same-origin XHRs.
 *
 * <p>Android WebView stamps the app package name ({@code X-Requested-With: com.velo.browser}) on every
 * request that does not carry the header already (a value the page sets on its XHR is kept; since 1.2.4
 * such XHRs are no longer relayed). The opt-out
 * ({@code setRequestedWithHeaderOriginAllowList}) became a no-op when Chromium ended the removal trial, so
 * sites that check the header (anti-bot readers, Laravel/Rails "is ajax" checks) reject Velo, e.g. a novel
 * reader answering "Lỗi không xác định ... mã báo lỗi:4005".
 *
 * <p>A document-start shim notes the value the page sets (if any). On {@code send()} of an async same-origin
 * XHR with a text body it hands method/body/value to this bridge and tags the request with a one-time id
 * header; {@code shouldInterceptRequest} then performs that request itself (cookies from CookieManager,
 * Set-Cookie written back) with exactly the page's header, or none when the page set none, so the WebView
 * never adds the package name. (STV sends its chapter request without the header once a session exists and
 * rejects any value there.) Anything unusual
 * (binary bodies, sync XHR, cross-origin, network error before a response) falls back to the normal WebView
 * request.
 */
public final class VeloXhrRelay {

    private static final String TAG = "VeloXhrRelay";
    public static final String JS_NAME = "__veloXhrRelay";
    public static final String ID_HEADER = "X-Velo-Relay";
    static final int MAX_PENDING = 64;
    static final long PENDING_TTL_MS = 60_000L;
    static final int MAX_BODY_CHARS = 2 * 1024 * 1024;
    static final int MAX_REDIRECTS = 5;

    /** Request headers never copied from the WebView request (set here or by the HTTP stack). */
    static final Set<String> SKIP_REQUEST_HEADERS = new HashSet<String>(Arrays.asList(
            "x-velo-relay", "x-requested-with", "cookie", "host", "content-length", "connection",
            "accept-encoding", "transfer-encoding", "keep-alive", "upgrade", "te", "proxy-connection"));
    /** Response headers dropped: the body handed to WebView is already decoded and unframed. */
    static final Set<String> SKIP_RESPONSE_HEADERS = new HashSet<String>(Arrays.asList(
            "content-encoding", "content-length", "transfer-encoding", "connection", "keep-alive", "set-cookie",
            "set-cookie2"));

    /**
     * Shim installed at document start in every frame. Wraps open/setRequestHeader/send and keeps
     * {@code toString()} of the wrappers identical to the native functions (some sites check it).
     */
    public static final String SHIM_JS = "(function(){try{if(window.__veloXrwHook)return;window.__veloXrwHook=1;"
            + "var B=window." + JS_NAME + ";if(!B||!B.put||!window.XMLHttpRequest)return;"
            + "var P=XMLHttpRequest.prototype,O=P.open,S=P.setRequestHeader,D=P.send;"
            + "var K=typeof WeakMap==='function'?new WeakMap():null;if(!K)return;"
            + "var FTS=Function.prototype.toString;"
            + "function nat(w,o){try{Object.defineProperty(w,'name',{value:o.name});}catch(e){}"
            + "try{Object.defineProperty(w,'length',{value:o.length});}catch(e){}"
            + "try{Object.defineProperty(w,'toString',{value:function toString(){return FTS.call(o);},"
            + "writable:true,configurable:true,enumerable:false});}catch(e){}return w;}"
            + "var o2=function open(m,u){var a=arguments.length<3||!!arguments[2];"
            + "K.set(this,{m:String(m||'GET'),u:u,a:a,x:null});return O.apply(this,arguments);};"
            + "var s2=function setRequestHeader(n,v){var st=K.get(this);"
            + "if(st&&String(n).toLowerCase()==='x-requested-with')st.x=String(v);return S.apply(this,arguments);};"
            + "var d2=function send(b){var st=K.get(this);try{if(st&&st.a){"
            + "var u=new URL(String(st.u),location.href);"
            + "var to=null;try{to=window.top.location.origin;}catch(e){}"
            + "if(u.origin===location.origin&&u.origin===to&&(u.protocol==='https:'||u.protocol==='http:')"
            // 1.2.8: never the site's bot check (Cloudflare answers only the browser's own connection)
            + "&&u.pathname.indexOf('/cdn-cgi/')!==0){"
            + "var body=null,ct='',ok=true;"
            + "if(b===undefined||b===null){body=null;}"
            + "else if(typeof b==='string'){body=b;ct='text/plain;charset=UTF-8';}"
            + "else if(typeof URLSearchParams!=='undefined'&&b instanceof URLSearchParams){body=b.toString();"
            + "ct='application/x-www-form-urlencoded;charset=UTF-8';}"
            + "else{ok=false;}"
            // 1.2.4: a value the page set itself is kept by WebView (it only adds the package name when the
            // header is absent), so those XHRs stay on the fast WebView path; only header-less ones relay.
            + "if(ok&&st.x===null&&(body===null||body.length<=" + MAX_BODY_CHARS + ")){"
            + "var id=B.put(st.m,u.href.split('#')[0],body===null?'':body,body!==null,st.x===null?'':st.x,ct,location.href);"
            + "if(id)S.call(this,'" + ID_HEADER + "',id);}}}}catch(e){}"
            + "return D.apply(this,arguments);};"
            + "P.open=nat(o2,O);P.setRequestHeader=nat(s2,S);P.send=nat(d2,D);"
            + VeloPageGuard.onCheckPage("function(){P.open=O;P.setRequestHeader=S;P.send=D;}")
            + "}catch(e){}})();";

    /** One XHR the page is about to send. */
    static final class Pending {
        final String method;
        final String url;
        final String body;
        final boolean hasBody;
        final String requestedWith;
        final String defaultContentType;
        final String referrer;
        final long createdMs;

        Pending(String method, String url, String body, boolean hasBody, String requestedWith,
                String defaultContentType, String referrer, long createdMs) {
            this.method = method;
            this.url = url;
            this.body = body;
            this.hasBody = hasBody;
            this.requestedWith = requestedWith;
            this.defaultContentType = defaultContentType;
            this.referrer = referrer;
            this.createdMs = createdMs;
        }
    }

    /** Response of a relayed request (pure Java, turned into a WebResourceResponse on Android). */
    static final class Result {
        int status;
        String reason;
        String finalUrl;
        final Map<String, String> headers = new LinkedHashMap<String, String>();
        final List<String> setCookies = new ArrayList<String>();
        InputStream body;
    }

    /** Receives Set-Cookie headers of every hop (CookieManager on Android). */
    interface CookieJar {
        String cookiesFor(String url);

        void store(String url, String setCookie);
    }

    private static final Map<String, Pending> PENDING = new ConcurrentHashMap<String, Pending>();
    private static final SecureRandom RNG = new SecureRandom();
    /** host -> SHA-256 of the leaf certificate the user accepted in the WebView ("Vẫn tiếp tục"). */
    private static final Map<String, Set<String>> ACCEPTED_CERTS = new ConcurrentHashMap<String, Set<String>>();

    private VeloXhrRelay() {
    }

    public static Object bridge() {
        return new Js();
    }

    /** JavaScript side; registered on every tab WebView. */
    static final class Js {
        @JavascriptInterface
        public String put(String method, String url, String body, boolean hasBody, String requestedWith,
                          String defaultContentType, String referrer) {
            return register(method, url, body, hasBody, requestedWith, defaultContentType, referrer,
                    System.currentTimeMillis());
        }
    }

    static String register(String method, String url, String body, boolean hasBody, String requestedWith,
                           String defaultContentType, String referrer, long nowMs) {
        if (method == null || url == null || requestedWith == null) {
            return "";
        }
        String m = method.trim().toUpperCase(Locale.US);
        if (!isRelayableMethod(m) || !(url.startsWith("https://") || url.startsWith("http://"))) {
            return "";
        }
        if (body != null && body.length() > MAX_BODY_CHARS) {
            return "";
        }
        if (isDirectHost(url)) {
            return ""; // 1.1.6: big app sites ignore the header; their XHRs keep the fast WebView path
        }
        if (requestedWith.indexOf('\r') >= 0 || requestedWith.indexOf('\n') >= 0 || requestedWith.length() > 256) {
            return "";
        }
        prune(nowMs);
        if (PENDING.size() >= MAX_PENDING) {
            return "";
        }
        byte[] raw = new byte[12];
        RNG.nextBytes(raw);
        String id = hex(raw);
        PENDING.put(id, new Pending(m, url, hasBody && body != null ? body : null, hasBody && body != null,
                requestedWith, defaultContentType == null ? "" : defaultContentType,
                referrer == null ? "" : referrer, nowMs));
        return id;
    }

    /**
     * (1.1.6) Large sites that never check X-Requested-With and send many XHRs (feeds, video, maps):
     * relaying them only costs HTTP/2 / QUIC and the WebView cache, so they always go direct.
     */
    static final String[] DIRECT_HOSTS = {
            "google.com", "admob.com", "youtube.com", "googlevideo.com", "gstatic.com", "googleapis.com",
            "apple.com", "icloud.com", "microsoft.com", "live.com", "microsoftonline.com",
            "facebook.com", "messenger.com", "instagram.com", "threads.net", "tiktok.com",
            "x.com", "twitter.com", "reddit.com", "zalo.me", "shopee.vn", "lazada.vn", "tiki.vn",
            "wikipedia.org", "github.com", "netflix.com", "spotify.com"};

    static boolean isDirectHost(String url) {
        String o = origin(url);
        if (o == null) {
            return false;
        }
        String h = o.substring(o.indexOf("://") + 3);
        int colon = h.indexOf(':');
        if (colon >= 0) {
            h = h.substring(0, colon);
        }
        for (String d : DIRECT_HOSTS) {
            if (h.equals(d) || h.endsWith("." + d)) {
                return true;
            }
        }
        return false;
    }

    static boolean isRelayableMethod(String m) {
        return "GET".equals(m) || "POST".equals(m) || "PUT".equals(m) || "PATCH".equals(m)
                || "DELETE".equals(m) || "HEAD".equals(m) || "OPTIONS".equals(m);
    }

    static void prune(long nowMs) {
        for (Iterator<Map.Entry<String, Pending>> it = PENDING.entrySet().iterator(); it.hasNext(); ) {
            if (nowMs - it.next().getValue().createdMs > PENDING_TTL_MS) {
                it.remove();
            }
        }
    }

    static int pendingCount() {
        return PENDING.size();
    }

    /** Removes and returns the pending XHR for {@code id} when it matches the intercepted request. */
    static Pending take(String id, String method, String url, String pageUrl, long nowMs) {
        if (id == null || id.isEmpty()) {
            return null;
        }
        Pending p = PENDING.remove(id.trim());
        if (p == null || nowMs - p.createdMs > PENDING_TTL_MS) {
            return null;
        }
        if (method != null && !p.method.equalsIgnoreCase(method)) {
            return null;
        }
        if (url == null || !stripFragment(url).equals(stripFragment(p.url))) {
            return null;
        }
        // Only the tab's own origin: a page could register a body for another site, but its request
        // there is never answered with that site's cookies by us.
        String o = origin(url);
        if (o == null || !o.equals(origin(pageUrl))) {
            return null;
        }
        return p;
    }

    static String stripFragment(String u) {
        int h = u.indexOf('#');
        return h >= 0 ? u.substring(0, h) : u;
    }

    /** scheme://host[:port] with default ports dropped; null for non-http(s) or broken URLs. */
    static String origin(String url) {
        if (url == null) {
            return null;
        }
        try {
            URI u = new URI(url);
            String s = u.getScheme();
            String h = u.getHost();
            if (s == null || h == null) {
                return null;
            }
            s = s.toLowerCase(Locale.US);
            if (!"http".equals(s) && !"https".equals(s)) {
                return null;
            }
            int port = u.getPort();
            if (port == ("https".equals(s) ? 443 : 80)) {
                port = -1;
            }
            return s + "://" + h.toLowerCase(Locale.US) + (port > 0 ? ":" + port : "");
        } catch (Exception e) {
            return null;
        }
    }

    static String headerValue(Map<String, String> headers, String name) {
        if (headers == null) {
            return null;
        }
        for (Map.Entry<String, String> e : headers.entrySet()) {
            if (e.getKey() != null && e.getKey().equalsIgnoreCase(name)) {
                return e.getValue();
            }
        }
        return null;
    }

    /** Headers sent by the relay: the WebView request's headers plus page value, cookies, Origin, Referer. */
    static Map<String, String> buildRequestHeaders(Pending p, Map<String, String> webViewHeaders,
                                                   String userAgent, String cookies, String targetUrl) {
        Map<String, String> out = new LinkedHashMap<String, String>();
        if (webViewHeaders != null) {
            for (Map.Entry<String, String> e : webViewHeaders.entrySet()) {
                String k = e.getKey();
                if (k == null || e.getValue() == null || SKIP_REQUEST_HEADERS.contains(k.toLowerCase(Locale.US))) {
                    continue;
                }
                out.put(k, e.getValue());
            }
        }
        // Exactly what the page set; nothing when it set none (as in a normal browser).
        if (!p.requestedWith.isEmpty()) {
            out.put("X-Requested-With", p.requestedWith);
        }
        if (headerValue(out, "User-Agent") == null && userAgent != null && !userAgent.isEmpty()) {
            out.put("User-Agent", userAgent);
        }
        if (headerValue(out, "Accept") == null) {
            out.put("Accept", "*/*");
        }
        if (headerValue(out, "Referer") == null && !p.referrer.isEmpty()
                && !(p.referrer.startsWith("https:") && targetUrl.startsWith("http:"))) {
            out.put("Referer", stripFragment(p.referrer));
        }
        boolean sendsOrigin = !"GET".equals(p.method) && !"HEAD".equals(p.method);
        if (sendsOrigin && headerValue(out, "Origin") == null) {
            String o = origin(targetUrl);
            if (o != null) {
                out.put("Origin", o);
            }
        }
        if (p.hasBody && headerValue(out, "Content-Type") == null && !p.defaultContentType.isEmpty()) {
            out.put("Content-Type", p.defaultContentType);
        }
        if (cookies != null && !cookies.isEmpty()) {
            out.put("Cookie", cookies);
        }
        return out;
    }

    /** Method of the next hop, as browsers do: 303 always GET, 301/302 turn POST into GET. */
    static String redirectMethod(int status, String method) {
        if (status == 303 && !"HEAD".equals(method)) {
            return "GET";
        }
        if ((status == 301 || status == 302) && "POST".equals(method)) {
            return "GET";
        }
        return method;
    }

    static boolean isRedirect(int status) {
        return status == 301 || status == 302 || status == 303 || status == 307 || status == 308;
    }

    /** WebResourceResponse refuses 3xx and codes outside 100..599. */
    static int webViewStatus(int status) {
        if (status < 100 || status > 599 || (status >= 300 && status <= 399)) {
            return 502;
        }
        return status;
    }

    /** Reason phrase WebResourceResponse accepts (non-empty printable ASCII). */
    static String safeReason(String reason, int status) {
        if (reason != null) {
            String r = reason.trim();
            boolean ok = !r.isEmpty();
            for (int i = 0; ok && i < r.length(); i++) {
                char c = r.charAt(i);
                ok = c >= 0x20 && c < 0x7f;
            }
            if (ok) {
                return r;
            }
        }
        return status >= 200 && status < 300 ? "OK" : (status == 502 ? "Bad Gateway" : "Error");
    }

    /** {mimeType, charset} of a Content-Type header (charset may be null). */
    static String[] parseContentType(String ct) {
        if (ct == null || ct.trim().isEmpty()) {
            return new String[]{"application/octet-stream", null};
        }
        String[] parts = ct.split(";");
        String mime = parts[0].trim().toLowerCase(Locale.US);
        String charset = null;
        for (int i = 1; i < parts.length; i++) {
            String p = parts[i].trim();
            if (p.toLowerCase(Locale.US).startsWith("charset=")) {
                charset = p.substring(8).trim().replace("\"", "");
            }
        }
        return new String[]{mime.isEmpty() ? "application/octet-stream" : mime, charset};
    }

    /**
     * Performs the XHR (following redirects like a browser). Pure java.net: unit-tested on localhost.
     * Returns null when no HTTP response could be obtained, so the caller lets WebView try instead.
     */
    static Result execute(Pending p, Map<String, String> webViewHeaders, String userAgent, CookieJar jar) {
        String url = p.url;
        String method = p.method;
        boolean withBody = p.hasBody;
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            HttpURLConnection c = null;
            try {
                java.net.Proxy viaUnblock = VeloUnblock.proxyFor(UrlClassifier.extractHost(url)); // 1.2.8
                c = (HttpURLConnection) (viaUnblock != null ? new URL(url).openConnection(viaUnblock)
                        : new URL(url).openConnection());
                if (c instanceof HttpsURLConnection) {
                    applyAcceptedCertificate((HttpsURLConnection) c, hostOf(url));
                }
                c.setInstanceFollowRedirects(false);
                c.setUseCaches(false);
                c.setConnectTimeout(20_000);
                c.setReadTimeout(300_000);
                c.setRequestMethod(method);
                String cookies = jar != null ? jar.cookiesFor(url) : null;
                Pending hopReq = new Pending(method, url, withBody ? p.body : null, withBody, p.requestedWith,
                        p.defaultContentType, p.referrer, p.createdMs);
                Map<String, String> h = buildRequestHeaders(hopReq, hop == 0 ? webViewHeaders
                        : withoutBodyHeaders(webViewHeaders, withBody), userAgent, cookies, url);
                for (Map.Entry<String, String> e : h.entrySet()) {
                    c.setRequestProperty(e.getKey(), e.getValue());
                }
                if (withBody) {
                    byte[] bytes = p.body.getBytes(StandardCharsets.UTF_8);
                    c.setDoOutput(true);
                    c.setFixedLengthStreamingMode(bytes.length);
                    OutputStream os = c.getOutputStream();
                    try {
                        os.write(bytes);
                    } finally {
                        os.close();
                    }
                }
                int status = c.getResponseCode();
                List<String> setCookies = new ArrayList<String>();
                for (Map.Entry<String, List<String>> e : c.getHeaderFields().entrySet()) {
                    if (e.getKey() != null && (e.getKey().equalsIgnoreCase("Set-Cookie")
                            || e.getKey().equalsIgnoreCase("Set-Cookie2"))) {
                        setCookies.addAll(e.getValue());
                    }
                }
                if (jar != null) {
                    for (String sc : setCookies) {
                        jar.store(url, sc);
                    }
                }
                String location = c.getHeaderField("Location");
                if (isRedirect(status) && location != null && hop < MAX_REDIRECTS) {
                    String next = new URL(new URL(url), location).toString();
                    if (!(next.startsWith("https://") || next.startsWith("http://"))) {
                        break;
                    }
                    String nm = redirectMethod(status, method);
                    if (!nm.equals(method)) {
                        withBody = false;
                    }
                    method = nm;
                    drain(c);
                    c.disconnect();
                    url = next;
                    continue;
                }
                Result r = new Result();
                r.status = status;
                r.reason = c.getResponseMessage();
                r.finalUrl = url;
                r.setCookies.addAll(setCookies);
                for (Map.Entry<String, List<String>> e : c.getHeaderFields().entrySet()) {
                    if (e.getKey() == null || SKIP_RESPONSE_HEADERS.contains(e.getKey().toLowerCase(Locale.US))) {
                        continue;
                    }
                    r.headers.put(e.getKey(), join(e.getValue()));
                }
                InputStream in;
                try {
                    in = status >= 400 ? c.getErrorStream() : c.getInputStream();
                } catch (IOException e) {
                    in = c.getErrorStream();
                }
                r.body = "HEAD".equals(method) || in == null ? new ByteArrayInputStream(new byte[0]) : in;
                return r;
            } catch (Exception e) {
                if (c != null) {
                    c.disconnect();
                }
                logWarn("relay failed for " + url, e);
                return null;
            }
        }
        Result r = new Result();
        r.status = 502;
        r.reason = "Bad Gateway";
        r.finalUrl = url;
        r.body = new ByteArrayInputStream(new byte[0]);
        return r;
    }

    private static Map<String, String> withoutBodyHeaders(Map<String, String> h, boolean keepBody) {
        if (h == null || keepBody) {
            return h;
        }
        Map<String, String> out = new LinkedHashMap<String, String>();
        for (Map.Entry<String, String> e : h.entrySet()) {
            if (e.getKey() != null && !e.getKey().equalsIgnoreCase("Content-Type")) {
                out.put(e.getKey(), e.getValue());
            }
        }
        return out;
    }

    private static void drain(HttpURLConnection c) {
        try {
            InputStream in = c.getInputStream();
            byte[] buf = new byte[4096];
            int total = 0;
            int n;
            while (total < 65536 && (n = in.read(buf)) > 0) {
                total += n;
            }
            in.close();
        } catch (Exception skip) {
            // redirect bodies are irrelevant
        }
    }

    private static String join(List<String> values) {
        StringBuilder sb = new StringBuilder();
        for (String v : values) {
            if (v == null) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(", ");
            }
            sb.append(v);
        }
        return sb.toString();
    }

    static String hostOf(String url) {
        try {
            String h = new URI(url).getHost();
            return h == null ? "" : h.toLowerCase(Locale.US);
        } catch (Exception e) {
            return "";
        }
    }

    // ---- certificates the user accepted in the WebView -------------------------------------------------

    /** Remembers the leaf certificate the user chose to trust for {@code host} ("Vẫn tiếp tục"). */
    public static void rememberAcceptedCertificate(String url, SslCertificate cert) {
        if (cert == null) {
            return;
        }
        try {
            Bundle b = SslCertificate.saveState(cert);
            byte[] der = b != null ? b.getByteArray("x509-certificate") : null;
            rememberAcceptedCertificateDer(hostOf(url), der);
        } catch (RuntimeException e) {
            logWarn("cannot read accepted certificate", e);
        }
    }

    static void rememberAcceptedCertificateDer(String host, byte[] der) {
        if (host == null || host.isEmpty() || der == null || der.length == 0) {
            return;
        }
        Set<String> s = ACCEPTED_CERTS.get(host);
        if (s == null) {
            s = Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
            Set<String> prev = ((ConcurrentHashMap<String, Set<String>>) ACCEPTED_CERTS).putIfAbsent(host, s);
            if (prev != null) {
                s = prev;
            }
        }
        s.add(sha256(der));
    }

    /** The user chose "Vẫn tiếp tục" past a certificate error for this page's host (menu site card). */
    public static boolean hasAcceptedCertificate(String url) {
        String h = hostOf(url);
        return h != null && !h.isEmpty() && ACCEPTED_CERTS.containsKey(h);
    }

    static boolean isAcceptedCertificate(String host, X509Certificate leaf) {
        Set<String> s = ACCEPTED_CERTS.get(host == null ? "" : host.toLowerCase(Locale.US));
        if (s == null || leaf == null) {
            return false;
        }
        try {
            return s.contains(sha256(leaf.getEncoded()));
        } catch (Exception e) {
            return false;
        }
    }

    /** Normal validation, except the exact certificate the user accepted for this host is trusted too. */
    private static void applyAcceptedCertificate(HttpsURLConnection c, final String host) throws Exception {
        if (!ACCEPTED_CERTS.containsKey(host)) {
            return;
        }
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init((java.security.KeyStore) null);
        X509TrustManager sys = null;
        for (TrustManager tm : tmf.getTrustManagers()) {
            if (tm instanceof X509TrustManager) {
                sys = (X509TrustManager) tm;
                break;
            }
        }
        final X509TrustManager system = sys;
        X509TrustManager pinned = new X509TrustManager() {
            @Override
            public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
                if (system == null) {
                    throw new CertificateException("no trust manager");
                }
                system.checkClientTrusted(chain, authType);
            }

            @Override
            public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
                if (chain != null && chain.length > 0 && isAcceptedCertificate(host, chain[0])) {
                    return;
                }
                if (system == null) {
                    throw new CertificateException("no trust manager");
                }
                system.checkServerTrusted(chain, authType);
            }

            @Override
            public X509Certificate[] getAcceptedIssuers() {
                return system != null ? system.getAcceptedIssuers() : new X509Certificate[0];
            }
        };
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(null, new TrustManager[]{pinned}, null);
        c.setSSLSocketFactory(ctx.getSocketFactory());
        final HostnameVerifier def = HttpsURLConnection.getDefaultHostnameVerifier();
        c.setHostnameVerifier(new HostnameVerifier() {
            @Override
            public boolean verify(String hostname, SSLSession session) {
                try {
                    java.security.cert.Certificate[] peer = session.getPeerCertificates();
                    if (peer.length > 0 && peer[0] instanceof X509Certificate
                            && isAcceptedCertificate(hostname, (X509Certificate) peer[0])) {
                        return true;
                    }
                } catch (Exception skip) {
                    // fall through to the normal check
                }
                return def.verify(hostname, session);
            }
        });
    }

    // ---- Android glue ---------------------------------------------------------------------------------

    /**
     * Called from shouldInterceptRequest (background thread). Returns the relayed response, or null to let
     * WebView load the request itself.
     */
    public static WebResourceResponse maybeRelay(WebResourceRequest request, String pageUrl, String userAgent) {
        if (request == null || request.getUrl() == null || request.isForMainFrame()) {
            return null;
        }
        if (PENDING.isEmpty()) {
            return null; // 1.3.0: the page registers a relay before sending it; most requests skip the header copy
        }
        Map<String, String> headers = request.getRequestHeaders();
        String id = headerValue(headers, ID_HEADER);
        if (id == null) {
            return null;
        }
        String url = request.getUrl().toString();
        Pending p = take(id, request.getMethod(), url, pageUrl, System.currentTimeMillis());
        if (p == null) {
            return null;
        }
        Result r = execute(p, headers, userAgent, new CookieJar() {
            @Override
            public String cookiesFor(String u) {
                try {
                    return CookieManager.getInstance().getCookie(u);
                } catch (RuntimeException e) {
                    return null;
                }
            }

            @Override
            public void store(String u, String setCookie) {
                try {
                    CookieManager.getInstance().setCookie(u, setCookie);
                } catch (RuntimeException skip) {
                    // cookie store unavailable
                }
            }
        });
        if (r == null) {
            return null;
        }
        if (!r.setCookies.isEmpty()) {
            try {
                CookieManager.getInstance().flush();
            } catch (RuntimeException skip) {
                // best effort
            }
        }
        String[] ct = parseContentType(headerValue(r.headers, "Content-Type"));
        int status = webViewStatus(r.status);
        WebResourceResponse resp = new WebResourceResponse(ct[0], ct[1], r.body);
        resp.setStatusCodeAndReasonPhrase(status, safeReason(status == r.status ? r.reason : null, status));
        resp.setResponseHeaders(r.headers);
        return resp;
    }

    // ---- helpers --------------------------------------------------------------------------------------

    static String sha256(byte[] data) {
        try {
            return hex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (Exception e) {
            return "";
        }
    }

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) {
            sb.append(Character.forDigit((x >> 4) & 0xf, 16)).append(Character.forDigit(x & 0xf, 16));
        }
        return sb.toString();
    }

    private static void logWarn(String msg, Exception e) {
        try {
            VeloLog.w(TAG, msg, e);
        } catch (Throwable noLog) {
            // unit tests run without android.util.Log
        }
    }
}
