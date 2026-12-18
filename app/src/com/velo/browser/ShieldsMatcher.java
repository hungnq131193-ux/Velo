package com.velo.browser;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * High-speed AdGuard-compatible filter engine:
 * - Domain hash-suffix index + wildcard/token-bucketed URL matcher
 * - Resource-type bitmasks ($script, $image, $xhr, $subdocument, $stylesheet, $media, $ping, ~type)
 * - Highest-priority $important rules overriding @@ site exceptions
 * - AdGuard cosmetic rules (##, #@#, #$#) with extended-pseudo-selector poisoning protection
 * - Clean URLs tracking query parameter stripper
 */
public final class ShieldsMatcher {

    public static final int TYPE_OTHER = 1;
    public static final int TYPE_SCRIPT = 1 << 1;
    public static final int TYPE_IMAGE = 1 << 2;
    public static final int TYPE_STYLESHEET = 1 << 3;
    public static final int TYPE_SUBDOCUMENT = 1 << 4;
    public static final int TYPE_XHR = 1 << 5;
    public static final int TYPE_MEDIA = 1 << 6;
    public static final int TYPE_FONT = 1 << 7;
    public static final int TYPE_PING = 1 << 8;
    public static final int TYPE_DOCUMENT = 1 << 9;
    public static final int TYPE_ANY = 0x3FF;

    private static final Set<String> TRACKING_PARAMS = new HashSet<String>(Arrays.asList(
            "fbclid", "gclid", "dclid", "msclkid", "twclid", "yclid", "mc_eid", "igshid",
            "utm_source", "utm_medium", "utm_campaign", "utm_term", "utm_content", "utm_id",
            "_hsenc", "_hsmi", "mkt_tok", "vero_id", "oly_anon_id", "oly_enc_id", "rb_clickid",
            "s_kwcid", "_gl", "ttclid"
    ));

    private static final Set<String> TWO_PART_TLDS = new HashSet<String>(Arrays.asList(
            "com.vn", "net.vn", "org.vn", "edu.vn", "gov.vn", "int.vn", "biz.vn", "info.vn", "name.vn", "pro.vn", "health.vn",
            "co.uk", "org.uk", "ac.uk", "com.au", "net.au", "co.jp", "co.kr", "com.br", "com.cn", "com.tw", "com.hk", "com.sg"
    ));

    private static final String[] EXTENDED_CSS_MARKERS = {
            ":-abp-", ":has-text(", ":contains(", ":xpath(", ":upward(", ":remove(",
            ":style(", ":matches-css(", ":matches-attr(", ":matches-path(",
            ":min-text-length(", ":nth-ancestor(", "[-ext-", ":abp-"
    };

    private static final class NetRule {
        final String pattern;
        final boolean domainAnchor;
        final String[] pathSegments;
        final boolean thirdPartyOnly;
        final boolean firstPartyOnly;
        final boolean popupOnly;
        final boolean important;
        final int typeMask;
        final String[] includeDomains;
        final String[] excludeDomains;
        final String[] denyAllowDomains;

        NetRule(String pattern, boolean domainAnchor, String[] pathSegments,
                boolean thirdPartyOnly, boolean firstPartyOnly, boolean popupOnly,
                boolean important, int typeMask,
                String[] includeDomains, String[] excludeDomains, String[] denyAllowDomains) {
            this.pattern = pattern;
            this.domainAnchor = domainAnchor;
            this.pathSegments = pathSegments;
            this.thirdPartyOnly = thirdPartyOnly;
            this.firstPartyOnly = firstPartyOnly;
            this.popupOnly = popupOnly;
            this.important = important;
            this.typeMask = typeMask;
            this.includeDomains = includeDomains;
            this.excludeDomains = excludeDomains;
            this.denyAllowDomains = denyAllowDomains;
        }

        boolean sameRule(NetRule o) {
            return o != null
                    && domainAnchor == o.domainAnchor
                    && thirdPartyOnly == o.thirdPartyOnly
                    && firstPartyOnly == o.firstPartyOnly
                    && popupOnly == o.popupOnly
                    && important == o.important
                    && typeMask == o.typeMask
                    && Objects.equals(pattern, o.pattern)
                    && Arrays.equals(pathSegments, o.pathSegments)
                    && Arrays.equals(includeDomains, o.includeDomains)
                    && Arrays.equals(excludeDomains, o.excludeDomains)
                    && Arrays.equals(denyAllowDomains, o.denyAllowDomains);
        }
    }

    private static final class CompiledIndex {
        final Set<String> importantDomains = new HashSet<String>(512);
        final Map<String, List<NetRule>> importantDomainRules = new HashMap<String, List<NetRule>>(256);
        final List<NetRule> importantPatternRules = new ArrayList<NetRule>();

        final Set<String> fastBlockDomains = new HashSet<String>(8192);
        final Set<String> fastThirdPartyDomains = new HashSet<String>(8192);
        final Set<String> exceptionDomains = new HashSet<String>(512);
        final Map<String, List<NetRule>> exceptionDomainRules = new HashMap<String, List<NetRule>>(512);
        final Set<String> genericHideDomains = new HashSet<String>(512);
        final Map<String, List<NetRule>> conditionalDomainRules = new HashMap<String, List<NetRule>>(2048);
        final Map<String, List<NetRule>> tokenBuckets = new HashMap<String, List<NetRule>>(2048);
        final List<NetRule> fallbackSubstringRules = new ArrayList<NetRule>();
        final List<NetRule> exceptionPatternRules = new ArrayList<NetRule>();

        final List<String> genericCosmetics = new ArrayList<String>(4096);
        final List<String> exceptableGenericCosmetics = new ArrayList<String>(64);
        final Map<String, List<String>> domainCosmetics = new HashMap<String, List<String>>(2048);
        final Map<String, Set<String>> domainCosmeticExceptions = new HashMap<String, Set<String>>(256);
        final Set<String> globalCosmeticExceptions = new HashSet<String>(64);
        final Map<String, List<String>> domainRawCss = new HashMap<String, List<String>>(256);
        final List<String> genericCookieCosmetics = new ArrayList<String>(256);
        final Map<String, List<String>> domainCookieCosmetics = new HashMap<String, List<String>>(256);
        /** 65,536-bit 2-hash Bloom filter over {@link #tokenBuckets} keys (8 KB, zero false negatives). */
        final long[] tokenBloom = new long[1024];
        /** Runtime partition of {@link #fallbackSubstringRules}: domain-scoped rules indexed by exact/parent page domain. */
        final Map<String, List<NetRule>> pageDomainFallbackRules = new HashMap<String, List<NetRule>>(256);
        /** Runtime 4-gram buckets for ASCII {@link #fallbackSubstringRules} (eliminates 250+ linear indexOf scans/URL). */
        final long[] gram4Bloom = new long[1024];
        final Map<Integer, List<NetRule>> gram4FallbackRules = new HashMap<Integer, List<NetRule>>(256);
        /** Remaining non-ASCII or <4-char fallback rules (typically 0). */
        final List<NetRule> globalFallbackRules = new ArrayList<NetRule>(8);
        boolean hasGram4Fallback = false;
        String cachedGenericCssChunk = "";
        String cachedGenericCookieChunk = "";
        int totalRules = 0;
    }

    private static final class PageHostCache {
        final String url;
        final String host;
        final String base;

        PageHostCache(String url, String host, String base) {
            this.url = url;
            this.host = host;
            this.base = base;
        }
    }

    private static final PageHostCache EMPTY_PAGE = new PageHostCache("", "", "");
    private volatile PageHostCache lastPageCache = EMPTY_PAGE;

    private volatile CompiledIndex index = new CompiledIndex();
    private final Set<String> disabledSiteBaseDomains = Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());

    public int getRuleCount() {
        return index.totalRules;
    }

    public static int inferResourceType(String url, boolean isMainFrame, String secFetchDest, String acceptHeader) {
        if (isMainFrame) {
            return TYPE_DOCUMENT;
        }
        if (secFetchDest != null && !secFetchDest.isEmpty()) {
            String d = secFetchDest.trim().toLowerCase(Locale.ROOT);
            if ("script".equals(d)) return TYPE_SCRIPT;
            if ("image".equals(d)) return TYPE_IMAGE;
            if ("style".equals(d)) return TYPE_STYLESHEET;
            if ("iframe".equals(d) || "frame".equals(d) || "document".equals(d)) return TYPE_SUBDOCUMENT;
            if ("empty".equals(d)) return TYPE_XHR;
            if ("video".equals(d) || "audio".equals(d) || "track".equals(d)) return TYPE_MEDIA;
            if ("font".equals(d)) return TYPE_FONT;
        }
        String lower = url != null ? url.toLowerCase(Locale.ROOT) : "";
        int q = lower.indexOf('?');
        String path = q >= 0 ? lower.substring(0, q) : lower;
        if (path.endsWith(".js") || path.endsWith(".mjs")) return TYPE_SCRIPT;
        if (path.endsWith(".css")) return TYPE_STYLESHEET;
        if (path.endsWith(".png") || path.endsWith(".jpg") || path.endsWith(".jpeg")
                || path.endsWith(".gif") || path.endsWith(".webp") || path.endsWith(".svg")
                || path.endsWith(".ico") || path.endsWith(".avif")) return TYPE_IMAGE;
        if (path.endsWith(".woff") || path.endsWith(".woff2") || path.endsWith(".ttf") || path.endsWith(".otf")) return TYPE_FONT;
        if (path.endsWith(".mp4") || path.endsWith(".webm") || path.endsWith(".m3u8") || path.endsWith(".mp3")) return TYPE_MEDIA;
        if (acceptHeader != null && !acceptHeader.isEmpty()) {
            String a = acceptHeader.toLowerCase(Locale.ROOT);
            if (a.startsWith("image/")) return TYPE_IMAGE;
            if (a.startsWith("text/css")) return TYPE_STYLESHEET;
            if (a.contains("javascript")) return TYPE_SCRIPT;
            if (a.contains("text/html")) return TYPE_SUBDOCUMENT;
            if (a.contains("application/json")) return TYPE_XHR;
        }
        return TYPE_OTHER;
    }

    public static final class DiagnosticReport {
        public final int blockedAds;
        public final int allowedClean;
        public final String summary;

        public DiagnosticReport(int blockedAds, int allowedClean, String summary) {
            this.blockedAds = blockedAds;
            this.allowedClean = allowedClean;
            this.summary = summary;
        }
    }

    public DiagnosticReport runSelfDiagnostic() {
        String[][] adProbes = {
                {"https://securepubads.g.doubleclick.net/gampad/ads", "https://vnexpress.net/"},
                {"https://www.googlesyndication.com/pagead/js/adsbygoogle.js", "https://dantri.com.vn/"},
                {"https://adi.admicro.vn/adt/banners/banner.js", "https://dantri.com.vn/"},
                {"https://jsc.mgid.com/site/123.js", "https://24h.com.vn/"},
                {"https://cdn.taboola.com/libtrc/impl.js", "https://tinhte.vn/"},
                {"https://static.criteo.net/banners/atrk.gif", "https://24h.com.vn/"}
        };
        String[][] cleanProbes = {
                {"https://vnexpress.net/thoi-su", "https://vnexpress.net/"},
                {"https://m.youtube.com/watch?v=123", "https://m.youtube.com/"}
        };
        int blocked = 0;
        for (String[] p : adProbes) {
            if (shouldBlock(p[0], p[1], false, true, TYPE_SCRIPT)) {
                blocked++;
            }
        }
        int allowed = 0;
        for (String[] p : cleanProbes) {
            if (!shouldBlock(p[0], p[1], true, true, TYPE_DOCUMENT)) {
                allowed++;
            }
        }
        String sum = "Bộ lọc đã chặn " + blocked + "/" + adProbes.length + " mẫu quảng cáo • Cho qua "
                + allowed + "/" + cleanProbes.length + " trang sạch";
        return new DiagnosticReport(blocked, allowed, sum);
    }

    public Set<String> getDisabledSitesSnapshot() {
        return new LinkedHashSet<String>(disabledSiteBaseDomains);
    }

    public void setDisabledSites(Set<String> domains) {
        disabledSiteBaseDomains.clear();
        if (domains != null) {
            for (String d : domains) {
                if (d != null && !d.trim().isEmpty()) {
                    disabledSiteBaseDomains.add(registrableDomain(extractHost(d)));
                }
            }
        }
    }

    public void setSiteShieldsEnabled(String pageUrlOrHost, boolean enabled) {
        String host = extractHost(pageUrlOrHost);
        if (host.isEmpty()) {
            return;
        }
        String base = registrableDomain(host);
        if (enabled) {
            disabledSiteBaseDomains.remove(base);
        } else {
            disabledSiteBaseDomains.add(base);
        }
    }

    public boolean isSiteShieldsEnabled(String pageUrlOrHost) {
        String host = extractHost(pageUrlOrHost);
        if (host.isEmpty()) {
            return true;
        }
        return !disabledSiteBaseDomains.contains(registrableDomain(host));
    }

    public static boolean isStandardCssSelector(String sel) {
        if (sel == null) {
            return false;
        }
        String s = sel.trim();
        if (s.isEmpty() || s.length() > 220) {
            return false;
        }
        if (s.indexOf('{') >= 0 || s.indexOf('}') >= 0 || s.startsWith("+js(")) {
            return false;
        }
        String lower = s.toLowerCase(Locale.ROOT);
        for (int i = 0; i < EXTENDED_CSS_MARKERS.length; i++) {
            if (lower.contains(EXTENDED_CSS_MARKERS[i])) {
                return false;
            }
        }
        int sq = 0;
        int par = 0;
        char quote = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (quote != 0) {
                if (c == '\\' && i + 1 < s.length()) {
                    i++;
                } else if (c == quote) {
                    quote = 0;
                }
                continue;
            }
            if (c == '\'' || c == '"') {
                quote = c;
            } else if (c == '[') {
                sq++;
            } else if (c == ']') {
                sq--;
                if (sq < 0) return false;
            } else if (c == '(') {
                par++;
            } else if (c == ')') {
                par--;
                if (par < 0) return false;
            }
        }
        return quote == 0 && sq == 0 && par == 0;
    }

    private static boolean isSafeRawCssDeclaration(String cssRule) {
        if (cssRule == null) return false;
        String s = cssRule.trim();
        if (s.length() < 5 || s.length() > 300) return false;
        int open = s.indexOf('{');
        int close = s.lastIndexOf('}');
        if (open <= 0 || close <= open || close != s.length() - 1) return false;
        String selector = s.substring(0, open).trim();
        if (!isStandardCssSelector(selector)) return false;
        String body = s.substring(open + 1, close).toLowerCase(Locale.ROOT);
        return !body.contains("@import") && !body.contains("url(") && !body.contains("expression(");
    }

    public void loadRulesFromString(String rulesText, boolean reset) throws IOException {
        if (rulesText == null) {
            return;
        }
        loadRulesFromStream(new ByteArrayInputStream(rulesText.getBytes(StandardCharsets.UTF_8)), reset);
    }

    public synchronized void loadRulesFromStream(InputStream in, boolean reset) throws IOException {
        CompiledIndex next = reset ? new CompiledIndex() : cloneBase(this.index);
        BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8), 32768);
        Set<String> seenGeneric = new LinkedHashSet<String>(next.genericCosmetics);
        seenGeneric.addAll(next.exceptableGenericCosmetics);
        Set<String> seenCookieGeneric = new LinkedHashSet<String>(next.genericCookieCosmetics);
        Set<String> badFilterDomains = new HashSet<String>();
        Set<String> allDomainExceptedSels = new HashSet<String>();
        for (Set<String> exSet : next.domainCosmeticExceptions.values()) {
            allDomainExceptedSels.addAll(exSet);
        }

        String rawLine;
        while ((rawLine = br.readLine()) != null) {
            String line = rawLine.trim();
            if (line.isEmpty()) {
                continue;
            }
            boolean isCookieRule = false;
            if (line.startsWith("!#cookie ")) {
                isCookieRule = true;
                line = line.substring(9).trim();
            } else if (line.charAt(0) == '!' || line.charAt(0) == '[') {
                continue;
            }

            // 1. Exclude AdGuard/uBO scriptlets & extended JS cosmetic rules BEFORE network parsing!
            if (line.contains("#%#") || line.contains("#@%#")
                    || line.contains("#?#") || line.contains("#@?#")
                    || line.contains("#$?#") || line.contains("#@$?#")
                    || line.contains("##+js(") || line.contains("#@#+js(")
                    || line.contains("$$") || line.contains("$@$")) {
                continue;
            }

            // 2. AdGuard #$# CSS injection rules & #$@# exceptions
            if (line.contains("#@$#") || line.contains("#$@#")) {
                continue;
            }
            int cssInjIdx = line.indexOf("#$#");
            if (cssInjIdx >= 0) {
                String domPart = line.substring(0, cssInjIdx).trim();
                String rawCss = line.substring(cssInjIdx + 3).trim();
                if (!domPart.isEmpty() && isSafeRawCssDeclaration(rawCss)) {
                    for (String d : domPart.split(",")) {
                        d = d.trim().toLowerCase(Locale.ROOT);
                        if (d.isEmpty() || d.charAt(0) == '~') continue;
                        List<String> list = next.domainRawCss.get(d);
                        if (list == null) {
                            list = new ArrayList<String>(2);
                            next.domainRawCss.put(d, list);
                        }
                        if (!list.contains(rawCss)) {
                            list.add(rawCss);
                        }
                    }
                }
                continue;
            }

            // 3. Cosmetic exception rules (#@#)
            int cosmExcIdx = line.indexOf("#@#");
            if (cosmExcIdx >= 0) {
                String domPart = line.substring(0, cosmExcIdx).trim();
                String selector = line.substring(cosmExcIdx + 3).trim();
                if (!selector.isEmpty()) {
                    if (domPart.isEmpty()) {
                        next.globalCosmeticExceptions.add(selector);
                    } else {
                        allDomainExceptedSels.add(selector);
                        for (String d : domPart.split(",")) {
                            d = d.trim().toLowerCase(Locale.ROOT);
                            if (d.isEmpty() || d.charAt(0) == '~') continue;
                            Set<String> set = next.domainCosmeticExceptions.get(d);
                            if (set == null) {
                                set = new HashSet<String>(4);
                                next.domainCosmeticExceptions.put(d, set);
                            }
                            set.add(selector);
                        }
                    }
                }
                continue;
            }

            // 4. Standard element hiding rules (##)
            int hashIdx = line.indexOf("##");
            if (hashIdx >= 0) {
                String domPart = line.substring(0, hashIdx).trim();
                String selector = line.substring(hashIdx + 2).trim();
                if (!isStandardCssSelector(selector)) {
                    continue;
                }
                if (domPart.isEmpty()) {
                    if (isCookieRule) {
                        seenCookieGeneric.add(selector);
                    } else {
                        seenGeneric.add(selector);
                    }
                } else {
                    String[] doms = domPart.split(",");
                    Map<String, List<String>> targetMap = isCookieRule ? next.domainCookieCosmetics : next.domainCosmetics;
                    for (String d : doms) {
                        d = d.trim().toLowerCase(Locale.ROOT);
                        if (d.isEmpty() || d.charAt(0) == '~') {
                            continue;
                        }
                        List<String> list = targetMap.get(d);
                        if (list == null) {
                            list = new ArrayList<String>(4);
                            targetMap.put(d, list);
                        }
                        if (!list.contains(selector)) {
                            list.add(selector);
                        }
                    }
                }
                continue;
            }

            // 5. Network filtering rules
            boolean isException = line.startsWith("@@");
            String body = isException ? line.substring(2) : line;
            if (body.isEmpty() || (body.startsWith("/") && body.endsWith("/") && body.length() > 2)) {
                continue;
            }
            String opts = null;
            int dollarIdx = findOptionsDollar(body);
            if (dollarIdx >= 0) {
                opts = body.substring(dollarIdx + 1);
                body = body.substring(0, dollarIdx);
            }

            boolean thirdParty = false;
            boolean firstParty = false;
            boolean popupOnly = false;
            boolean ghideOpt = false;
            boolean important = false;
            int posTypes = 0;
            int negTypes = 0;
            List<String> incDom = null;
            List<String> excDom = null;
            List<String> denyAllow = null;
            boolean unsupportedOpt = false;

            if (opts != null && !opts.isEmpty()) {
                String[] optTokens = opts.toLowerCase(Locale.ROOT).split(",");
                for (String tok : optTokens) {
                    tok = tok.trim();
                    if (tok.isEmpty()) {
                        continue;
                    }
                    if ("badfilter".equals(tok)) {
                        if (!isException && body.startsWith("||")) {
                            String rem = body.substring(2).toLowerCase(Locale.ROOT);
                            int cIdx = rem.indexOf('^');
                            int sIdx = rem.indexOf('/');
                            String bfHost = (cIdx >= 0 && (sIdx < 0 || cIdx < sIdx)) ? rem.substring(0, cIdx)
                                    : (sIdx >= 0 ? rem.substring(0, sIdx) : rem);
                            if (!bfHost.isEmpty() && incDom == null && excDom == null) {
                                badFilterDomains.add(bfHost);
                            }
                        }
                        unsupportedOpt = true;
                        break;
                    } else if ("ehide".equals(tok) || "elemhide".equals(tok)
                            || "shide".equals(tok) || "specifichide".equals(tok)
                            || "jsinject".equals(tok) || "content".equals(tok) || "urlblock".equals(tok)
                            || "extension".equals(tok) || "cname".equals(tok)
                            || "document".equals(tok) || "doc".equals(tok) || "all".equals(tok)
                            || tok.startsWith("app=") || tok.startsWith("~app=")
                            || tok.startsWith("csp") || tok.startsWith("redirect-rule")
                            || tok.startsWith("removeparam") || tok.startsWith("removeheader")
                            || tok.startsWith("replace=") || tok.startsWith("hls=")
                            || tok.startsWith("jsonprune") || tok.startsWith("permissions")
                            || tok.startsWith("referrerpolicy") || tok.startsWith("rewrite")
                            || tok.startsWith("header=") || tok.startsWith("method=")
                            || tok.startsWith("to=")) {
                        unsupportedOpt = true;
                        break;
                    } else if ("important".equals(tok)) {
                        important = true;
                    } else if ("ghide".equals(tok) || "generichide".equals(tok)) {
                        ghideOpt = true;
                    } else if ("popup".equals(tok) || "popunder".equals(tok)) {
                        popupOnly = true;
                    } else if ("third-party".equals(tok) || "3p".equals(tok)) {
                        thirdParty = true;
                    } else if ("~third-party".equals(tok) || "first-party".equals(tok) || "1p".equals(tok)) {
                        firstParty = true;
                    } else if ("script".equals(tok)) {
                        posTypes |= TYPE_SCRIPT;
                    } else if ("~script".equals(tok)) {
                        negTypes |= TYPE_SCRIPT;
                    } else if ("image".equals(tok) || "img".equals(tok)) {
                        posTypes |= TYPE_IMAGE;
                    } else if ("~image".equals(tok) || "~img".equals(tok)) {
                        negTypes |= TYPE_IMAGE;
                    } else if ("stylesheet".equals(tok) || "css".equals(tok)) {
                        posTypes |= TYPE_STYLESHEET;
                    } else if ("~stylesheet".equals(tok) || "~css".equals(tok)) {
                        negTypes |= TYPE_STYLESHEET;
                    } else if ("subdocument".equals(tok) || "frame".equals(tok)) {
                        posTypes |= TYPE_SUBDOCUMENT;
                    } else if ("~subdocument".equals(tok) || "~frame".equals(tok)) {
                        negTypes |= TYPE_SUBDOCUMENT;
                    } else if ("xmlhttprequest".equals(tok) || "xhr".equals(tok)) {
                        posTypes |= TYPE_XHR;
                    } else if ("~xmlhttprequest".equals(tok) || "~xhr".equals(tok)) {
                        negTypes |= TYPE_XHR;
                    } else if ("media".equals(tok)) {
                        posTypes |= TYPE_MEDIA;
                    } else if ("~media".equals(tok)) {
                        negTypes |= TYPE_MEDIA;
                    } else if ("font".equals(tok)) {
                        posTypes |= TYPE_FONT;
                    } else if ("~font".equals(tok)) {
                        negTypes |= TYPE_FONT;
                    } else if ("ping".equals(tok) || "beacon".equals(tok)) {
                        posTypes |= TYPE_PING;
                    } else if ("~ping".equals(tok) || "~beacon".equals(tok)) {
                        negTypes |= TYPE_PING;
                    } else if ("other".equals(tok) || "websocket".equals(tok) || "object".equals(tok)) {
                        posTypes |= TYPE_OTHER;
                    } else if ("~other".equals(tok) || "~websocket".equals(tok) || "~object".equals(tok)) {
                        negTypes |= TYPE_OTHER;
                    } else if (tok.startsWith("denyallow=")) {
                        String[] daList = tok.substring(10).split("\\|");
                        for (String da : daList) {
                            da = da.trim();
                            if (!da.isEmpty()) {
                                if (denyAllow == null) denyAllow = new ArrayList<String>(4);
                                denyAllow.add(da);
                            }
                        }
                    } else if (tok.startsWith("domain=")) {
                        String[] dList = tok.substring(7).split("\\|");
                        for (String dm : dList) {
                            dm = dm.trim();
                            if (dm.isEmpty()) continue;
                            if (dm.charAt(0) == '~') {
                                if (excDom == null) excDom = new ArrayList<String>(2);
                                excDom.add(dm.substring(1));
                            } else {
                                if (incDom == null) incDom = new ArrayList<String>(2);
                                incDom.add(dm);
                            }
                        }
                    } else if ("match-case".equals(tok) || "~match-case".equals(tok)
                            || "empty".equals(tok) || "mp4".equals(tok)
                            || "noopjs".equals(tok) || "nooptext".equals(tok)
                            || "noopframe".equals(tok) || "1x1.gif".equals(tok)
                            || tok.startsWith("redirect=")) {
                        // Supported AdGuard response/matching hint; rule remains active
                    } else {
                        // Unknown or non-network AdGuard modifier ($stealth, $cookie, $genericblock, etc.):
                        // MUST skip rather than misinterpreting as an unconditional block/whitelist!
                        unsupportedOpt = true;
                        break;
                    }
                }
            }
            if (unsupportedOpt) {
                continue;
            }
            if (ghideOpt) {
                if (isException && body.startsWith("||")) {
                    String rem = body.substring(2).toLowerCase(Locale.ROOT);
                    int end = rem.length();
                    int caret = rem.indexOf('^');
                    int slash = rem.indexOf('/');
                    if (caret >= 0 && caret < end) end = caret;
                    if (slash >= 0 && slash < end) end = slash;
                    String ghHost = rem.substring(0, end);
                    if (!ghHost.isEmpty() && ghHost.indexOf('.') >= 0) {
                        next.genericHideDomains.add(ghHost);
                    }
                }
                continue;
            }

            int typeMask = (posTypes != 0 ? posTypes : TYPE_ANY) & (~negTypes);
            if (typeMask == 0 && !popupOnly) {
                continue;
            }

            String[] incArr = incDom != null ? incDom.toArray(new String[0]) : null;
            String[] excArr = excDom != null ? excDom.toArray(new String[0]) : null;
            String[] denyAllowArr = denyAllow != null ? denyAllow.toArray(new String[0]) : null;

            if (body.startsWith("||")) {
                String rem = body.substring(2).toLowerCase(Locale.ROOT);
                String host;
                String rawAfter = null;
                int caret = rem.indexOf('^');
                int slash = rem.indexOf('/');
                if (caret >= 0 && (slash < 0 || caret < slash)) {
                    host = rem.substring(0, caret);
                    String after = rem.substring(caret + 1).replace("^", "");
                    if (!after.isEmpty()) {
                        rawAfter = after;
                    }
                } else if (slash >= 0) {
                    host = rem.substring(0, slash);
                    String after = rem.substring(slash).replace("^", "");
                    if (after.length() > 1) {
                        rawAfter = after;
                    }
                } else {
                    host = rem;
                }
                if (host.endsWith("|")) {
                    host = host.substring(0, host.length() - 1);
                }
                if (host.isEmpty() || host.indexOf('*') >= 0 || host.indexOf('.') < 0) {
                    continue;
                }
                String[] pathSegs = parsePathSegments(rawAfter);
                if (rawAfter != null && pathSegs == null) {
                    continue;
                }
                boolean unconditionalType = (typeMask == TYPE_ANY);
                boolean plainDomainOnly = pathSegs == null && incArr == null && excArr == null
                        && denyAllowArr == null && !popupOnly && !firstParty;

                if (isException) {
                    if (plainDomainOnly && !thirdParty && unconditionalType) {
                        next.exceptionDomains.add(host);
                    } else {
                        addDomainRule(next.exceptionDomainRules, host,
                                new NetRule(host, true, pathSegs, thirdParty, firstParty, popupOnly,
                                        important, typeMask, incArr, excArr, denyAllowArr));
                    }
                } else if (important) {
                    if (plainDomainOnly && !thirdParty && unconditionalType) {
                        next.importantDomains.add(host);
                    } else {
                        addDomainRule(next.importantDomainRules, host,
                                new NetRule(host, true, pathSegs, thirdParty, firstParty, popupOnly,
                                        true, typeMask, incArr, excArr, denyAllowArr));
                    }
                } else {
                    if (plainDomainOnly && unconditionalType) {
                        if (thirdParty) {
                            next.fastThirdPartyDomains.add(host);
                        } else {
                            next.fastBlockDomains.add(host);
                        }
                    } else {
                        addDomainRule(next.conditionalDomainRules, host,
                                new NetRule(host, true, pathSegs, thirdParty, firstParty, popupOnly,
                                        false, typeMask, incArr, excArr, denyAllowArr));
                    }
                }
            } else {
                String pat = body.toLowerCase(Locale.ROOT).replace("^", "");
                if (pat.startsWith("|") && !pat.startsWith("http")) {
                    pat = pat.substring(1);
                }
                if (pat.endsWith("|")) {
                    pat = pat.substring(0, pat.length() - 1);
                }
                while (pat.startsWith("*")) pat = pat.substring(1);
                while (pat.endsWith("*")) pat = pat.substring(0, pat.length() - 1);
                if (pat.isEmpty()) {
                    if (!isException && incArr != null && (popupOnly || denyAllowArr != null)) {
                        addUniqueRule(next.fallbackSubstringRules, new NetRule("", false, null, thirdParty, firstParty,
                                popupOnly, important, typeMask, incArr, excArr, denyAllowArr));
                    }
                    continue;
                }
                String[] wildSegs = pat.indexOf('*') >= 0 ? parsePathSegments(pat) : null;
                String anchorPat = wildSegs != null ? longestSegment(wildSegs) : pat;
                if (anchorPat == null || anchorPat.length() < 4) {
                    continue;
                }
                NetRule rule = new NetRule(pat, false, wildSegs, thirdParty, firstParty, popupOnly,
                        important, typeMask, incArr, excArr, denyAllowArr);
                if (isException) {
                    addUniqueRule(next.exceptionPatternRules, rule);
                } else if (important) {
                    addUniqueRule(next.importantPatternRules, rule);
                } else {
                    String bestToken = extractBestToken(anchorPat);
                    if (bestToken != null) {
                        List<NetRule> bucket = next.tokenBuckets.get(bestToken);
                        if (bucket == null) {
                            bucket = new ArrayList<NetRule>(2);
                            next.tokenBuckets.put(bestToken, bucket);
                        }
                        addUniqueRule(bucket, rule);
                    } else {
                        addUniqueRule(next.fallbackSubstringRules, rule);
                    }
                }
            }
        }

        if (!badFilterDomains.isEmpty()) {
            next.fastBlockDomains.removeAll(badFilterDomains);
            next.fastThirdPartyDomains.removeAll(badFilterDomains);
            next.importantDomains.removeAll(badFilterDomains);
        }

        // Partition generic cosmetics into unexcepted (99.8%, pre-cached string) vs domain-exceptable
        next.genericCosmetics.clear();
        next.exceptableGenericCosmetics.clear();
        for (String sel : seenGeneric) {
            if (next.globalCosmeticExceptions.contains(sel)) {
                continue;
            }
            if (allDomainExceptedSels.contains(sel)) {
                next.exceptableGenericCosmetics.add(sel);
            } else {
                next.genericCosmetics.add(sel);
            }
        }
        next.genericCookieCosmetics.clear();
        for (String sel : seenCookieGeneric) {
            if (!next.globalCosmeticExceptions.contains(sel)) {
                next.genericCookieCosmetics.add(sel);
            }
        }
        next.cachedGenericCssChunk = joinSelectorsCss(next.genericCosmetics);
        next.cachedGenericCookieChunk = joinSelectorsCss(next.genericCookieCosmetics);
        rebuildRuntimeTables(next);
        next.totalRules = computeAccurateRuleCount(next);
        this.index = next;
    }

    // ------------------------------------------------------------------ compiled index cache
    //
    // Parsing ~100k text rules takes most of a cold start's ad-block wait. The parsed index is saved
    // once in a compact binary form (string table + rule table + the index's maps as id lists) and read
    // back on later starts, which skips every split / trim / option parse. ShieldsEngine decides when
    // the cache is valid (same rule sources); a stale or broken cache is ignored and rebuilt.

    static final int INDEX_FORMAT = 1;
    private static final int INDEX_MAGIC = 0x56534958; // "VSIX"

    /** Saves the current index. {@code sourceKey} identifies the rule files it was built from. */
    public void writeIndex(java.io.OutputStream os, String sourceKey) throws IOException {
        CompiledIndex c = this.index;
        java.util.IdentityHashMap<NetRule, Integer> ruleIds = new java.util.IdentityHashMap<NetRule, Integer>();
        List<NetRule> rules = new ArrayList<NetRule>();
        for (List<NetRule> l : allRuleLists(c)) {
            for (NetRule r : l) {
                if (!ruleIds.containsKey(r)) {
                    ruleIds.put(r, rules.size());
                    rules.add(r);
                }
            }
        }
        Map<String, Integer> strIds = new HashMap<String, Integer>(65536);
        List<String> strs = new ArrayList<String>(65536);
        // pass 1: collect strings
        for (NetRule r : rules) {
            str(strIds, strs, r.pattern);
            strArr(strIds, strs, r.pathSegments);
            strArr(strIds, strs, r.includeDomains);
            strArr(strIds, strs, r.excludeDomains);
            strArr(strIds, strs, r.denyAllowDomains);
        }
        for (java.util.Collection<String> col : allStringCollections(c)) {
            for (String x : col) {
                str(strIds, strs, x);
            }
        }
        for (Map<String, ?> m : allKeyedMaps(c)) {
            for (Map.Entry<String, ?> e : m.entrySet()) {
                str(strIds, strs, e.getKey());
                if (e.getValue() instanceof java.util.Collection) {
                    for (Object o : (java.util.Collection<?>) e.getValue()) {
                        if (o instanceof String) {
                            str(strIds, strs, (String) o);
                        }
                    }
                }
            }
        }
        java.io.DataOutputStream out = new java.io.DataOutputStream(new java.io.BufferedOutputStream(os, 65536));
        out.writeInt(INDEX_MAGIC);
        out.writeInt(INDEX_FORMAT);
        out.writeUTF(sourceKey == null ? "" : sourceKey);
        out.writeInt(strs.size());
        for (String x : strs) {
            byte[] b = x.getBytes(StandardCharsets.UTF_8);
            out.writeInt(b.length);
            out.write(b);
        }
        out.writeInt(rules.size());
        for (NetRule r : rules) {
            out.writeInt(sid(strIds, r.pattern));
            writeIds(out, strIds, r.pathSegments);
            int flags = (r.domainAnchor ? 1 : 0) | (r.thirdPartyOnly ? 2 : 0) | (r.firstPartyOnly ? 4 : 0)
                    | (r.popupOnly ? 8 : 0) | (r.important ? 16 : 0);
            out.writeByte(flags);
            out.writeInt(r.typeMask);
            writeIds(out, strIds, r.includeDomains);
            writeIds(out, strIds, r.excludeDomains);
            writeIds(out, strIds, r.denyAllowDomains);
        }
        // sets / lists of strings, in a fixed order
        for (java.util.Collection<String> col : allStringCollections(c)) {
            out.writeInt(col.size());
            for (String x : col) {
                out.writeInt(strIds.get(x));
            }
        }
        // rule lists
        for (List<NetRule> l : plainRuleLists(c)) {
            out.writeInt(l.size());
            for (NetRule r : l) {
                out.writeInt(ruleIds.get(r));
            }
        }
        // String -> List<NetRule> maps
        for (Map<String, List<NetRule>> m : ruleMaps(c)) {
            out.writeInt(m.size());
            for (Map.Entry<String, List<NetRule>> e : m.entrySet()) {
                out.writeInt(strIds.get(e.getKey()));
                out.writeInt(e.getValue().size());
                for (NetRule r : e.getValue()) {
                    out.writeInt(ruleIds.get(r));
                }
            }
        }
        // String -> collection of String maps
        for (Map<String, ? extends java.util.Collection<String>> m : stringMaps(c)) {
            out.writeInt(m.size());
            for (Map.Entry<String, ? extends java.util.Collection<String>> e : m.entrySet()) {
                out.writeInt(strIds.get(e.getKey()));
                out.writeInt(e.getValue().size());
                for (String x : e.getValue()) {
                    out.writeInt(strIds.get(x));
                }
            }
        }
        out.writeInt(c.totalRules);
        out.writeInt(INDEX_MAGIC);
        out.flush();
    }

    /** The source key stored in a saved index, or null when the stream is not a valid index header. */
    public static String readIndexKey(java.io.InputStream is) {
        try {
            java.io.DataInputStream in = new java.io.DataInputStream(is);
            if (in.readInt() != INDEX_MAGIC || in.readInt() != INDEX_FORMAT) {
                return null;
            }
            return in.readUTF();
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /**
     * Replaces the index with a saved one. Returns false (and keeps the current index) when the data is
     * not a complete index built from {@code expectedKey}.
     */
    public synchronized boolean readIndex(java.io.InputStream is, String expectedKey) {
        try {
            java.io.DataInputStream in = new java.io.DataInputStream(new java.io.BufferedInputStream(is, 65536));
            if (in.readInt() != INDEX_MAGIC || in.readInt() != INDEX_FORMAT) {
                return false;
            }
            String key = in.readUTF();
            if (expectedKey != null && !expectedKey.equals(key)) {
                return false;
            }
            int ns = in.readInt();
            String[] strs = new String[ns];
            byte[] buf = new byte[256];
            for (int i = 0; i < ns; i++) {
                int len = in.readInt();
                if (len > buf.length) {
                    buf = new byte[Math.max(len, buf.length * 2)];
                }
                in.readFully(buf, 0, len);
                strs[i] = new String(buf, 0, len, StandardCharsets.UTF_8);
            }
            int nr = in.readInt();
            NetRule[] rules = new NetRule[nr];
            for (int i = 0; i < nr; i++) {
                int pid = in.readInt();
                String[] path = readStrArr(in, strs);
                int flags = in.readByte();
                int typeMask = in.readInt();
                String[] inc = readStrArr(in, strs);
                String[] exc = readStrArr(in, strs);
                String[] deny = readStrArr(in, strs);
                rules[i] = new NetRule(pid < 0 ? null : strs[pid], (flags & 1) != 0, path, (flags & 2) != 0,
                        (flags & 4) != 0, (flags & 8) != 0, (flags & 16) != 0, typeMask, inc, exc, deny);
            }
            CompiledIndex c = new CompiledIndex();
            for (java.util.Collection<String> col : allStringCollections(c)) {
                int n = in.readInt();
                for (int i = 0; i < n; i++) {
                    col.add(strs[in.readInt()]);
                }
            }
            for (List<NetRule> l : plainRuleLists(c)) {
                int n = in.readInt();
                for (int i = 0; i < n; i++) {
                    l.add(rules[in.readInt()]);
                }
            }
            for (Map<String, List<NetRule>> m : ruleMaps(c)) {
                int n = in.readInt();
                for (int i = 0; i < n; i++) {
                    String k = strs[in.readInt()];
                    int cnt = in.readInt();
                    List<NetRule> l = new ArrayList<NetRule>(cnt);
                    for (int j = 0; j < cnt; j++) {
                        l.add(rules[in.readInt()]);
                    }
                    m.put(k, l);
                }
            }
            readStringListMap(in, strs, c.domainCosmetics);
            readStringSetMap(in, strs, c.domainCosmeticExceptions);
            readStringListMap(in, strs, c.domainRawCss);
            readStringListMap(in, strs, c.domainCookieCosmetics);
            c.totalRules = in.readInt();
            if (in.readInt() != INDEX_MAGIC) {
                return false;
            }
            c.cachedGenericCssChunk = joinSelectorsCss(c.genericCosmetics);
            c.cachedGenericCookieChunk = joinSelectorsCss(c.genericCookieCosmetics);
            rebuildRuntimeTables(c);
            this.index = c;
            return true;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    private static void readStringListMap(java.io.DataInputStream in, String[] strs, Map<String, List<String>> m)
            throws IOException {
        int n = in.readInt();
        for (int i = 0; i < n; i++) {
            String k = strs[in.readInt()];
            int cnt = in.readInt();
            List<String> l = new ArrayList<String>(cnt);
            for (int j = 0; j < cnt; j++) {
                l.add(strs[in.readInt()]);
            }
            m.put(k, l);
        }
    }

    private static void readStringSetMap(java.io.DataInputStream in, String[] strs, Map<String, Set<String>> m)
            throws IOException {
        int n = in.readInt();
        for (int i = 0; i < n; i++) {
            String k = strs[in.readInt()];
            int cnt = in.readInt();
            Set<String> l = new HashSet<String>(cnt * 2);
            for (int j = 0; j < cnt; j++) {
                l.add(strs[in.readInt()]);
            }
            m.put(k, l);
        }
    }

    private static String[] readStrArr(java.io.DataInputStream in, String[] strs) throws IOException {
        int n = in.readInt();
        if (n < 0) {
            return null;
        }
        String[] a = new String[n];
        for (int i = 0; i < n; i++) {
            a[i] = strs[in.readInt()];
        }
        return a;
    }

    private static void writeIds(java.io.DataOutputStream out, Map<String, Integer> ids, String[] arr) throws IOException {
        if (arr == null) {
            out.writeInt(-1);
            return;
        }
        out.writeInt(arr.length);
        for (String x : arr) {
            out.writeInt(ids.get(x));
        }
    }

    private static int sid(Map<String, Integer> ids, String x) {
        return x == null ? -1 : ids.get(x);
    }

    private static void str(Map<String, Integer> ids, List<String> strs, String x) {
        if (x != null && !ids.containsKey(x)) {
            ids.put(x, strs.size());
            strs.add(x);
        }
    }

    private static void strArr(Map<String, Integer> ids, List<String> strs, String[] arr) {
        if (arr != null) {
            for (String x : arr) {
                str(ids, strs, x);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static List<java.util.Collection<String>> allStringCollections(CompiledIndex c) {
        return Arrays.<java.util.Collection<String>>asList(c.importantDomains, c.fastBlockDomains,
                c.fastThirdPartyDomains, c.exceptionDomains, c.genericHideDomains, c.genericCosmetics,
                c.exceptableGenericCosmetics, c.globalCosmeticExceptions, c.genericCookieCosmetics);
    }

    private static List<List<NetRule>> plainRuleLists(CompiledIndex c) {
        List<List<NetRule>> l = new ArrayList<List<NetRule>>();
        l.add(c.importantPatternRules);
        l.add(c.fallbackSubstringRules);
        l.add(c.exceptionPatternRules);
        return l;
    }

    private static List<Map<String, List<NetRule>>> ruleMaps(CompiledIndex c) {
        List<Map<String, List<NetRule>>> l = new ArrayList<Map<String, List<NetRule>>>();
        l.add(c.importantDomainRules);
        l.add(c.exceptionDomainRules);
        l.add(c.conditionalDomainRules);
        l.add(c.tokenBuckets);
        return l;
    }

    /** Must match the read order in {@link #readIndex}. */
    private static List<Map<String, ? extends java.util.Collection<String>>> stringMaps(CompiledIndex c) {
        List<Map<String, ? extends java.util.Collection<String>>> l =
                new ArrayList<Map<String, ? extends java.util.Collection<String>>>();
        l.add(c.domainCosmetics);
        l.add(c.domainCosmeticExceptions);
        l.add(c.domainRawCss);
        l.add(c.domainCookieCosmetics);
        return l;
    }

    private static List<Map<String, ?>> allKeyedMaps(CompiledIndex c) {
        List<Map<String, ?>> l = new ArrayList<Map<String, ?>>();
        l.addAll(ruleMaps(c));
        l.addAll(stringMaps(c));
        return l;
    }

    private static List<List<NetRule>> allRuleLists(CompiledIndex c) {
        List<List<NetRule>> l = plainRuleLists(c);
        for (Map<String, List<NetRule>> m : ruleMaps(c)) {
            l.addAll(m.values());
        }
        return l;
    }

    private static void addUniqueRule(List<NetRule> list, NetRule rule) {
        for (int i = 0, n = list.size(); i < n; i++) {
            if (list.get(i).sameRule(rule)) {
                return;
            }
        }
        list.add(rule);
    }

    private static void addDomainRule(Map<String, List<NetRule>> map, String host, NetRule rule) {
        List<NetRule> list = map.get(host);
        if (list == null) {
            list = new ArrayList<NetRule>(2);
            map.put(host, list);
            list.add(rule);
            return;
        }
        addUniqueRule(list, rule);
    }

    private static int tokenRangeHash(String s, int start, int end) {
        int h = 0x811c9dc5;
        for (int i = start; i < end; i++) {
            char c = s.charAt(i);
            if (c >= 'A' && c <= 'Z') {
                c = (char) (c + 32);
            }
            h ^= c;
            h *= 0x01000193;
        }
        h ^= (h >>> 16);
        h *= 0x85ebca6b;
        h ^= (h >>> 13);
        return h;
    }

    private static int mixGram4(int g) {
        int h = g * 0x9e3779b9;
        h ^= (h >>> 16);
        h *= 0x85ebca6b;
        h ^= (h >>> 13);
        return h;
    }

    private static int packLastGram4Ascii(String anchor) {
        if (anchor == null || anchor.length() < 4 || !isPureAscii(anchor)) {
            return 0;
        }
        int off = anchor.length() - 4;
        int g = 0;
        for (int i = 0; i < 4; i++) {
            char c = anchor.charAt(off + i);
            if (c >= 'A' && c <= 'Z') {
                c = (char) (c + 32);
            }
            g = (g << 8) | (c & 0xFF);
        }
        return g;
    }

    private static void rebuildRuntimeTables(CompiledIndex c) {
        Arrays.fill(c.tokenBloom, 0L);
        for (String tok : c.tokenBuckets.keySet()) {
            int h = tokenRangeHash(tok, 0, tok.length());
            int b1 = h & 0xFFFF;
            int b2 = (h >>> 16) & 0xFFFF;
            c.tokenBloom[b1 >>> 6] |= (1L << (b1 & 63));
            c.tokenBloom[b2 >>> 6] |= (1L << (b2 & 63));
        }
        Arrays.fill(c.gram4Bloom, 0L);
        c.gram4FallbackRules.clear();
        c.pageDomainFallbackRules.clear();
        c.globalFallbackRules.clear();
        for (int i = 0, n = c.fallbackSubstringRules.size(); i < n; i++) {
            NetRule r = c.fallbackSubstringRules.get(i);
            if (r.includeDomains != null && r.includeDomains.length > 0 && canIndexByPageDomain(r.includeDomains)) {
                for (String dm : r.includeDomains) {
                    addDomainRule(c.pageDomainFallbackRules, dm, r);
                }
                continue;
            }
            String anchor = r.pathSegments != null ? longestSegment(r.pathSegments) : r.pattern;
            int g4 = packLastGram4Ascii(anchor);
            if (g4 != 0) {
                Integer key = Integer.valueOf(g4);
                List<NetRule> bucket = c.gram4FallbackRules.get(key);
                if (bucket == null) {
                    bucket = new ArrayList<NetRule>(2);
                    c.gram4FallbackRules.put(key, bucket);
                }
                addUniqueRule(bucket, r);
                int h = mixGram4(g4);
                int b1 = h & 0xFFFF;
                int b2 = (h >>> 16) & 0xFFFF;
                c.gram4Bloom[b1 >>> 6] |= (1L << (b1 & 63));
                c.gram4Bloom[b2 >>> 6] |= (1L << (b2 & 63));
            } else {
                c.globalFallbackRules.add(r);
            }
        }
        c.hasGram4Fallback = !c.gram4FallbackRules.isEmpty();
    }

    private static boolean canIndexByPageDomain(String[] includeDomains) {
        for (String dm : includeDomains) {
            if (dm == null || dm.isEmpty() || dm.endsWith(".*")) {
                return false;
            }
        }
        return true;
    }

    private static int findOptionsDollar(String body) {
        int idx = body.lastIndexOf('$');
        if (idx < 0) return -1;
        // Guard against regex/query ending in '$' with no option letters after it
        if (idx == body.length() - 1) return -1;
        for (int i = idx + 1; i < body.length(); i++) {
            char c = body.charAt(i);
            if (c == '/' || c == '?' || c == '&') {
                return -1;
            }
        }
        return idx;
    }

    private static String longestSegment(String[] segs) {
        String best = null;
        for (String s : segs) {
            if (best == null || s.length() > best.length()) {
                best = s;
            }
        }
        return best;
    }

    private static int countMapListEntries(Map<String, ? extends List<?>> map) {
        int n = 0;
        for (List<?> l : map.values()) {
            n += l.size();
        }
        return n;
    }

    private static int computeAccurateRuleCount(CompiledIndex c) {
        int total = c.importantDomains.size()
                + countMapListEntries(c.importantDomainRules)
                + c.importantPatternRules.size()
                + c.fastBlockDomains.size()
                + c.fastThirdPartyDomains.size()
                + c.exceptionDomains.size()
                + countMapListEntries(c.exceptionDomainRules)
                + c.genericHideDomains.size()
                + countMapListEntries(c.conditionalDomainRules)
                + countMapListEntries(c.tokenBuckets)
                + c.fallbackSubstringRules.size()
                + c.exceptionPatternRules.size()
                + c.genericCosmetics.size()
                + c.exceptableGenericCosmetics.size()
                + c.genericCookieCosmetics.size()
                + countMapListEntries(c.domainCosmetics)
                + countMapListEntries(c.domainCookieCosmetics)
                + countMapListEntries(c.domainRawCss);
        return total;
    }

    private static CompiledIndex cloneBase(CompiledIndex src) {
        CompiledIndex c = new CompiledIndex();
        c.importantDomains.addAll(src.importantDomains);
        c.importantDomainRules.putAll(src.importantDomainRules);
        c.importantPatternRules.addAll(src.importantPatternRules);
        c.fastBlockDomains.addAll(src.fastBlockDomains);
        c.fastThirdPartyDomains.addAll(src.fastThirdPartyDomains);
        c.exceptionDomains.addAll(src.exceptionDomains);
        c.exceptionDomainRules.putAll(src.exceptionDomainRules);
        c.genericHideDomains.addAll(src.genericHideDomains);
        c.conditionalDomainRules.putAll(src.conditionalDomainRules);
        c.tokenBuckets.putAll(src.tokenBuckets);
        c.fallbackSubstringRules.addAll(src.fallbackSubstringRules);
        c.exceptionPatternRules.addAll(src.exceptionPatternRules);
        c.genericCosmetics.addAll(src.genericCosmetics);
        c.exceptableGenericCosmetics.addAll(src.exceptableGenericCosmetics);
        c.domainCosmetics.putAll(src.domainCosmetics);
        c.domainCosmeticExceptions.putAll(src.domainCosmeticExceptions);
        c.globalCosmeticExceptions.addAll(src.globalCosmeticExceptions);
        c.domainRawCss.putAll(src.domainRawCss);
        c.genericCookieCosmetics.addAll(src.genericCookieCosmetics);
        c.domainCookieCosmetics.putAll(src.domainCookieCosmetics);
        rebuildRuntimeTables(c);
        c.totalRules = src.totalRules;
        return c;
    }

    private PageHostCache resolvePageHost(String pageUrl) {
        if (pageUrl == null || pageUrl.isEmpty()) {
            return EMPTY_PAGE;
        }
        PageHostCache cur = this.lastPageCache;
        if (pageUrl.equals(cur.url)) {
            return cur;
        }
        String h = extractHost(pageUrl);
        String b = h.isEmpty() ? "" : registrableDomain(h);
        PageHostCache next = new PageHostCache(pageUrl, h, b);
        this.lastPageCache = next;
        return next;
    }

    public boolean shouldBlock(String requestUrl, String pageUrl, boolean isMainFrame, boolean aggressiveMode) {
        int inferred = inferResourceType(requestUrl, isMainFrame, null, null);
        return shouldBlockInternal(requestUrl, pageUrl, isMainFrame, aggressiveMode, false, inferred);
    }

    public boolean shouldBlock(String requestUrl, String pageUrl, boolean isMainFrame,
                               boolean aggressiveMode, int resourceType) {
        return shouldBlockInternal(requestUrl, pageUrl, isMainFrame, aggressiveMode, false, resourceType);
    }

    public boolean shouldBlockPopup(String requestUrl, String pageUrl, boolean aggressiveMode) {
        return shouldBlockInternal(requestUrl, pageUrl, false, aggressiveMode, true, TYPE_DOCUMENT);
    }

    private boolean shouldBlockInternal(String requestUrl, String pageUrl, boolean isMainFrame,
                                        boolean aggressiveMode, boolean isPopup, int resourceType) {
        if (requestUrl == null || requestUrl.isEmpty()) {
            return false;
        }
        char c0 = requestUrl.charAt(0);
        if (c0 == 'd' || c0 == 'b' || c0 == 'a' || c0 == 'j') {
            if (requestUrl.startsWith("data:") || requestUrl.startsWith("blob:")
                    || requestUrl.startsWith("about:") || requestUrl.startsWith("javascript:")) {
                return false;
            }
        }
        String reqHost = extractHost(requestUrl);
        if (reqHost.isEmpty()) {
            return false;
        }
        PageHostCache page = resolvePageHost(pageUrl);
        String pageHost = page.host;
        if (!page.base.isEmpty() && !disabledSiteBaseDomains.isEmpty()
                && disabledSiteBaseDomains.contains(page.base)) {
            return false;
        }
        if (isMainFrame && !aggressiveMode) {
            return false;
        }

        boolean isThirdParty = !pageHost.isEmpty()
                && !(reqHost.equals(pageHost) || registrableDomain(reqHost).equals(page.base));
        boolean allowDomainBlock = isThirdParty || pageHost.isEmpty();
        if (!aggressiveMode && !isThirdParty && !pageHost.isEmpty()) {
            return false;
        }

        CompiledIndex idx = this.index;
        String[] suffixes = domainSuffixes(reqHost);
        int suffixCount = suffixes.length;
        String[] lowerHolder = null;

        // 1. AdGuard $important rules take precedence over standard @@ exceptions!
        if (!isMainFrame) {
            boolean hasImpDom = !idx.importantDomains.isEmpty();
            boolean hasImpRules = !idx.importantDomainRules.isEmpty();
            if (hasImpDom || hasImpRules) {
                for (int s = 0; s < suffixCount; s++) {
                    String suffix = suffixes[s];
                    if (!isPopup && allowDomainBlock && hasImpDom && idx.importantDomains.contains(suffix)) {
                        return true;
                    }
                    if (hasImpRules) {
                        List<NetRule> impCond = idx.importantDomainRules.get(suffix);
                        if (impCond != null) {
                            if (lowerHolder == null) lowerHolder = new String[1];
                            for (int i = 0; i < impCond.size(); i++) {
                                if (matchesNetRuleLazy(impCond.get(i), reqHost, requestUrl, lowerHolder, pageHost, isThirdParty, isPopup, resourceType, false)) {
                                    return true;
                                }
                            }
                        }
                    }
                }
            }
            if (!idx.importantPatternRules.isEmpty()) {
                if (lowerHolder == null) lowerHolder = new String[1];
                for (int i = 0; i < idx.importantPatternRules.size(); i++) {
                    if (matchesNetRuleLazy(idx.importantPatternRules.get(i), reqHost, requestUrl, lowerHolder, pageHost, isThirdParty, isPopup, resourceType, false)) {
                        return true;
                    }
                }
            }
        }

        // 2. Fast O(1) domain & conditional domain blocking rules (@@ exceptions checked lazily ONLY on match!)
        boolean matchedStandardBlock = false;
        boolean hasCondDom = !idx.conditionalDomainRules.isEmpty();
        for (int s = 0; s < suffixCount; s++) {
            String suffix = suffixes[s];
            if (!isMainFrame && !isPopup && allowDomainBlock && idx.fastBlockDomains.contains(suffix)) {
                matchedStandardBlock = true;
                break;
            }
            if (isThirdParty && !isPopup && idx.fastThirdPartyDomains.contains(suffix)) {
                matchedStandardBlock = true;
                break;
            }
            if (hasCondDom) {
                List<NetRule> cond = idx.conditionalDomainRules.get(suffix);
                if (cond != null) {
                    if (lowerHolder == null) lowerHolder = new String[1];
                    for (int i = 0; i < cond.size(); i++) {
                        if (matchesNetRuleLazy(cond.get(i), reqHost, requestUrl, lowerHolder, pageHost, isThirdParty, isPopup, resourceType, false)) {
                            matchedStandardBlock = true;
                            break;
                        }
                    }
                    if (matchedStandardBlock) {
                        break;
                    }
                }
            }
        }
        if (!matchedStandardBlock && isMainFrame) {
            return false;
        }

        // 3. Single-pass Bloom-filtered token & 4-gram scan (zero String allocations on clean requests)
        final boolean hasToks = !idx.tokenBuckets.isEmpty();
        final boolean hasG4 = idx.hasGram4Fallback;
        if (!matchedStandardBlock && (hasToks || hasG4)) {
            String scanSrc;
            if (lowerHolder != null && lowerHolder[0] != null) {
                scanSrc = lowerHolder[0];
            } else if (isPureAscii(requestUrl)) {
                scanSrc = requestUrl;
            } else {
                if (lowerHolder == null) lowerHolder = new String[1];
                lowerHolder[0] = requestUrl.toLowerCase(Locale.ROOT);
                scanSrc = lowerHolder[0];
            }
            final long[] bloom = idx.tokenBloom;
            final long[] g4Bloom = idx.gram4Bloom;
            int len = scanSrc.length();
            int tokStart = -1;
            int rolling4 = 0;
            for (int i = 0; i <= len && !matchedStandardBlock; i++) {
                if (hasG4 && i < len) {
                    char rc = scanSrc.charAt(i);
                    if (rc >= 'A' && rc <= 'Z') {
                        rc = (char) (rc + 32);
                    }
                    rolling4 = (rolling4 << 8) | (rc & 0xFF);
                    if (i >= 3) {
                        int gh = mixGram4(rolling4);
                        int gb1 = gh & 0xFFFF;
                        int gb2 = (gh >>> 16) & 0xFFFF;
                        if ((g4Bloom[gb1 >>> 6] & (1L << (gb1 & 63))) != 0L
                                && (g4Bloom[gb2 >>> 6] & (1L << (gb2 & 63))) != 0L) {
                            List<NetRule> gBucket = idx.gram4FallbackRules.get(Integer.valueOf(rolling4));
                            if (gBucket != null) {
                                if (lowerHolder == null) lowerHolder = new String[1];
                                for (int k = 0, gn = gBucket.size(); k < gn; k++) {
                                    if (matchesNetRuleLazy(gBucket.get(k), reqHost, requestUrl, lowerHolder, pageHost, isThirdParty, isPopup, resourceType, false)) {
                                        matchedStandardBlock = true;
                                        break;
                                    }
                                }
                                if (matchedStandardBlock) {
                                    break;
                                }
                            }
                        }
                    }
                }
                if (hasToks) {
                    char ch = (i < len) ? scanSrc.charAt(i) : '/';
                    if (isTokenCharAnyCase(ch)) {
                        if (tokStart < 0) {
                            tokStart = i;
                        }
                    } else if (tokStart >= 0) {
                        int tokLen = i - tokStart;
                        if (tokLen >= 4) {
                            int end = Math.min(i, tokStart + 16);
                            int h = tokenRangeHash(scanSrc, tokStart, end);
                            int b1 = h & 0xFFFF;
                            int b2 = (h >>> 16) & 0xFFFF;
                            if ((bloom[b1 >>> 6] & (1L << (b1 & 63))) != 0L
                                    && (bloom[b2 >>> 6] & (1L << (b2 & 63))) != 0L) {
                                if (lowerHolder == null) lowerHolder = new String[1];
                                if (lowerHolder[0] == null) {
                                    lowerHolder[0] = requestUrl.toLowerCase(Locale.ROOT);
                                }
                                String tok = lowerHolder[0].substring(tokStart, end);
                                List<NetRule> bucket = idx.tokenBuckets.get(tok);
                                if (bucket != null) {
                                    for (int k = 0; k < bucket.size(); k++) {
                                        if (matchesNetRuleLazy(bucket.get(k), reqHost, requestUrl, lowerHolder, pageHost, isThirdParty, isPopup, resourceType, false)) {
                                            matchedStandardBlock = true;
                                            break;
                                        }
                                    }
                                }
                            }
                        }
                        tokStart = -1;
                    }
                }
            }
        }
        if (!matchedStandardBlock && !idx.globalFallbackRules.isEmpty()) {
            if (lowerHolder == null) lowerHolder = new String[1];
            for (int i = 0, n = idx.globalFallbackRules.size(); i < n; i++) {
                if (matchesNetRuleLazy(idx.globalFallbackRules.get(i), reqHost, requestUrl, lowerHolder, pageHost, isThirdParty, isPopup, resourceType, false)) {
                    matchedStandardBlock = true;
                    break;
                }
            }
        }
        if (!matchedStandardBlock && !pageHost.isEmpty() && !idx.pageDomainFallbackRules.isEmpty()) {
            for (String pSuffix = pageHost; pSuffix != null && !matchedStandardBlock; pSuffix = nextParentDomain(pSuffix)) {
                List<NetRule> scoped = idx.pageDomainFallbackRules.get(pSuffix);
                if (scoped != null) {
                    if (lowerHolder == null) lowerHolder = new String[1];
                    for (int i = 0, n = scoped.size(); i < n; i++) {
                        if (matchesNetRuleLazy(scoped.get(i), reqHost, requestUrl, lowerHolder, pageHost, isThirdParty, isPopup, resourceType, false)) {
                            matchedStandardBlock = true;
                            break;
                        }
                    }
                }
            }
        }
        if (!matchedStandardBlock) {
            return false;
        }

        // 4. @@ Exception rules (evaluated ONLY when a non-$important block rule matched!)
        boolean hasExcDom = !idx.exceptionDomains.isEmpty();
        boolean hasExcRules = !idx.exceptionDomainRules.isEmpty();
        if (hasExcDom || hasExcRules) {
            for (int s = 0; s < suffixCount; s++) {
                String suffix = suffixes[s];
                if (hasExcDom && idx.exceptionDomains.contains(suffix)) {
                    return false;
                }
                if (hasExcRules) {
                    List<NetRule> exDomList = idx.exceptionDomainRules.get(suffix);
                    if (exDomList != null) {
                        if (lowerHolder == null) lowerHolder = new String[1];
                        for (int i = 0; i < exDomList.size(); i++) {
                            if (matchesNetRuleLazy(exDomList.get(i), reqHost, requestUrl, lowerHolder, pageHost, isThirdParty, isPopup, resourceType, true)) {
                                return false;
                            }
                        }
                    }
                }
            }
        }
        if (!idx.exceptionPatternRules.isEmpty()) {
            if (lowerHolder == null) lowerHolder = new String[1];
            for (int i = 0; i < idx.exceptionPatternRules.size(); i++) {
                if (matchesNetRuleLazy(idx.exceptionPatternRules.get(i), reqHost, requestUrl, lowerHolder, pageHost, isThirdParty, isPopup, resourceType, true)) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean matchesNetRuleLazy(NetRule r, String reqHost, String rawUrl, String[] lowerHolder,
                                              String pageHost, boolean isThirdParty, boolean isPopup,
                                              int resourceType, boolean isException) {
        if (isPopup) {
            if (isException) {
                if (!r.popupOnly && (r.typeMask & TYPE_DOCUMENT) == 0) {
                    return false;
                }
            } else if (!r.popupOnly) {
                return false;
            }
        } else if (r.popupOnly || (r.typeMask & resourceType) == 0) {
            return false;
        }
        if (r.thirdPartyOnly && !isThirdParty) {
            return false;
        }
        if (r.firstPartyOnly && isThirdParty) {
            return false;
        }
        if (r.denyAllowDomains != null) {
            for (String allow : r.denyAllowDomains) {
                if (domainMatches(reqHost, allow)) {
                    return false;
                }
            }
        }
        if (r.excludeDomains != null && !pageHost.isEmpty()) {
            for (String ex : r.excludeDomains) {
                if (domainMatches(pageHost, ex)) {
                    return false;
                }
            }
        }
        if (r.includeDomains != null) {
            if (pageHost.isEmpty()) {
                return false;
            }
            boolean matchedInc = false;
            for (String inc : r.includeDomains) {
                if (domainMatches(pageHost, inc)) {
                    matchedInc = true;
                    break;
                }
            }
            if (!matchedInc) {
                return false;
            }
        }
        if (r.domainAnchor) {
            if (!domainMatches(reqHost, r.pattern)) {
                return false;
            }
            if (r.pathSegments == null) {
                if (!isException && !isPopup && !pageHost.isEmpty() && !isThirdParty
                        && !r.firstPartyOnly && r.includeDomains == null) {
                    return false;
                }
                return true;
            }
            String lowerUrl = lowerHolder[0];
            if (lowerUrl == null) {
                lowerUrl = rawUrl.toLowerCase(Locale.ROOT);
                lowerHolder[0] = lowerUrl;
            }
            int schemeIdx = lowerUrl.indexOf("://");
            int pathStart = schemeIdx >= 0 ? lowerUrl.indexOf('/', schemeIdx + 3) : 0;
            return containsOrderedSegments(lowerUrl, pathStart >= 0 ? pathStart : 0, r.pathSegments);
        }
        if (r.pathSegments == null && r.pattern.isEmpty()) {
            return true;
        }
        String lowerUrl = lowerHolder[0];
        if (lowerUrl == null) {
            lowerUrl = rawUrl.toLowerCase(Locale.ROOT);
            lowerHolder[0] = lowerUrl;
        }
        int startPos = 0;
        if (!isException && !r.firstPartyOnly && r.includeDomains == null && !pageHost.isEmpty()
                && (isPopup ? !isThirdParty : reqHost.equals(pageHost))) {
            int schemeIdx = lowerUrl.indexOf("://");
            int slashIdx = schemeIdx >= 0 ? lowerUrl.indexOf('/', schemeIdx + 3) : -1;
            startPos = slashIdx >= 0 ? slashIdx : lowerUrl.length();
        }
        if (r.pathSegments != null) {
            return containsOrderedSegments(lowerUrl, startPos, r.pathSegments);
        }
        return lowerUrl.indexOf(r.pattern, startPos) >= 0;
    }

    private static boolean containsOrderedSegments(String hay, int startPos, String[] segs) {
        int pos = startPos;
        for (int i = 0; i < segs.length; i++) {
            int found = hay.indexOf(segs[i], pos);
            if (found < 0) {
                return false;
            }
            pos = found + segs[i].length();
        }
        return true;
    }

    private static String[] parsePathSegments(String rawAfter) {
        if (rawAfter == null || rawAfter.isEmpty()) {
            return null;
        }
        String cleaned = rawAfter;
        if (cleaned.endsWith("|")) {
            cleaned = cleaned.substring(0, cleaned.length() - 1);
        }
        String[] parts = cleaned.split("\\*");
        List<String> out = new ArrayList<String>(parts.length);
        for (String p : parts) {
            if (!p.isEmpty()) {
                out.add(p);
            }
        }
        return out.isEmpty() ? null : out.toArray(new String[0]);
    }

    private static boolean isGenericHideSite(CompiledIndex idx, String host) {
        for (String suffix = host; suffix != null; suffix = nextParentDomain(suffix)) {
            if (idx.genericHideDomains.contains(suffix)) {
                return true;
            }
        }
        for (String gh : idx.genericHideDomains) {
            if (gh.endsWith(".*") && domainMatches(host, gh)) {
                return true;
            }
        }
        return false;
    }

    public String buildCosmeticCss(String pageUrl, boolean blockCookieNotices) {
        String host = extractHost(pageUrl);
        if (host.isEmpty() || disabledSiteBaseDomains.contains(registrableDomain(host))) {
            return "";
        }
        CompiledIndex idx = this.index;
        Set<String> hostExceptions = null;
        for (String suffix = host; suffix != null; suffix = nextParentDomain(suffix)) {
            Set<String> ex = idx.domainCosmeticExceptions.get(suffix);
            if (ex != null && !ex.isEmpty()) {
                if (hostExceptions == null) hostExceptions = new HashSet<String>();
                hostExceptions.addAll(ex);
            }
        }

        boolean skipGeneric = isGenericHideSite(idx, host);
        StringBuilder sb = new StringBuilder(skipGeneric ? 512 : (idx.cachedGenericCssChunk.length() + 512));
        if (!skipGeneric) {
            sb.append(idx.cachedGenericCssChunk);
            if (!idx.exceptableGenericCosmetics.isEmpty()) {
                List<String> keptGen = new ArrayList<String>(idx.exceptableGenericCosmetics.size());
                for (int i = 0; i < idx.exceptableGenericCosmetics.size(); i++) {
                    String sel = idx.exceptableGenericCosmetics.get(i);
                    if (hostExceptions == null || !hostExceptions.contains(sel)) {
                        keptGen.add(sel);
                    }
                }
                if (!keptGen.isEmpty()) {
                    sb.append(joinSelectorsCss(keptGen));
                }
            }
        }
        if (blockCookieNotices && !idx.cachedGenericCookieChunk.isEmpty()) {
            sb.append(idx.cachedGenericCookieChunk);
        }

        List<String> domSels = new ArrayList<String>();
        List<String> rawDecls = new ArrayList<String>();
        for (String suffix = host; suffix != null; suffix = nextParentDomain(suffix)) {
            List<String> s1 = idx.domainCosmetics.get(suffix);
            if (s1 != null) {
                for (int i = 0; i < s1.size(); i++) {
                    String sel = s1.get(i);
                    if (hostExceptions == null || !hostExceptions.contains(sel)) {
                        domSels.add(sel);
                    }
                }
            }
            if (blockCookieNotices) {
                List<String> s2 = idx.domainCookieCosmetics.get(suffix);
                if (s2 != null) {
                    for (int i = 0; i < s2.size(); i++) {
                        String sel = s2.get(i);
                        if (hostExceptions == null || !hostExceptions.contains(sel)) {
                            domSels.add(sel);
                        }
                    }
                }
            }
            List<String> rc = idx.domainRawCss.get(suffix);
            if (rc != null) {
                rawDecls.addAll(rc);
            }
        }
        if (!domSels.isEmpty()) {
            sb.append(joinSelectorsCss(domSels));
        }
        for (int i = 0; i < rawDecls.size(); i++) {
            sb.append(rawDecls.get(i)).append('\n');
        }
        return sb.toString();
    }

    private static final String HIDE_DECL = "{display:none!important;visibility:hidden!important;}\n";

    /**
     * Groups plain selectors 40 per rule, but gives every selector that uses a functional pseudo-class
     * ({@code :has()}, {@code :is()}, {@code :not(a b)}...) its own rule: a single selector the WebView
     * does not support invalidates the entire comma-separated rule, which used to silently disable
     * 39 unrelated hiding rules on older WebView versions.
     */
    static String joinSelectorsCss(List<String> selectors) {
        if (selectors == null || selectors.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(selectors.size() * 28);
        StringBuilder risky = new StringBuilder();
        int batch = 0;
        for (int i = 0; i < selectors.size(); i++) {
            String sel = selectors.get(i);
            if (sel == null || sel.isEmpty()) {
                continue;
            }
            if (sel.indexOf('(') >= 0 || sel.contains("::")) {
                risky.append(sel).append(HIDE_DECL);
                continue;
            }
            if (batch > 0) {
                sb.append(',');
            }
            sb.append(sel);
            batch++;
            if (batch >= 40) {
                sb.append(HIDE_DECL);
                batch = 0;
            }
        }
        if (batch > 0) {
            sb.append(HIDE_DECL);
        }
        sb.append(risky);
        return sb.toString();
    }

    public static String cleanTrackingUrl(String url) {
        if (url == null || url.indexOf('?') < 0) {
            return url;
        }
        int qIdx = url.indexOf('?');
        int hashIdx = url.indexOf('#', qIdx);
        String base = url.substring(0, qIdx);
        String query = hashIdx >= 0 ? url.substring(qIdx + 1, hashIdx) : url.substring(qIdx + 1);
        String frag = hashIdx >= 0 ? url.substring(hashIdx) : "";
        if (query.isEmpty()) {
            return url;
        }
        String[] pairs = query.split("&");
        StringBuilder kept = new StringBuilder(query.length());
        boolean strippedAny = false;
        for (String pair : pairs) {
            if (pair.isEmpty()) {
                continue;
            }
            int eq = pair.indexOf('=');
            String key = (eq >= 0 ? pair.substring(0, eq) : pair).toLowerCase(Locale.ROOT);
            if (TRACKING_PARAMS.contains(key)) {
                strippedAny = true;
            } else {
                if (kept.length() > 0) {
                    kept.append('&');
                }
                kept.append(pair);
            }
        }
        if (!strippedAny) {
            return url;
        }
        return kept.length() > 0 ? (base + "?" + kept + frag) : (base + frag);
    }

    public static String extractHost(String urlOrHost) {
        if (urlOrHost == null) {
            return "";
        }
        int sStart = 0;
        int sEnd = urlOrHost.length();
        while (sStart < sEnd && urlOrHost.charAt(sStart) <= ' ') {
            sStart++;
        }
        while (sEnd > sStart && urlOrHost.charAt(sEnd - 1) <= ' ') {
            sEnd--;
        }
        if (sStart >= sEnd) {
            return "";
        }
        int schemeEnd = urlOrHost.indexOf("://", sStart);
        int start = (schemeEnd >= 0 && schemeEnd < sEnd) ? schemeEnd + 3 : sStart;
        int end = sEnd;
        boolean needLower = false;
        for (int i = start; i < end; i++) {
            char c = urlOrHost.charAt(i);
            if (c == '/' || c == '?' || c == '#' || c == ':') {
                end = i;
                break;
            }
            if ((c >= 'A' && c <= 'Z') || c >= 0x80) {
                needLower = true;
            }
        }
        while (end > start && urlOrHost.charAt(end - 1) == '.') {
            end--;
        }
        if (end <= start) {
            return "";
        }
        String host = urlOrHost.substring(start, end);
        return needLower ? host.toLowerCase(Locale.ROOT) : host;
    }

    public static String registrableDomain(String host) {
        if (host == null || host.isEmpty()) {
            return "";
        }
        int lastDot = host.lastIndexOf('.');
        if (lastDot <= 0) {
            return host;
        }
        int prevDot = host.lastIndexOf('.', lastDot - 1);
        if (prevDot < 0) {
            return host;
        }
        String lastTwo = host.substring(prevDot + 1);
        if (TWO_PART_TLDS.contains(lastTwo)) {
            int thirdDot = host.lastIndexOf('.', prevDot - 1);
            return thirdDot >= 0 ? host.substring(thirdDot + 1) : host;
        }
        return lastTwo;
    }

    public static boolean isSameSite(String hostA, String hostB) {
        return hostA.equals(hostB) || registrableDomain(hostA).equals(registrableDomain(hostB));
    }

    private static boolean domainMatches(String host, String ruleDomain) {
        if (host.equals(ruleDomain)) {
            return true;
        }
        if (ruleDomain.endsWith(".*") && ruleDomain.length() > 2) {
            String prefix = ruleDomain.substring(0, ruleDomain.length() - 2);
            String reg = registrableDomain(host);
            int dot = reg.indexOf('.');
            String regBase = dot > 0 ? reg.substring(0, dot) : reg;
            return regBase.equals(prefix)
                    || host.startsWith(prefix + ".")
                    || host.contains("." + prefix + ".");
        }
        return host.length() > ruleDomain.length()
                && host.endsWith(ruleDomain)
                && host.charAt(host.length() - ruleDomain.length() - 1) == '.';
    }

    private static String[] domainSuffixes(String domain) {
        int dots = 0;
        for (int i = 0, n = domain.length(); i < n; i++) {
            if (domain.charAt(i) == '.') {
                dots++;
            }
        }
        if (dots <= 1) {
            return new String[]{domain};
        }
        String[] chain = new String[dots];
        chain[0] = domain;
        int count = 1;
        int dot = domain.indexOf('.');
        while (dot >= 0) {
            int nextDot = domain.indexOf('.', dot + 1);
            if (nextDot < 0) {
                break;
            }
            chain[count++] = domain.substring(dot + 1);
            dot = nextDot;
        }
        return count == chain.length ? chain : Arrays.copyOf(chain, count);
    }

    private static String nextParentDomain(String domain) {
        int dot = domain.indexOf('.');
        if (dot < 0) {
            return null;
        }
        String parent = domain.substring(dot + 1);
        return parent.indexOf('.') >= 0 ? parent : null;
    }

    private static boolean isPureAscii(String s) {
        for (int i = 0, n = s.length(); i < n; i++) {
            if (s.charAt(i) >= 0x80) {
                return false;
            }
        }
        return true;
    }

    private static boolean isTokenCharAnyCase(char c) {
        return (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || (c >= 'A' && c <= 'Z');
    }

    private static boolean isTokenChar(char c) {
        return (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9');
    }

    private static String extractBestToken(String pattern) {
        String best = null;
        int len = pattern.length();
        int start = -1;
        for (int i = 0; i <= len; i++) {
            char c = (i < len) ? pattern.charAt(i) : '/';
            if (isTokenChar(c)) {
                if (start < 0) {
                    start = i;
                }
            } else if (start >= 0) {
                int tokLen = i - start;
                if (tokLen >= 4) {
                    String cand = pattern.substring(start, Math.min(i, start + 16));
                    if (!"http".equals(cand) && !"https".equals(cand) && !"html".equals(cand)) {
                        if (best == null || cand.length() > best.length()) {
                            best = cand;
                        }
                    }
                }
                start = -1;
            }
        }
        return best;
    }
}
