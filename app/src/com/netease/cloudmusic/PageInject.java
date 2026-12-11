package com.netease.cloudmusic;

/** Pure helpers for injecting page scripts without resending what a document already has. */
final class PageInject {

    static final char COSMETIC = 'c';
    static final char MEDIA = 'm';

    /** After this long at 100% without onPageFinished, the load UI is settled anyway. */
    static final long LOAD_SETTLE_MS = 3000L;

    /** Returns a string with {@link #COSMETIC} / {@link #MEDIA} for each piece already in the document. */
    static final String PROBE_JS = "(function(){try{var h=location.hostname||'';"
            + "return (window.__veloMediaBooted?'m':'')"
            + "+((window.__veloCosmHost===h&&(window.__veloCosmSheetOk||document.getElementById('__velo_cosmetic')))?'c':'');"
            + "}catch(e){return '';}})()";

    private PageInject() {
    }

    /** {@code probeResult} is the raw evaluateJavascript value (JSON string, or "null" on failure). */
    static boolean has(String probeResult, char piece) {
        if (probeResult == null || probeResult.length() < 2 || probeResult.charAt(0) != '"') {
            return false;
        }
        return probeResult.indexOf(piece) > 0;
    }
}
