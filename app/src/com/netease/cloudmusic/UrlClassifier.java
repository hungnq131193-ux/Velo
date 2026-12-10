package com.netease.cloudmusic;

import java.io.UnsupportedEncodingException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLEncoder;
import java.util.Locale;

/**
 * Omnibox URL vs search query classifier with HTTPS-First auto-upgrade
 * and local loopback preservation (127.0.0.1 / localhost).
 */
public final class UrlClassifier {

    public static final String DEFAULT_SEARCH_TEMPLATE = "https://www.google.com/search?q=%s";
    public static final String NTP_URL = "velo://newtab";

    private UrlClassifier() {
    }

    public static String resolveInput(String rawInput, String searchTemplate) {
        String tpl = (searchTemplate != null && searchTemplate.contains("%s"))
                ? searchTemplate : DEFAULT_SEARCH_TEMPLATE;
        if (rawInput == null) {
            return NTP_URL;
        }
        String trimmed = rawInput.trim();
        if (trimmed.isEmpty()) {
            return NTP_URL;
        }
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (lower.startsWith("velo://") || lower.startsWith("about:")) {
            return trimmed;
        }
        if (lower.startsWith("https://")) {
            return trimmed;
        }
        if (lower.startsWith("http://")) {
            return upgradeExternalHttpToHttps(trimmed);
        }
        // Any whitespace in omnibox input always routes to search engine
        for (int i = 0; i < trimmed.length(); i++) {
            if (Character.isWhitespace(trimmed.charAt(i))) {
                return buildSearchUrl(trimmed, tpl);
            }
        }
        if (looksLikeHostOrPath(trimmed)) {
            if (isLoopbackTarget(trimmed)) {
                return "http://" + trimmed;
            }
            return "https://" + trimmed;
        }
        return buildSearchUrl(trimmed, tpl);
    }

    public static String upgradeExternalHttpToHttps(String url) {
        if (url == null) {
            return "";
        }
        String trimmed = url.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (!lower.startsWith("http://")) {
            return trimmed;
        }
        String rest = trimmed.substring(7);
        if (isLoopbackTarget(rest)) {
            return trimmed;
        }
        return "https://" + rest;
    }

    public static boolean isLoopbackUrl(String url) {
        if (url == null) {
            return false;
        }
        String lower = url.trim().toLowerCase(Locale.ROOT);
        if (lower.startsWith("http://")) {
            return isLoopbackTarget(lower.substring(7));
        }
        if (lower.startsWith("https://")) {
            return isLoopbackTarget(lower.substring(8));
        }
        return false;
    }

    private static boolean isLoopbackTarget(String hostAndRest) {
        String lower = hostAndRest.toLowerCase(Locale.ROOT);
        if (lower.startsWith("127.0.0.1")
                || lower.startsWith("localhost:")
                || lower.startsWith("localhost/")
                || lower.equals("localhost")
                || lower.startsWith("[::1]")) {
            return true;
        }
        int end = lower.length();
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if (c == '/' || c == ':' || c == '?' || c == '#') {
                end = i;
                break;
            }
        }
        String host = lower.substring(0, end);
        if (host.endsWith(".local") || host.endsWith(".lan")) {
            return true;
        }
        return isPrivateIpv4(host);
    }

    private static boolean isPrivateIpv4(String host) {
        if (host == null || host.length() < 7 || host.length() > 15) {
            return false;
        }
        String[] p = host.split("\\.");
        if (p.length != 4) {
            return false;
        }
        int[] oct = new int[4];
        for (int i = 0; i < 4; i++) {
            String seg = p[i];
            if (seg.isEmpty() || seg.length() > 3) {
                return false;
            }
            for (int j = 0; j < seg.length(); j++) {
                char c = seg.charAt(j);
                if (c < '0' || c > '9') {
                    return false;
                }
            }
            oct[i] = Integer.parseInt(seg);
            if (oct[i] < 0 || oct[i] > 255) {
                return false;
            }
        }
        if (oct[0] == 10 || oct[0] == 127) {
            return true;
        }
        if (oct[0] == 192 && oct[1] == 168) {
            return true;
        }
        return oct[0] == 172 && oct[1] >= 16 && oct[1] <= 31;
    }

    private static boolean looksLikeHostOrPath(String s) {
        int slash = s.indexOf('/');
        String authority = slash >= 0 ? s.substring(0, slash) : s;
        if (authority.isEmpty()) {
            return false;
        }
        int colon = authority.indexOf(':');
        String host = colon >= 0 ? authority.substring(0, colon) : authority;
        if (host.equalsIgnoreCase("localhost")) {
            return true;
        }
        int dot = host.lastIndexOf('.');
        if (dot <= 0 || dot >= host.length() - 1) {
            return false;
        }
        // Check IPv4
        if (host.matches("\\d{1,3}(\\.\\d{1,3}){3}")) {
            return true;
        }
        String tld = host.substring(dot + 1);
        if (tld.length() < 2 || tld.length() > 18) {
            return false;
        }
        for (int i = 0; i < host.length(); i++) {
            char c = host.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '-' || c == '.';
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    public static String buildSearchUrl(String query, String template) {
        String tpl = (template != null && template.contains("%s")) ? template : DEFAULT_SEARCH_TEMPLATE;
        try {
            String encoded = URLEncoder.encode(query, "UTF-8");
            return tpl.replace("%s", encoded);
        } catch (UnsupportedEncodingException e) {
            VeloLog.w("UrlClassifier", "UTF-8 encoding missing", e);
            return tpl.replace("%s", query.replace(' ', '+'));
        }
    }

    /**
     * The query of a search-results page (Google, Bing, DuckDuckGo, Yahoo, YouTube), or "" for any other URL.
     * Pure Java so it can be unit tested.
     */
    public static String extractSearchQuery(String url) {
        if (url == null || !url.regionMatches(true, 0, "https://", 0, 8)) {
            return "";
        }
        String host = extractHost(url);
        int q = url.indexOf('?');
        if (host.isEmpty() || q < 0) {
            return "";
        }
        String path = url.substring(url.indexOf(host) + host.length(), q);
        int portEnd = path.indexOf('/');
        path = portEnd >= 0 ? path.substring(portEnd) : "/";
        String param;
        // google.com, www.google.com.vn, google.co.jp... (not google.evil.com)
        boolean google = host.matches("(www\\.)?google\\.(com|[a-z]{2}|com?\\.[a-z]{2})");
        if (google && path.equals("/search")) {
            param = "q";
        } else if ((host.equals("www.bing.com") || host.equals("bing.com")) && path.equals("/search")) {
            param = "q";
        } else if (host.equals("duckduckgo.com") && (path.equals("/") || path.isEmpty())) {
            param = "q";
        } else if (host.endsWith("search.yahoo.com") && path.equals("/search")) {
            param = "p";
        } else if ((host.equals("m.youtube.com") || host.equals("www.youtube.com")) && path.equals("/results")) {
            param = "search_query";
        } else {
            return "";
        }
        String query = url.substring(q + 1);
        int hash = query.indexOf('#');
        if (hash >= 0) {
            query = query.substring(0, hash);
        }
        for (String pair : query.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0 && pair.substring(0, eq).equals(param)) {
                try {
                    String v = java.net.URLDecoder.decode(pair.substring(eq + 1), "UTF-8").trim();
                    return v.length() > 200 ? v.substring(0, 200) : v;
                } catch (UnsupportedEncodingException | IllegalArgumentException e) {
                    return "";
                }
            }
        }
        return "";
    }

    public static String extractHost(String url) {
        if (url == null || url.isEmpty()) {
            return "";
        }
        String s = url.trim().toLowerCase(Locale.ROOT);
        if (s.startsWith("http://")) {
            s = s.substring(7);
        } else if (s.startsWith("https://")) {
            s = s.substring(8);
        } else {
            int firstSlash = s.indexOf('/');
            int firstColon = s.indexOf(':');
            if (firstColon >= 0 && (firstSlash < 0 || firstColon < firstSlash)) {
                String beforeColon = s.substring(0, firstColon);
                boolean looksLikeScheme = !beforeColon.isEmpty() && !beforeColon.contains(".");
                if (looksLikeScheme) {
                    return "";
                }
            }
        }
        int end = s.length();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '/' || c == '?' || c == '#') {
                end = i;
                break;
            }
        }
        String authority = s.substring(0, end);
        int at = authority.lastIndexOf('@');
        if (at >= 0) {
            authority = authority.substring(at + 1);
        }
        if (authority.isEmpty()) {
            return "";
        }
        if (authority.startsWith("[")) {
            int close = authority.indexOf(']');
            return close > 1 ? authority.substring(0, close + 1) : "";
        }
        int colon = authority.indexOf(':');
        String host = colon >= 0 ? authority.substring(0, colon) : authority;
        return host.trim();
    }

    public static String extractNormalizedOrigin(String url) {
        if (url == null || url.isEmpty()) {
            return "";
        }
        String s = url.trim().toLowerCase(Locale.ROOT);
        String scheme;
        String rest;
        int defaultPort;
        if (s.startsWith("https://")) {
            scheme = "https";
            rest = s.substring(8);
            defaultPort = 443;
        } else if (s.startsWith("http://")) {
            scheme = "http";
            rest = s.substring(7);
            defaultPort = 80;
        } else {
            return "";
        }
        int end = rest.length();
        for (int i = 0; i < rest.length(); i++) {
            char c = rest.charAt(i);
            if (c == '/' || c == '?' || c == '#') {
                end = i;
                break;
            }
        }
        String authority = rest.substring(0, end);
        int at = authority.lastIndexOf('@');
        if (at >= 0) {
            authority = authority.substring(at + 1);
        }
        if (authority.isEmpty()) {
            return "";
        }
        String host;
        int port = defaultPort;
        if (authority.startsWith("[")) {
            int close = authority.indexOf(']');
            if (close <= 1) {
                return "";
            }
            host = authority.substring(0, close + 1);
            if (close + 1 < authority.length() && authority.charAt(close + 1) == ':') {
                try {
                    port = Integer.parseInt(authority.substring(close + 2));
                } catch (NumberFormatException e) {
                    return "";
                }
            }
        } else {
            int colon = authority.indexOf(':');
            if (colon >= 0) {
                host = authority.substring(0, colon);
                try {
                    port = Integer.parseInt(authority.substring(colon + 1));
                } catch (NumberFormatException e) {
                    return "";
                }
            } else {
                host = authority;
            }
        }
        if (host.isEmpty() || port <= 0 || port > 65535) {
            return "";
        }
        return scheme + "://" + host + ":" + port;
    }

    public static boolean shouldFallbackToHttpsNotice(String pendingUpgradeHost, String failingOrRedirectUrl) {
        if (pendingUpgradeHost == null || pendingUpgradeHost.isEmpty()
                || failingOrRedirectUrl == null || isLoopbackUrl(failingOrRedirectUrl)) {
            return false;
        }
        String targetHost = extractHost(failingOrRedirectUrl);
        if (targetHost.isEmpty()) {
            return false;
        }
        return stripWww(pendingUpgradeHost.toLowerCase(Locale.ROOT)).equals(stripWww(targetHost));
    }

    private static String stripWww(String host) {
        return (host != null && host.startsWith("www.") && host.length() > 4) ? host.substring(4) : host;
    }

    public static String toHttpFallbackUrl(String url) {
        if (url == null) {
            return "";
        }
        String trimmed = url.trim();
        if (trimmed.regionMatches(true, 0, "https://", 0, 8)) {
            return "http://" + trimmed.substring(8);
        }
        return trimmed;
    }

    public static String buildCleanMobileUserAgent(String rawWebViewUa) {
        if (rawWebViewUa == null || rawWebViewUa.trim().isEmpty()) {
            return "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Mobile Safari/537.36";
        }
        // Same reduced UA a normal mobile browser sends: "Linux; Android 10; K" + major version only.
        // The device/"Build/" tokens and "; wv" are WebView fingerprints that make Google refuse sign-in
        // ("This browser or app may not be secure").
        String major = chromeMajor(rawWebViewUa);
        return "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/"
                + major + ".0.0.0 Mobile Safari/537.36";
    }

    /** Major engine version from a UA string ("Chrome/131.0..." -> "131"); "134" when absent. */
    public static String chromeMajor(String ua) {
        if (ua != null) {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("Chrome/(\\d+)").matcher(ua);
            if (m.find()) {
                return m.group(1);
            }
        }
        return "134";
    }

    public static String extractIntentFallbackUrl(String intentUri) {
        if (intentUri == null || !intentUri.regionMatches(true, 0, "intent:", 0, 7)) {
            return null;
        }
        String marker = "S.browser_fallback_url=";
        int idx = intentUri.indexOf(marker);
        if (idx < 0) {
            return null;
        }
        int start = idx + marker.length();
        int semi = intentUri.indexOf(';', start);
        String encoded = semi >= 0 ? intentUri.substring(start, semi) : intentUri.substring(start);
        if (encoded.isEmpty()) {
            return null;
        }
        try {
            String decoded = java.net.URLDecoder.decode(encoded, "UTF-8").trim();
            String lower = decoded.toLowerCase(Locale.ROOT);
            if (lower.startsWith("https://") || lower.startsWith("http://")) {
                return decoded;
            }
        } catch (UnsupportedEncodingException | IllegalArgumentException e) {
            VeloLog.w("UrlClassifier", "Malformed browser_fallback_url in intent", e);
        }
        return null;
    }

    public static String formatDisplayHost(String url) {
        if (url == null || url.isEmpty() || url.startsWith("velo://")) {
            return "";
        }
        String host = extractHost(url);
        if (host.startsWith("www.") && host.length() > 4) {
            host = host.substring(4);
        }
        return host.isEmpty() ? url : host;
    }
}
