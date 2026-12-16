package com.velo.browser;

import android.webkit.ValueCallback;
import android.webkit.WebSettings;
import android.webkit.WebView;

/**
 * "Trang web cho máy tính" (desktop site): desktop User-Agent, a 1024 px layout viewport, and zooming
 * the page out so its whole width is visible.
 */
public final class VeloDesktopMode {

    private static final String TAG = "VeloDesktopMode";

    public static final String DESKTOP_UA =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36";

    /**
     * 1.2.4: the desktop UA carries the installed WebView's real major version. A fixed "Chrome/134" next
     * to client hints of the real engine is a mismatch that bot checks treat as a forged browser.
     */
    public static String desktopUaFor(String mobileUa) {
        return "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/"
                + UrlClassifier.chromeMajor(mobileUa) + ".0.0.0 Safari/537.36";
    }

    /** Desktop layout width. */
    public static final int DESKTOP_VIEWPORT_WIDTH = 1024;

    /** Lets a delayed fit check that the tab still shows the same page in desktop mode. */
    public interface Still {
        boolean valid();
    }

    private VeloDesktopMode() {
    }

    public static void applyUserAgent(WebView wv, String mobileUa, boolean desktop, int screenWidthPx) {
        WebSettings s = wv.getSettings();
        s.setUserAgentString(desktop ? desktopUaFor(mobileUa) : mobileUa);
        VeloWebViewCompat.applyBrowserIdentity(wv, mobileUa, desktop);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        // Let the user zoom out to see the whole desktop page.
        s.setSupportZoom(true);
        s.setBuiltInZoomControls(true);
        // Open desktop pages zoomed out so the whole 1024px layout fits the screen width.
        wv.setInitialScale(desktop ? computeDesktopInitialScalePercent(screenWidthPx, DESKTOP_VIEWPORT_WIDTH) : 0);
    }

    public static void applyViewport(WebView view) {
        view.evaluateJavascript(buildDesktopViewportJs(DESKTOP_VIEWPORT_WIDTH), null);
    }

    /**
     * Desktop mode must also replace the page's {@code width=device-width} viewport, otherwise the site
     * gets a desktop User-Agent but still lays out at phone width and overflows sideways. The observer
     * keeps the override in place while the page builds its head, then disconnects.
     */
    public static String buildDesktopViewportJs(int width) {
        String content = "width=" + width;
        return "(function(){if(window.__veloDeskVp)return;window.__veloDeskVp=1;"
                + "function fix(){var ms=document.querySelectorAll('meta[name=\"viewport\" i]');"
                + "if(!ms.length){var h=document.head||document.documentElement;if(!h)return;"
                + "var m=document.createElement('meta');m.setAttribute('name','viewport');h.appendChild(m);ms=[m];}"
                + "for(var i=0;i<ms.length;i++){if(ms[i].getAttribute('content')!=='" + content + "')"
                + "ms[i].setAttribute('content','" + content + "');}}"
                + "fix();try{var mo=new MutationObserver(fix);"
                + "mo.observe(document.documentElement,{childList:true,subtree:true,attributes:true,attributeFilter:['content']});"
                + "setTimeout(function(){mo.disconnect();},8000);}catch(e){}})();";
    }

    /** WebView initial scale (percent of physical pixels per CSS pixel) that fits {@code cssWidth} on screen. */
    public static int computeDesktopInitialScalePercent(int screenWidthPx, int cssWidth) {
        if (screenWidthPx <= 0 || cssWidth <= 0) {
            return 0;
        }
        return Math.max(1, (int) Math.floor(100.0 * screenWidthPx / cssWidth));
    }

    /** Physical px per CSS px that shows a page {@code contentCssWidth} wide (>= the desktop viewport) in full. */
    public static float computeDesktopFitScale(int viewWidthPx, int contentCssWidth) {
        int w = Math.max(DESKTOP_VIEWPORT_WIDTH, Math.min(3000, contentCssWidth));
        return viewWidthPx / (float) w;
    }

    /**
     * Zooms a desktop-mode page out so its full layout width is visible. Most desktop sites are
     * 1200-1400px wide: fit the page's real width, not just the 1024px viewport. Measured twice because
     * layouts keep growing.
     */
    @SuppressWarnings("deprecation")
    public static void fitPageToWidth(final WebView view, final Still still) {
        final Runnable fit = new Runnable() {
            @Override
            public void run() {
                if (!still.valid() || view.getWidth() <= 0) {
                    return;
                }
                view.evaluateJavascript("(function(){var d=document.documentElement,b=document.body;"
                        + "return Math.max(d?d.scrollWidth:0,b?b.scrollWidth:0);})()", new ValueCallback<String>() {
                    @Override
                    public void onReceiveValue(String value) {
                        if (!still.valid() || view.getWidth() <= 0) {
                            return;
                        }
                        int cssW = DESKTOP_VIEWPORT_WIDTH;
                        try {
                            cssW = (int) Math.round(Double.parseDouble(value));
                        } catch (NumberFormatException | NullPointerException e) {
                            VeloLog.w(TAG, "Desktop width probe returned " + value, e);
                        }
                        float target = computeDesktopFitScale(view.getWidth(), cssW);
                        float cur = view.getScale();
                        if (cur > target * 1.03f) {
                            view.zoomBy(Math.max(0.02f, target / cur));
                        }
                    }
                });
            }
        };
        view.postDelayed(fit, 350L);
        view.postDelayed(fit, 1500L);
    }
}
