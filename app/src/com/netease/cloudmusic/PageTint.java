package com.netease.cloudmusic;

/**
 * Page colour for the browser bars ("màu theo trang"): which colour a page asks for and the matching
 * foreground / pill / divider colours. Pure functions, unit tested.
 *
 * <p>Source order: the page's {@code <meta name="theme-color">} (honouring its {@code media} query, the
 * same signal installed web apps use), else the solid background at the very top of the page (its
 * header), else the page background. Translucent colours are ignored.
 */
public final class PageTint {

    private PageTint() {
    }

    /**
     * Returns {@code "meta|top|body"} CSS colour strings. Cheap: a few computed-style reads, no layout
     * flush beyond elementFromPoint.
     */
    public static final String PROBE_JS = "(function(){"
            + "function bg(e){try{return getComputedStyle(e).backgroundColor||'';}catch(x){return '';}}"
            + "function solid(c){return c&&c!=='transparent'&&!/^rgba\\([^)]*,\\s*0(\\.\\d+)?\\)$/.test(c);}"
            + "var meta='';try{var ms=document.querySelectorAll('meta[name=\"theme-color\" i]');"
            + "for(var i=0;i<ms.length;i++){var md=ms[i].getAttribute('media');"
            + "if(!md||(window.matchMedia&&window.matchMedia(md).matches)){meta=ms[i].getAttribute('content')||'';break;}}}catch(x){}"
            + "var top='';try{var w=window.innerWidth||document.documentElement.clientWidth||360;"
            + "var xs=[w*0.5,w*0.12,w*0.88];for(var k=0;k<xs.length&&!top;k++){"
            + "var el=document.elementFromPoint(xs[k],2);while(el&&el.nodeType===1){var c=bg(el);"
            + "if(solid(c)){var r=el.getBoundingClientRect();if(r.top<=4&&r.width>=w*0.6)top=c;break;}"
            + "el=el.parentElement;}}}catch(x){}"
            + "var body='';try{body=bg(document.body);if(!solid(body))body=bg(document.documentElement);}catch(x){}"
            + "return meta+'|'+top+'|'+body;})()";

    /** The bar colour for a probe result, or 0 when the page gives none (use the app theme). */
    public static int pick(String probeResult) {
        if (probeResult == null) {
            return 0;
        }
        String r = probeResult.trim();
        if (r.length() >= 2 && r.charAt(0) == '"' && r.charAt(r.length() - 1) == '"') {
            r = r.substring(1, r.length() - 1); // evaluateJavascript returns a JSON string
        }
        r = r.replace("\\\"", "\"");
        String[] parts = r.split("\\|", -1);
        for (String p : parts) {
            int c = parseCssColor(p);
            if (c != 0) {
                return c;
            }
        }
        return 0;
    }

    /**
     * Parses {@code #rgb}, {@code #rgba}, {@code #rrggbb}, {@code #rrggbbaa}, {@code rgb()} and
     * {@code rgba()} (plus a few names). Returns an opaque ARGB colour, or 0 for anything invalid or
     * clearly translucent (alpha below 0.6).
     */
    public static int parseCssColor(String css) {
        if (css == null) {
            return 0;
        }
        String s = css.trim().toLowerCase(java.util.Locale.ROOT);
        if (s.isEmpty() || s.equals("transparent") || s.equals("none")) {
            return 0;
        }
        try {
            if (s.charAt(0) == '#') {
                String h = s.substring(1);
                int r;
                int g;
                int b;
                int a = 255;
                if (h.length() == 3 || h.length() == 4) {
                    r = Integer.parseInt(h.substring(0, 1), 16) * 17;
                    g = Integer.parseInt(h.substring(1, 2), 16) * 17;
                    b = Integer.parseInt(h.substring(2, 3), 16) * 17;
                    if (h.length() == 4) {
                        a = Integer.parseInt(h.substring(3, 4), 16) * 17;
                    }
                } else if (h.length() == 6 || h.length() == 8) {
                    r = Integer.parseInt(h.substring(0, 2), 16);
                    g = Integer.parseInt(h.substring(2, 4), 16);
                    b = Integer.parseInt(h.substring(4, 6), 16);
                    if (h.length() == 8) {
                        a = Integer.parseInt(h.substring(6, 8), 16);
                    }
                } else {
                    return 0;
                }
                return a < 153 ? 0 : (0xFF000000 | (r << 16) | (g << 8) | b);
            }
            if (s.startsWith("rgb")) {
                int open = s.indexOf('(');
                int close = s.lastIndexOf(')');
                if (open < 0 || close < open) {
                    return 0;
                }
                String[] v = s.substring(open + 1, close).replace('/', ',').split("[,\\s]+");
                java.util.List<String> nums = new java.util.ArrayList<String>();
                for (String x : v) {
                    if (!x.isEmpty()) {
                        nums.add(x);
                    }
                }
                if (nums.size() < 3) {
                    return 0;
                }
                int r = channel(nums.get(0));
                int g = channel(nums.get(1));
                int b = channel(nums.get(2));
                float a = 1f;
                if (nums.size() >= 4) {
                    String av = nums.get(3);
                    a = av.endsWith("%") ? Float.parseFloat(av.substring(0, av.length() - 1)) / 100f : Float.parseFloat(av);
                }
                return a < 0.6f ? 0 : (0xFF000000 | (r << 16) | (g << 8) | b);
            }
            if (s.equals("white")) {
                return 0xFFFFFFFF;
            }
            if (s.equals("black")) {
                return 0xFF000000;
            }
        } catch (RuntimeException e) {
            return 0;
        }
        return 0;
    }

    private static int channel(String v) {
        float f = v.endsWith("%") ? Float.parseFloat(v.substring(0, v.length() - 1)) * 2.55f : Float.parseFloat(v);
        return Math.max(0, Math.min(255, Math.round(f)));
    }

    /** WCAG relative luminance (0..1). */
    public static double luminance(int c) {
        return 0.2126 * lin((c >> 16) & 0xFF) + 0.7152 * lin((c >> 8) & 0xFF) + 0.0722 * lin(c & 0xFF);
    }

    private static double lin(int v) {
        double s = v / 255.0;
        return s <= 0.03928 ? s / 12.92 : Math.pow((s + 0.055) / 1.055, 2.4);
    }

    /** True when dark text reads better than light text on {@code c}. */
    public static boolean isLight(int c) {
        // contrast with black (L+0.05)/0.05 vs with white 1.05/(L+0.05): equal at L ≈ 0.179
        return luminance(c) > 0.179;
    }

    public static int foregroundFor(int bar) {
        return isLight(bar) ? 0xFF17191F : 0xFFF3F4F6;
    }

    public static int secondaryFor(int bar) {
        return blend(bar, foregroundFor(bar), 0.66f);
    }

    /** Address pill fill: the bar colour pushed slightly towards the text colour. */
    public static int pillFor(int bar) {
        return blend(bar, foregroundFor(bar), isLight(bar) ? 0.075f : 0.13f);
    }

    public static int dividerFor(int bar) {
        return blend(bar, foregroundFor(bar), 0.12f);
    }

    public static int blend(int from, int to, float t) {
        float u = Math.max(0f, Math.min(1f, t));
        int a = Math.round(((from >>> 24) & 0xFF) + ((((to >>> 24) & 0xFF) - ((from >>> 24) & 0xFF)) * u));
        int r = Math.round(((from >> 16) & 0xFF) + ((((to >> 16) & 0xFF) - ((from >> 16) & 0xFF)) * u));
        int g = Math.round(((from >> 8) & 0xFF) + ((((to >> 8) & 0xFF) - ((from >> 8) & 0xFF)) * u));
        int b = Math.round((from & 0xFF) + (((to & 0xFF) - (from & 0xFF)) * u));
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    // ------------------------------------------------------------ per-site memory

    private static final int MEMORY_SIZE = 96;
    private static final java.util.LinkedHashMap<String, Integer> MEMORY =
            new java.util.LinkedHashMap<String, Integer>(128, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(java.util.Map.Entry<String, Integer> e) {
                    return size() > MEMORY_SIZE;
                }
            };

    /** Remembers the colour last seen on a site, so the next visit paints it at once. */
    static void remember(String host, int color) {
        if (host == null || host.isEmpty()) {
            return;
        }
        synchronized (MEMORY) {
            MEMORY.put(host, color);
        }
    }

    /** Colour last seen on this site, or null if unknown (0 = the site uses the theme colour). */
    static Integer recall(String host) {
        if (host == null || host.isEmpty()) {
            return null;
        }
        synchronized (MEMORY) {
            return MEMORY.get(host);
        }
    }

    static void forgetAll() {
        synchronized (MEMORY) {
            MEMORY.clear();
        }
    }
}
