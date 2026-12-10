package com.netease.cloudmusic;

import java.security.SecureRandom;

/**
 * Capability-token, origin, and user-gesture security validator for {@code window.__veloBridge}.
 * Blocks cross-origin ad iframes, spoofed tokens, and automated background calls without a touch gesture.
 */
public final class JsBridgeGuard {

    public static final long MAX_GESTURE_AGE_MS = 2500L;
    private static final SecureRandom RNG = new SecureRandom();
    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private JsBridgeGuard() {
    }

    public static String newSessionToken() {
        byte[] bytes = new byte[16];
        RNG.nextBytes(bytes);
        char[] out = new char[32];
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xFF;
            out[i * 2] = HEX[v >>> 4];
            out[i * 2 + 1] = HEX[v & 0x0F];
        }
        return new String(out);
    }

    public static boolean canNotify(String expectedToken, String givenToken,
                                    String mainFrameUrl, String reportedPageUrl) {
        if (!constantTimeEquals(expectedToken, givenToken)) {
            return false;
        }
        return sameHostOrigin(mainFrameUrl, reportedPageUrl);
    }

    public static boolean canRunPrivilegedAction(String expectedToken, String givenToken,
                                                 String mainFrameUrl, String reportedPageUrl,
                                                 long lastTouchUptimeMs, long nowUptimeMs) {
        if (!canNotify(expectedToken, givenToken, mainFrameUrl, reportedPageUrl)) {
            return false;
        }
        if (lastTouchUptimeMs <= 0L || nowUptimeMs < lastTouchUptimeMs) {
            return false;
        }
        return (nowUptimeMs - lastTouchUptimeMs) <= MAX_GESTURE_AGE_MS;
    }

    private static boolean sameHostOrigin(String mainFrameUrl, String reportedPageUrl) {
        if (mainFrameUrl == null || reportedPageUrl == null) {
            return false;
        }
        String mainOrigin = UrlClassifier.extractNormalizedOrigin(mainFrameUrl);
        String repOrigin = UrlClassifier.extractNormalizedOrigin(reportedPageUrl);
        return !mainOrigin.isEmpty() && mainOrigin.equals(repOrigin);
    }

    private static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null || a.isEmpty() || a.length() != b.length()) {
            return false;
        }
        int diff = 0;
        for (int i = 0; i < a.length(); i++) {
            diff |= (a.charAt(i) ^ b.charAt(i));
        }
        return diff == 0;
    }
}
