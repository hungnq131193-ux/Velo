package com.velo.browser;

import android.os.Build;
import android.webkit.WebSettings;
import android.webkit.WebView;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.chromium.support_lib_boundary.WebSettingsBoundaryInterface;
import org.chromium.support_lib_boundary.WebViewProviderBoundaryInterface;
import org.chromium.support_lib_boundary.WebViewProviderFactoryBoundaryInterface;
import org.chromium.support_lib_boundary.WebkitToCompatConverterBoundaryInterface;

/**
 * Talks to the installed WebView's "support library" glue directly (the same channel AndroidX uses), so
 * Velo gets three newer WebView features without bundling AndroidX:
 * <ul>
 *   <li>no {@code X-Requested-With: com.velo.browser} header,</li>
 *   <li>user-agent client hints that match the browser UA (instead of "Android WebView"),</li>
 *   <li>a script that runs before the page's own scripts on Google sign-in pages.</li>
 * </ul>
 * Google uses these WebView fingerprints to refuse sign-in ("This browser or app may not be secure").
 * Every call is optional: on an old WebView each feature silently stays off.
 */
public final class VeloWebViewCompat {

    private static final String TAG = "VeloWebViewCompat";
    static final String FEATURE_REQUESTED_WITH = "REQUESTED_WITH_HEADER_ALLOW_LIST";
    static final String FEATURE_UA_METADATA = "USER_AGENT_METADATA";
    static final String FEATURE_DOC_START = "DOCUMENT_START_SCRIPT";
    static final String FEATURE_PROXY = "PROXY_OVERRIDE";
    static final String FEATURE_PROXY_REVERSE = "PROXY_OVERRIDE_REVERSE_BYPASS";

    static final String FEATURE_DARKENING = "ALGORITHMIC_DARKENING";

    private static volatile boolean initDone;
    private static InvocationHandler factory;
    private static InvocationHandler converter;
    private static Set<String> features = Collections.emptySet();

    private VeloWebViewCompat() {
    }

    private static synchronized void init() {
        if (initDone) {
            return;
        }
        initDone = true;
        try {
            ClassLoader wvLoader = webViewClassLoader();
            if (wvLoader == null) {
                return;
            }
            Class<?> util = Class.forName("org.chromium.support_lib_glue.SupportLibReflectionUtil", false, wvLoader);
            Method create = util.getDeclaredMethod("createWebViewProviderFactory");
            factory = (InvocationHandler) create.invoke(null);
            String[] f = (String[]) call(factory, WebViewProviderFactoryBoundaryInterface.class
                    .getMethod("getSupportedFeatures"));
            features = f != null ? new HashSet<String>(Arrays.asList(f)) : Collections.<String>emptySet();
            converter = (InvocationHandler) call(factory, WebViewProviderFactoryBoundaryInterface.class
                    .getMethod("getWebkitToCompatConverter"));
            // Chromium names some features with a ":<n>" revision suffix (DOCUMENT_START_SCRIPT:1);
            // register the bare name too so feature checks match.
            Set<String> norm = new HashSet<String>(features);
            for (String feat : features) {
                int colon = feat.indexOf(':');
                if (colon > 0) {
                    norm.add(feat.substring(0, colon));
                }
            }
            features = norm;
            VeloLog.i(TAG, "WebView glue ready, features=" + features.size()
                    + " docStart=" + features.contains(FEATURE_DOC_START)
                    + " uaMeta=" + features.contains(FEATURE_UA_METADATA)
                    + " xrw=" + features.contains(FEATURE_REQUESTED_WITH));
        } catch (Throwable t) {
            factory = null;
            converter = null;
            VeloLog.w(TAG, "WebView glue unavailable", t instanceof Exception ? t : new Exception(t));
        }
    }

    private static ClassLoader webViewClassLoader() throws Exception {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            return WebView.getWebViewClassLoader();
        }
        Class<?> wvf = Class.forName("android.webkit.WebViewFactory");
        Method getProvider = wvf.getDeclaredMethod("getProvider");
        getProvider.setAccessible(true);
        Object provider = getProvider.invoke(null);
        return provider != null ? provider.getClass().getClassLoader() : null;
    }

    private static Object call(InvocationHandler h, Method m, Object... args) throws Throwable {
        return h.invoke(null, m, args);
    }

    public static boolean isSupported(String feature) {
        init();
        return features.contains(feature);
    }

    /** (1.3.6) The engine can darken pages itself: Android 13+, or Android 10-12 with a WebView that offers it. */
    static boolean canDarken() {
        return canDarken(Build.VERSION.SDK_INT, Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                && isSupported(FEATURE_DARKENING) && converter != null);
    }

    static boolean canDarken(int sdk, boolean glueOffersIt) {
        return sdk >= 33 || (sdk >= 29 && glueOffersIt);
    }

    /** Android 10-12: the call WebSettings only has from Android 13 on. No-op where it is not offered. */
    static void setAlgorithmicDarkeningAllowed(WebView wv, boolean allow) {
        if (wv == null || !canDarken()) {
            return;
        }
        try {
            InvocationHandler s = (InvocationHandler) call(converter, WebkitToCompatConverterBoundaryInterface.class
                    .getMethod("convertSettings", WebSettings.class), wv.getSettings());
            call(s, WebSettingsBoundaryInterface.class.getMethod("setAlgorithmicDarkeningAllowed", boolean.class),
                    Boolean.valueOf(allow));
        } catch (Throwable t) {
            VeloLog.w(TAG, "Page darkening failed", t instanceof Exception ? (Exception) t : new Exception(t));
        }
    }

    /** UA-CH metadata matching a reduced mobile browser UA with the given major version. */
    static Map<String, Object> buildUaMetadata(String major, String androidRelease) {
        String full = major + ".0.0.0";
        Map<String, Object> m = new HashMap<String, Object>();
        m.put("BRAND_VERSION_LIST", new String[][]{
                {"Chromium", major, full},
                {"Google Chrome", major, full},
                {"Not?A_Brand", "99", "99.0.0.0"}
        });
        m.put("FULL_VERSION", full);
        m.put("PLATFORM", "Android");
        m.put("PLATFORM_VERSION", androidRelease == null || androidRelease.isEmpty() ? "13.0.0" : androidRelease);
        m.put("ARCHITECTURE", "");
        m.put("MODEL", "");
        m.put("MOBILE", Boolean.TRUE);
        m.put("BITNESS", Integer.valueOf(0));
        m.put("WOW64", Boolean.FALSE);
        return m;
    }

    /**
     * Applies the browser identity to one WebView: drops X-Requested-With, sets UA client hints and
     * installs the Google sign-in compatibility script. Safe to call on any WebView version.
     */
    public static void applyBrowserIdentity(WebView wv, String userAgent, boolean desktop) {
        applyBrowserIdentity(wv, userAgent, desktop, true);
    }

    /**
     * @param chromiumHints false for a non-Chromium UA (Gecko sign-in mode): keeps the default client hints
     *                      instead of claiming Chrome brands that would contradict the UA string.
     */
    public static void applyBrowserIdentity(WebView wv, String userAgent, boolean desktop, boolean chromiumHints) {
        if (wv == null) {
            return;
        }
        init();
        if (converter == null) {
            return;
        }
        WebSettings settings = wv.getSettings();
        InvocationHandler s = null;
        try {
            s = (InvocationHandler) call(converter, WebkitToCompatConverterBoundaryInterface.class
                    .getMethod("convertSettings", WebSettings.class), settings);
        } catch (Throwable t) {
            VeloLog.w(TAG, "convertSettings failed", t instanceof Exception ? (Exception) t : new Exception(t));
        }
        if (s != null && features.contains(FEATURE_REQUESTED_WITH)) {
            try {
                call(s, WebSettingsBoundaryInterface.class.getMethod("setRequestedWithHeaderOriginAllowList", Set.class),
                        Collections.<String>emptySet());
            } catch (Throwable t) {
                VeloLog.w(TAG, "X-Requested-With allow-list failed", t instanceof Exception ? (Exception) t : new Exception(t));
            }
        }
        if (chromiumHints && s != null && features.contains(FEATURE_UA_METADATA)) {
            try {
                Map<String, Object> md = buildUaMetadata(UrlClassifier.chromeMajor(userAgent),
                        Build.VERSION.RELEASE + ".0.0");
                if (desktop) {
                    md.put("PLATFORM", "Linux");
                    md.put("PLATFORM_VERSION", "");
                    md.put("MOBILE", Boolean.FALSE);
                }
                call(s, WebSettingsBoundaryInterface.class.getMethod("setUserAgentMetadataFromMap", Map.class), md);
            } catch (Throwable t) {
                VeloLog.w(TAG, "UA metadata failed", t instanceof Exception ? (Exception) t : new Exception(t));
            }
        }
    }

    /** Runs {@code script} before any page script on the given origins (e.g. "https://accounts.google.com"). */
    public static boolean addDocumentStartScript(WebView wv, String script, String[] origins) {
        init();
        if (factory == null || wv == null || !features.contains(FEATURE_DOC_START)) {
            return false;
        }
        try {
            InvocationHandler provider = (InvocationHandler) call(factory,
                    WebViewProviderFactoryBoundaryInterface.class.getMethod("createWebView", WebView.class), wv);
            call(provider, WebViewProviderBoundaryInterface.class.getMethod("addDocumentStartJavaScript",
                    String.class, String[].class), script, origins);
            return true;
        } catch (Throwable t) {
            VeloLog.w(TAG, "Document-start script failed", t instanceof Exception ? (Exception) t : new Exception(t));
            return false;
        }
    }

    /**
     * 1.2.8: sends this app's WebView traffic for {@code hosts} (bypass-rule patterns such as
     * "example.ws", "*.example.ws") through the HTTP proxy at {@code proxy} ("127.0.0.1:port"); everything
     * else stays direct. Without reverse-bypass support every request goes through the proxy instead
     * ({@code reverse} false is never used with an empty list). Returns false when the WebView cannot.
     */
    public static boolean setProxyOverride(String proxy, String[] hosts, final Runnable applied) {
        init();
        if (factory == null || !features.contains(FEATURE_PROXY)) {
            return false;
        }
        try {
            InvocationHandler pc = (InvocationHandler) call(factory,
                    WebViewProviderFactoryBoundaryInterface.class.getMethod("getProxyController"));
            if (pc == null) {
                return false;
            }
            String[][] rules = {{"*", proxy}};
            Runnable listener = applied != null ? applied : new Runnable() {
                @Override
                public void run() {
                }
            };
            java.util.concurrent.Executor direct = new java.util.concurrent.Executor() {
                @Override
                public void execute(Runnable r) {
                    r.run();
                }
            };
            if (features.contains(FEATURE_PROXY_REVERSE)) {
                call(pc, org.chromium.support_lib_boundary.ProxyControllerBoundaryInterface.class.getMethod(
                        "setProxyOverride", String[][].class, String[].class, Runnable.class,
                        java.util.concurrent.Executor.class, boolean.class), rules, hosts, listener, direct, Boolean.TRUE);
            } else {
                // no reverse list: everything goes through the proxy (it connects other hosts normally)
                call(pc, org.chromium.support_lib_boundary.ProxyControllerBoundaryInterface.class.getMethod(
                        "setProxyOverride", String[][].class, String[].class, Runnable.class,
                        java.util.concurrent.Executor.class), rules, new String[]{"<local>"}, listener, direct);
            }
            return true;
        } catch (Throwable t) {
            VeloLog.w(TAG, "Proxy override failed", t instanceof Exception ? (Exception) t : new Exception(t));
            return false;
        }
    }

    /** Undoes {@link #setProxyOverride}: every request goes direct again. */
    public static void clearProxyOverride() {
        init();
        if (factory == null || !features.contains(FEATURE_PROXY)) {
            return;
        }
        try {
            InvocationHandler pc = (InvocationHandler) call(factory,
                    WebViewProviderFactoryBoundaryInterface.class.getMethod("getProxyController"));
            if (pc != null) {
                call(pc, org.chromium.support_lib_boundary.ProxyControllerBoundaryInterface.class.getMethod(
                        "clearProxyOverride", Runnable.class, java.util.concurrent.Executor.class), new Runnable() {
                            @Override
                            public void run() {
                            }
                        }, new java.util.concurrent.Executor() {
                            @Override
                            public void execute(Runnable r) {
                                r.run();
                            }
                        });
            }
        } catch (Throwable t) {
            VeloLog.w(TAG, "Proxy override clear failed", t instanceof Exception ? (Exception) t : new Exception(t));
        }
    }

    /** Same, for the Gecko identity used when Google refuses the Chromium one. */
    public static void prepareForGoogleSignIn(WebView wv, String userAgent, boolean gecko) {
        applyBrowserIdentity(wv, userAgent, false, !gecko);
        addDocumentStartScript(wv, gecko ? VeloGoogleSyncManager.buildGeckoShim()
                        : VeloGoogleSyncManager.buildUaDataShim(userAgent),
                new String[]{"https://accounts.google.com", "https://myaccount.google.com"});
    }
}
