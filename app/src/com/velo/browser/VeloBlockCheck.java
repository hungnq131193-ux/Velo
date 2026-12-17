package com.velo.browser;

import android.os.Handler;
import android.os.Looper;

import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;

/**
 * 1.2.8: tells "the network blocks this site" apart from "the site is down" when a page does not open.
 *
 * <p>Vietnamese networks block some sites in their DNS: the name does not resolve,
 * or resolves to 0.0.0.0 / a private address / the operator's warning server, so the page fails with a
 * lookup, connection or certificate error. When that happens and Velo's own Secure DNS is not running,
 * the host is looked up once more over DNS-over-HTTPS; if the answers disagree, Velo offers to open the
 * page through Secure DNS. Ad blocking and jump blocking stay as they are.
 */
final class VeloBlockCheck {

    static final int UNKNOWN = 0;
    /** Both answers agree: not a DNS block (site down, or blocked some other way). */
    static final int SAME = 1;
    /** The network's DNS gives no / a fake address while DNS-over-HTTPS has a real one. */
    static final int DNS_BLOCKED = 2;

    private VeloBlockCheck() {
    }

    /** Address the network's DNS may hand out for a blocked name instead of the real one. */
    static boolean isBogusIpv4(String ip) {
        if (ip == null) {
            return true;
        }
        String[] p = ip.split("\\.");
        if (p.length != 4) {
            return false; // IPv6 or garbage: not judged here
        }
        int a;
        int b;
        try {
            a = Integer.parseInt(p[0]);
            b = Integer.parseInt(p[1]);
        } catch (NumberFormatException e) {
            return false;
        }
        return a == 0 || a == 127 || a == 10 || (a == 192 && b == 168) || (a == 172 && b >= 16 && b <= 31)
                || (a == 100 && b >= 64 && b <= 127) || (a == 169 && b == 254);
    }

    /**
     * {@code systemIps}: what the network's DNS answered (empty when the lookup failed);
     * {@code dohIp}: the DNS-over-HTTPS answer (null when that failed too).
     */
    static int verdict(List<String> systemIps, String dohIp) {
        if (dohIp == null || isBogusIpv4(dohIp)) {
            return UNKNOWN;
        }
        if (systemIps == null || systemIps.isEmpty()) {
            return DNS_BLOCKED;
        }
        boolean anyReal = false;
        for (String ip : systemIps) {
            if (dohIp.equals(ip)) {
                return SAME;
            }
            if (ip != null && ip.indexOf(':') < 0 && !isBogusIpv4(ip)) {
                anyReal = true;
            }
        }
        // different real addresses are normal for big CDNs; only fake ones count as a block
        return anyReal ? SAME : DNS_BLOCKED;
    }

    /** WebView error codes worth a DNS check (lookup, connect, timeout, TLS, generic failure). */
    static boolean worthChecking(int webViewErrorCode) {
        switch (webViewErrorCode) {
            case -2:  // ERROR_HOST_LOOKUP
            case -6:  // ERROR_CONNECT
            case -8:  // ERROR_TIMEOUT
            case -11: // ERROR_FAILED_SSL_HANDSHAKE
            case -1:  // ERROR_UNKNOWN (connection reset / refused)
            case -7:  // ERROR_IO
                return true;
            default:
                return false;
        }
    }

    interface Callback {
        void onVerdict(String host, int verdict);
    }

    /** Looks {@code host} up both ways off the UI thread; the callback runs on the main thread. */
    static void check(final String host, final Callback cb) {
        if (host == null || host.isEmpty() || cb == null) {
            return;
        }
        final Handler main = new Handler(Looper.getMainLooper());
        VeloExecutors.net(new Runnable() {
            @Override
            public void run() {
                List<String> sys = new ArrayList<String>();
                try {
                    for (InetAddress a : InetAddress.getAllByName(host)) {
                        sys.add(a.getHostAddress());
                    }
                } catch (Exception e) {
                    // the network's DNS refused the name: exactly what a block looks like
                }
                String doh = null;
                int[] providers = {SecureDnsConfig.PROVIDER_CLOUDFLARE, SecureDnsConfig.PROVIDER_GOOGLE};
                for (int i = 0; i < providers.length && doh == null; i++) {
                    DoHClient c = new DoHClient(null, SecureDnsConfig.presetEndpoint(providers[i]));
                    try {
                        doh = DnsPacketCodec.extractFirstIpv4Answer(
                                c.resolveDoHOnly(DnsPacketCodec.buildARecordQuery(host)));
                    } catch (RuntimeException e) {
                        doh = null;
                    } finally {
                        c.closeAll();
                    }
                }
                final int v = verdict(sys, doh);
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        cb.onVerdict(host, v);
                    }
                });
            }
        });
    }
}
