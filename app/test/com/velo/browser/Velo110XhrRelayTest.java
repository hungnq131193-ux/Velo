package com.velo.browser;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 1.1.0: same-origin XHRs keep the page's X-Requested-With (WebView would send the package name, which
 * sites such as the STV reader reject with "mã báo lỗi:4005"). Real HTTP on a localhost socket server.
 */
public class Velo110XhrRelayTest {

    /** Raw requests the server saw (request line + headers + body). */
    static final List<String> seen = Collections.synchronizedList(new ArrayList<String>());

    public static void main(String[] args) throws Exception {
        // The desktop JDK refuses to send "Origin" unless allowed; Android's HTTP stack has no such list.
        System.setProperty("sun.net.http.allowRestrictedHeaders", "true");
        final ServerSocket ss = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
        Thread acceptor = new Thread(new Runnable() {
            @Override
            public void run() {
                while (!ss.isClosed()) {
                    try {
                        final Socket s = ss.accept();
                        Thread t = new Thread(new Runnable() {
                            @Override
                            public void run() {
                                serve(s);
                            }
                        });
                        t.setDaemon(true);
                        t.start();
                    } catch (java.io.IOException closed) {
                        return;
                    }
                }
            }
        });
        acceptor.setDaemon(true);
        acceptor.start();
        String base = "http://127.0.0.1:" + ss.getLocalPort();
        try {
            pureLogic(base);
            relayPost(base);
            relayWithoutHeader(base);
            relayRedirect(base);
            relayErrorStatus(base);
            relayNetworkFailure();
            shimContract();
            activityWiring();
        } finally {
            ss.close();
        }
        System.out.println("Velo110XhrRelayTest: all assertions passed");
    }

    static void pureLogic(String base) {
        long now = 1_000_000L;
        String page = base + "/truyen/qidian/1/1/2/";
        // origin / same-origin rules
        assert "https://a.com".equals(VeloXhrRelay.origin("https://A.com:443/x?y#z"));
        assert "http://a.com:8080".equals(VeloXhrRelay.origin("http://a.com:8080/"));
        assert VeloXhrRelay.origin("blob:https://a.com/1") == null;
        assert VeloXhrRelay.origin("javascript:alert(1)") == null;

        // register -> take is single use and must match method + URL + tab origin
        String id = VeloXhrRelay.register("post", base + "/index.php?a=1", "x=1", true, "XmlHttpRequest",
                "", page, now);
        assert id.length() == 24 : id;
        assert VeloXhrRelay.take(id, "GET", base + "/index.php?a=1", page, now) == null : "method mismatch";
        id = VeloXhrRelay.register("POST", base + "/index.php?a=1", "x=1", true, "XmlHttpRequest", "", page, now);
        assert VeloXhrRelay.take(id, "POST", base + "/index.php?a=2", page, now) == null : "url mismatch";
        id = VeloXhrRelay.register("POST", base + "/index.php?a=1", "x=1", true, "XmlHttpRequest", "", page, now);
        assert VeloXhrRelay.take(id, "POST", base + "/index.php?a=1", "https://evil.example/", now) == null
                : "other tab origin must never be relayed";
        id = VeloXhrRelay.register("POST", base + "/index.php?a=1", "x=1", true, "XmlHttpRequest", "", page, now);
        assert VeloXhrRelay.take(id, "POST", base + "/index.php?a=1#f", page, now + VeloXhrRelay.PENDING_TTL_MS + 1)
                == null : "expired";
        id = VeloXhrRelay.register("POST", base + "/index.php?a=1", "x=1", true, "XmlHttpRequest", "", page, now);
        VeloXhrRelay.Pending p = VeloXhrRelay.take(id, "POST", base + "/index.php?a=1", page, now);
        assert p != null && "x=1".equals(p.body) && "POST".equals(p.method);
        assert VeloXhrRelay.take(id, "POST", base + "/index.php?a=1", page, now) == null : "single use";

        // rejects
        assert VeloXhrRelay.register("CONNECT", base + "/", "", false, "x", "", page, now).isEmpty();
        assert VeloXhrRelay.register("GET", "file:///sdcard/a", "", false, "x", "", page, now).isEmpty();
        assert VeloXhrRelay.register("GET", base + "/", "", false, "a\r\nB: c", "", page, now).isEmpty();
        assert VeloXhrRelay.register("GET", base + "/", "", false, null, "", page, now).isEmpty();
        // bounded queue, old entries pruned
        VeloXhrRelay.prune(Long.MAX_VALUE);
        for (int i = 0; i < VeloXhrRelay.MAX_PENDING; i++) {
            assert !VeloXhrRelay.register("GET", base + "/" + i, "", false, "x", "", page, now).isEmpty();
        }
        assert VeloXhrRelay.register("GET", base + "/full", "", false, "x", "", page, now).isEmpty();
        VeloXhrRelay.prune(now + VeloXhrRelay.PENDING_TTL_MS + 1);
        assert VeloXhrRelay.pendingCount() == 0;

        // headers: WebView's package-name value and our id never leave; page value, cookies, Origin set
        Map<String, String> wv = new LinkedHashMap<String, String>();
        wv.put("X-Requested-With", "com.velo.browser");
        wv.put("x-velo-relay", "abc");
        wv.put("Content-type", "application/x-www-form-urlencoded");
        wv.put("Accept-Encoding", "gzip");
        wv.put("Accept-Language", "vi-VN");
        VeloXhrRelay.Pending q = new VeloXhrRelay.Pending("POST", base + "/i", "a", true, "XmlHttpRequest",
                "text/plain;charset=UTF-8", page + "#top", now);
        Map<String, String> h = VeloXhrRelay.buildRequestHeaders(q, wv, "UA/1", "PHPSESSID=1; _ac=2", q.url);
        assert "XmlHttpRequest".equals(VeloXhrRelay.headerValue(h, "x-requested-with")) : h;
        assert VeloXhrRelay.headerValue(h, "X-Velo-Relay") == null;
        assert VeloXhrRelay.headerValue(h, "Accept-Encoding") == null;
        assert "application/x-www-form-urlencoded".equals(VeloXhrRelay.headerValue(h, "content-type"))
                : "page content type wins over the default";
        assert "PHPSESSID=1; _ac=2".equals(VeloXhrRelay.headerValue(h, "Cookie"));
        assert base.equals(VeloXhrRelay.headerValue(h, "Origin"));
        assert page.equals(VeloXhrRelay.headerValue(h, "Referer")) : "fragment stripped";
        assert "UA/1".equals(VeloXhrRelay.headerValue(h, "User-Agent"));
        assert "vi-VN".equals(VeloXhrRelay.headerValue(h, "Accept-Language"));
        int xrw = 0;
        for (String k : h.keySet()) {
            if (k.equalsIgnoreCase("x-requested-with")) {
                xrw++;
            }
        }
        assert xrw == 1;
        VeloXhrRelay.Pending g = new VeloXhrRelay.Pending("GET", base + "/i", null, false, "XmlHttpRequest",
                "", "https://s.example/p", now);
        Map<String, String> hg = VeloXhrRelay.buildRequestHeaders(g, null, "UA", null, "http://s.example/i");
        assert VeloXhrRelay.headerValue(hg, "Origin") == null : "simple GET sends no Origin";
        assert VeloXhrRelay.headerValue(hg, "Referer") == null : "no https referrer to http";
        assert VeloXhrRelay.headerValue(hg, "Content-Type") == null;
        // page set no X-Requested-With: none is sent (WebView would have added the package name)
        VeloXhrRelay.Pending none = new VeloXhrRelay.Pending("POST", base + "/i", "", true, "", "", page, now);
        Map<String, String> hn = VeloXhrRelay.buildRequestHeaders(none, wv, "UA", null, none.url);
        assert VeloXhrRelay.headerValue(hn, "X-Requested-With") == null : hn;
        assert !VeloXhrRelay.register("POST", base + "/i", "", true, "", "", page, now).isEmpty()
                : "XHRs without the header are relayed too";
        VeloXhrRelay.prune(Long.MAX_VALUE);

        // status / reason / content type mapping for WebResourceResponse
        assert VeloXhrRelay.webViewStatus(200) == 200 && VeloXhrRelay.webViewStatus(404) == 404;
        assert VeloXhrRelay.webViewStatus(302) == 502 && VeloXhrRelay.webViewStatus(99) == 502;
        assert "OK".equals(VeloXhrRelay.safeReason("", 200));
        assert "OK".equals(VeloXhrRelay.safeReason("Thành công", 200));
        assert "Not Found".equals(VeloXhrRelay.safeReason(" Not Found ", 404));
        String[] ct = VeloXhrRelay.parseContentType("application/json; charset=\"utf-8\"");
        assert "application/json".equals(ct[0]) && "utf-8".equals(ct[1]);
        assert "application/octet-stream".equals(VeloXhrRelay.parseContentType(null)[0]);
        assert "GET".equals(VeloXhrRelay.redirectMethod(302, "POST"));
        assert "POST".equals(VeloXhrRelay.redirectMethod(307, "POST"));
        assert "GET".equals(VeloXhrRelay.redirectMethod(303, "PUT"));
        assert "HEAD".equals(VeloXhrRelay.redirectMethod(303, "HEAD"));
    }

    /** Minimal cookie jar standing in for CookieManager. */
    static final class Jar implements VeloXhrRelay.CookieJar {
        final Map<String, String> cookies = new LinkedHashMap<String, String>();

        @Override
        public String cookiesFor(String url) {
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<String, String> e : cookies.entrySet()) {
                if (sb.length() > 0) {
                    sb.append("; ");
                }
                sb.append(e.getKey()).append('=').append(e.getValue());
            }
            return sb.toString();
        }

        @Override
        public void store(String url, String setCookie) {
            String kv = setCookie.split(";")[0];
            int eq = kv.indexOf('=');
            cookies.put(kv.substring(0, eq).trim(), kv.substring(eq + 1).trim());
        }
    }

    static void relayPost(String base) throws Exception {
        seen.clear();
        Jar jar = new Jar();
        jar.cookies.put("PHPSESSID", "s1");
        String body = "rescan=true&k=Tiếng Việt";
        VeloXhrRelay.Pending p = new VeloXhrRelay.Pending("POST", base + "/index.php?ngmar=readc&sajax=readchapter",
                body, true, "XmlHttpRequest", "text/plain;charset=UTF-8", base + "/truyen/x/", 0);
        Map<String, String> wv = new LinkedHashMap<String, String>();
        wv.put("X-Requested-With", "com.velo.browser");
        wv.put("Content-type", "application/x-www-form-urlencoded");
        VeloXhrRelay.Result r = VeloXhrRelay.execute(p, wv, "VeloUA", jar);
        assert r != null;
        String resp = readAll(r.body);
        assert r.status == 200 : r.status;
        assert resp.equals("{\"code\":\"0\",\"xrw\":\"XmlHttpRequest\"}") : resp;
        String req = seen.get(0);
        assert req.startsWith("POST /index.php?ngmar=readc&sajax=readchapter ") : req;
        assert header(req, "x-requested-with").equals("XmlHttpRequest") : req;
        assert !req.toLowerCase(Locale.US).contains("com.velo.browser") : "package name leaked: " + req;
        assert !req.toLowerCase(Locale.US).contains("x-velo-relay");
        assert header(req, "cookie").equals("PHPSESSID=s1") : req;
        assert header(req, "content-type").equals("application/x-www-form-urlencoded");
        assert header(req, "origin").equals(base);
        assert header(req, "referer").equals(base + "/truyen/x/");
        assert req.endsWith("\r\n\r\n" + body) : "UTF-8 body intact: " + req;
        // Set-Cookie written back to the jar, removed from the headers handed to WebView
        assert "v2".equals(jar.cookies.get("_ac")) : jar.cookies;
        assert VeloXhrRelay.headerValue(r.headers, "Set-Cookie") == null;
        assert "application/json; charset=utf-8".equals(VeloXhrRelay.headerValue(r.headers, "Content-Type"));
        assert "42".equals(VeloXhrRelay.headerValue(r.headers, "X-ReqId")) : "page reads custom headers";
        assert VeloXhrRelay.headerValue(r.headers, "Content-Length") == null;
    }

    static void relayWithoutHeader(String base) throws Exception {
        seen.clear();
        VeloXhrRelay.Pending p = new VeloXhrRelay.Pending("POST", base + "/index.php?ngmar=readc", "", true,
                "", "", base + "/truyen/x/", 0);
        Map<String, String> wv = new LinkedHashMap<String, String>();
        wv.put("X-Requested-With", "com.velo.browser");
        VeloXhrRelay.Result r = VeloXhrRelay.execute(p, wv, "UA", new Jar());
        assert r != null && r.status == 200;
        assert readAll(r.body).equals("{\"code\":\"0\",\"xrw\":\"\"}");
        assert header(seen.get(0), "x-requested-with").isEmpty() : seen.get(0);
        assert !seen.get(0).contains("com.velo.browser");
    }

    static void relayRedirect(String base) throws Exception {
        seen.clear();
        Jar jar = new Jar();
        VeloXhrRelay.Pending p = new VeloXhrRelay.Pending("POST", base + "/redirect", "a=1", true,
                "XmlHttpRequest", "application/x-www-form-urlencoded;charset=UTF-8", base + "/", 0);
        VeloXhrRelay.Result r = VeloXhrRelay.execute(p, null, "UA", jar);
        assert r != null && r.status == 200 : r == null ? "null" : r.status;
        assert readAll(r.body).startsWith("{\"code\":\"0\"");
        assert seen.size() == 2 : seen;
        assert seen.get(1).startsWith("GET /index.php?after=redirect ") : seen.get(1);
        assert header(seen.get(1), "x-requested-with").equals("XmlHttpRequest");
        assert header(seen.get(1), "cookie").equals("hop=1") : "cookie from the 302 used on the next hop";
        assert header(seen.get(1), "content-type").isEmpty() : "no body headers after POST->GET";
        assert r.finalUrl.endsWith("/index.php?after=redirect");
    }

    static void relayErrorStatus(String base) throws Exception {
        VeloXhrRelay.Pending p = new VeloXhrRelay.Pending("GET", base + "/missing", null, false,
                "XMLHttpRequest", "", base + "/", 0);
        VeloXhrRelay.Result r = VeloXhrRelay.execute(p, null, "UA", new Jar());
        assert r != null && r.status == 404;
        assert readAll(r.body).equals("nope") : "error body passed to the page";
    }

    static void relayNetworkFailure() throws Exception {
        ServerSocket tmp = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
        int port = tmp.getLocalPort();
        tmp.close();
        VeloXhrRelay.Pending p = new VeloXhrRelay.Pending("GET", "http://127.0.0.1:" + port + "/x", null, false,
                "XMLHttpRequest", "", "", 0);
        assert VeloXhrRelay.execute(p, null, "UA", new Jar()) == null : "no response -> WebView loads it itself";
    }

    static void shimContract() {
        String js = VeloXhrRelay.SHIM_JS;
        assert js.contains("window." + VeloXhrRelay.JS_NAME);
        assert js.contains("'" + VeloXhrRelay.ID_HEADER + "'");
        assert js.contains("u.origin===location.origin&&u.origin===to") : "same-origin as the frame and the tab only";
        assert js.contains("if(st&&st.a)") : "async only, with or without a page header";
        assert js.contains("st.x===null?'':st.x");
        assert js.contains("FTS.call(o)") : "wrappers look native";
        assert !js.contains("console.") : "no console noise";
    }

    static void activityWiring() throws Exception {
        String src = new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(
                "app/src/com/velo/browser/VeloBrowserActivity.java")), StandardCharsets.UTF_8);
        assert src.contains("wv.addJavascriptInterface(VeloXhrRelay.bridge(), VeloXhrRelay.JS_NAME);");
        assert src.contains("addDocumentStartScript(wv, VeloPageGuard.guard(VeloXhrRelay.SHIM_JS),");
        assert src.contains("return VeloXhrRelay.maybeRelay(request, pageUrl,");
        assert src.contains("VeloXhrRelay.rememberAcceptedCertificate(failing,");
        int block = src.indexOf("ShieldsEngine.createBlockedResponse(request);\n                }\n                if (request.isForMainFrame() || isFrameRequest(request)) {");
        assert block > 0 && block < src.indexOf("return VeloXhrRelay.maybeRelay") : "ad-block still runs first";
    }

    // ---- tiny server ---------------------------------------------------------------------------------

    static void serve(Socket s) {
        try {
            InputStream in = s.getInputStream();
            ByteArrayOutputStream head = new ByteArrayOutputStream();
            int b;
            int state = 0;
            while ((b = in.read()) >= 0) {
                head.write(b);
                state = (b == '\r' || b == '\n') ? state + 1 : 0;
                if (state == 4) {
                    break;
                }
            }
            String h = new String(head.toByteArray(), StandardCharsets.ISO_8859_1);
            int len = 0;
            String cl = header(h, "content-length");
            if (!cl.isEmpty()) {
                len = Integer.parseInt(cl);
            }
            byte[] body = new byte[len];
            int off = 0;
            while (off < len) {
                int n = in.read(body, off, len - off);
                if (n < 0) {
                    break;
                }
                off += n;
            }
            String req = new String(head.toByteArray(), StandardCharsets.UTF_8) + new String(body, StandardCharsets.UTF_8);
            seen.add(req);
            String path = h.split(" ")[1];
            String resp;
            if (path.startsWith("/redirect")) {
                resp = "HTTP/1.1 302 Found\r\nLocation: /index.php?after=redirect\r\nSet-Cookie: hop=1; Path=/\r\n"
                        + "Content-Length: 0\r\nConnection: close\r\n\r\n";
                send(s, resp, new byte[0]);
            } else if (path.startsWith("/missing")) {
                byte[] out = "nope".getBytes(StandardCharsets.UTF_8);
                send(s, "HTTP/1.1 404 Not Found\r\nContent-Type: text/plain\r\nContent-Length: " + out.length
                        + "\r\nConnection: close\r\n\r\n", out);
            } else {
                String xrw = header(h, "x-requested-with");
                byte[] out = ("{\"code\":\"0\",\"xrw\":\"" + xrw + "\"}").getBytes(StandardCharsets.UTF_8);
                send(s, "HTTP/1.1 200 OK\r\nContent-Type: application/json; charset=utf-8\r\nX-ReqId: 42\r\n"
                        + "Set-Cookie: _ac=v2; Path=/\r\nContent-Length: " + out.length
                        + "\r\nConnection: close\r\n\r\n", out);
            }
        } catch (Exception e) {
            // test server
        } finally {
            try {
                s.close();
            } catch (Exception ignored) {
                // closing
            }
        }
    }

    static void send(Socket s, String head, byte[] body) throws Exception {
        OutputStream os = s.getOutputStream();
        os.write(head.getBytes(StandardCharsets.ISO_8859_1));
        os.write(body);
        os.flush();
    }

    static String header(String raw, String name) {
        for (String line : raw.split("\r\n")) {
            int c = line.indexOf(':');
            if (c > 0 && line.substring(0, c).trim().equalsIgnoreCase(name)) {
                return line.substring(c + 1).trim();
            }
        }
        return "";
    }

    static String readAll(InputStream in) throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) > 0) {
            bo.write(buf, 0, n);
        }
        in.close();
        return new String(bo.toByteArray(), StandardCharsets.UTF_8);
    }
}
