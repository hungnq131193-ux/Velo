package com.velo.browser;

/**
 * 1.2.8: keeps Velo's page scripts away from anti-bot checks.
 *
 * <p>Cloudflare's "Just a moment…" page (many film / manga sites), Turnstile, hCaptcha,
 * Arkose and DataDome look for a browser whose built-in functions were replaced: Velo's scripts wrap
 * {@code XMLHttpRequest}, {@code fetch}, {@code document.hidden}, {@code HTMLMediaElement.play},
 * {@code URL.revokeObjectURL}… and the X-Requested-With relay re-sends the page's XHRs from Java. On a
 * check page that is enough to fail it, so the site never opens (the check reloads forever or says
 * the browser is not supported).
 *
 * <ul>
 *   <li>Frames of the check providers ({@link #isCheckHost}) get no Velo script at all.</li>
 *   <li>On the site itself the check page is only known once its inline script sets
 *   {@code window._cf_chl_opt}: {@link #PRELUDE_JS}, the first document-start script, catches that
 *   assignment, undoes the patches made so far and turns every later Velo script off for this document.
 *   The real page that loads after the check is a new document and gets everything again.</li>
 *   <li>Scripts injected later ask {@link #OFF_EXPR} first.</li>
 * </ul>
 * Ad blocking is not touched: network rules and the cosmetic CSS still apply.
 */
final class VeloPageGuard {

    private VeloPageGuard() {
    }

    /** Hosts that serve bot checks / captchas inside a frame or as a whole page. */
    static final String[] CHECK_HOST_SUFFIXES = {
            "challenges.cloudflare.com", "hcaptcha.com", "arkoselabs.com", "funcaptcha.com",
            "captcha-delivery.com", "recaptcha.net",
    };

    /** Path prefixes of check pages / frames served from the site's own host. */
    static final String[] CHECK_PATH_PREFIXES = {"/cdn-cgi/challenge-platform/", "/recaptcha/"};

    static boolean isCheckHost(String host) {
        if (host == null || host.isEmpty()) {
            return false;
        }
        String h = host.toLowerCase(java.util.Locale.ROOT);
        for (String s : CHECK_HOST_SUFFIXES) {
            if (h.equals(s) || h.endsWith("." + s)) {
                return true;
            }
        }
        return false;
    }

    /** Pure check used by Java code paths (relay, injection) for a URL. */
    static boolean isCheckUrl(String url) {
        if (url == null) {
            return false;
        }
        String host = UrlClassifier.extractHost(url);
        if (isCheckHost(host)) {
            return true;
        }
        int scheme = url.indexOf("://");
        int slash = scheme >= 0 ? url.indexOf('/', scheme + 3) : -1;
        if (slash < 0) {
            return false;
        }
        String path = url.substring(slash);
        if (path.startsWith("/cdn-cgi/challenge-platform/")) {
            return true;
        }
        return path.startsWith("/recaptcha/") && ("google.com".equals(host) || host.endsWith(".google.com"));
    }

    private static String hostRegex() {
        StringBuilder b = new StringBuilder("/(^|\\.)(");
        for (int i = 0; i < CHECK_HOST_SUFFIXES.length; i++) {
            if (i > 0) {
                b.append('|');
            }
            b.append(CHECK_HOST_SUFFIXES[i].replace(".", "\\."));
        }
        return b.append(")$/i").toString();
    }

    /** JS expression: this frame belongs to a check provider (no global needed). */
    static final String CHECK_FRAME_EXPR = "(function(){try{var h=location.hostname||'',p=location.pathname||'';"
            + "return " + hostRegex() + ".test(h)||p.indexOf('/cdn-cgi/challenge-platform/')===0"
            + "||(/(^|\\.)google\\.com$/i.test(h)&&p.indexOf('/recaptcha/')===0);}catch(e){return false;}})()";

    /**
     * JS expression: Velo must stay out of this document (check frame, or the site's own check page).
     * Works with or without {@link #PRELUDE_JS} (document-start scripts are missing on old WebViews).
     */
    static final String OFF_EXPR = "(function(){var G=window.__veloGuard;if(G)return !!G.off;"
            + "try{if(window._cf_chl_opt)return true;}catch(e){}return " + CHECK_FRAME_EXPR + ";})()";

    /**
     * First document-start script of every frame. In check frames it only marks the frame off. Elsewhere
     * it watches for {@code window._cf_chl_opt = {...}}: then it runs the undo list (patches that
     * already happened), marks the document off and leaves an ordinary property behind.
     */
    static final String PRELUDE_JS = "(function(){try{if(window.__veloGuard)return;"
            + "var g={off:" + CHECK_FRAME_EXPR + ",u:[]};"
            + "Object.defineProperty(window,'__veloGuard',{value:g,enumerable:false,configurable:false,writable:false});"
            + "if(g.off||window.top!==window.self)return;"
            + "var K='_cf_chl_opt';if(Object.getOwnPropertyDescriptor(window,K))return;"
            + "Object.defineProperty(window,K,{configurable:true,enumerable:true,"
            + "get:function(){return undefined;},"
            + "set:function(v){g.off=true;try{delete window[K];}catch(e){}window[K]=v;"
            + "var u=g.u;g.u=[];for(var i=u.length-1;i>=0;i--){try{u[i]();}catch(e){}}"
            + "try{var J=window.__veloJumpGuard;if(J)J.blocked('cf-off',location.href);}catch(e){}}});"
            + "}catch(e){}})();";

    /** Wraps a page script so it does nothing on check pages / frames. */
    static String guard(String js) {
        if (js == null || js.isEmpty()) {
            return "";
        }
        return "(function(){if(" + OFF_EXPR + ")return;" + js + "})();";
    }

    /** JS statement for a script that patched built-ins: registers {@code undoFn} (a JS function expression). */
    static String onCheckPage(String undoFn) {
        return "try{var __vg=window.__veloGuard;if(__vg&&__vg.u)__vg.u.push(" + undoFn + ");}catch(e){}";
    }
}
