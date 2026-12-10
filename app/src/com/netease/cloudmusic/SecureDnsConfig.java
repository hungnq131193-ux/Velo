package com.netease.cloudmusic;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;

/**
 * Secure DNS (DNS-over-HTTPS RFC 8484) provider registry and endpoint parser.
 */
public final class SecureDnsConfig {

    public static final int MODE_AUTOMATIC = 0;
    public static final int MODE_CUSTOM_PROVIDER = 1;

    public static final int PROVIDER_CUSTOM = 0;
    public static final int PROVIDER_OPENDNS = 1;
    public static final int PROVIDER_GOOGLE = 2;
    public static final int PROVIDER_CLOUDFLARE = 3;
    public static final int PROVIDER_CLEANBROWSING = 4;
    public static final int PROVIDER_ADGUARD = 5;
    public static final int PROVIDER_QUAD9 = 6;

    public static final String[] DROPDOWN_LABELS = {
            "Tùy chỉnh",
            "OpenDNS",
            "Google (Public DNS)",
            "Cloudflare (1.1.1.1)",
            "CleanBrowsing (Family Filter)",
            "AdGuard DNS (Chặn quảng cáo)",
            "Quad9 (Bảo mật)"
    };

    public static final class Endpoint {
        public final String label;
        public final String host;
        public final int port;
        public final String path;
        public final String[] bootstrapIps;
        public final boolean supportsDot853;

        public Endpoint(String label, String host, int port, String path, String[] bootstrapIps, boolean supportsDot853) {
            this.label = label;
            this.host = host;
            this.port = port;
            this.path = path;
            this.bootstrapIps = bootstrapIps != null ? bootstrapIps : new String[0];
            this.supportsDot853 = supportsDot853;
        }
    }

    private static final Endpoint EP_OPENDNS = new Endpoint(
            "OpenDNS", "doh.opendns.com", 443, "/dns-query",
            new String[]{"208.67.222.222", "208.67.220.220"}, true);

    private static final Endpoint EP_GOOGLE = new Endpoint(
            "Google (Public DNS)", "dns.google", 443, "/dns-query",
            new String[]{"8.8.8.8", "8.8.4.4"}, true);

    private static final Endpoint EP_CLOUDFLARE = new Endpoint(
            "Cloudflare (1.1.1.1)", "cloudflare-dns.com", 443, "/dns-query",
            new String[]{"1.1.1.1", "1.0.0.1"}, true);

    private static final Endpoint EP_CLEANBROWSING = new Endpoint(
            "CleanBrowsing (Family Filter)", "doh.cleanbrowsing.org", 443, "/doh/family-filter/",
            new String[]{"185.228.168.168", "185.228.169.168"}, true);

    private static final Endpoint EP_ADGUARD = new Endpoint(
            "AdGuard DNS (Chặn quảng cáo)", "dns.adguard-dns.com", 443, "/dns-query",
            new String[]{"94.140.14.14", "94.140.15.15"}, true);

    private static final Endpoint EP_QUAD9 = new Endpoint(
            "Quad9 (Bảo mật)", "dns.quad9.net", 443, "/dns-query",
            new String[]{"9.9.9.9", "149.112.112.112"}, true);

    private SecureDnsConfig() {
    }

    public static Endpoint presetEndpoint(int providerIndex) {
        switch (providerIndex) {
            case PROVIDER_OPENDNS:
                return EP_OPENDNS;
            case PROVIDER_GOOGLE:
                return EP_GOOGLE;
            case PROVIDER_CLEANBROWSING:
                return EP_CLEANBROWSING;
            case PROVIDER_ADGUARD:
                return EP_ADGUARD;
            case PROVIDER_QUAD9:
                return EP_QUAD9;
            case PROVIDER_CLOUDFLARE:
            default:
                return EP_CLOUDFLARE;
        }
    }

    public static Endpoint parseCustomUrl(String rawUrl) {
        if (rawUrl == null) {
            return null;
        }
        String cleaned = rawUrl.trim();
        if (cleaned.isEmpty()) {
            return null;
        }
        int braceIdx = cleaned.indexOf('{');
        if (braceIdx > 0) {
            cleaned = cleaned.substring(0, braceIdx).trim();
        }
        URI uri;
        try {
            uri = new URI(cleaned);
        } catch (URISyntaxException e) {
            return null;
        }
        String scheme = uri.getScheme();
        if (scheme == null || !"https".equalsIgnoreCase(scheme)) {
            return null;
        }
        String host = uri.getHost();
        if (host == null || host.isEmpty() || !host.contains(".")) {
            return null;
        }
        host = host.toLowerCase(Locale.ROOT);
        int port = uri.getPort() > 0 ? uri.getPort() : 443;
        if (port < 1 || port > 65535) {
            return null;
        }
        String path = uri.getRawPath();
        if (path == null || path.isEmpty()) {
            path = "/dns-query";
        }
        if (uri.getRawQuery() != null && !uri.getRawQuery().isEmpty()) {
            path = path + "?" + uri.getRawQuery();
        }
        return new Endpoint(host, host, port, path, knownBootstrapIpsForHost(host), port == 443);
    }

    public static String[] knownBootstrapIpsForHost(String host) {
        if (host == null) {
            return new String[0];
        }
        String h = host.toLowerCase(Locale.ROOT);
        if (h.contains("cloudflare-dns.com") || "one.one.one.one".equals(h)) {
            return new String[]{"1.1.1.1", "1.0.0.1"};
        }
        if ("dns.google".equals(h) || "dns.google.com".equals(h)) {
            return new String[]{"8.8.8.8", "8.8.4.4"};
        }
        if (h.endsWith("opendns.com")) {
            return new String[]{"208.67.222.222", "208.67.220.220"};
        }
        if (h.endsWith("cleanbrowsing.org")) {
            return new String[]{"185.228.168.168", "185.228.169.168"};
        }
        if (h.contains("adguard-dns.com") || h.contains("adguard.com")) {
            return new String[]{"94.140.14.14", "94.140.15.15"};
        }
        if (h.endsWith("quad9.net")) {
            return new String[]{"9.9.9.9", "149.112.112.112"};
        }
        return new String[0];
    }

    public static Endpoint opportunisticForDnsIp(String ip) {
        if (ip == null) {
            return null;
        }
        String t = ip.trim();
        if ("1.1.1.1".equals(t) || "1.0.0.1".equals(t)) {
            return EP_CLOUDFLARE;
        }
        if ("8.8.8.8".equals(t) || "8.8.4.4".equals(t)) {
            return EP_GOOGLE;
        }
        if ("208.67.222.222".equals(t) || "208.67.220.220".equals(t)) {
            return EP_OPENDNS;
        }
        if ("185.228.168.168".equals(t) || "185.228.169.168".equals(t)) {
            return EP_CLEANBROWSING;
        }
        if ("94.140.14.14".equals(t) || "94.140.15.15".equals(t)) {
            return EP_ADGUARD;
        }
        if ("9.9.9.9".equals(t) || "149.112.112.112".equals(t)) {
            return EP_QUAD9;
        }
        return null;
    }

    public static Endpoint opportunisticOrDefaultForDnsIp(String ip) {
        Endpoint matched = opportunisticForDnsIp(ip);
        return matched != null ? matched : EP_CLOUDFLARE;
    }
}
