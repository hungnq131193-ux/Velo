package com.netease.cloudmusic;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * Multi-provider DNS-over-HTTPS (RFC 8484) client with TLS connection pooling and DoT/UDP fallback.
 */
public final class DoHClient {

    private static final String TAG = "DoHClient";

    public interface SocketProtector {
        boolean protectSocket(Socket socket);
        boolean protectDatagram(DatagramSocket socket);
    }

    private static final int CONNECT_TIMEOUT_MS = 2800;
    private static final int READ_TIMEOUT_MS = 3200;
    private static final long CACHE_TTL_MS = 120_000L;
    private static final int MAX_CACHE_ENTRIES = 256;

    private static final class CacheEntry {
        final byte[] response;
        final long expiresAt;

        CacheEntry(byte[] response, long expiresAt) {
            this.response = response;
            this.expiresAt = expiresAt;
        }
    }

    private static final class PooledTlsConn {
        final SSLSocket socket;
        final BufferedInputStream in;
        final OutputStream out;

        PooledTlsConn(SSLSocket socket) throws IOException {
            this.socket = socket;
            this.in = new BufferedInputStream(socket.getInputStream(), 2048);
            this.out = socket.getOutputStream();
        }

        boolean isUsable() {
            return !socket.isClosed() && socket.isConnected();
        }

        void close() {
            closeSocketSafely(socket);
        }
    }

    private final SocketProtector protector;
    private final SecureDnsConfig.Endpoint endpoint;
    private volatile String resolvedCustomIp;
    private final ArrayBlockingQueue<PooledTlsConn> dohPool = new ArrayBlockingQueue<PooledTlsConn>(4);
    private final Map<String, CacheEntry> cache = new LinkedHashMap<String, CacheEntry>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, CacheEntry> eldest) {
            return size() > MAX_CACHE_ENTRIES;
        }
    };

    public DoHClient(SocketProtector protector) {
        this(protector, SecureDnsConfig.presetEndpoint(SecureDnsConfig.PROVIDER_CLOUDFLARE));
    }

    public DoHClient(SocketProtector protector, SecureDnsConfig.Endpoint endpoint) {
        this.protector = protector;
        this.endpoint = endpoint != null
                ? endpoint
                : SecureDnsConfig.presetEndpoint(SecureDnsConfig.PROVIDER_CLOUDFLARE);
    }

    public SecureDnsConfig.Endpoint getEndpoint() {
        return endpoint;
    }

    public static boolean probeEndpoint(SecureDnsConfig.Endpoint ep) {
        if (ep == null) {
            return false;
        }
        DoHClient probe = new DoHClient(null, ep);
        try {
            byte[] q = DnsPacketCodec.buildARecordQuery("example.com");
            byte[] ans = probe.resolveDoHOnly(q);
            return ans != null && ans.length >= 12 && (ans[3] & 0x0F) == 0;
        } finally {
            probe.closeAll();
        }
    }

    public byte[] resolveDoHOnly(byte[] dnsQuery) {
        if (dnsQuery == null || dnsQuery.length < 12) {
            return null;
        }
        String[] ips = getTargetIps();
        for (String ip : ips) {
            try {
                byte[] ans = queryDoH(ip, dnsQuery);
                if (ans != null && ans.length >= 12) {
                    return DnsPacketCodec.withTransactionId(ans, dnsQuery[0], dnsQuery[1]);
                }
            } catch (IOException e) {
                VeloLog.w(TAG, "DoH probe/query failed on " + ip, e);
            }
        }
        return null;
    }

    public byte[] resolve(byte[] dnsQuery) {
        if (dnsQuery == null || dnsQuery.length < 12) {
            return null;
        }
        String key = DnsPacketCodec.cacheKey(dnsQuery);
        if (key != null) {
            byte[] cached = getCached(key);
            if (cached != null) {
                return DnsPacketCodec.withTransactionId(cached, dnsQuery[0], dnsQuery[1]);
            }
        }

        String[] ips = getTargetIps();
        byte[] answer = null;

        for (String ip : ips) {
            try {
                answer = queryDoH(ip, dnsQuery);
                if (answer != null && answer.length >= 12) {
                    break;
                }
            } catch (IOException e) {
                VeloLog.w(TAG, "DoH query error on " + ip, e);
            }
        }

        if ((answer == null || answer.length < 12) && endpoint.supportsDot853) {
            for (String ip : ips) {
                try {
                    answer = queryDoT(ip, dnsQuery);
                    if (answer != null && answer.length >= 12) {
                        break;
                    }
                } catch (IOException e) {
                    VeloLog.w(TAG, "DoT fallback error on " + ip, e);
                }
            }
        }

        if (answer != null && answer.length >= 12) {
            if (key != null && (answer[3] & 0x0F) == 0) {
                putCached(key, answer);
            }
            return DnsPacketCodec.withTransactionId(answer, dnsQuery[0], dnsQuery[1]);
        }
        return null;
    }

    private String[] getTargetIps() {
        if (endpoint.bootstrapIps.length > 0) {
            return endpoint.bootstrapIps;
        }
        String cachedIp = resolvedCustomIp;
        if (cachedIp != null) {
            return new String[]{cachedIp};
        }
        if (isIpv4Literal(endpoint.host)) {
            resolvedCustomIp = endpoint.host;
            return new String[]{endpoint.host};
        }
        byte[] q = DnsPacketCodec.buildARecordQuery(endpoint.host);
        if (q != null) {
            SecureDnsConfig.Endpoint[] bootstraps = {
                    SecureDnsConfig.presetEndpoint(SecureDnsConfig.PROVIDER_CLOUDFLARE),
                    SecureDnsConfig.presetEndpoint(SecureDnsConfig.PROVIDER_GOOGLE)
            };
            for (SecureDnsConfig.Endpoint bs : bootstraps) {
                DoHClient bsClient = new DoHClient(protector, bs);
                try {
                    byte[] resp = bsClient.resolveDoHOnly(q);
                    String ip = DnsPacketCodec.extractFirstIpv4Answer(resp);
                    if (ip != null) {
                        resolvedCustomIp = ip;
                        return new String[]{ip};
                    }
                } finally {
                    bsClient.closeAll();
                }
            }
        }
        return new String[0];
    }

    private static boolean isIpv4Literal(String s) {
        if (s == null) {
            return false;
        }
        String[] p = s.split("\\.");
        if (p.length != 4) {
            return false;
        }
        for (String seg : p) {
            if (seg.isEmpty() || seg.length() > 3) {
                return false;
            }
            for (int i = 0; i < seg.length(); i++) {
                char c = seg.charAt(i);
                if (c < '0' || c > '9') {
                    return false;
                }
            }
            int v = Integer.parseInt(seg);
            if (v < 0 || v > 255) {
                return false;
            }
        }
        return true;
    }

    private synchronized byte[] getCached(String key) {
        CacheEntry entry = cache.get(key);
        if (entry == null) {
            return null;
        }
        if (System.currentTimeMillis() > entry.expiresAt) {
            cache.remove(key);
            return null;
        }
        return entry.response;
    }

    private synchronized void putCached(String key, byte[] resp) {
        cache.put(key, new CacheEntry(resp, System.currentTimeMillis() + CACHE_TTL_MS));
    }

    private SSLSocket openProtectedTlsSocket(String ipLiteral, int port) throws IOException {
        Socket raw = new Socket();
        try {
            // Bind ephemeral port first so underlying OS fd >= 0 exists before VpnService.protect(Socket)
            raw.bind(new InetSocketAddress(0));
            if (protector != null && !protector.protectSocket(raw)) {
                throw new IOException("VpnService.protect failed for DoH socket");
            }
            InetAddress addr = InetAddress.getByAddress(endpoint.host, parseIpv4Literal(ipLiteral));
            raw.connect(new InetSocketAddress(addr, port), CONNECT_TIMEOUT_MS);
            raw.setSoTimeout(READ_TIMEOUT_MS);
            raw.setTcpNoDelay(true);
            SSLSocketFactory factory = (SSLSocketFactory) SSLSocketFactory.getDefault();
            SSLSocket ssl = (SSLSocket) factory.createSocket(raw, endpoint.host, port, true);
            SSLParameters params = ssl.getSSLParameters();
            params.setEndpointIdentificationAlgorithm("HTTPS");
            ssl.setSSLParameters(params);
            ssl.startHandshake();
            return ssl;
        } catch (IOException | RuntimeException e) {
            closeSocketSafely(raw);
            if (e instanceof IOException) {
                throw (IOException) e;
            }
            throw new IOException("DoH TLS handshake error", e);
        }
    }

    private byte[] queryDoH(String ipLiteral, byte[] dnsQuery) throws IOException {
        PooledTlsConn pooled = dohPool.poll();
        if (pooled != null) {
            if (pooled.isUsable()) {
                try {
                    byte[] res = sendDoHOverConn(pooled, dnsQuery);
                    if (res != null && res.length >= 12) {
                        if (!dohPool.offer(pooled)) {
                            pooled.close();
                        }
                        return res;
                    }
                } catch (IOException e) {
                    VeloLog.w(TAG, "Pooled DoH connection stale, reopening", e);
                }
            }
            pooled.close();
        }

        PooledTlsConn fresh = new PooledTlsConn(openProtectedTlsSocket(ipLiteral, endpoint.port));
        try {
            byte[] res = sendDoHOverConn(fresh, dnsQuery);
            if (res != null && res.length >= 12) {
                if (!dohPool.offer(fresh)) {
                    fresh.close();
                }
                return res;
            }
            fresh.close();
            return null;
        } catch (IOException e) {
            fresh.close();
            throw e;
        }
    }

    private byte[] sendDoHOverConn(PooledTlsConn conn, byte[] dnsQuery) throws IOException {
        String hostHdr = endpoint.port == 443 ? endpoint.host : (endpoint.host + ":" + endpoint.port);
        String reqHeader = "POST " + endpoint.path + " HTTP/1.1\r\n"
                + "Host: " + hostHdr + "\r\n"
                + "Content-Type: application/dns-message\r\n"
                + "Accept: application/dns-message\r\n"
                + "Content-Length: " + dnsQuery.length + "\r\n"
                + "Connection: keep-alive\r\n\r\n";
        byte[] hdr = reqHeader.getBytes(StandardCharsets.US_ASCII);
        byte[] frame = new byte[hdr.length + dnsQuery.length];
        System.arraycopy(hdr, 0, frame, 0, hdr.length);
        System.arraycopy(dnsQuery, 0, frame, hdr.length, dnsQuery.length);
        conn.out.write(frame);
        conn.out.flush();
        return readHttpResponse(conn.in);
    }

    /**
     * Closes pooled connections on a worker thread: closing a TLS socket writes close_notify, which is
     * network I/O and crashed the app (NetworkOnMainThreadException) when the service reloaded its client.
     */
    public void closeAll() {
        final java.util.List<PooledTlsConn> drained = new java.util.ArrayList<PooledTlsConn>();
        PooledTlsConn c;
        while ((c = dohPool.poll()) != null) {
            drained.add(c);
        }
        if (drained.isEmpty()) {
            return;
        }
        Thread t = VeloExecutors.newThread("VeloDoH-close", new Runnable() {
            @Override
            public void run() {
                for (PooledTlsConn conn : drained) {
                    conn.close();
                }
            }
        });
        t.setDaemon(true);
        t.start();
    }

    /** True when this client talks to the same DoH endpoint (no need to rebuild it). */
    public boolean sameEndpoint(SecureDnsConfig.Endpoint other) {
        return other != null && endpoint.host.equals(other.host) && endpoint.port == other.port
                && endpoint.path.equals(other.path);
    }

    private static void closeSocketSafely(Socket s) {
        if (s != null) {
            try {
                s.close();
            } catch (IOException e) {
                VeloLog.w(TAG, "Socket close warning", e);
            }
        }
    }

    private byte[] queryDoT(String ipLiteral, byte[] dnsQuery) throws IOException {
        try (SSLSocket ssl = openProtectedTlsSocket(ipLiteral, 853)) {
            DataOutputStream out = new DataOutputStream(ssl.getOutputStream());
            out.writeShort(dnsQuery.length);
            out.write(dnsQuery);
            out.flush();
            DataInputStream in = new DataInputStream(new BufferedInputStream(ssl.getInputStream()));
            int respLen = in.readUnsignedShort();
            if (respLen < 12 || respLen > 4096) {
                return null;
            }
            byte[] buf = new byte[respLen];
            in.readFully(buf);
            return buf;
        }
    }

    private byte[] queryUdp(String ipLiteral, byte[] dnsQuery) throws IOException {
        try (DatagramSocket ds = new DatagramSocket()) {
            if (protector != null) {
                protector.protectDatagram(ds);
            }
            ds.setSoTimeout(2000);
            InetAddress addr = InetAddress.getByAddress(ipLiteral, parseIpv4Literal(ipLiteral));
            DatagramPacket req = new DatagramPacket(dnsQuery, dnsQuery.length, addr, 53);
            ds.send(req);
            byte[] buf = new byte[1472];
            DatagramPacket resp = new DatagramPacket(buf, buf.length);
            ds.receive(resp);
            byte[] out = new byte[resp.getLength()];
            System.arraycopy(buf, 0, out, 0, resp.getLength());
            return out;
        }
    }

    public static byte[] readHttpResponse(InputStream in) throws IOException {
        String statusLine = readAsciiLine(in);
        if (statusLine == null || !statusLine.contains(" 200")) {
            return null;
        }
        int contentLength = -1;
        boolean chunked = false;
        while (true) {
            String line = readAsciiLine(in);
            if (line == null || line.isEmpty()) {
                break;
            }
            String lower = line.toLowerCase(Locale.ROOT);
            if (lower.startsWith("content-length:")) {
                try {
                    contentLength = Integer.parseInt(line.substring(15).trim());
                } catch (NumberFormatException e) {
                    VeloLog.w(TAG, "Malformed Content-Length header", e);
                }
            } else if (lower.startsWith("transfer-encoding:") && lower.contains("chunked")) {
                chunked = true;
            }
        }
        if (chunked) {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            while (true) {
                String szLine = readAsciiLine(in);
                if (szLine == null) {
                    break;
                }
                int chunkSize = parseChunkSizeHex(szLine);
                if (chunkSize == 0) {
                    break;
                }
                if (baos.size() + chunkSize > 65536) {
                    throw new IOException("DoH chunked response exceeds 64 KiB cap");
                }
                byte[] chunk = readExact(in, chunkSize);
                baos.write(chunk);
                readAsciiLine(in);
            }
            return baos.toByteArray();
        }
        if (contentLength == 0) {
            return new byte[0];
        }
        if (contentLength > 0 && contentLength <= 8192) {
            return readExact(in, contentLength);
        }
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[512];
        int r;
        while ((r = in.read(buf)) != -1 && baos.size() < 8192) {
            baos.write(buf, 0, r);
        }
        return baos.toByteArray();
    }

    static int parseChunkSizeHex(String szLine) throws IOException {
        if (szLine == null) {
            throw new IOException("Missing DoH chunk size line");
        }
        int semi = szLine.indexOf(';');
        String clean = (semi >= 0 ? szLine.substring(0, semi) : szLine).trim();
        if (clean.isEmpty()) {
            throw new IOException("Empty DoH chunk size");
        }
        final int chunkSize;
        try {
            chunkSize = Integer.parseInt(clean, 16);
        } catch (NumberFormatException e) {
            throw new IOException("Malformed DoH chunk size hex: " + clean, e);
        }
        if (chunkSize < 0 || chunkSize > 65536) {
            throw new IOException("DoH chunk size out of range: " + chunkSize);
        }
        return chunkSize;
    }

    private static byte[] readExact(InputStream in, int len) throws IOException {
        byte[] out = new byte[len];
        int off = 0;
        while (off < len) {
            int r = in.read(out, off, len - off);
            if (r < 0) {
                throw new EOFException("Unexpected EOF reading DoH body");
            }
            off += r;
        }
        return out;
    }

    private static String readAsciiLine(InputStream in) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(64);
        int b;
        boolean readAny = false;
        while ((b = in.read()) != -1) {
            readAny = true;
            if (b == '\n') {
                break;
            }
            if (b != '\r') {
                baos.write(b);
            }
        }
        if (!readAny && baos.size() == 0) {
            return null;
        }
        return new String(baos.toByteArray(), StandardCharsets.US_ASCII);
    }

    private static byte[] parseIpv4Literal(String ip) {
        String[] parts = ip.split("\\.");
        return new byte[]{
                (byte) Integer.parseInt(parts[0]),
                (byte) Integer.parseInt(parts[1]),
                (byte) Integer.parseInt(parts[2]),
                (byte) Integer.parseInt(parts[3])
        };
    }
}
