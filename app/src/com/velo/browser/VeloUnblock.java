package com.velo.browser;

import android.content.Context;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/**
 * 1.2.8 "Vượt chặn nhà mạng": opens sites that the network blocks in its DNS, with no VPN.
 *
 * <p>Vietnamese operators answer blocked names with 127.0.0.1, so the
 * WebView connects to the phone itself and fails. Before a page (or frame) of a new host loads, its
 * system DNS answer is checked once ({@link #precheck}); a fake answer that DNS-over-HTTPS contradicts
 * marks the site as blocked. Blocked sites, and only those, are then sent by WebView's proxy override
 * through a small proxy on 127.0.0.1 inside Velo, which connects to the address found over
 * DNS-over-HTTPS and just passes the encrypted bytes on (HTTPS stays end to end between the page and the
 * site). Ad blocking, pop-up and jump blocking are untouched: they run in the WebView before the network.
 *
 * <p>The list of blocked sites is remembered, so later visits go straight through. Velo's own Secure DNS
 * (VPN) makes all this unnecessary and turns it off.
 */
final class VeloUnblock {

    private static final String TAG = "VeloUnblock";
    private static final String PREFS = "velo_unblock";
    private static final String KEY_HOSTS = "hosts";
    private static final String KEY_ENABLED = "unblock_isp_v128";
    static final int MAX_SITES = 200;
    private static final long DOH_TTL_MS = 10L * 60L * 1000L;

    private static Context app;
    /** Registrable domains sent through the proxy. */
    private static final Set<String> SITES = Collections.synchronizedSet(new LinkedHashSet<String>());
    /** Host → already checked (true = blocked). */
    private static final Map<String, Boolean> CHECKED = new ConcurrentHashMap<String, Boolean>();
    /** Hosts currently queued/running in precheckAsync (prevents 40 duplicate tasks for 1 CDN host). */
    private static final Set<String> IN_FLIGHT = Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
    private static final Map<String, String[]> DOH_CACHE = new ConcurrentHashMap<String, String[]>();
    private static volatile ServerSocket server;
    private static volatile boolean everything;
    private static volatile boolean applied;
    private static volatile boolean enabledCached = true;
    private static volatile boolean enabledLoaded = false;
    /** Incognito windows route remembered sites but never write new ones down. */
    private static volatile boolean incognito;
    private static DoHClient cloudflare;
    private static DoHClient google;

    private VeloUnblock() {
    }

    // ------------------------------------------------------------------ settings

    static boolean isEnabled(Context ctx) {
        if (ctx == null) {
            return false;
        }
        if (enabledLoaded && ctx.getApplicationContext() == app) {
            return enabledCached;
        }
        boolean v = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, true);
        if (ctx.getApplicationContext() == app) {
            enabledCached = v;
            enabledLoaded = true;
        }
        return v;
    }

    static void setEnabled(Context ctx, boolean on) {
        enabledCached = on;
        enabledLoaded = true;
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ENABLED, on).apply();
        if (on) {
            init(ctx, incognito);
            if (!SITES.isEmpty()) {
                applyAsync(null);
            }
        } else {
            clearOverride();
        }
    }

    /** Called once per process start (browser activity onCreate). Re-applies remembered blocked sites. */
    static synchronized void init(Context ctx, boolean incognitoWindow) {
        if (ctx == null) {
            return;
        }
        incognito = incognitoWindow;
        if (app == null) {
            app = ctx.getApplicationContext();
            android.content.SharedPreferences sp = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            enabledCached = sp.getBoolean(KEY_ENABLED, true);
            enabledLoaded = true;
            String saved = sp.getString(KEY_HOSTS, "");
            SITES.addAll(parseSites(saved));
        }
        if (isActive() && !SITES.isEmpty() && !applied) {
            applyAsync(null);
        }
    }

    /**
     * 1.2.8: also while Velo's Secure DNS (VPN) runs: that only fixes the DNS answer, and Viettel also
     * cuts connections by reading the site name in the TLS hello, which only this proxy works around.
     */
    static boolean isActive() {
        return app != null && isEnabled(app);
    }

    // ------------------------------------------------------------------ pure rules (unit-tested)

    static List<String> parseSites(String saved) {
        List<String> out = new ArrayList<String>();
        if (saved == null) {
            return out;
        }
        for (String s : saved.split(",")) {
            String t = s.trim().toLowerCase(Locale.ROOT);
            if (!t.isEmpty() && t.indexOf('/') < 0 && t.indexOf(':') < 0 && !out.contains(t)) {
                out.add(t);
            }
        }
        return out;
    }

    /** WebView proxy-override patterns for the listed sites: the domain and every subdomain. */
    static String[] proxyPatterns(Iterable<String> sites) {
        List<String> out = new ArrayList<String>();
        for (String s : sites) {
            out.add(s);
            out.add("*." + s);
        }
        return out.toArray(new String[0]);
    }

    /** The site a host belongs to (example.ws for www.example.ws). */
    static String siteOf(String host) {
        String h = host == null ? "" : host.toLowerCase(Locale.ROOT);
        String r = ShieldsMatcher.registrableDomain(h);
        return r == null || r.isEmpty() ? h : r;
    }

    static boolean isIpLiteral(String host) {
        if (host == null || host.isEmpty()) {
            return true;
        }
        if (host.indexOf(':') >= 0) {
            return true;
        }
        for (int i = 0; i < host.length(); i++) {
            char c = host.charAt(i);
            if (c != '.' && (c < '0' || c > '9')) {
                return false;
            }
        }
        return true;
    }

    /** Names that only the local network knows (never sent to DNS-over-HTTPS). */
    static boolean isLocalName(String host) {
        return host == null || host.indexOf('.') < 0 || host.endsWith(".local") || host.endsWith(".lan")
                || host.endsWith(".home") || host.endsWith(".internal") || host.equals("localhost")
                || host.endsWith(".localhost");
    }

    /** Every address the network's DNS gave is a fake one (loopback, 0.0.0.0, private ranges). */
    static boolean allBogus(List<String> ips) {
        if (ips == null || ips.isEmpty()) {
            return false; // no answer at all: offline or a real NXDOMAIN, not this kind of block
        }
        for (String ip : ips) {
            if (ip == null || ip.indexOf(':') >= 0) {
                if (ip != null && !"::1".equals(ip) && !ip.startsWith("::ffff:127.") && !"::".equals(ip)) {
                    return false;
                }
                continue;
            }
            if (!VeloBlockCheck.isBogusIpv4(ip)) {
                return false;
            }
        }
        return true;
    }

    /** Parses "CONNECT host:443 HTTP/1.1" or "GET http://host:port/path HTTP/1.1" into {host, port, path}. */
    static String[] parseTarget(String requestLine) {
        if (requestLine == null) {
            return null;
        }
        String[] p = requestLine.split(" ");
        if (p.length < 3) {
            return null;
        }
        String method = p[0];
        String target = p[1];
        if ("CONNECT".equalsIgnoreCase(method)) {
            int c = target.lastIndexOf(':');
            if (c <= 0) {
                return new String[]{target, "443", null};
            }
            return new String[]{stripBrackets(target.substring(0, c)), target.substring(c + 1), null};
        }
        if (!target.toLowerCase(Locale.ROOT).startsWith("http://")) {
            return null;
        }
        String rest = target.substring(7);
        int slash = rest.indexOf('/');
        String hostPort = slash >= 0 ? rest.substring(0, slash) : rest;
        String path = slash >= 0 ? rest.substring(slash) : "/";
        int c = hostPort.lastIndexOf(':');
        String host = c > 0 && hostPort.indexOf(']') < c ? hostPort.substring(0, c) : hostPort;
        String port = c > 0 && hostPort.indexOf(']') < c ? hostPort.substring(c + 1) : "80";
        return new String[]{stripBrackets(host), port, path};
    }

    private static String stripBrackets(String h) {
        return h.startsWith("[") && h.endsWith("]") ? h.substring(1, h.length() - 1) : h;
    }

    static boolean isRouted(String host) {
        if (host == null) {
            return false;
        }
        return SITES.contains(siteOf(host));
    }

    // ------------------------------------------------------------------ detection

    /**
     * Runs on a WebView network thread (shouldInterceptRequest) for documents: the first time a host is
     * seen, checks the system DNS answer. Returns true when the host was just found blocked and the
     * proxy now carries it (the caller lets the request go on; it goes through the proxy).
     */
    static boolean precheck(String url) {
        if (!isActive() || url == null || !(url.startsWith("https://") || url.startsWith("http://"))) {
            return false;
        }
        final String host = UrlClassifier.extractHost(url).toLowerCase(Locale.ROOT);
        if (isRouted(host)) {
            if (!applied) {
                applyAndWait(2500L); // a remembered site opened right at start: wait for the proxy
            }
            return false;
        }
        if (isIpLiteral(host) || isLocalName(host) || CHECKED.containsKey(host)) {
            return false;
        }
        if (VeloDnsVpnService.isRunning()) {
            // 1.3.0: Velo's own DNS tunnel answers over DoH (it covers only Velo), so no carrier answer to test
            return false;
        }
        CHECKED.put(host, Boolean.FALSE);
        List<String> sys = systemLookup(host, 2500L);
        if (sys == null) {
            CHECKED.remove(host); // the lookup hung: try again next time
            return false;
        }
        if (!allBogus(sys)) {
            return false;
        }
        String[] doh = dohLookup(host);
        if (doh == null || doh.length == 0 || VeloBlockCheck.isBogusIpv4(doh[0])) {
            return false;
        }
        CHECKED.put(host, Boolean.TRUE);
        addSite(siteOf(host));
        return applyAndWait(2500L);
    }

    /**
     * Sub-resources (pictures, scripts, video from other domains such as the site's CDN): the same check,
     * off the WebView thread, so a blocked CDN joins the list without slowing the page down.
     */
    static void precheckAsync(final String url) {
        if (!isActive() || url == null || VeloDnsVpnService.isRunning()) {
            return;
        }
        final String host = UrlClassifier.extractHost(url).toLowerCase(Locale.ROOT);
        if (host.isEmpty() || isIpLiteral(host) || isLocalName(host)
                || CHECKED.containsKey(host) || isRouted(host) || !IN_FLIGHT.add(host)) {
            return;
        }
        VeloExecutors.net(new Runnable() {
            @Override
            public void run() {
                try {
                    precheck(url);
                } finally {
                    IN_FLIGHT.remove(host);
                }
            }
        });
    }

    /** Proxy for Velo's own requests made for a page (XHR relay), or null when the host goes direct. */
    static java.net.Proxy proxyFor(String host) {
        ServerSocket s = server;
        if (!isActive() || s == null || s.isClosed() || !isRouted(host)) {
            return null;
        }
        return new java.net.Proxy(java.net.Proxy.Type.HTTP, new InetSocketAddress("127.0.0.1", s.getLocalPort()));
    }

    /** The proxy could still take {@code host} (on, supported by this WebView, a public name not routed yet). */
    static boolean canRoute(String host) {
        return isActive() && host != null && !host.isEmpty() && !isIpLiteral(host) && !isLocalName(host)
                && !isRouted(host) && VeloWebViewCompat.isSupported(VeloWebViewCompat.FEATURE_PROXY);
    }

    /**
     * 1.2.8: a page's own connection just failed (lookup, connect, reset, timeout or a wrong certificate).
     * Whatever the network did — fake address, its warning server, or cutting the TLS hello — when
     * DNS-over-HTTPS knows a public address the site is routed through the proxy and {@code reload} runs
     * (main thread); otherwise {@code otherwise} runs (main thread).
     */
    static void routeAfterFailure(final String host, final Runnable reload, final Runnable otherwise) {
        if (!canRoute(host)) {
            if (otherwise != null) VeloExecutors.main(otherwise);
            return;
        }
        VeloExecutors.net(new Runnable() {
            @Override
            public void run() {
                String[] doh = dohLookup(host);
                if (doh != null && doh.length > 0 && !VeloBlockCheck.isBogusIpv4(doh[0]) && routeAndThen(host, reload)) {
                    return;
                }
                if (otherwise != null) VeloExecutors.main(otherwise);
            }
        });
    }

    /**
     * A page failed and {@link VeloBlockCheck} found its host blocked (the pre-check missed it):
     * route the site and run {@code then} on the main thread once WebView uses the proxy.
     * Returns false when routing is off or impossible (the caller offers Secure DNS instead).
     */
    static boolean routeAndThen(String host, final Runnable then) {
        if (!isActive() || host == null || isIpLiteral(host) || isLocalName(host)
                || !VeloWebViewCompat.isSupported(VeloWebViewCompat.FEATURE_PROXY)) {
            return false;
        }
        CHECKED.put(host, Boolean.TRUE);
        addSite(siteOf(host));
        applyAsync(new Runnable() {
            @Override
            public void run() {
                VeloExecutors.main(then);
            }
        });
        return true;
    }

    /**
     * Dedicated bounded DNS lookup pool (never shared with VeloExecutors.net(), preventing 4-thread
     * self-deadlock when 4 concurrent precheckAsync tasks each await systemLookup).
     */
    private static final java.util.concurrent.ThreadPoolExecutor DNS_POOL = buildDnsPool();

    private static java.util.concurrent.ThreadPoolExecutor buildDnsPool() {
        java.util.concurrent.ThreadPoolExecutor p = new java.util.concurrent.ThreadPoolExecutor(
                2, 2, 30L, TimeUnit.SECONDS, new java.util.concurrent.LinkedBlockingQueue<Runnable>(),
                new java.util.concurrent.ThreadFactory() {
                    @Override
                    public Thread newThread(Runnable r) {
                        return VeloExecutors.newThread("VeloUnblock-dns", r);
                    }
                });
        p.allowCoreThreadTimeOut(true);
        return p;
    }

    private static List<String> systemLookup(final String host, long timeoutMs) {
        FutureTask<List<String>> f = new FutureTask<List<String>>(new java.util.concurrent.Callable<List<String>>() {
            @Override
            public List<String> call() {
                List<String> out = new ArrayList<String>();
                try {
                    for (InetAddress a : InetAddress.getAllByName(host)) {
                        out.add(a.getHostAddress());
                    }
                } catch (IOException e) {
                    // no answer: not a fake-address block
                }
                return out;
            }
        });
        DNS_POOL.execute(f);
        try {
            return f.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (Exception e) {
            f.cancel(true);
            return null;
        }
    }

    /** Google first: Vietnamese networks sometimes slow 1.1.1.1 down by seconds. */
    private static synchronized DoHClient doh(boolean googleFirst) {
        if (!googleFirst) {
            if (cloudflare == null) {
                cloudflare = new DoHClient(null, SecureDnsConfig.presetEndpoint(SecureDnsConfig.PROVIDER_CLOUDFLARE));
            }
            return cloudflare;
        }
        if (google == null) {
            google = new DoHClient(null, SecureDnsConfig.presetEndpoint(SecureDnsConfig.PROVIDER_GOOGLE));
        }
        return google;
    }

    /** IPv4 addresses of {@code host} over DNS-over-HTTPS (cached), or null. */
    static String[] dohLookup(String host) {
        String[] c = DOH_CACHE.get(host);
        if (c != null && c.length > 1 && System.currentTimeMillis() < Long.parseLong(c[c.length - 1])) {
            return Arrays.copyOf(c, c.length - 1);
        }
        String ip = null;
        for (int i = 0; i < 2 && ip == null; i++) {
            try {
                ip = DnsPacketCodec.extractFirstIpv4Answer(doh(i == 0).resolveDoHOnly(DnsPacketCodec.buildARecordQuery(host)));
            } catch (RuntimeException e) {
                ip = null;
            }
        }
        if (ip == null) {
            return null;
        }
        DOH_CACHE.put(host, new String[]{ip, String.valueOf(System.currentTimeMillis() + DOH_TTL_MS)});
        return new String[]{ip};
    }

    private static void addSite(String site) {
        if (site == null || site.isEmpty()) {
            return;
        }
        synchronized (SITES) {
            if (!SITES.add(site)) {
                return;
            }
            while (SITES.size() > MAX_SITES) {
                SITES.remove(SITES.iterator().next());
            }
            if (app != null && !incognito) {
                app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                        .putString(KEY_HOSTS, android.text.TextUtils.join(",", new ArrayList<String>(SITES))).apply();
            }
        }
        applied = false;
        VeloLog.i(TAG, "Blocked by the network, now routed: " + site);
    }

    // ------------------------------------------------------------------ proxy override

    private static boolean applyAndWait(long timeoutMs) {
        final CountDownLatch done = new CountDownLatch(1);
        applyAsync(new Runnable() {
            @Override
            public void run() {
                done.countDown();
            }
        });
        try {
            return done.await(timeoutMs, TimeUnit.MILLISECONDS) && applied;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** Starts the proxy if needed and hands the current site list to WebView (main thread). */
    private static void applyAsync(final Runnable then) {
        VeloExecutors.net(new Runnable() {
            @Override
            public void run() {
                final int port = ensureServer();
                VeloExecutors.main(new Runnable() {
                    @Override
                    public void run() {
                        if (port <= 0 || SITES.isEmpty()) {
                            if (then != null) then.run();
                            return;
                        }
                        String[] patterns;
                        synchronized (SITES) {
                            patterns = proxyPatterns(new ArrayList<String>(SITES));
                        }
                        boolean ok = VeloWebViewCompat.setProxyOverride("127.0.0.1:" + port, patterns, new Runnable() {
                            @Override
                            public void run() {
                                applied = true;
                                if (then != null) then.run();
                            }
                        });
                        everything = ok && !VeloWebViewCompat.isSupported(VeloWebViewCompat.FEATURE_PROXY_REVERSE);
                        if (!ok && then != null) {
                            then.run();
                        }
                    }
                });
            }
        });
    }

    private static void clearOverride() {
        applied = false;
        VeloExecutors.main(new Runnable() {
            @Override
            public void run() {
                VeloWebViewCompat.clearProxyOverride();
            }
        });
    }

    // ------------------------------------------------------------------ the local proxy

    /** Connection threads, reused (a page opens dozens of connections). */
    private static final java.util.concurrent.ThreadPoolExecutor POOL = new java.util.concurrent.ThreadPoolExecutor(
            0, 64, 30L, TimeUnit.SECONDS, new java.util.concurrent.SynchronousQueue<Runnable>(),
            new java.util.concurrent.ThreadFactory() {
                @Override
                public Thread newThread(Runnable r) {
                    return VeloExecutors.newThread("VeloUnblock-io", r);
                }
            });

    private static void spawn(Runnable r) {
        try {
            POOL.execute(r);
        } catch (java.util.concurrent.RejectedExecutionException e) {
            VeloExecutors.startLong("VeloUnblock-x", r); // more than 64 at once: still serve it
        }
    }

    private static synchronized int ensureServer() {
        ServerSocket s = server;
        if (s != null && !s.isClosed()) {
            return s.getLocalPort();
        }
        try {
            s = new ServerSocket(0, 64, InetAddress.getByName("127.0.0.1"));
        } catch (IOException e) {
            VeloLog.w(TAG, "Unblock proxy could not start", e);
            return -1;
        }
        server = s;
        final ServerSocket ss = s;
        VeloExecutors.startLong("VeloUnblock", new Runnable() {
            @Override
            public void run() {
                while (!ss.isClosed()) {
                    try {
                        final Socket client = ss.accept();
                        spawn(new Runnable() {
                            @Override
                            public void run() {
                                serve(client);
                            }
                        });
                    } catch (IOException e) {
                        if (!ss.isClosed()) {
                            VeloLog.w(TAG, "Unblock proxy accept failed", e);
                        }
                    }
                }
            }
        });
        return s.getLocalPort();
    }

    private static void serve(Socket client) {
        Socket upstream = null;
        try {
            client.setSoTimeout(30000);
            InputStream in = client.getInputStream();
            byte[] head = readHead(in);
            if (head == null) {
                return;
            }
            String text = new String(head, StandardCharsets.ISO_8859_1);
            int eol = text.indexOf("\r\n");
            String[] t = parseTarget(eol > 0 ? text.substring(0, eol) : text);
            if (t == null) {
                reply(client, "400 Bad Request");
                return;
            }
            String host = t[0].toLowerCase(Locale.ROOT);
            int port;
            try {
                port = Integer.parseInt(t[1]);
            } catch (NumberFormatException e) {
                reply(client, "400 Bad Request");
                return;
            }
            boolean routed = isRouted(host);
            if (!routed && !everything) {
                reply(client, "403 Forbidden"); // only the blocked sites go through here
                return;
            }
            String ip = routed ? first(dohLookup(host)) : null;
            InetAddress addr = ip != null ? InetAddress.getByName(ip) : InetAddress.getByName(host);
            upstream = new Socket();
            upstream.setTcpNoDelay(true);
            upstream.connect(new InetSocketAddress(addr, port), 15000);
            client.setTcpNoDelay(true);
            upstream.setSoTimeout(0);
            client.setSoTimeout(0);
            OutputStream up = upstream.getOutputStream();
            if (t[2] == null) {
                client.getOutputStream().write("HTTP/1.1 200 Connection Established\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
                client.getOutputStream().flush();
            } else {
                // plain http: the request line names the full URL; servers expect only the path
                String rest = eol > 0 ? text.substring(eol) : "\r\n\r\n";
                String method = text.substring(0, text.indexOf(' '));
                rest = rest.replaceAll("(?im)^Proxy-Connection:[^\r\n]*\r\n", "");
                up.write((method + " " + t[2] + " HTTP/1.1" + rest).getBytes(StandardCharsets.ISO_8859_1));
                up.flush();
            }
            if (t[2] == null) {
                pipe(client, upstream);
            } else {
                pipePlain(client, upstream);
            }
            upstream = null; // pipe owns both sockets now
            client = null;
        } catch (IOException e) {
            if (client != null) {
                reply(client, "502 Bad Gateway");
            }
        } finally {
            closeQuietly(upstream);
            closeQuietly(client);
        }
    }

    private static String first(String[] a) {
        return a != null && a.length > 0 ? a[0] : null;
    }

    /** Reads up to the blank line that ends the request head (max 32 KB). */
    private static byte[] readHead(InputStream in) throws IOException {
        java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream(1024);
        int state = 0;
        while (b.size() < 32 * 1024) {
            int c = in.read();
            if (c < 0) {
                return null;
            }
            b.write(c);
            if ((state == 0 || state == 2) && c == '\r') {
                state++;
            } else if ((state == 1 || state == 3) && c == '\n') {
                state++;
                if (state == 4) {
                    return b.toByteArray();
                }
            } else {
                state = c == '\r' ? 1 : 0;
            }
        }
        return null;
    }

    private static void reply(Socket s, String status) {
        try {
            s.getOutputStream().write(("HTTP/1.1 " + status + "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
                    .getBytes(StandardCharsets.ISO_8859_1));
        } catch (IOException e) {
            // the browser already went away
        }
    }

    /** Copies both ways until either side closes; returns at once (one thread per direction). */
    private static void pipe(final Socket a, final Socket b) {
        spawn(new Runnable() {
            @Override
            public void run() {
                copy(a, b, true);
            }
        });
        copy(b, a, false);
    }

    /**
     * {@code hello}: this is the browser → site direction of a CONNECT tunnel, whose first bytes are the TLS
     * ClientHello. It is sent split into small TLS records, each in its own TCP packet, cut through the
     * site name, so equipment that looks for blocked names in the hello does not see one.
     */
    private static void pipePlain(final Socket a, final Socket b) {
        spawn(new Runnable() {
            @Override
            public void run() {
                copy(a, b, false);
            }
        });
        copy(b, a, false);
    }

    private static void copy(Socket from, Socket to, boolean hello) {
        byte[] buf = new byte[16 * 1024 + 5];
        try {
            InputStream in = from.getInputStream();
            OutputStream out = to.getOutputStream();
            int n;
            if (hello) {
                n = readRecord(in, buf);
                if (n < 0) {
                    return;
                }
                if (!writeHelloSplit(out, buf, n)) {
                    out.write(buf, 0, n);
                    out.flush();
                }
            }
            while ((n = in.read(buf)) >= 0) {
                out.write(buf, 0, n);
                out.flush();
            }
        } catch (IOException e) {
            // one side closed
        } finally {
            closeQuietly(from);
            closeQuietly(to);
        }
    }

    /** Reads the first TLS record whole when the stream starts with one (else whatever one read gives). */
    private static int readRecord(InputStream in, byte[] buf) throws IOException {
        int n = in.read(buf, 0, 5);
        if (n <= 0) {
            return -1;
        }
        while (n < 5) {
            int r = in.read(buf, n, 5 - n);
            if (r < 0) {
                return n;
            }
            n += r;
        }
        if ((buf[0] & 0xFF) != 0x16) {
            return n;
        }
        int want = 5 + (((buf[3] & 0xFF) << 8) | (buf[4] & 0xFF));
        if (want > buf.length) {
            return n;
        }
        while (n < want) {
            int r = in.read(buf, n, want - n);
            if (r < 0) {
                return n;
            }
            n += r;
        }
        return n;
    }

    private static boolean writeHelloSplit(OutputStream out, byte[] buf, int n) throws IOException {
        int[] cuts = helloCuts(buf, n);
        if (cuts == null) {
            return false;
        }
        int recLen = ((buf[3] & 0xFF) << 8) | (buf[4] & 0xFF);
        int prev = 0;
        for (int i = 0; i <= cuts.length; i++) {
            int end = i < cuts.length ? cuts[i] : recLen;
            byte[] rec = new byte[5 + end - prev];
            rec[0] = 0x16;
            rec[1] = buf[1];
            rec[2] = buf[2];
            rec[3] = (byte) ((end - prev) >> 8);
            rec[4] = (byte) (end - prev);
            System.arraycopy(buf, 5 + prev, rec, 5, end - prev);
            out.write(rec);
            out.flush(); // TCP_NODELAY: one packet each
            prev = end;
        }
        if (n > 5 + recLen) {
            out.write(buf, 5 + recLen, n - 5 - recLen);
            out.flush();
        }
        return true;
    }

    /**
     * Where to cut a whole TLS ClientHello record (offsets into its body): after the first 2 bytes, and in the
     * middle of the server name. Null when {@code buf} does not start with a whole handshake record.
     */
    static int[] helloCuts(byte[] buf, int n) {
        if (n < 5 + 40 || (buf[0] & 0xFF) != 0x16 || (buf[1] & 0xFF) != 0x03 || (buf[5] & 0xFF) != 0x01) {
            return null;
        }
        int recLen = ((buf[3] & 0xFF) << 8) | (buf[4] & 0xFF);
        if (5 + recLen > n || recLen < 40) {
            return null;
        }
        int sni = serverNameOffset(buf, 5, 5 + recLen);
        int mid;
        if (sni > 0) {
            int len = ((buf[sni - 2] & 0xFF) << 8) | (buf[sni - 1] & 0xFF);
            mid = sni - 5 + Math.max(1, len / 2);
        } else {
            mid = recLen / 2;
        }
        if (mid <= 2 || mid >= recLen) {
            return new int[]{2};
        }
        return new int[]{2, mid};
    }

    /** Offset of the host name bytes of the server_name extension in a ClientHello body, or -1. */
    static int serverNameOffset(byte[] b, int start, int end) {
        try {
            int p = start + 4;          // handshake type + length
            p += 2 + 32;                // version + random
            p += 1 + (b[p] & 0xFF);     // session id
            p += 2 + (((b[p] & 0xFF) << 8) | (b[p + 1] & 0xFF)); // cipher suites
            p += 1 + (b[p] & 0xFF);     // compression methods
            int extEnd = p + 2 + (((b[p] & 0xFF) << 8) | (b[p + 1] & 0xFF));
            p += 2;
            while (p + 4 <= Math.min(extEnd, end)) {
                int type = ((b[p] & 0xFF) << 8) | (b[p + 1] & 0xFF);
                int len = ((b[p + 2] & 0xFF) << 8) | (b[p + 3] & 0xFF);
                if (type == 0) {
                    // list length (2), name type (1), name length (2), name
                    int name = p + 4 + 2 + 1 + 2;
                    return name <= end ? name : -1;
                }
                p += 4 + len;
            }
        } catch (ArrayIndexOutOfBoundsException e) {
            return -1;
        }
        return -1;
    }

    private static void closeQuietly(Socket s) {
        if (s != null) {
            try {
                s.close();
            } catch (IOException e) {
                // already closed
            }
        }
    }
}
