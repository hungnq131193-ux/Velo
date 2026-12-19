package com.velo.browser;

/**
 * 1.1.2 background playback policy (pure, unit tested). A short pause (next video autoplay, ad break,
 * buffering, track change) keeps the media service in the foreground with its locks for
 * {@link #PAUSE_GRACE_MS}: dropping out at once let Android freeze the app with the screen off, so the
 * next video never started.
 */
final class MediaKeepAlive {

    static final long PAUSE_GRACE_MS = 90_000L;

    /** (1.3.4) The CPU lock is a short lease, renewed only while sound really comes out. */
    static final long WAKE_LEASE_MS = 10L * 60L * 1000L;
    static final long WAKE_RENEW_MS = 3L * 60L * 1000L;

    private MediaKeepAlive() {
    }

    /** {@code lastPlayingAt} / {@code now}: elapsedRealtime millis; 0 = never played. */
    static boolean inPauseGrace(long lastPlayingAt, long now) {
        return lastPlayingAt > 0L && now >= lastPlayingAt && now - lastPlayingAt < PAUSE_GRACE_MS;
    }

    /**
     * Take the CPU lock now? The first time a page starts playing: yes. Once the lease ran out (the page
     * says "playing" but nothing was heard at any renewal): only when sound is really there again.
     */
    static boolean shouldTakeLock(boolean held, boolean leasedBefore, boolean soundActive) {
        return !held && (!leasedBefore || soundActive);
    }
}
